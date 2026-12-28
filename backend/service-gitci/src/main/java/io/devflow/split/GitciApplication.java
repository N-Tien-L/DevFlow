package io.devflow.split;

import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.gitci.GitCiOfflineBindingCommand;
import io.devflow.split.gitci.GitCiTaskRemovalConsumer;
import io.devflow.split.transport.OperatorReplayCommand;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;

public final class GitciApplication {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "fixture".equals(args[0])) {
            runFixture(args);
            return;
        }
        if (args.length > 0 && "replay".equals(args[0])) {
            String token = System.getenv("SPLIT_OPERATOR_REPLAY_TOKEN_FILE");
            int exit;
            try (var data = Database.openRuntimeDataSource("gitci", 2)) {
                exit = OperatorReplayCommand.run("gitci", data, token == null ? null : Path.of(token), args,
                        store -> new GitCiTaskRemovalConsumer(store)::consume);
            }
            System.exit(exit);
        }
        Database.launch("gitci", 4, args, (data, beans) -> {
            GitCiRuntime.consumeRemovals(data, beans);
            GitCiRuntime.start(data, beans);
            registerRest(data, beans);
        });
    }

    static void registerRest(DataSource data, SingletonBeanRegistry beans) {
        beans.registerSingleton("gitCiDataSource", data);
        new AnnotatedBeanDefinitionReader((BeanDefinitionRegistry) beans).register(GitCiOwnerConfiguration.class);
    }

    static byte[] loadRepositoryKey(String file) {
        if (file == null || file.isBlank()) return null;
        try {
            byte[] key = Base64.getDecoder().decode(Files.readString(Path.of(file)).strip());
            if (key.length == 32) return key;
        } catch (IOException | IllegalArgumentException invalid) {
            throw new IllegalStateException("GitCI repository key is unavailable.");
        }
        throw new IllegalStateException("GitCI repository key is unavailable.");
    }

    private static void runFixture(String[] args) throws Exception {
        String env = argValue(args, "--env", "UNKNOWN");
        String target = argValue(args, "--target", "");
        String version = argValue(args, "--version", "");
        String operator = argValue(args, "--operator", "");
        UUID workspaceId = UUID.fromString(argValue(args, "--workspace-id", ""));
        UUID boardId = UUID.fromString(argValue(args, "--board-id", ""));
        String remoteRepoId = argValue(args, "--remote-repo-id", "");
        String repoName = argValue(args, "--repo-name", "");
        String repoUrl = argValue(args, "--repo-url", "");
        String secretFile = argValue(args, "--webhook-secret-file", "");
        String keyFile = argValue(args, "--encryption-key-file", "");
        String allowlistRaw = System.getenv().getOrDefault("FIXTURE_TARGET_ALLOWLIST", "");
        Set<String> allowlist = allowlistRaw.isBlank() ? Set.of() : Set.of(allowlistRaw.split(","));
        var req = new FixtureRunRequest(
                FixtureEnvironment.valueOf(env), target, allowlist, version,
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, operator, null);
        String webhookSecret = Files.readString(Path.of(secretFile)).strip();
        byte[] aesKey = Base64.getDecoder().decode(Files.readString(Path.of(keyFile)).strip());
        try (var ds = Database.openRuntimeDataSource("gitci", 2)) {
            var res = new GitCiOfflineBindingCommand(ds).execute(
                    req, workspaceId, boardId, remoteRepoId, repoName, repoUrl, webhookSecret, aesKey);
            System.out.println("GITCI_FIXTURE_OK repositoryId=" + res.repositoryId()
                    + " signedIngestionEnabled=" + res.signedIngestionEnabled());
        }
    }

    private static String argValue(String[] args, String flag, String fallback) {
        for (int i = 0; i < args.length - 1; i++) {
            if (flag.equals(args[i])) {
                return args[i + 1];
            }
        }
        return fallback;
    }
}
