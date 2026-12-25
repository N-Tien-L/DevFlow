package io.devflow.split.fixture;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureKey;
import io.devflow.split.contract.fixture.FixtureParticipantManifest;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.contract.fixture.FixtureRunResult;
import io.devflow.split.contract.fixture.FixtureRunStatus;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * Offline operator CLI entrypoint invoked via {@code AuthApplication bootstrap ...}.
 *
 * <p>Never starts an HTTP server. Refuses invalid environments, targets, invocation modes,
 * and client suppression flags before opening a database connection.
 */
public final class AuthBootstrapCli {

    private static final ObjectMapper JSON = new ObjectMapper();

    private AuthBootstrapCli() {
    }

    public static int run(String[] args) throws IOException {
        return run(args, System.getenv(), System.out, System.err);
    }

    public static int run(String[] args, Map<String, String> env, PrintStream out, PrintStream err)
            throws IOException {
        ParsedOptions options;
        try {
            options = parseArgs(args, env);
        } catch (IllegalArgumentException ex) {
            err.println("REFUSED_INVALID_INVOCATION: " + ex.getMessage());
            return 2;
        }

        // Evaluate all guards strictly before opening any DB connection or writing files.
        FixtureRunResult preflight = FixtureGuard.validate(options.request()).orElse(null);
        if (preflight != null) {
            err.println(preflight.status() + ": " + preflight.reason());
            return 1;
        }

        try (HikariDataSource dataSource = openAuthDataSource(env)) {
            if (!isOwnedAuthDatabase(dataSource)) {
                err.println("REFUSED_UNLISTED_TARGET: Database identity check failed for devflow_auth");
                return 1;
            }
            AuthBootstrapJdbcExecutor executor = new AuthBootstrapJdbcExecutor(
                    dataSource,
                    new BCryptPasswordEncoder(),
                    FixtureCredentialSource.fromEnvironmentOrRandom(env),
                    Clock.systemUTC());
            FixtureRunResult result = executor.execute(options.request());
            if (result.status() != FixtureRunStatus.COMPLETED) {
                err.println(result.status() + ": " + result.reason());
                return 1;
            }
            if (options.manifestOut() != null && result.manifest() != null) {
                writeProtectedManifest(options.manifestOut(), result.manifest());
            }
            out.println("COMPLETED: " + result.reason());
            return 0;
        }
    }

