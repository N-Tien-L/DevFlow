package io.devflow.split;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.devflow.gitci.internal.GitCiService;
import io.devflow.gitci.internal.GitHubActionsLogs;
import io.devflow.gitci.internal.GitHubWebhookLimits;
import io.devflow.split.gitci.*;
import io.devflow.split.transport.ErasedWorkspaces;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Function;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.SingletonBeanRegistry;

/** Workers, private reads and signed webhook ingestion. Calls GitHub only with a mounted file of log tokens. */
final class GitCiRuntime implements GitCiScopedReadGateway {
    private static final boolean EVIDENCE = Boolean.parseBoolean(System.getenv("DEVFLOW_GITCI_EVIDENCE_ENABLED"));
    private final ScopedReads reads = new ScopedReads("gitci");

    /** Without a token file only the local files are read, and there is no client for GitHub. */
    static GitCiLogFetchAndOutboxWorker.GitCiLogFetcher logSource(String tokens,
            GitCiLogFetchAndOutboxWorker.GitCiLogFetcher localFiles, SingletonBeanRegistry beans) throws IOException {
        if (tokens == null || tokens.isBlank()) return localFiles;
        var github = GitHubActionsLogs.load(Path.of(tokens), EVIDENCE);
        beans.registerSingleton("gitHubActionsLogs", github);
        return new GitHubLogSource(github, localFiles);
    }

    static SplitGitHubWebhookService webhookService(DataSource data, byte[] key, GitCiScopedReadGateway board,
            BiConsumer<UUID, Set<UUID>> activity) {
        return new SplitGitHubWebhookService(data, new GitHubRawWebhookVerifier(data, key), board, activity,
                new GitHubWebhookLimits()::allowRepository);
    }

    /** The private reads of this service. All of them are open to AI alone and name one workspace. */
    static Function<String[], String> privateReads(DataSource data) {
        return privateReads(data, EVIDENCE);
    }

    static Function<String[], String> privateReads(DataSource data, boolean evidence) {
        var excerpts = new GitCiScopedExcerptReader(data);
        var tasks = GitCiService.taskReads(data,
                Boolean.parseBoolean(System.getenv("DEVFLOW_GITCI_RESOLUTIONS_ENABLED")), evidence);
        var json = new ObjectMapper().findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        return params -> {
            UUID workspace = UUID.fromString(params[5]);
            Object answer = switch (params[4]) {
                case "excerpt" -> excerpts.read(workspace, UUID.fromString(params[6]), UUID.fromString(params[7]),
                        Instant.now()).map(value -> json.createObjectNode().put("content", value.content())
                                .put("expiresAt", value.expiresAt().toString())).orElse(null);
                case "task-git" -> tasks.findTaskGitSummaries(workspace,
                        Arrays.stream(params[6].split(",")).map(UUID::fromString).toList());
                case "project-git" -> tasks.findProjectGitFacts(workspace);
                case "task-attempt" ->
                        tasks.findLatestFailedAttemptForTask(workspace, UUID.fromString(params[6])).orElse(null);
                case "failure-context" ->
                        tasks.findFailureContext(workspace, UUID.fromString(params[6])).orElse(null);
                case "failure-evidence" ->
                        tasks.findFailureEvidence(workspace, UUID.fromString(params[6])).orElse(null);
                case "linked-attempt" -> tasks.findLinkedFailedAttemptForTask(workspace, UUID.fromString(params[6]),
                        new String(Base64.getUrlDecoder().decode(params[7]), StandardCharsets.UTF_8)).orElse(null);
                default -> throw new IllegalArgumentException();
            };
            try {
                return json.writeValueAsString(answer);
            } catch (JsonProcessingException impossible) {
                throw new IllegalStateException(impossible);
            }
        };
    }

    /** Also runs without a repository key, so that no removal waits and a deleted workspace can be erased. */
    static void consumeRemovals(DataSource data, SingletonBeanRegistry beans) {
        if (System.getenv("SPLIT_BROKER_PASSWORD_FILE") == null) return;
        var store = new JdbcSplitTransportStore(data, null);
        beans.registerSingleton("gitTaskRemovals", BrokerLoop.consume("gitci", Management.meters(beans), store,
                new GitCiTaskRemovalConsumer(store)::consume));
        beans.registerSingleton("gitCiExcerptReads", ScopedReads.serve("gitci", privateReads(data),
                server -> ErasureCalls.register(server, "gitci", SplitRuntimeEndpoints.loadInternalHmacKey(),
                        new ScopedReads("gitci"), erasers(data))));
    }

