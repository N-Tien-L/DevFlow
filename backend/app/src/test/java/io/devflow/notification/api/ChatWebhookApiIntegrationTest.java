package io.devflow.notification.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * T-063 Task 2.1/2.3/2.4: H2 API integration tests for workspace chat webhook administration.
 *
 * <p>Flyway is disabled on H2 and no JPA entity owns these tables, so every case seeds the V41 schema
 * in {@code @BeforeEach} (the pattern of {@code TaskWatcherAndNotificationH2IntegrationTest}). The
 * DDL mirrors {@code V41__chat_webhook_alerts.sql}, so a migration change must be mirrored here.
 *
 * <p>C9: the webhook URL is a credential. The tests assert that no response body, {@code ProblemDetail}
 * or application log line ever contains the raw URL or its path token.
 */
class ChatWebhookApiIntegrationTest {
    /** Synthetic, non-matching fixture tokens that must never appear in a response or a log. */
    private static final String SLACK_TOKEN = "fixture-webhook-path-token-8KQ2ZP";
    private static final String ALT_SLACK_TOKEN = "fixture-webhook-path-token-QW7R4M";
    private static final String DISCORD_TOKEN = "fixture-discord-path-token-3PL9XW";
    private static final String TEAMS_TOKEN = "fixture-teams-token-5TZ1KD";
    private static final String HIJACK_TOKEN = "fixture-hijack-token-1AA2BB";

    private static final String SLACK_URL = "https://hooks.slack.com/services/workspace-fixture/channel-fixture/"
            + SLACK_TOKEN;
    private static final String ALT_SLACK_URL = "https://hooks.slack.com/services/workspace-alt/channel-alt/"
            + ALT_SLACK_TOKEN;
    private static final String DISCORD_URL = "https://discord.com/api/webhooks/fixture-channel-id/" + DISCORD_TOKEN;
    private static final String TEAMS_URL = "https://acme.webhook.office.com/webhookb2/fixture-tenant-id@fixture-thread"
            + "/IncomingWebhook/" + TEAMS_TOKEN;
    private static final String HIJACK_URL = "https://hooks.slack.com/services/workspace-hijack/channel-hijack/"
            + HIJACK_TOKEN;

    private static final String API = "/api/v1/workspaces";

    @Nested
    @SpringBootTest
    @AutoConfigureMockMvc
    @org.springframework.context.annotation.Import(io.devflow.notification.internal.ChatWebhookTestAdmission.class)
    @TestPropertySource(properties = {
            // A synthetic 256-bit test key; the deployment key is a base64 secret and never in git.
            "devflow.notification.webhooks.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
            // One GET is unthrottled; the 429 test drives its own bucket into the floor.
            "devflow.notification.webhook-manage-per-minute=1000"
    })
    class ConfiguredKey {
        @Autowired MockMvc mvc;
        @Autowired JdbcTemplate jdbc;
        @Autowired JwtTokenProvider tokens;
        @Autowired ObjectMapper json;

        UUID workspace;
        UUID otherWorkspace;
        UUID owner;
        UUID admin;
        UUID member;
        UUID outsider;
        UUID foreignWebhook;

        ListAppender<ILoggingEvent> logs;
        Logger logger;

        @BeforeEach
        void setUp() {
            Fixtures.schema(jdbc);
            logs = new ListAppender<>();
            logs.start();
            logger = (Logger) LoggerFactory.getLogger("io.devflow.notification");
            logger.addAppender(logs);

            owner = Fixtures.user(jdbc);
            admin = Fixtures.user(jdbc);
            member = Fixtures.user(jdbc);
            outsider = Fixtures.user(jdbc);
            workspace = Fixtures.workspace(jdbc, owner);
            otherWorkspace = Fixtures.workspace(jdbc, outsider);
            Fixtures.member(jdbc, workspace, owner, "OWNER");
            Fixtures.member(jdbc, workspace, admin, "ADMIN");
            Fixtures.member(jdbc, workspace, member, "MEMBER");
            Fixtures.member(jdbc, otherWorkspace, outsider, "OWNER");
            foreignWebhook = Fixtures.webhook(jdbc, otherWorkspace, "Foreign alerts", "TEAMS",
                    "v1:1:ciphertext-fixture", Fixtures.mask(TEAMS_URL), "acme.webhook.office.com", true, outsider);
        }

