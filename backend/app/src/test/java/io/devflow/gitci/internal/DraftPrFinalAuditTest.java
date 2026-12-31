package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.DraftPrSuggestion;
import io.devflow.common.security.AuthenticatedActor;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class DraftPrFinalAuditTest {
    private static final String ORIGIN = "https://devflow.example.org";
    private static final String COOKIE_BROWSER = "__Host-df-app-browser";
    private static final String COOKIE_GRANT = "__Host-df-app-grant";
    private static final String BROWSER = pad43("oauth_state_canary");
    private static final String GRANT = pad43("grant_session_canary");
    private static final String DIGEST = "a".repeat(64);
    private static final String BASE_SHA = "b".repeat(40);
    private static final String BASE_TREE_SHA = "c".repeat(40);
    private static final String RESULT_TREE_SHA = "d".repeat(40);
    private static final String RESULT_COMMIT_SHA = "e".repeat(40);
    private static final String CREDENTIAL_CANARY = "ghp_CREDENTIAL_CANARY_123456789";
    private static final String DIFF_CANARY = "DIFF_SECRET_CANARY";
    private static final String CODE_CANARY = "CODE_SECRET_CANARY";
    private static final String PROVIDER_ERROR_CANARY = "PROVIDER_ERROR_SECRET_CANARY";
    private static final String PULL_REQUEST_URL = "https://github.com/acme/repo/pull/17";
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private static final Instant RESUME_UNTIL = Instant.parse("2026-12-20T00:15:00Z");

    private final UUID actor = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private final UUID workspace = UUID.fromString("10000000-0000-0000-0000-000000000002");
    private final UUID board = UUID.fromString("10000000-0000-0000-0000-000000000003");
    private final UUID task = UUID.fromString("10000000-0000-0000-0000-000000000004");
    private final UUID pipeline = UUID.fromString("10000000-0000-0000-0000-000000000005");
    private final UUID repository = UUID.fromString("10000000-0000-0000-0000-000000000006");
    private final UUID grant = UUID.fromString("10000000-0000-0000-0000-000000000007");
    private final UUID preview = UUID.fromString("10000000-0000-0000-0000-000000000008");
    private final UUID operation = UUID.fromString("10000000-0000-0000-0000-000000000009");

    private static final String DIFF = """
            diff --git a/src/a.txt b/src/a.txt
            index 1234..5678 100644
            --- a/src/a.txt
            +++ b/src/a.txt
            @@ -1 +1 @@
            -hello
            +world DIFF_SECRET_CANARY
            """;

    @Test
    void previewAndConfirmationAreNoStoreAndUnexpectedFailuresAreRedacted() throws Exception {
        DraftPrPreviewService previewService = mock(DraftPrPreviewService.class);
        DraftPrPublishService publishService = mock(DraftPrPublishService.class);
        GitHubAppOAuthConfig oauth = oauth();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new DraftPrPreviewController(previewService, oauth),
                        new DraftPrPublishController(publishService, oauth))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(
                        Jackson2ObjectMapperBuilder.json().build()))
                .build();
        Authentication authentication = authentication();

        DraftPrPreviewResult previewResult = new DraftPrPreviewResult(
                preview, DIGEST, DIFF, List.of("src/a.txt"), "main", BASE_SHA, RESUME_UNTIL);
        DraftPrPublishService.View publishView = new DraftPrPublishService.View(
                operation, preview, DraftPrOperation.Stage.SUCCEEDED, 17L, PULL_REQUEST_URL, true);
        when(previewService.create(actor, task, pipeline, BROWSER, GRANT))
                .thenReturn(previewResult)
                .thenThrow(new IllegalStateException(String.join(" ",
                        PROVIDER_ERROR_CANARY, CREDENTIAL_CANARY, DIFF_CANARY, CODE_CANARY,
                        BROWSER, GRANT)));
        when(publishService.confirm(actor, task, preview, DIGEST, BROWSER, GRANT))
                .thenReturn(publishView)
                .thenThrow(new IllegalStateException(String.join(" ",
                        PROVIDER_ERROR_CANARY, CREDENTIAL_CANARY, DIFF_CANARY, CODE_CANARY,
                        BROWSER, GRANT)));

        mvc.perform(authenticated(post(previewUrl())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pipelineId\":\"" + pipeline + "\"}"), authentication)
                        .header("Origin", ORIGIN)
                        .header("Sec-Fetch-Site", "same-origin")
                        .cookie(new Cookie(COOKIE_BROWSER, BROWSER), new Cookie(COOKIE_GRANT, GRANT)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));

        mvc.perform(authenticated(post(confirmUrl())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"digest\":\"" + DIGEST + "\"}"), authentication)
                        .header("Origin", ORIGIN)
                        .header("Sec-Fetch-Site", "same-origin")
                        .cookie(new Cookie(COOKIE_BROWSER, BROWSER), new Cookie(COOKIE_GRANT, GRANT)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));

        MvcResult previewFailure;
        MvcResult publishFailure;
        List<String> controllerLogs;
        MDC.put("correlationId", "corr-safe");
        try (LogCapture previewCapture = new LogCapture(DraftPrPreviewController.class.getName(), Level.WARN);
             LogCapture publishCapture = new LogCapture(DraftPrPublishController.class.getName(), Level.WARN)) {
            previewFailure = mvc.perform(authenticated(post(previewUrl())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"pipelineId\":\"" + pipeline + "\"}"), authentication)
                            .header("Origin", ORIGIN)
                            .header("Sec-Fetch-Site", "same-origin")
                            .cookie(new Cookie(COOKIE_BROWSER, BROWSER), new Cookie(COOKIE_GRANT, GRANT)))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(header().string("Referrer-Policy", "no-referrer"))
                    .andReturn();

            publishFailure = mvc.perform(authenticated(post(confirmUrl())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"digest\":\"" + DIGEST + "\"}"), authentication)
                            .header("Origin", ORIGIN)
                            .header("Sec-Fetch-Site", "same-origin")
                            .cookie(new Cookie(COOKIE_BROWSER, BROWSER), new Cookie(COOKIE_GRANT, GRANT)))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(header().string("Referrer-Policy", "no-referrer"))
                    .andReturn();

            controllerLogs = java.util.stream.Stream.concat(
                            previewCapture.messages().stream(), publishCapture.messages().stream())
                    .toList();
        } finally {
            MDC.remove("correlationId");
        }

        assertThat(controllerLogs).hasSize(2);
        assertThat(controllerLogs).allMatch(message -> message.contains("exceptionType=IllegalStateException"));
        assertRedacted(controllerLogs);
        assertThat(previewFailure.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain(PROVIDER_ERROR_CANARY, CREDENTIAL_CANARY, DIFF_CANARY,
                        CODE_CANARY, BROWSER, GRANT);
        assertThat(publishFailure.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain(PROVIDER_ERROR_CANARY, CREDENTIAL_CANARY, DIFF_CANARY,
                        CODE_CANARY, BROWSER, GRANT);
    }

    @Test
    void publishSuccessAuditsAndMetricsAreBoundedAndRedacted() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        PublishState state = publishHarness(registry, false, false);

        List<String> logs;
        DraftPrPublishService service = state.service();
        try (LogCapture capture = new LogCapture("gitci.audit.draft_pr", Level.INFO)) {
            DraftPrPublishService.View result = service.confirm(
                    actor, task, preview, DIGEST, BROWSER, GRANT);
            assertThat(result.succeeded()).isTrue();
            assertThat(result.pullRequestNumber()).isEqualTo(17L);
            logs = capture.messages();
        }

        assertThat(logs).hasSize(10);
        assertThat(logs).anyMatch(message -> message.contains("event=confirmed"));
        assertThat(logs).anyMatch(message -> message.contains("event=succeeded"));
        assertThat(logs).allMatch(message -> message.startsWith("Draft PR operation event="));
        assertRedacted(logs);
        assertPublishMetrics(registry, 10.0);
        verify(state.publisher()).createDraftPullRequest(
                eq(state.scope()), eq(CREDENTIAL_CANARY), any(), any(), any(Runnable.class));
    }

    @Test
    void publishProviderFailureAuditsAndMetricsAreBoundedAndRedacted() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        PublishState state = publishHarness(registry, true, false);

        List<String> logs;
        try (LogCapture capture = new LogCapture("gitci.audit.draft_pr", Level.INFO)) {
            assertThatThrownBy(() -> state.service().confirm(
                    actor, task, preview, DIGEST, BROWSER, GRANT))
                    .isInstanceOfSatisfying(GitCiReadException.class,
                            failure -> assertThat(failure.code()).isEqualTo("SERVICE_UNAVAILABLE"));
            logs = capture.messages();
        }

        assertThat(logs).hasSize(5);
        assertThat(logs).anyMatch(message -> message.contains("event=reconciliation"));
        assertThat(logs).allMatch(message -> message.startsWith("Draft PR operation event="));
        assertRedacted(logs);
        assertPublishMetrics(registry, 5.0);
        verify(state.gitObjects(), never()).createRef(any(), any(), any(), any(), any(), any(Runnable.class));
        verify(state.publisher(), never()).createDraftPullRequest(any(), any(), any(), any(), any(Runnable.class));
    }

    @Test
    void previewMetricsAreBoundedAndFailuresDoNotExposeProviderText() {
        SimpleMeterRegistry successRegistry = new SimpleMeterRegistry();
        DraftPrAdmission admission = mock(DraftPrAdmission.class);
        DraftPrAdmission.Admitted admitted = mock(DraftPrAdmission.Admitted.class);
        AiServiceApi ai = mock(AiServiceApi.class);
        DraftPrBaseClient baseClient = mock(DraftPrBaseClient.class);
        DraftPrPreviewStore store = mock(DraftPrPreviewStore.class);
        DraftPrAdmission.Scope scope = scope();
        DraftPrAdmission.Request request = new DraftPrAdmission.Request(
                actor, task, pipeline, BROWSER, GRANT);

        when(admission.admit(any(DraftPrAdmission.Request.class))).thenReturn(admitted);
        when(admitted.scope()).thenReturn(scope);
        when(admitted.credential()).thenReturn(CREDENTIAL_CANARY);
        when(ai.suggestDraftPr(eq(actor), eq(task), eq(pipeline)))
                .thenReturn(new DraftPrSuggestion(workspace, task, pipeline.toString(), "789", 2, DIFF));
        DraftPrBaseClient.Base base = new DraftPrBaseClient.Base(
                "main", BASE_SHA, BASE_TREE_SHA,
                Map.of("src/a.txt", "hello\n".getBytes(StandardCharsets.UTF_8)));
        when(baseClient.fetch(eq(scope), eq(CREDENTIAL_CANARY), anyList())).thenReturn(base);
        when(store.save(eq(request), eq(admitted), any(DraftPrPatch.Result.class), eq(base)))
                .thenReturn(new DraftPrPreviewStore.Stored(preview, RESUME_UNTIL));

        DraftPrPreviewService success = new DraftPrPreviewService(
                admission, ai, baseClient, store, successRegistry);
        DraftPrPreviewResult result = success.create(actor, task, pipeline, BROWSER, GRANT);

        assertThat(result.toString()).doesNotContain(CREDENTIAL_CANARY, DIFF_CANARY);
        assertPreviewMetrics(successRegistry, "ok", 1.0);

        SimpleMeterRegistry failureRegistry = new SimpleMeterRegistry();
        DraftPrAdmission failureAdmission = mock(DraftPrAdmission.class);
        DraftPrAdmission.Admitted failureAdmitted = mock(DraftPrAdmission.Admitted.class);
        AiServiceApi failingAi = mock(AiServiceApi.class);
        DraftPrBaseClient failingBaseClient = mock(DraftPrBaseClient.class);
        DraftPrPreviewStore failingStore = mock(DraftPrPreviewStore.class);
        when(failureAdmission.admit(any(DraftPrAdmission.Request.class))).thenReturn(failureAdmitted);
        when(failureAdmitted.scope()).thenReturn(scope);
        when(failingAi.suggestDraftPr(eq(actor), eq(task), eq(pipeline)))
                .thenThrow(new RuntimeException(String.join(" ",
                        PROVIDER_ERROR_CANARY, CREDENTIAL_CANARY, DIFF_CANARY, CODE_CANARY,
                        BROWSER, GRANT)));

        DraftPrPreviewService failure = new DraftPrPreviewService(
                failureAdmission, failingAi, failingBaseClient, failingStore, failureRegistry);
        assertThatThrownBy(() -> failure.create(actor, task, pipeline, BROWSER, GRANT))
                .isInstanceOfSatisfying(DraftPrPreviewException.class, error -> {
                    assertThat(error.code()).isEqualTo("DRAFT_PR_AI_UNAVAILABLE");
                    assertThat(error.toString()).doesNotContain(
                            PROVIDER_ERROR_CANARY, CREDENTIAL_CANARY, DIFF_CANARY, CODE_CANARY,
                            BROWSER, GRANT);
                });
        assertPreviewMetrics(failureRegistry, "unavailable", 1.0);
    }

    private PublishState publishHarness(SimpleMeterRegistry registry,
            boolean uncertainCommit, boolean uncertainTree) {
        DraftPrConfirmationService confirmations = mock(DraftPrConfirmationService.class);
        DraftPrOperationStore operations = mock(DraftPrOperationStore.class);
        DraftPrAdmission admission = mock(DraftPrAdmission.class);
        DraftPrGitObjects gitObjects = mock(DraftPrGitObjects.class);
        DraftPrPublishClient publisher = mock(DraftPrPublishClient.class);
        GitCiReadRateLimiter statusQuota = mock(GitCiReadRateLimiter.class);
        DraftPrAdmission.Scope scope = scope();
        DraftPrAdmission.Request request = new DraftPrAdmission.Request(
                actor, task, pipeline, BROWSER, GRANT);
        DraftPrAdmission.Admitted admitted = mock(DraftPrAdmission.Admitted.class);
        when(admitted.scope()).thenReturn(scope);
        when(admitted.credential()).thenReturn(CREDENTIAL_CANARY);
        when(admission.admit(request)).thenReturn(admitted);

        DraftPrConfirmation.Base base = new DraftPrConfirmation.Base(
                "main", BASE_SHA, BASE_TREE_SHA);
        DraftPrConfirmation.Reviewed reviewed = new DraftPrConfirmation.Reviewed(
                DIFF + " " + DIFF_CANARY,
                Map.of("src/Example.java", (CODE_CANARY + "\n").getBytes(StandardCharsets.UTF_8)));
        DraftPrOperation.Status initial = initialStatus();
        when(confirmations.confirm(actor, task, preview, DIGEST, BROWSER, GRANT))
                .thenReturn(new DraftPrConfirmation.Confirmed(
                        request, admitted, initial, base, reviewed));

        when(gitObjects.createTree(eq(scope), eq(CREDENTIAL_CANARY),
                any(DraftPrGitObjects.Operation.class), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    if (uncertainTree) {
                        throw new DraftPrGitObjects.PublishFailure(
                                DraftPrGitObjects.FailureCode.UNCERTAIN, null);
                    }
                    return new DraftPrGitObjects.Tree(RESULT_TREE_SHA);
                });
        when(gitObjects.createCommit(eq(scope), eq(CREDENTIAL_CANARY),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Tree.class), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    if (uncertainCommit) {
                        throw new DraftPrGitObjects.PublishFailure(
                                DraftPrGitObjects.FailureCode.UNCERTAIN, null);
                    }
                    return new DraftPrGitObjects.Commit(RESULT_COMMIT_SHA, RESULT_TREE_SHA);
                });
        when(gitObjects.createRef(eq(scope), eq(CREDENTIAL_CANARY),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Tree.class),
                any(DraftPrGitObjects.Commit.class), any(Runnable.class)))
                .thenReturn(new DraftPrGitObjects.Head(
                        "refs/heads/devflow/draft-pr/" + operation, RESULT_COMMIT_SHA));
        when(publisher.createDraftPullRequest(eq(scope), eq(CREDENTIAL_CANARY),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Commit.class), any(Runnable.class)))
                .thenReturn(new DraftPrPublishClient.Link(PULL_REQUEST_URL, 17L));

        installStore(operations, initial);
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        DraftPrPublishService service = new DraftPrPublishService(
                confirmations, operations, admission, gitObjects, publisher,
                statusQuota, clock, registry);
        return new PublishState(service, scope, gitObjects, publisher);
    }

    private void installStore(DraftPrOperationStore operations, DraftPrOperation.Status initial) {
        AtomicReference<DraftPrOperation.Status> current = new AtomicReference<>(initial);
        when(operations.renewLease(any(UUID.class), anyLong(),
                any(DraftPrAdmission.Request.class), any(DraftPrAdmission.Admitted.class)))
                .thenAnswer(invocation -> current.get());
        java.util.function.BiFunction<DraftPrOperation.Update, String, DraftPrOperation.Status> applyUpdate =
                (update, url) -> {
                    DraftPrOperation.Status status = current.get();
                    String tree = update.expectedTreeSha() == null
                            ? status.expectedTreeSha() : update.expectedTreeSha();
                    String commit = update.expectedCommitSha() == null
                            ? status.expectedCommitSha() : update.expectedCommitSha();
                    Long prNumber = update.prNumber() == null
                            ? status.prNumber() : update.prNumber();
                    Instant leaseUntil = status.leaseUntil();
                    Instant terminalAt = status.terminalAt();
                    if (update.nextStage() == DraftPrOperation.Stage.SUCCEEDED) {
                        leaseUntil = null;
                        terminalAt = NOW;
                    } else if (update.nextStage()
                            == DraftPrOperation.Stage.RECONCILIATION_REQUIRED) {
                        leaseUntil = null;
                    }
                    DraftPrOperation.Status next = new DraftPrOperation.Status(
                            status.id(), status.previewId(), status.workspaceId(),
                            status.repositoryId(), status.taskId(), status.actorId(),
                            status.bindingRevision(), status.baseSha(), tree, commit, prNumber,
                            update.nextStage(), status.leaseEpoch(), leaseUntil,
                            status.createdAt(), status.resumeUntil(), terminalAt, "main", DIGEST, url, null);
                    current.set(next);
                    return next;
                };
        when(operations.transition(any(UUID.class), anyLong(),
                any(DraftPrOperation.Update.class), any(DraftPrAdmission.Request.class),
                any(DraftPrAdmission.Admitted.class)))
                .thenAnswer(invocation -> applyUpdate.apply(invocation.getArgument(2), null));
        when(operations.recordOutcome(any(DraftPrOperation.Status.class),
                any(DraftPrOperation.Update.class), org.mockito.ArgumentMatchers.nullable(String.class)))
                .thenAnswer(invocation -> applyUpdate.apply(invocation.getArgument(1), invocation.getArgument(2)));
        when(operations.findByPreview(preview))
                .thenAnswer(invocation -> Optional.ofNullable(current.get()));
    }

    private DraftPrOperation.Status initialStatus() {
        return new DraftPrOperation.Status(operation, preview, workspace, repository, task, actor,
                3L, BASE_SHA, null, null, null, DraftPrOperation.Stage.CLAIMED,
                1L, NOW.plusSeconds(30), NOW, RESUME_UNTIL, null);
    }

    private DraftPrAdmission.Scope scope() {
        return new DraftPrAdmission.Scope(
                actor, workspace, board, task, pipeline, "789", 2, BASE_SHA,
                repository, 456L, 123L, "acme/repo", 3L, 4L, grant, NOW.plusSeconds(600));
    }

    private GitHubAppOAuthConfig oauth() {
        return new GitHubAppOAuthConfig(true, ORIGIN, "devflow-test", "Iv1.test",
                "synthetic-client-secret",
                "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
    }

    private Authentication authentication() {
        AuthenticatedActor principal = mock(AuthenticatedActor.class);
        when(principal.userId()).thenReturn(actor);
        Authentication authentication = mock(Authentication.class);
        when(authentication.isAuthenticated()).thenReturn(true);
        when(authentication.getPrincipal()).thenReturn(principal);
        return authentication;
    }

    private MockHttpServletRequestBuilder authenticated(
            MockHttpServletRequestBuilder builder, Authentication authentication) {
        return builder.with(request -> {
            request.setUserPrincipal(authentication);
            return request;
        });
    }

    private String previewUrl() {
        return "/api/v1/gitci/tasks/" + task + "/draft-pr-previews";
    }

    private String confirmUrl() {
        return previewUrl() + "/" + preview + "/confirm";
    }

    private static String pad43(String value) {
        return value + "x".repeat(43 - value.length());
    }

    private static void assertRedacted(List<String> messages) {
        assertThat(messages).allSatisfy(message -> assertThat(message)
                .doesNotContain(PROVIDER_ERROR_CANARY, CREDENTIAL_CANARY, DIFF_CANARY,
                        CODE_CANARY, BROWSER, GRANT));
    }

    private static void assertPublishMetrics(SimpleMeterRegistry registry, double expectedCount) {
        Set<String> outcomes = Set.of(
                "confirmed", "pending", "ready", "succeeded", "reconciliation",
                "failed", "duplicate");
        assertThat(registry.getMeters()).allSatisfy(meter -> {
            assertThat(meter.getId().getName()).isEqualTo("gitci.draft_pr.publish");
            assertThat(meter.getId().getTags()).extracting(Tag::getKey)
                    .containsExactlyInAnyOrder("stage", "outcome");
            assertThat(DraftPrOperation.Stage.valueOf(meter.getId().getTag("stage"))).isNotNull();
            assertThat(outcomes).contains(meter.getId().getTag("outcome"));
            assertThat(meter.getId().toString()).doesNotContain(
                    PROVIDER_ERROR_CANARY, CREDENTIAL_CANARY, DIFF_CANARY, CODE_CANARY,
                    BROWSER, GRANT);
        });
        double total = registry.find("gitci.draft_pr.publish").counters().stream()
                .mapToDouble(counter -> counter.count()).sum();
        assertThat(total).isEqualTo(expectedCount);
    }

    private static void assertPreviewMetrics(SimpleMeterRegistry registry,
            String outcome, double expectedCount) {
        assertThat(registry.getMeters()).allSatisfy(meter -> {
            assertThat(meter.getId().getName()).isEqualTo("gitci.draft_pr.preview");
            assertThat(meter.getId().getTags()).extracting(Tag::getKey)
                    .containsExactly("outcome");
            assertThat(Set.of("ok", "unusable", "limited", "conflict",
                    "unavailable", "denied", "error")).contains(meter.getId().getTag("outcome"));
            assertThat(meter.getId().toString()).doesNotContain(
                    PROVIDER_ERROR_CANARY, CREDENTIAL_CANARY, DIFF_CANARY, CODE_CANARY,
                    BROWSER, GRANT);
        });
        Timer timer = registry.find("gitci.draft_pr.preview")
                .tag("outcome", outcome).timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo((long) expectedCount);
    }

    private record PublishState(DraftPrPublishService service,
                                DraftPrAdmission.Scope scope,
                                DraftPrGitObjects gitObjects,
                                DraftPrPublishClient publisher) {
    }

    private static final class LogCapture implements AutoCloseable {
        private final ch.qos.logback.classic.Logger logger;
        private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
        private final Level previous;

        private LogCapture(String name, Level level) {
            logger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(name);
            previous = logger.getLevel();
            logger.setLevel(level);
            appender.start();
            logger.addAppender(appender);
        }

        private List<String> messages() {
            return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        }

        @Override
        public void close() {
            logger.detachAppender(appender);
            appender.stop();
            logger.setLevel(previous);
        }
    }
}