    static Map<ErasureCalls.Subject, ErasureCalls.Eraser> erasers(DataSource data) {
        return Map.of(ErasureCalls.Subject.WORKSPACE, workspace -> {
            GitCiWorkspaceErasure.erase(data, workspace);
            return ErasureCalls.Answer.ERASED;
        }, ErasureCalls.Subject.USER, user -> {
            // The texts belong to their workspaces and stay without the name.
            ErasedWorkspaces.inTransaction(data, conn -> {
                for (String column : List.of("confirmed_by", "approved_by")) {
                    ErasedWorkspaces.execute(conn, "UPDATE ci_failure_resolutions SET " + column + " = NULL WHERE "
                            + column + " = ?", user);
                }
            });
            return ErasureCalls.Answer.ERASED;
        });
    }

    static void start(DataSource data, SingletonBeanRegistry beans) {
        byte[] key = GitciApplication.loadRepositoryKey(System.getenv("SPLIT_GITCI_KEY_FILE"));
        if (key == null) return;
        try {
            var meters = Management.meters(beans);
            var hints = new GitCiActivityHints(new ScopedReads("gitci"), new RealtimeRelay("gitci", meters), meters);
            beans.registerSingleton("realtimeRelay", hints);
            var service = webhookService(data, key, new GitCiRuntime(), hints::changed);
            beans.registerSingleton("signedWebhookService", service);
            beans.registerSingleton("signedWebhook", new SplitGitHubWebhookHttpServer(service, Clock.systemUTC(), 8082));
            beans.registerSingleton("gitRelay", BrokerLoop.start("gitci", meters, broker -> {
                for (String queue : List.of("board", "notification", "ai")) broker.declareAndBindDestinationQueue(queue);
                var relay = new GitCiOutboxRelayWorker(data, broker);
                while (!Thread.currentThread().isInterrupted()) {
                    if (!relay.relayOne(Instant.now())) Thread.sleep(300);
                }
            }));
            GitCiLogFetchAndOutboxWorker.GitCiLogFetcher source = (repo, remote, run, attempt, sha) -> {
                if (!run.matches("[0-9]+") || !sha.matches("[0-9a-f]{40}")) throw new IOException();
                Path file = Path.of("/run/ci-logs", repo.toString(), run + "-" + attempt + "-" + sha);
                try (var stream = Files.newInputStream(file)) {
                    byte[] raw = stream.readNBytes(1048577);
                    if (raw.length > 1048576) throw new IOException();
                    return new String(raw, java.nio.charset.StandardCharsets.UTF_8);
                }
            };
            source = logSource(System.getenv("SPLIT_GITCI_GITHUB_LOG_TOKENS_FILE"), source, beans);
            var logs = new GitCiLogFetchAndOutboxWorker(data, source, key, !EVIDENCE ? null : outcome ->
                    meters.counter("devflow.gitci.ci.evidence", "outcome", outcome).increment());
            var clusters = new SplitCiFailureClusterRecoveryService(data);
            var localJobErrors = meters.counter("devflow.split.gitci.jobs.errors");
            var worker = Thread.ofPlatform().daemon(true).name("gitci-local-jobs").start(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        logs.runOne(Instant.now());
                        clusters.recoverOne(Instant.now());
                    } catch (Exception failure) {
                        localJobErrors.increment();
                        org.slf4j.LoggerFactory.getLogger(GitCiRuntime.class).warn("GitCI local job unavailable");
                    }
                    try { Thread.sleep(1000); } catch (InterruptedException stop) { return; }
                }
            });
            beans.registerSingleton("gitJobs", BrokerLoop.stopping(worker));
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    public Optional<UUID> findUserIdByGitHubId(long id) {
        return reads.get("auth", "actor/" + id).lines().findFirst().map(UUID::fromString);
    }

    public boolean isWorkspaceMember(UUID workspace, UUID user) {
        return reads.member(workspace, user);
    }

    public boolean boardBelongsToWorkspace(UUID workspace, UUID board) {
        return Boolean.parseBoolean(reads.get("board", "board/" + workspace + "/" + board));
    }

    public Optional<Boolean> checkTaskInWorkspace(UUID workspace, UUID task) {
        return Optional.of(Boolean.parseBoolean(reads.get("board", "task/" + workspace + "/" + task)));
    }

    public Map<String, ResolvedTaskRef> resolveTaskReferences(UUID workspace, UUID board, List<String> keys) {
        if (keys.isEmpty()) return Map.of();
        if (keys.size() > MAX_BATCH_SIZE) throw new IllegalArgumentException();
        var result = new HashMap<String, ResolvedTaskRef>();
        reads.get("board", "refs/" + workspace + "/" + board + "/" + String.join(",", keys)).lines().forEach(row -> {
            String[] parts = row.split(":");
            String key = String.format(Locale.ROOT, "T-%03d", Integer.parseInt(parts[0]));
            if (keys.contains(key)) result.put(key, new ResolvedTaskRef(UUID.fromString(parts[1]), board, workspace, key, false));
        });
        return result;
    }
}
