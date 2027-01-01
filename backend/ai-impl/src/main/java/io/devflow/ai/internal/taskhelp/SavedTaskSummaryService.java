package io.devflow.ai.internal.taskhelp;

import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.ai.api.TaskSummaryGitContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.devflow.ai.api.SavedTaskSummary;
import io.devflow.ai.api.SavedTaskSummary.State;
import io.devflow.ai.api.TaskSummaryProposal;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.summary.TaskSummaryService;
import io.devflow.ai.internal.taskhelp.TaskHelpCalls.Counted;
import io.devflow.board.api.TaskChecklistItem;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** One summary for each task and language, made by the model only when a member asks and the task has changed. */
@Service
public class SavedTaskSummaryService {
    /** Raise it when the prompt changes so much that every stored text should count as old. */
    private static final int PROMPT_VERSION = 2;
    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule());

    private final TaskHelpCalls calls;
    private final TaskSummaryService summaries;
    private final TaskSummaryStore store;
    private final AiRateLimiter aiLimit;
    private final LogSanitizer secrets;

    SavedTaskSummaryService(TaskHelpCalls calls, TaskSummaryService summaries, TaskSummaryStore store,
            AiRateLimiter aiLimit, LogSanitizer secrets) {
        this.calls = calls;
        this.summaries = summaries;
        this.store = store;
        this.aiLimit = aiLimit;
        this.secrets = secrets;
    }

    /**
     * @param taskHash of the input without Git, for the time when Git cannot be read
     * @param coreHash also without checklist, due date and blockers, for the time when those cannot be read
     */
    private record Content(String taskHash, String coreHash, String overview, List<String> decisions,
            List<String> openQuestions, List<String> nextActions) {
    }

    /**
     * @param task null when checklist or blockers could not be read
     * @param all  null when they or Git could not be read
     */
    private record Hashes(String core, String task, String all) {
    }

    public SavedTaskSummary read(UUID user, UUID taskId, String language) {
        return calls.run("summary_read", user, taskId, workspace -> {
            SavedTaskSummary found = view(workspace, taskId, language, hashes(summaries.load(workspace, taskId)));
            return new Counted<>(found, found.state() == State.READY && found.stale() ? "stale" : tag(found));
        });
    }

    public SavedTaskSummary make(UUID user, UUID taskId, String language) {
        return calls.run("summary_make", user, taskId, workspace -> make(user, workspace, taskId, language));
    }

    private Counted<SavedTaskSummary> make(UUID user, UUID workspace, UUID taskId, String language) {
        TaskSummaryService.Input input = summaries.load(workspace, taskId);
        Hashes hashes = hashes(input);
        if (!input.gitKnown()) {
            SavedTaskSummary found = view(workspace, taskId, language, hashes);
            if (found.state() == State.GENERATING || found.state() == State.READY && !found.stale()) {
                return existing(found);
            }
            // A text made without Git facts would look complete.
            throw AiApiException.serviceUnavailable("GITCI_DATA_UNAVAILABLE",
                    "Linked Git and CI activity could not be loaded. Please try again later.");
        }
        if (input.facts() == null) {
            // A hash without them would call a text current that may not be.
            throw AiApiException.projectDataUnavailable();
        }
        summaries.requireInput(input);
        Optional<UUID> claim = store.claim(workspace, taskId, language, hashes.all());
        if (claim.isEmpty()) {
            return existing(view(workspace, taskId, language, hashes));
        }
        boolean saved = false;
        try {
            aiLimit.check(user, AiFeature.TASK_SUMMARY.tag());
            TaskSummaryProposal made = summaries.generate(workspace, taskId, safe(input), language);
            saved = store.save(workspace, taskId, language, claim.get(), hashes.all(),
                    json(new Content(hashes.task(), hashes.core(), made.overview(), made.decisions(), made.openQuestions(), made.nextActions())));
        } finally {
            if (!saved) {
                store.release(taskId, language, claim.get());
            }
        }
        return new Counted<>(view(workspace, taskId, language, hashes), saved ? "made" : "lost");
    }

    /** The text is stored and shared, so no secret of a member may get into it. */
    private TaskSummaryService.Input safe(TaskSummaryService.Input input) {
        TaskCommentThread thread = input.thread();
        TaskSummaryGitContext git = input.git();
        return new TaskSummaryService.Input(new TaskCommentThread(thread.taskId(), thread.workspaceId(),
                thread.boardId(), safe(thread.title()), safe(thread.description()), thread.status(), thread.active(),
                thread.totalCommentCount(), thread.truncated(), thread.comments().stream().map(comment ->
                        new TaskCommentExcerpt(comment.id(), comment.authorDisplayName(), safe(comment.content()),
                                comment.createdAt())).toList()),
                git == null ? null : new TaskSummaryGitContext(git.commitCount(), git.latestCommitShortSha(),
                        safe(git.latestCommitMessagePreview()), git.latestCommitAt(), git.prCount(), git.openPrCount(),
                        git.primaryPrNumber(), safe(git.primaryPrTitle()), git.primaryPrStatus(), git.ciStatus(),
                        git.ciConclusion(), git.ciStaleForLatestCommit()), input.gitKnown(), safe(input.facts()));
    }

    private TaskSummaryService.Facts safe(TaskSummaryService.Facts facts) {
        return new TaskSummaryService.Facts(facts.checklist().stream()
                .map(item -> new TaskChecklistItem(safe(item.title()), item.done())).toList(), facts.dueAt(),
                facts.blockers().stream().map(blocker -> new TaskSummaryService.Blocking(blocker.key(),
                        safe(blocker.title()))).toList());
    }

    private String safe(String text) {
        return text == null ? null : secrets.sanitize(AiTextSanitizer.sanitize(secrets.sanitize(text)));
    }

    private static Counted<SavedTaskSummary> existing(SavedTaskSummary found) {
        return new Counted<>(found, found.state() == State.READY ? "reused" : tag(found));
    }

    private static String tag(SavedTaskSummary summary) {
        return summary.state().name().toLowerCase(Locale.ROOT);
    }

    private SavedTaskSummary view(UUID workspace, UUID taskId, String language, Hashes now) {
        TaskSummaryStore.Row row = store.find(workspace, taskId, language).orElse(null);
        boolean claimed = row != null && row.claimed();
        if (row == null || row.content() == null) {
            return new SavedTaskSummary(claimed ? State.GENERATING : State.NONE, false, null, List.of(), List.of(),
                    List.of(), null);
        }
        Content text;
        try {
            text = JSON.readValue(row.content(), Content.class);
        } catch (JsonProcessingException unreadable) {
            throw new IllegalStateException("Stored summary is unreadable");
        }
        boolean stale = now.all() != null ? !now.all().equals(row.inputHash())
                : now.task() != null ? !now.task().equals(text.taskHash()) : !now.core().equals(text.coreHash());
        return new SavedTaskSummary(claimed ? State.GENERATING : State.READY, stale, text.overview(),
                text.decisions(), text.openQuestions(), text.nextActions(), row.createdAt());
    }

    /** Names of authors are left out, because a renamed member does not make a summary old. */
    private static Hashes hashes(TaskSummaryService.Input input) {
        TaskCommentThread thread = input.thread();
        String core = sha256(PROMPT_VERSION, thread.title(), thread.description(), thread.status(),
                thread.comments().stream().map(comment -> Arrays.asList(comment.createdAt(), comment.content()))
                        .toList());
        String task = input.facts() == null ? null : sha256(core, input.facts());
        return new Hashes(core, task, task != null && input.gitKnown() ? sha256(task, input.git()) : null);
    }

    private static String sha256(Object... parts) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(parts)));
        } catch (NoSuchAlgorithmException | JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String json(Content content) {
        try {
            return JSON.writeValueAsString(content);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
