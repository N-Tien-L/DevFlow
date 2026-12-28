package io.devflow.split;

import io.devflow.gitci.internal.GitHubActionsLogs;
import io.devflow.gitci.internal.GitHubWebhookLimits;
import io.devflow.split.gitci.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.function.BiConsumer;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.SingletonBeanRegistry;

/** Workers, private reads and signed webhook ingestion. Calls GitHub only with a mounted file of log tokens. */
final class GitCiRuntime implements GitCiScopedReadGateway {
    private final ScopedReads reads = new ScopedReads("gitci");

    /** Without a token file only the local files are read, and there is no client for GitHub. */
    static GitCiLogFetchAndOutboxWorker.GitCiLogFetcher logSource(String tokens,
            GitCiLogFetchAndOutboxWorker.GitCiLogFetcher localFiles, SingletonBeanRegistry beans) throws IOException {
        if (tokens == null || tokens.isBlank()) return localFiles;
        var github = GitHubActionsLogs.load(Path.of(tokens));
        beans.registerSingleton("gitHubActionsLogs", github);
        return new GitHubLogSource(github, localFiles);
    }

    static SplitGitHubWebhookService webhookService(DataSource data, byte[] key, GitCiScopedReadGateway board,
            BiConsumer<UUID, Set<UUID>> activity) {
        return new SplitGitHubWebhookService(data, new GitHubRawWebhookVerifier(data, key), board, activity,
                new GitHubWebhookLimits()::allowRepository);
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
            var excerptReader = new GitCiScopedExcerptReader(data);
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            beans.registerSingleton("gitCiExcerptReads", ScopedReads.serve("gitci", params -> {
                var excerpt = excerptReader.read(UUID.fromString(params[5]), UUID.fromString(params[6]),
                        UUID.fromString(params[7]), Instant.now());
                return excerpt.map(value -> json.createObjectNode().put("content", value.content())
                        .put("expiresAt", value.expiresAt().toString()).toString()).orElse("null");
            }));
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
            var logs = new GitCiLogFetchAndOutboxWorker(data, source, key);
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
