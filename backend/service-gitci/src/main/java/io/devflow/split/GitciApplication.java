package io.devflow.split;

import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.gitci.GitCiOfflineBindingCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;

public final class GitciApplication {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "fixture".equals(args[0])) {
            runFixture(args);
            return;
        }
        Database.launch("gitci", 4, args, GitCiRuntime::start);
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
