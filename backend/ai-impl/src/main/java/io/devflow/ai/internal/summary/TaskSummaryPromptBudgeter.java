package io.devflow.ai.internal.summary;

import io.devflow.ai.api.TaskSummaryGitContext;
import io.devflow.ai.api.TaskSummarySelectionStrategy;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Dynamically budgets task metadata, optional Git/CI context, and newest-first comments so that the assembled
 * prompt strictly fits within {@code devflow.ai.chat.max-prompt-chars} (T-073 D4).
 */
final class TaskSummaryPromptBudgeter {

    static final int MAX_TITLE_CHARS = 200;
    static final int MAX_STATUS_CHARS = 64;
    static final int MAX_DESCRIPTION_CHARS = 2_000;
    static final int MAX_GIT_BLOCK_CHARS = 1_200;
    static final int MAX_FACTS_BLOCK_CHARS = 2_500;
    static final int MAX_CHECKLIST_ITEMS = 30;
    static final int MAX_SINGLE_COMMENT_CHARS = 1_000;
    static final int MIN_COMMENT_BUDGET_CHARS = 80;
    static final int MAX_AUTHOR_CHARS = 80;
    private static final int MIN_COMMENT_BODY_CHARS = 16;

    private TaskSummaryPromptBudgeter() {
    }

    record BudgetedPrompt(
            String systemPrompt,
            String userPrompt,
            int includedCommentCount,
            int totalCommentCount,
            boolean truncated,
            TaskSummarySelectionStrategy selectionStrategy,
            boolean gitContextIncluded) {
    }

    static BudgetedPrompt assemble(
            TaskCommentThread thread,
            TaskSummaryGitContext gitContext,
            int maxPromptChars) {
        return assemble(TaskSummaryPrompts.SYSTEM, thread, gitContext, maxPromptChars);
    }

    static BudgetedPrompt assemble(
            String systemPrompt,
            TaskCommentThread thread,
            TaskSummaryGitContext gitContext,
            int maxPromptChars) {
        return assemble(systemPrompt, thread, gitContext, TaskSummaryService.Facts.NONE, maxPromptChars);
    }

