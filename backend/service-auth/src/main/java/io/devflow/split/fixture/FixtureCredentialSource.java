package io.devflow.split.fixture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;

/**
 * Supplies plaintext fixture account passwords exclusively to the BCrypt encoder during
 * offline Auth bootstrap. Reads vault/secret files when configured; otherwise generates
 * CSPRNG disposable passwords that are never persisted, logged, or placed in manifests.
 */
@FunctionalInterface
public interface FixtureCredentialSource {

    String passwordFor(String logicalUserStep);

    static FixtureCredentialSource randomGenerated() {
        SecureRandom rng = new SecureRandom();
        return logicalUserStep -> {
            byte[] entropy = new byte[32];
            rng.nextBytes(entropy);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        };
    }

    static FixtureCredentialSource fromEnvironmentOrRandom(Map<String, String> env) {
        FixtureCredentialSource fallback = randomGenerated();
        return logicalUserStep -> {
            String varName = switch (logicalUserStep) {
                case AuthBootstrapPlan.STEP_USER_OWNER -> "FIXTURE_OWNER_PASSWORD_FILE";
                case AuthBootstrapPlan.STEP_USER_MEMBER -> "FIXTURE_MEMBER_PASSWORD_FILE";
                case AuthBootstrapPlan.STEP_USER_OUTSIDER -> "FIXTURE_OUTSIDER_PASSWORD_FILE";
                default -> throw new IllegalArgumentException("Unknown user step: " + logicalUserStep);
            };
            String path = env.get(varName);
            if (path == null || path.isBlank()) {
                return fallback.passwordFor(logicalUserStep);
            }
            try {
                String value = Files.readString(Path.of(path.trim())).strip();
                if (value.isEmpty()) {
                    throw new IllegalStateException("Password file is empty: " + varName);
                }
                return value;
            } catch (IOException ex) {
                throw new IllegalStateException("Cannot read password file configured by " + varName, ex);
            }
        };
    }
}