        @AfterEach
        void detach() {
            logger.detachAppender(logs);
            logs.stop();
        }

        @Test
        void adminManagesDestinationsEndToEnd() throws Exception {
            MvcResult created = mvc.perform(post(API + "/" + workspace + "/webhooks")
                            .header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("CI alerts", "SLACK", SLACK_URL, List.of("CI_FAILURE", "PR_MERGED"), true)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.label").value("CI alerts"))
                    .andExpect(jsonPath("$.platform").value("SLACK"))
                    .andExpect(jsonPath("$.enabled").value(true))
                    .andExpect(jsonPath("$.events").isArray())
                    .andExpect(jsonPath("$.maskedUrl").value(Fixtures.mask(SLACK_URL)))
                    .andExpect(jsonPath("$.circuitBreakerState").value("CLOSED"))
                    .andReturn();
            String body = created.getResponse().getContentAsString();
            String webhookId = json.readTree(body).get("id").asText();
            UUID id = UUID.fromString(webhookId);
            assertThat(noLeak(body)).isTrue();

            // The stored credential is encrypted and bound to the destination id, never plaintext.
            String stored = ciphertext(id);
            assertThat(stored).startsWith("v1:1:").doesNotContain(SLACK_TOKEN).doesNotContain(SLACK_URL);

            mvc.perform(get(API + "/" + workspace + "/webhooks").header("Authorization", bearer(admin)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].id").value(webhookId))
                    .andExpect(jsonPath("$[0].maskedUrl").value(Fixtures.mask(SLACK_URL)));

            // Metadata-only update: the credential survives untouched (spec: Metadata-only update).
            mvc.perform(put(API + "/" + workspace + "/webhooks/" + webhookId)
                            .header("Authorization", bearer(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"label":"CI and merges","platform":"SLACK","events":["PR_OPENED"],"enabled":false}
                                    """))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.label").value("CI and merges"))
                    .andExpect(jsonPath("$.enabled").value(false))
                    .andExpect(jsonPath("$.events.length()").value(1))
                    .andExpect(jsonPath("$.maskedUrl").value(Fixtures.mask(SLACK_URL)));
            assertThat(ciphertext(id)).isEqualTo(stored);

            mvc.perform(delete(API + "/" + workspace + "/webhooks/" + webhookId)
                            .header("Authorization", bearer(admin)))
                    .andExpect(status().isNoContent());
            assertThat(count()).isZero();
        }

        @Test
        void eachPlatformIsAcceptedAndMasked() throws Exception {
            for (String[] fixture : List.of(
                    new String[] {"SLACK", SLACK_URL},
                    new String[] {"DISCORD", DISCORD_URL},
                    new String[] {"TEAMS", TEAMS_URL})) {
                mvc.perform(post(API + "/" + workspace + "/webhooks")
                                .header("Authorization", bearer(admin))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body("Alerts " + fixture[0], fixture[0], fixture[1],
                                        List.of("DEADLINE_RISK"), true)))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.platform").value(fixture[0]))
                        .andExpect(jsonPath("$.maskedUrl").value(Fixtures.mask(fixture[1])));
            }
            assertThat(count()).isEqualTo(3);
        }

        @Test
        void memberIsForbiddenAndANonMemberSeesNotFound() throws Exception {
            mvc.perform(get(API + "/" + workspace + "/webhooks").header("Authorization", bearer(member)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.status").value(403))
                    .andExpect(jsonPath("$.code").value("WORKSPACE_ADMIN_REQUIRED"));
            mvc.perform(post(API + "/" + workspace + "/webhooks").header("Authorization", bearer(member))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("Blocked", "SLACK", SLACK_URL, List.of("CI_FAILURE"), true)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("WORKSPACE_ADMIN_REQUIRED"));

            mvc.perform(get(API + "/" + workspace + "/webhooks").header("Authorization", bearer(outsider)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404))
                    .andExpect(jsonPath("$.code").value("WORKSPACE_NOT_FOUND"));
            mvc.perform(get(API + "/" + workspace + "/webhooks"))
                    .andExpect(status().isUnauthorized());
            assertThat(count()).isZero();
        }

        @Test
        void aForeignWebhookIdIsNotFoundAndLeavesTheOtherWorkspaceUntouched() throws Exception {
            String before = ciphertext(foreignWebhook);

            mvc.perform(put(API + "/" + workspace + "/webhooks/" + foreignWebhook)
                            .header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("Hijacked", "SLACK", HIJACK_URL, List.of("CI_FAILURE"), true)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("WEBHOOK_NOT_FOUND"));
            mvc.perform(delete(API + "/" + workspace + "/webhooks/" + foreignWebhook)
                            .header("Authorization", bearer(admin)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("WEBHOOK_NOT_FOUND"));

            assertThat(ciphertext(foreignWebhook)).isEqualTo(before);
            assertThat(jdbc.queryForObject("SELECT label FROM chat_webhook_destinations WHERE id = ?",
                    String.class, foreignWebhook)).isEqualTo("Foreign alerts");
            // A list never leaks another workspace's destinations either.
            mvc.perform(get(API + "/" + workspace + "/webhooks").header("Authorization", bearer(admin)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(0));
        }

        @Test
        void unknownFieldUnknownPlatformAndBadPayloadAreRejectedAsInvalidWebhookRequest() throws Exception {
            mvc.perform(post(API + "/" + workspace + "/webhooks").header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"label":"Leaky","platform":"SLACK","events":["CI_FAILURE"],"enabled":true,
                                     "url":"%s","surprise":"value"}
                                    """.formatted(SLACK_URL)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_REQUEST"));
            mvc.perform(post(API + "/" + workspace + "/webhooks").header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("Bad platform", "MATTERMOST", SLACK_URL, List.of("CI_FAILURE"), true)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_REQUEST"));
            mvc.perform(post(API + "/" + workspace + "/webhooks").header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("Bad event", "SLACK", SLACK_URL, List.of("CI_SUCCESS"), true)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_REQUEST"));
            mvc.perform(post(API + "/" + workspace + "/webhooks").header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("", "SLACK", SLACK_URL, List.of(), true)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_REQUEST"))
                    .andExpect(jsonPath("$.errors").exists());
            mvc.perform(post(API + "/" + workspace + "/webhooks").header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"label\":\"Broken\","))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_REQUEST"));
            assertThat(count()).isZero();
        }

        @Test
        void duplicateLabelIsRejectedCaseInsensitivelyAndThePerWorkspaceCapIsEnforced() throws Exception {
            mvc.perform(post(API + "/" + workspace + "/webhooks").header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("Deploys", "SLACK", SLACK_URL, List.of("CI_FAILURE"), true)))
                    .andExpect(status().isCreated());
            mvc.perform(post(API + "/" + workspace + "/webhooks").header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("Deploys ", "DISCORD", DISCORD_URL, List.of("PR_OPENED"), true)))
                    .andExpect(status().is4xxClientError())
                    .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_REQUEST"));
            assertThat(count()).isEqualTo(1);

            // Same label in another workspace stays allowed.
            mvc.perform(post(API + "/" + otherWorkspace + "/webhooks").header("Authorization", bearer(outsider))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("Deploys", "TEAMS", TEAMS_URL, List.of("CI_FAILURE"), true)))
                    .andExpect(status().isCreated());

            for (int index = 1; index < 10; index++) {
                mvc.perform(post(API + "/" + workspace + "/webhooks").header("Authorization", bearer(admin))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body("Alerts " + index, "SLACK", SLACK_URL, List.of("CI_FAILURE"), true)))
                        .andExpect(status().isCreated());
            }
            assertThat(count()).isEqualTo(10);
            mvc.perform(post(API + "/" + workspace + "/webhooks").header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("Alerts over cap", "SLACK", SLACK_URL, List.of("CI_FAILURE"), true)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_REQUEST"));
            assertThat(count()).isEqualTo(10);
        }

        @Test
        void repeatedAdminReadsStayUnderTheManagementQuota() throws Exception {
            for (int index = 0; index < 5; index++) {
                mvc.perform(get(API + "/" + workspace + "/webhooks").header("Authorization", bearer(admin)))
                        .andExpect(status().isOk());
            }
        }

        /**
         * T-063 Task 3.4: the Test button answers 200 with the attempt outcome and the breaker state even
         * when the endpoint cannot be reached, and never leaks the credential. The H2 stack has no
         * external network, so this exercises the real transport path failing closed.
         */
        @Test
        void theTestEndpointReportsAnUnreachableEndpointCleanlyAndNeverLeaksTheCredential() throws Exception {
            UUID id = create("Test target", "SLACK", SLACK_URL, List.of("CI_FAILURE"));

            MvcResult result = mvc.perform(post(API + "/" + workspace + "/webhooks/" + id + "/test")
                            .header("Authorization", bearer(admin)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.outcome").isString())
                    .andExpect(jsonPath("$.httpStatus").isNumber())
                    .andExpect(jsonPath("$.circuitBreakerState").isString())
                    .andReturn();

            assertThat(noLeak(result.getResponse().getContentAsString())).isTrue();
        }

        @Test
        void theTestEndpointIsForbiddenForAMemberAndNotFoundAcrossWorkspaces() throws Exception {
            UUID id = create("Guarded", "SLACK", SLACK_URL, List.of("CI_FAILURE"));

            mvc.perform(post(API + "/" + workspace + "/webhooks/" + id + "/test")
                            .header("Authorization", bearer(member)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("WORKSPACE_ADMIN_REQUIRED"));
            mvc.perform(post(API + "/" + workspace + "/webhooks/" + foreignWebhook + "/test")
                            .header("Authorization", bearer(admin)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("WEBHOOK_NOT_FOUND"));
        }

        @Test
        void theTestEndpointWorksForADisabledDestination() throws Exception {
            UUID id = create("Disabled target", "SLACK", SLACK_URL, List.of("CI_FAILURE"));
            mvc.perform(put(API + "/" + workspace + "/webhooks/" + id).header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"label\":\"Disabled target\",\"platform\":\"SLACK\","
                                    + "\"events\":[\"CI_FAILURE\"],\"enabled\":false}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.enabled").value(false));

            mvc.perform(post(API + "/" + workspace + "/webhooks/" + id + "/test")
                            .header("Authorization", bearer(admin)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.outcome").isString());
        }

        @Test
        void disablingADestinationCancelsItsQueuedWork() throws Exception {
            UUID id = create("Queued target", "SLACK", SLACK_URL, List.of("CI_FAILURE"));
            jdbc.update("""
                    INSERT INTO chat_webhook_deliveries
                        (id, destination_id, workspace_id, event_id, event_type, task_id, correlation_id, payload,
                         status, attempts, next_attempt_at)
                    VALUES (?, ?, ?, ?, 'ci.task_failed', NULL, ?, '{}', 'PENDING', 0, CURRENT_TIMESTAMP)
                    """, java.util.UUID.randomUUID(), id, workspace, java.util.UUID.randomUUID(),
                    java.util.UUID.randomUUID());

            mvc.perform(put(API + "/" + workspace + "/webhooks/" + id).header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"label\":\"Queued target\",\"platform\":\"SLACK\","
                                    + "\"events\":[\"CI_FAILURE\"],\"enabled\":false}"))
                    .andExpect(status().isOk());

            assertThat(jdbc.queryForObject("""
                    SELECT status FROM chat_webhook_deliveries WHERE destination_id = ?
                    """, String.class, id)).isEqualTo("CANCELLED");
        }

        @Test
        void aRejectedReplacementKeepsTheStoredCredentialAndAValidOneRotatesIt() throws Exception {
            UUID id = create("Rotate", "SLACK", SLACK_URL, List.of("CI_FAILURE"));
            String original = ciphertext(id);

            mvc.perform(put(API + "/" + workspace + "/webhooks/" + id).header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("Rotate", "SLACK", "https://evil.fixture.test/hooks/not-allowed",
                                    List.of("CI_FAILURE"), true)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("WEBHOOK_TARGET_BLOCKED"))
                    .andExpect(jsonPath("$.detail").value(Matchers.not(Matchers.containsString("evil.fixture.test"))));
            assertThat(ciphertext(id)).isEqualTo(original);

            mvc.perform(put(API + "/" + workspace + "/webhooks/" + id).header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("Rotate", "SLACK", ALT_SLACK_URL, List.of("CI_FAILURE"), true)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.maskedUrl").value(Fixtures.mask(ALT_SLACK_URL)));
            assertThat(ciphertext(id)).isNotEqualTo(original).doesNotContain(ALT_SLACK_TOKEN);

            // A platform change without a new URL must satisfy the new platform's configured host rule.
            mvc.perform(put(API + "/" + workspace + "/webhooks/" + id).header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"label":"Rotate","platform":"DISCORD","events":["CI_FAILURE"],"enabled":true}
                                    """))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("WEBHOOK_TARGET_BLOCKED"))
                    .andExpect(jsonPath("$.detail").value(Matchers.containsString("DISCORD")));
            assertThat(jdbc.queryForObject("SELECT platform FROM chat_webhook_destinations WHERE id = ?",
                    String.class, id)).isEqualTo("SLACK");
        }

        @Test
        void aPlatformChangeToAMatchingHostKeepsTheStoredCredential() throws Exception {
            UUID id = create("Teams", "TEAMS", TEAMS_URL, List.of("CI_FAILURE"));
            String original = ciphertext(id);

            mvc.perform(put(API + "/" + workspace + "/webhooks/" + id).header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"label":"Teams","platform":"TEAMS","events":["PR_MERGED"],"enabled":true}
                                    """))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.maskedUrl").value(Fixtures.mask(TEAMS_URL)));
            assertThat(ciphertext(id)).isEqualTo(original);
        }

        @Test
        void responseAndLogLinesNeverCarryTheRawUrlOrPathToken() throws Exception {
            UUID id = create("Leak check", "SLACK", SLACK_URL, List.of("CI_FAILURE"));
            List<String> bodies = new ArrayList<>();
            bodies.add(mvc.perform(get(API + "/" + workspace + "/webhooks").header("Authorization", bearer(admin)))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            bodies.add(mvc.perform(put(API + "/" + workspace + "/webhooks/" + id).header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("Leak check", "SLACK", SLACK_URL, List.of("CI_FAILURE"), false)))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            bodies.add(mvc.perform(put(API + "/" + workspace + "/webhooks/" + id).header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"label\":\"Leak check\",\"platform\":\"NOPE\",\"events\":[\"CI_FAILURE\"],"
                                    + "\"enabled\":true}"))
                    .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString());

            assertThat(noLeak(String.join("\n", bodies))).isTrue();
            assertThat(noLeak(String.join("\n",
                    logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList())))
                    .as("application log lines must never carry the credential")
                    .isTrue();
        }

        @Test
        void unknownWorkspaceWithAValidSessionIsNotFound() throws Exception {
            mvc.perform(get(API + "/" + UUID.randomUUID() + "/webhooks").header("Authorization", bearer(admin)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("WORKSPACE_NOT_FOUND"));
            mvc.perform(get(API + "/" + UUID.randomUUID() + "/webhooks").header("Authorization", bearer(admin)))
                    .andExpect(status().isNotFound());
        }

        private UUID create(String label, String platform, String url, List<String> events) throws Exception {
            MvcResult created = mvc.perform(post(API + "/" + workspace + "/webhooks")
                            .header("Authorization", bearer(admin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body(label, platform, url, events, true)))
                    .andExpect(status().isCreated()).andReturn();
            return UUID.fromString(json.readTree(created.getResponse().getContentAsString()).get("id").asText());
        }

        private String body(String label, String platform, String url, List<String> events, boolean enabled)
                throws Exception {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("label", label);
            payload.put("platform", platform);
            payload.put("url", url);
            payload.put("events", events);
            payload.put("enabled", enabled);
            return json.writeValueAsString(payload);
        }

        private String ciphertext(UUID id) {
            return jdbc.queryForObject("SELECT url_ciphertext FROM chat_webhook_destinations WHERE id = ?",
                    String.class, id);
        }

        private String bearer(UUID userId) {
            return "Bearer " + tokens.generateAccessToken(userId, userId + "@devflow.test", 0);
        }

        private int count() {
            return jdbc.queryForObject("SELECT count(*) FROM chat_webhook_destinations WHERE workspace_id = ?",
                    Integer.class, workspace);
        }
    }

    @Nested
    @SpringBootTest
    @AutoConfigureMockMvc
    @org.springframework.context.annotation.Import(io.devflow.notification.internal.ChatWebhookTestAdmission.class)
    @TestPropertySource(properties = {
            "devflow.notification.webhooks.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
            // A two-request bucket: the third call is throttled.
            "devflow.notification.webhook-manage-per-minute=2"
    })
    class Throttled {
        @Autowired MockMvc mvc;
        @Autowired JdbcTemplate jdbc;
        @Autowired JwtTokenProvider tokens;

        UUID workspace;
        UUID owner;

        @BeforeEach
        void setUp() {
            Fixtures.schema(jdbc);
            owner = Fixtures.user(jdbc);
            workspace = Fixtures.workspace(jdbc, owner);
            Fixtures.member(jdbc, workspace, owner, "OWNER");
        }

        @Test
        void theManagementQuotaAnswers429WithRetryAfter() throws Exception {
            mvc.perform(get(API + "/" + workspace + "/webhooks").header("Authorization", bearer(owner)))
                    .andExpect(status().isOk());
            mvc.perform(get(API + "/" + workspace + "/webhooks").header("Authorization", bearer(owner)))
                    .andExpect(status().isOk());
            mvc.perform(get(API + "/" + workspace + "/webhooks").header("Authorization", bearer(owner)))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(header().exists("Retry-After"))
                    .andExpect(jsonPath("$.status").value(429))
                    // A throttled webhook call keeps the module's stable rate-limit code.
                    .andExpect(jsonPath("$.code").value("NOTIFICATION_RATE_LIMITED"));
        }

        private String bearer(UUID userId) {
            return "Bearer " + tokens.generateAccessToken(userId, userId + "@devflow.test", 0);
        }
    }

    @Nested
    @SpringBootTest
    @AutoConfigureMockMvc
    @org.springframework.context.annotation.Import(io.devflow.notification.internal.ChatWebhookTestAdmission.class)
    @TestPropertySource(properties = "devflow.notification.webhooks.key=")
    class MissingEncryptionKey {
        @Autowired MockMvc mvc;
        @Autowired JdbcTemplate jdbc;
        @Autowired JwtTokenProvider tokens;

        UUID workspace;
        UUID owner;
        UUID stored;

        @BeforeEach
        void setUp() {
            Fixtures.schema(jdbc);
            owner = Fixtures.user(jdbc);
            workspace = Fixtures.workspace(jdbc, owner);
            Fixtures.member(jdbc, workspace, owner, "OWNER");
            stored = Fixtures.webhook(jdbc, workspace, "Stored", "DISCORD", "v1:1:ciphertext-fixture",
                    Fixtures.mask(DISCORD_URL), "discord.com", true, owner);
        }

        @Test
        void writesFailClosedWhileTheListStillServesTheStoredMask() throws Exception {
            mvc.perform(get(API + "/" + workspace + "/webhooks").header("Authorization", bearer(owner)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].id").value(stored.toString()))
                    .andExpect(jsonPath("$[0].maskedUrl").value(Fixtures.mask(DISCORD_URL)));

            mvc.perform(post(API + "/" + workspace + "/webhooks").header("Authorization", bearer(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"label":"New","platform":"SLACK","events":["CI_FAILURE"],"enabled":true,
                                     "url":"%s"}
                                    """.formatted(SLACK_URL)))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("WEBHOOK_SECRET_STORAGE_UNAVAILABLE"));
            mvc.perform(put(API + "/" + workspace + "/webhooks/" + stored).header("Authorization", bearer(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"label":"Stored","platform":"DISCORD","events":["CI_FAILURE"],"enabled":true,
                                     "url":"%s"}
                                    """.formatted(DISCORD_URL)))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("WEBHOOK_SECRET_STORAGE_UNAVAILABLE"));

            // A metadata-only update needs no key at all.
            mvc.perform(put(API + "/" + workspace + "/webhooks/" + stored).header("Authorization", bearer(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"label":"Renamed","platform":"DISCORD","events":["PR_OPENED"],"enabled":false}
                                    """))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.label").value("Renamed"))
                    .andExpect(jsonPath("$.maskedUrl").value(Fixtures.mask(DISCORD_URL)));

            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM chat_webhook_destinations WHERE workspace_id = ?", Integer.class, workspace))
                    .isEqualTo(1);
        }

        private String bearer(UUID userId) {
            return "Bearer " + tokens.generateAccessToken(userId, userId + "@devflow.test", 0);
        }
    }

    /** Shared H2 schema and fixture helpers; the DDL mirrors {@code V41__chat_webhook_alerts.sql}. */
    static final class Fixtures {
        static void schema(JdbcTemplate jdbc) {
            jdbc.execute("""
                    CREATE TABLE IF NOT EXISTS chat_webhook_destinations (
                        id UUID PRIMARY KEY,
                        workspace_id UUID NOT NULL,
                        label VARCHAR(80) NOT NULL,
                        platform TEXT NOT NULL,
                        url_ciphertext TEXT NOT NULL,
                        masked_url VARCHAR(255) NOT NULL,
                        host VARCHAR(253) NOT NULL,
                        url_key_version INTEGER NOT NULL DEFAULT 1,
                        enabled BOOLEAN NOT NULL DEFAULT TRUE,
                        created_by UUID NOT NULL,
                        created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        version BIGINT NOT NULL DEFAULT 0)
                    """);
            jdbc.execute("""
                    CREATE TABLE IF NOT EXISTS chat_webhook_destination_events (
                        destination_id UUID NOT NULL,
                        event_type TEXT NOT NULL,
                        PRIMARY KEY (destination_id, event_type))
                    """);
            jdbc.execute("""
                    CREATE TABLE IF NOT EXISTS chat_webhook_deliveries (
                        id UUID PRIMARY KEY,
                        destination_id UUID NOT NULL,
                        workspace_id UUID NOT NULL,
                        event_id UUID NOT NULL,
                        event_type TEXT NOT NULL,
                        task_id UUID,
                        correlation_id UUID NOT NULL,
                        payload TEXT NOT NULL,
                        status TEXT NOT NULL DEFAULT 'PENDING',
                        attempts INTEGER NOT NULL DEFAULT 0,
                        next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        claim_token UUID,
                        lease_until TIMESTAMP WITH TIME ZONE,
                        last_outcome TEXT,
                        created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        finished_at TIMESTAMP WITH TIME ZONE,
                        UNIQUE (destination_id, event_id))
                    """);
        }

        static UUID user(JdbcTemplate jdbc) {
            UUID id = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at)
                    VALUES (?, ?, 'hash', ?, 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, id, "t063-" + id + "@devflow.test", "T063 " + id.toString().substring(0, 6));
            return id;
        }

        static UUID workspace(JdbcTemplate jdbc, UUID owner) {
            UUID id = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                    VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, id, "T063 workspace", "t063-" + id, owner);
            return id;
        }

        static void member(JdbcTemplate jdbc, UUID workspace, UUID user, String role) {
            jdbc.update("""
                    INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                    VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, UUID.randomUUID(), workspace, user, role);
        }

        static UUID webhook(JdbcTemplate jdbc, UUID workspace, String label, String platform, String ciphertext,
                String maskedUrl, String host, boolean enabled, UUID createdBy) {
            UUID id = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO chat_webhook_destinations
                        (id, workspace_id, label, platform, url_ciphertext, masked_url, host, enabled, created_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, id, workspace, label, platform, ciphertext, maskedUrl, host, enabled, createdBy);
            jdbc.update("""
                    INSERT INTO chat_webhook_destination_events (destination_id, event_type) VALUES (?, 'CI_FAILURE')
                    """, id);
            return id;
        }

        /** The server-derived mask: host, first path segment, an ellipsis and the last four characters. */
        static String mask(String url) {
            URI uri = URI.create(url);
            String path = uri.getRawPath().startsWith("/") ? uri.getRawPath().substring(1) : uri.getRawPath();
            int slash = path.indexOf('/');
            String first = slash < 0 ? path : path.substring(0, slash);
            String trimmed = path;
            while (trimmed.endsWith("/") && !trimmed.isEmpty()) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            String last = trimmed.substring(trimmed.lastIndexOf('/') + 1);
            String tail = last.length() <= 4 ? "" : last.substring(last.length() - 4);
            return uri.getScheme() + "://" + uri.getHost() + "/" + first + "/\u2026/****" + tail;
        }
    }

    private static boolean noLeak(String text) {
        String lowered = text.toLowerCase(Locale.ROOT);
        for (String token : List.of(SLACK_TOKEN, ALT_SLACK_TOKEN, DISCORD_TOKEN, TEAMS_TOKEN, HIJACK_TOKEN,
                "ciphertext-fixture")) {
            if (lowered.contains(token.toLowerCase(Locale.ROOT))) {
                return false;
            }
        }
        return !text.contains(SLACK_URL) && !text.contains(TEAMS_URL) && !text.contains(DISCORD_URL);
    }
}