    static ParsedOptions parseArgs(String[] args, Map<String, String> env) {
        String envRaw = env.getOrDefault("FIXTURE_ENV", "UNKNOWN");
        String target = env.getOrDefault("FIXTURE_TARGET", "");
        String allowlistRaw = env.getOrDefault("FIXTURE_TARGET_ALLOWLIST", "");
        String version = env.getOrDefault("FIXTURE_VERSION", "");
        String operator = env.getOrDefault("FIXTURE_OPERATOR_ID", "");
        String interruptAfter = null;
        String modeRaw = FixtureInvocationMode.OFFLINE_OPERATOR_CLI.name();
        boolean suppressionFlag = false;
        Path manifestOut = null;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--env" -> envRaw = nextValue(args, ++i, "--env");
                case "--target" -> target = nextValue(args, ++i, "--target");
                case "--version" -> version = nextValue(args, ++i, "--version");
                case "--operator" -> operator = nextValue(args, ++i, "--operator");
                case "--interrupt-after" -> interruptAfter = nextValue(args, ++i, "--interrupt-after");
                case "--invocation-mode" -> modeRaw = nextValue(args, ++i, "--invocation-mode");
                case "--manifest-out" -> manifestOut = Path.of(nextValue(args, ++i, "--manifest-out"));
                case "--client-suppression-flag" -> suppressionFlag = true;
                default -> throw new IllegalArgumentException("Unexpected bootstrap option: " + arg);
            }
        }

        FixtureEnvironment environment = parseEnvironment(envRaw);
        FixtureInvocationMode invocationMode = parseInvocationMode(modeRaw);
        Set<String> allowlist = Arrays.stream(allowlistRaw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());

        return new ParsedOptions(
                new FixtureRunRequest(
                        environment,
                        target,
                        allowlist,
                        version,
                        invocationMode,
                        suppressionFlag,
                        operator,
                        interruptAfter),
                manifestOut);
    }

    private static FixtureEnvironment parseEnvironment(String raw) {
        if (raw == null || raw.isBlank()) {
            return FixtureEnvironment.UNKNOWN;
        }
        try {
            return FixtureEnvironment.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return FixtureEnvironment.UNKNOWN;
        }
    }

    private static FixtureInvocationMode parseInvocationMode(String raw) {
        try {
            return FixtureInvocationMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Unknown invocation mode: " + raw);
        }
    }

    private static String nextValue(String[] args, int index, String flag) {
        if (index >= args.length) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[index];
    }

    private static HikariDataSource openAuthDataSource(Map<String, String> env) throws IOException {
        if (!env.getOrDefault("DB_NAME", "devflow_auth").equals("devflow_auth")) {
            throw new IllegalStateException("Invalid database identity; expected devflow_auth");
        }
        String host = env.getOrDefault("DB_HOST", "postgres");
        String tls = env.getOrDefault("DB_SSLMODE", "disable");
        if (!host.matches("[a-zA-Z0-9.-]+") || !tls.matches("disable|verify-full")) {
            throw new IllegalArgumentException("Invalid database host or SSL mode");
        }
        int port = Integer.parseInt(env.getOrDefault("DB_PORT", "5432"));
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Invalid DB_PORT");
        }
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:postgresql://" + host + ":" + port + "/devflow_auth");
        config.addDataSourceProperty("sslmode", tls);
        if ("verify-full".equals(tls)) {
            config.addDataSourceProperty("sslrootcert", env.getOrDefault("DB_SSLROOTCERT", "/run/secrets/db_ca"));
        }
        config.addDataSourceProperty("connectTimeout", "4");
        config.addDataSourceProperty("socketTimeout", "30");
        config.addDataSourceProperty("logServerErrorDetail", "false");
        config.setUsername("auth_runtime");
        config.setPassword(Files.readString(Path.of(env.getOrDefault("DB_PASSWORD_FILE", "/run/secrets/db_password"))).strip());
        config.setMaximumPoolSize(2);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(4000);
        return new HikariDataSource(config);
    }

    private static boolean isOwnedAuthDatabase(HikariDataSource dataSource) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT current_database() = 'devflow_auth'
                        AND current_user = 'auth_runtime'
                        AND EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pgcrypto')
                     """)) {
            ps.setQueryTimeout(2);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        } catch (SQLException ex) {
            return false;
        }
    }

    private static void writeProtectedManifest(Path path, FixtureParticipantManifest manifest) throws IOException {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("workspaceAId", manifest.workspaceAId().toString());
        payload.put("workspaceBId", manifest.workspaceBId().toString());
        payload.put("ownerUserId", manifest.ownerUserId().toString());
        payload.put("memberUserId", manifest.memberUserId().toString());
        payload.put("outsiderUserId", manifest.outsiderUserId().toString());
        Map<String, Long> githubIds = new LinkedHashMap<>();
        manifest.preboundGitHubIds().forEach((k, v) -> githubIds.put(k.toString(), v));
        payload.put("preboundGitHubIds", githubIds);
        Map<String, String> keys = new LinkedHashMap<>();
        for (Map.Entry<FixtureKey, java.util.UUID> entry : manifest.idempotencyKeys().entrySet()) {
            keys.put(entry.getKey().canonicalString(), entry.getValue().toString());
        }
        payload.put("idempotencyKeys", keys);
        payload.put("signupClosed", manifest.signupClosed());
        payload.put("seededMfaFactorCount", manifest.seededMfaFactorCount());
        payload.put("seededRefreshTokenCount", manifest.seededRefreshTokenCount());
        payload.put("seededSessionFamilyCount", manifest.seededSessionFamilyCount());

        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String json = JSON.writerWithDefaultPrettyPrinter().writeValueAsString(payload);
        Path tmp;
        try {
            tmp = Files.createTempFile(
                    parent,
                    ".devflow-manifest-",
                    ".tmp",
                    PosixFilePermissions.asFileAttribute(EnumSet.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE)));
        } catch (UnsupportedOperationException nonPosix) {
            tmp = Files.createTempFile(parent, ".devflow-manifest-", ".tmp");
        }
        try {
            Files.writeString(tmp, json);
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    record ParsedOptions(FixtureRunRequest request, Path manifestOut) {
    }
}