    /** {@code facts} is null when they could not be read. */
    static BudgetedPrompt assemble(
            String systemPrompt,
            TaskCommentThread thread,
            TaskSummaryGitContext gitContext,
            TaskSummaryService.Facts facts,
            int maxPromptChars) {
        Objects.requireNonNull(systemPrompt, "systemPrompt must not be null");
        Objects.requireNonNull(thread, "thread must not be null");

        int formatOverhead = AiChatGateway.structuredFormatOverheadChars(TaskSummaryLlmDraft.class);
        int availableUserChars = Math.max(
                0, maxPromptChars - systemPrompt.length() - formatOverhead - TaskSummaryPrompts.FRAMING_RESERVE);
        boolean anyTextTrimmed = false;

        // 1. Sanitize and bound core task metadata.
        if (AiTextSanitizer.hasOverlongToken(thread.title()) || AiTextSanitizer.hasOverlongToken(thread.description())) {
            anyTextTrimmed = true;
        }
        String rawTitle = AiTextSanitizer.sanitizeSingleLine(thread.title());
        String title = rawTitle.isEmpty() ? "(untitled)" : rawTitle;
        if (title.length() > MAX_TITLE_CHARS) {
            title = AiTextSanitizer.truncateWithEllipsis(title, MAX_TITLE_CHARS);
            anyTextTrimmed = true;
        }

        String rawStatus = AiTextSanitizer.sanitizeSingleLine(thread.status());
        String status = rawStatus.isEmpty() ? "unknown" : AiTextSanitizer.truncate(rawStatus, MAX_STATUS_CHARS);

        String rawDescription = AiTextSanitizer.sanitize(thread.description());
        String description = rawDescription;
        if (description.length() > MAX_DESCRIPTION_CHARS) {
            description = AiTextSanitizer.truncateWithEllipsis(description, MAX_DESCRIPTION_CHARS);
            anyTextTrimmed = true;
        }

        String taskBlock = formatTaskBlock(title, status, description);
        if (taskBlock.length() > availableUserChars) {
            String headerWithoutDesc = formatTaskBlock(title, status, "");
            int descAllowance = Math.max(0, availableUserChars - headerWithoutDesc.length());
            if (descAllowance > 0 && !description.isEmpty()) {
                description = AiTextSanitizer.truncateWithEllipsis(description, descAllowance);
                anyTextTrimmed = true;
                taskBlock = formatTaskBlock(title, status, description);
            } else {
                if (!description.isEmpty()) {
                    anyTextTrimmed = true;
                }
                taskBlock = AiTextSanitizer.truncate(formatTaskBlock(title, status, ""), availableUserChars);
                if (taskBlock.length() < headerWithoutDesc.length()) {
                    anyTextTrimmed = true;
                }
            }
        }

        // The checklist, due date and blockers stand with the task, in front of Git and the comments.
        String factsBlock = formatFactsBlock(facts);
        int factsAllowance = Math.min(MAX_FACTS_BLOCK_CHARS, Math.max(0, availableUserChars - taskBlock.length()));
        if (factsBlock.length() > factsAllowance) {
            factsBlock = AiTextSanitizer.truncate(factsBlock, factsAllowance);
            anyTextTrimmed = true;
        }
        if (facts != null && facts.checklist().size() > MAX_CHECKLIST_ITEMS) {
            anyTextTrimmed = true;
        }
        taskBlock += factsBlock;

        int remainingAfterTask = Math.max(0, availableUserChars - taskBlock.length());

        // 2. Optional sanitized Git/CI context block (<= 1,200 chars).
        String gitBlock = "";
        if (gitContext != null && remainingAfterTask > 0) {
            String formattedGit = formatGitBlock(gitContext);
            int gitAllowance = Math.min(MAX_GIT_BLOCK_CHARS, remainingAfterTask);
            if (formattedGit.length() > gitAllowance) {
                gitBlock = AiTextSanitizer.truncateWithEllipsis(formattedGit, gitAllowance);
                anyTextTrimmed = true;
            } else {
                gitBlock = formattedGit;
            }
        } else if (gitContext != null) {
            anyTextTrimmed = true;
        }

        int remainingCommentBudget = Math.max(0, availableUserChars - taskBlock.length() - gitBlock.length());

        // 3. Walk Board's newest-first comment list (up to TaskCommentThread.MAX_COMMENTS = 200).
        List<TaskCommentExcerpt> sourceComments = thread.comments();
        int cap = Math.min(sourceComments.size(), TaskCommentThread.MAX_COMMENTS);
        List<String> selectedNewestFirst = new ArrayList<>();

        for (int i = 0; i < cap; i++) {
            if (remainingCommentBudget < MIN_COMMENT_BUDGET_CHARS) {
                break;
            }
            TaskCommentExcerpt comment = sourceComments.get(i);
            if (comment == null) {
                continue;
            }
            String author = AiTextSanitizer.sanitizeSingleLine(comment.authorDisplayName());
            if (author.isEmpty()) {
                author = "Member";
            } else if (author.length() > MAX_AUTHOR_CHARS) {
                author = AiTextSanitizer.truncate(author, MAX_AUTHOR_CHARS);
            }
            String timestamp = comment.createdAt() == null ? "unknown" : comment.createdAt().toString();
            String prefix = "[" + timestamp + "] " + author + ": ";
            int entryOverhead = prefix.length() + 1; // +1 for trailing newline
            int maxBodyChars = Math.min(MAX_SINGLE_COMMENT_CHARS, remainingCommentBudget - entryOverhead);
            if (maxBodyChars < MIN_COMMENT_BODY_CHARS) {
                break;
            }

            if (AiTextSanitizer.hasOverlongToken(comment.content())) {
                anyTextTrimmed = true;
            }
            String sanitizedContent = AiTextSanitizer.sanitize(comment.content());
            String body;
            if (sanitizedContent.isEmpty()) {
                body = "(empty)";
            } else if (sanitizedContent.length() > maxBodyChars) {
                body = AiTextSanitizer.truncateWithEllipsis(sanitizedContent, maxBodyChars);
                anyTextTrimmed = true;
            } else {
                body = sanitizedContent;
            }

            String entry = prefix + body;
            selectedNewestFirst.add(entry);
            remainingCommentBudget -= (entry.length() + 1);
        }

        // 4. Reverse selected comments into chronological order (createdAt ASC, id ASC) for prompting.
        List<String> chronologicalComments = new ArrayList<>(selectedNewestFirst);
        Collections.reverse(chronologicalComments);

        int includedCommentCount = chronologicalComments.size();
        int totalCommentCount = Math.max(thread.totalCommentCount(), sourceComments.size());
        TaskSummarySelectionStrategy selectionStrategy = includedCommentCount < totalCommentCount
                ? TaskSummarySelectionStrategy.NEWEST_FIRST
                : TaskSummarySelectionStrategy.ALL;
        boolean truncated = includedCommentCount < totalCommentCount || thread.truncated() || anyTextTrimmed;

        String userPrompt = TaskSummaryPrompts.user(taskBlock, gitBlock, chronologicalComments);
        if (systemPrompt.length() + formatOverhead + userPrompt.length() > maxPromptChars) {
            throw new AiPromptRejectedException(
                    "AI_PROMPT_TOO_LARGE", "The request is too large for the AI assistant.");
        }

        boolean gitContextIncluded = !gitBlock.isEmpty();
        return new BudgetedPrompt(
                systemPrompt,
                userPrompt,
                includedCommentCount,
                totalCommentCount,
                truncated,
                selectionStrategy,
                gitContextIncluded);
    }

