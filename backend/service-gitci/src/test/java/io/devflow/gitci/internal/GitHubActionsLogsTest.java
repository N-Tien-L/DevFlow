package io.devflow.gitci.internal;

import static io.devflow.gitci.internal.StubGitHub.STORAGE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

/** The real client over TLS against {@link StubGitHub}. Nothing here leaves loopback. */
class GitHubActionsLogsTest {
    private static final UUID REPO = UUID.randomUUID();
    /** No known prefix: only the exact value can hide it. */
    private static final String TOKEN = "canary0".repeat(6);
    private static final String LOGS = "/repos/acme/app/actions/runs/77/attempts/1/logs";
    private static final String ARCHIVE = "/archive/77?sig=signed-canary";
    private static final GitHubActionsLogs.Run RUN = new GitHubActionsLogs.Run(REPO, "42",
            "https://github.com/acme/app", "77", 1, StubGitHub.SHA);

    @TempDir Path temp;
    private StubGitHub github;
    private Path credentials;
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    @BeforeEach
    void start() throws Exception {
        github = new StubGitHub(temp);
        credentials = Files.writeString(temp.resolve("tokens"), "# repository, GitHub ID, token\n\n" + REPO + " 42 " + TOKEN + "\n");
        logged.start();
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).addAppender(logged);
        github.failedRun("acme/app", 42, "77", StubGitHub.log("compiling\nerror: build broke with " + TOKEN + "\n"));
    }

    @AfterEach
    void nothingSecretWasLogged() {
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).detachAppender(logged);
        github.close();
        assertThat(logged.list).extracting(ILoggingEvent::getFormattedMessage)
                .noneMatch(line -> line.contains(TOKEN) || line.contains("signed-canary"));
    }

    @Test
    void sendsTheTokenToTheApiOnlyAndHidesItInTheLog() throws Exception {
        try (var logs = github.logs(credentials)) {
            assertThat(logs.download(RUN, List.of("compiling"), () -> true).text()).contains("error: build broke with")
                    .doesNotContain(TOKEN, "compiling");
        }
        assertThat(github.requests).hasSize(4);
        for (var request : github.requests) {
            assertThat(request.authorization()).isEqualTo(request.path().equals(ARCHIVE) ? null : "Bearer " + TOKEN);
            assertThat(request.host()).startsWith(request.path().equals(ARCHIVE) ? STORAGE : "api.github.com");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://evil.example/archive/77", "http://" + STORAGE + "/archive/77",
            "https://" + STORAGE + ".evil.example/archive/77", "https://" + STORAGE + ":8443/archive/77",
            "https://user@" + STORAGE + "/archive/77", "https://api.github.com/user", "https://127.0.0.1/archive/77",
            "//evil.example/archive", "/archive/77"})
    void refusesARedirectOutsideTheList(String location) throws Exception {
        github.on(LOGS, StubGitHub.redirect(location));
        refused("ARCHIVE_HOST_BLOCKED", 3);
        // The second hop is checked like the first.
        github.on(LOGS, StubGitHub.redirect("https://" + STORAGE + ARCHIVE));
        github.on(ARCHIVE, StubGitHub.redirect(location));
        refused("ARCHIVE_HOST_BLOCKED", 4);
        assertThat(github.lookups).containsOnly("api.github.com", STORAGE);
    }

    @Test
    void stopsAfterThreeRedirects() throws Exception {
        for (int hop = 0; hop < 5; hop++) {
            github.on("/hop/" + hop, StubGitHub.redirect("https://" + STORAGE + "/hop/" + (hop + 1)));
        }
        github.on(LOGS, StubGitHub.redirect("https://" + STORAGE + "/hop/0"));
        refused("ARCHIVE_REDIRECT_LIMIT", 6);
    }

    @Test
    void neverConnectsToAPrivateAddress() throws Exception {
        try (var logs = github.logs(GitHubActionsLogs.properties(credentials), GitHubActionsReadClient::publicAddress)) {
            assertThat(failure(logs).code()).isEqualTo("GITHUB_DNS_BLOCKED");
        }
        assertThat(github.requests).isEmpty();
        assertThat(github.lookups).containsExactly("api.github.com");
    }

    @Test
    void limitsTheSizeOfTheArchiveAndOfItsContent() throws Exception {
        byte[] noise = new byte[8 * 1024 * 1024 + 1];
        new Random(1).nextBytes(noise);
        github.on(ARCHIVE, StubGitHub.bytes(noise));
        refused("LIMIT_EXCEEDED", 4);

        var many = new HashMap<String, byte[]>();
        for (int i = 0; i <= 200; i++) many.put("build/" + i + "_step.txt", "error".getBytes(StandardCharsets.UTF_8));
        refusedArchive(many);
        refusedArchive(Map.of("build/1_Test.txt", text(2 * 1024 * 1024 + 1)));
        var large = new HashMap<String, byte[]>();
        for (int i = 0; i < 17; i++) large.put("build/" + i + "_step.txt", text(2 * 1024 * 1024 - i));
        assertThat(StubGitHub.zip(large).length).isLessThan(8 * 1024 * 1024);
        refusedArchive(large);
        refusedArchive(Map.of("build/nested.zip", StubGitHub.zip(StubGitHub.log("error"))), "ARCHIVE_UNSAFE");
        refusedArchive(Map.of("../escape.txt", "error".getBytes(StandardCharsets.UTF_8)), "ARCHIVE_UNSAFE");
    }

    @Test
    void bringsEvidenceWithTheLogOnlyWhenTurnedOn() throws Exception {
        github.failedRun("acme/app", 42, "77", StubGitHub.log("src/A.java:3: error: broke with " + TOKEN + "\n"));
        for (boolean on : new boolean[] {false, true}) {
            var properties = GitHubActionsLogs.properties(credentials);
            properties.setEvidenceEnabled(on);
            try (var logs = github.logs(properties, address -> true)) {
                var log = logs.download(RUN, List.of(), () -> true);
                assertThat(log.toString()).doesNotContain("A.java");
                if (!on) assertThat(log.evidence()).isNull();
                else assertThat(CiEvidenceExtractor.toJson(log.evidence().facts())).contains("src/A.java").doesNotContain(TOKEN);
            }
        }
    }

    @Test
    void refusesAnArchiveThatGrowsTooMuch() throws Exception {
        byte[] repeated = new byte[1_500_000];
        Arrays.fill(repeated, (byte) 'x');
        System.arraycopy("error ".getBytes(StandardCharsets.UTF_8), 0, repeated, 0, 6);
        refusedArchive(Map.of("build/1_Test.txt", repeated));
        // A short repetitive log is normal.
        github.failedRun("acme/app", 42, "77", Map.of("build/1_Test.txt", Arrays.copyOf(repeated, 900_000)));
        try (var logs = github.logs(credentials)) {
            assertThat(logs.download(RUN, List.of(), () -> true).text()).contains("error xxx");
        }
    }

    @Test
    void givesUpWhenTheTimeIsOver() throws Exception {
        github.on(ARCHIVE, exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try {
                // Never idle long enough for the read timeout.
                for (int i = 0; i < 100; i++) {
                    exchange.getResponseBody().write('x');
                    exchange.getResponseBody().flush();
                    Thread.sleep(200);
                }
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
            }
        });
        var properties = GitHubActionsLogs.properties(credentials);
        properties.setConnectSeconds(2);
        properties.setReadSeconds(2);
        properties.setBudgetSeconds(3);
        long start = System.nanoTime();
        try (var logs = github.logs(properties, address -> true)) {
            var failure = failure(logs);
            assertThat(failure.code()).isEqualTo("CLAIM_TIMEOUT");
            assertThat(failure.finalStatus()).as("may be tried again").isNull();
        }
        assertThat((System.nanoTime() - start) / 1_000_000_000.0).isLessThan(8);
    }

    @Test
    void aTokenServesOneRepositoryAndABadFileIsRefusedWithoutQuotingIt() throws Exception {
        try (var logs = github.logs(credentials)) {
            assertThat(logs.covers(REPO, "42")).isTrue();
            assertThat(logs.covers(REPO, "43")).isFalse();
            assertThat(logs.covers(UUID.randomUUID(), "42")).isFalse();
        }
        for (String content : List.of("", TOKEN, REPO + " " + TOKEN, REPO + " 42 short", "no-id 42 " + TOKEN,
                REPO + " x " + TOKEN, (REPO + " 42 " + TOKEN + "\n").repeat(2), REPO + " 42 " + TOKEN + " more")) {
            Path file = Files.writeString(temp.resolve("bad"), content);
            assertThatThrownBy(() -> GitHubActionsLogs.load(file, false)).isInstanceOf(IllegalStateException.class).hasNoCause()
                    .hasMessage("The GitHub log credentials file is not valid");
        }
    }

    private static byte[] text(int size) {
        var random = new Random(size);
        byte[] text = new byte[size];
        // Shrinks about seven times: less than the ratio limit, and 34 MB fit into the archive limit.
        for (int i = 0; i < size; i++) text[i] = (byte) ('a' + random.nextInt(2));
        return text;
    }

    private void refusedArchive(Map<String, byte[]> entries) throws Exception {
        refusedArchive(entries, "LIMIT_EXCEEDED");
    }

    private void refusedArchive(Map<String, byte[]> entries, String code) throws Exception {
        github.failedRun("acme/app", 42, "77", entries);
        refused(code, 4);
    }

    private void refused(String code, int requests) throws Exception {
        github.requests.clear();
        try (var logs = github.logs(credentials)) {
            var failure = failure(logs);
            assertThat(failure.code()).isEqualTo(code);
            assertThat(failure.finalStatus()).isEqualTo("UNAVAILABLE");
        }
        assertThat(github.requests).hasSize(requests);
    }

    private static GitHubActionsLogs.Unavailable failure(GitHubActionsLogs logs) {
        return catchThrowableOfType(GitHubActionsLogs.Unavailable.class, () -> logs.download(RUN, List.of(), () -> true));
    }
}