    private static String formatTaskBlock(String title, String status, String description) {
        return "Title: " + title + "\n"
                + "Status: " + status + "\n"
                + "Description: " + (description.isEmpty() ? "(none)" : description);
    }

    /** Empty for a task without any of them. Each line starts with a line break. */
    private static String formatFactsBlock(TaskSummaryService.Facts facts) {
        if (facts == null) {
            return "";
        }
        StringBuilder block = new StringBuilder();
        if (facts.dueAt() != null) {
            block.append("\nDue: ").append(facts.dueAt());
        }
        if (!facts.checklist().isEmpty()) {
            block.append("\nChecklist:");
            facts.checklist().stream().limit(MAX_CHECKLIST_ITEMS).forEach(item -> block
                    .append(item.done() ? "\n- [x] " : "\n- [ ] ").append(line(item.title())));
        }
        if (!facts.blockers().isEmpty()) {
            block.append("\nBlocked by unfinished tasks:");
            facts.blockers().forEach(blocker -> block.append("\n- ").append(line(blocker.key())).append(": ")
                    .append(line(blocker.title())));
        }
        return block.toString();
    }

    private static String line(String text) {
        String clean = AiTextSanitizer.sanitizeSingleLine(text);
        return clean.isEmpty() ? "(untitled)" : AiTextSanitizer.truncate(clean, MAX_TITLE_CHARS);
    }

    private static String formatGitBlock(TaskSummaryGitContext git) {
        StringBuilder sb = new StringBuilder();
        sb.append("Commits: ").append(git.commitCount());
        if (git.latestCommitShortSha() != null && !git.latestCommitShortSha().isBlank()) {
            sb.append(" (latest ").append(AiTextSanitizer.sanitizeSingleLine(git.latestCommitShortSha()));
            if (git.latestCommitAt() != null) {
                sb.append(" at ").append(git.latestCommitAt());
            }
            String preview = AiTextSanitizer.sanitizeSingleLine(git.latestCommitMessagePreview());
            if (!preview.isEmpty()) {
                sb.append(": ").append(preview);
            }
            sb.append(")");
        }
        sb.append("\nPull Requests: ").append(git.prCount()).append(" (").append(git.openPrCount()).append(" open)");
        if (git.primaryPrNumber() != null) {
            sb.append(" primary #").append(git.primaryPrNumber());
            String prStatus = AiTextSanitizer.sanitizeSingleLine(git.primaryPrStatus());
            if (!prStatus.isEmpty()) {
                sb.append(" [").append(prStatus).append("]");
            }
            String prTitle = AiTextSanitizer.sanitizeSingleLine(git.primaryPrTitle());
            if (!prTitle.isEmpty()) {
                sb.append(" ").append(prTitle);
            }
        }
        if (git.ciStatus() != null || git.ciConclusion() != null) {
            sb.append("\nCI: status=").append(nonBlankOrUnknown(git.ciStatus()));
            if (git.ciConclusion() != null && !git.ciConclusion().isBlank()) {
                sb.append(" conclusion=").append(AiTextSanitizer.sanitizeSingleLine(git.ciConclusion()));
            }
            if (git.ciStaleForLatestCommit()) {
                sb.append(" (stale for latest commit)");
            }
        }
        return sb.toString();
    }

    private static String nonBlankOrUnknown(String value) {
        String cleaned = AiTextSanitizer.sanitizeSingleLine(value);
        return cleaned.isEmpty() ? "unknown" : cleaned;
    }
}
