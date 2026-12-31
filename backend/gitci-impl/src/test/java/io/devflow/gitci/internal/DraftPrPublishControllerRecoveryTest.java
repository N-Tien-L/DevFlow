package io.devflow.gitci.internal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.common.security.AuthenticatedActor;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class DraftPrPublishControllerRecoveryTest {
    private static final String BROWSER = "b".repeat(43);
    private static final String GRANT = "g".repeat(43);
    private static final String COOKIE_BROWSER = "__Host-df-app-browser";
    private static final String COOKIE_GRANT = "__Host-df-app-grant";
    private static final String ORIGIN = "https://devflow.example.org";
    private static final String DIGEST = "a".repeat(64);
    private static final String PULL_REQUEST_URL =
            "https://github.com/acme/repo/pull/17";

    private final UUID actorId = UUID.fromString("40000000-0000-0000-0000-000000000001");
    private final UUID taskId = UUID.fromString("40000000-0000-0000-0000-000000000002");
    private final UUID previewId = UUID.fromString("40000000-0000-0000-0000-000000000003");
    private final UUID operationId = UUID.fromString("40000000-0000-0000-0000-000000000004");
    private DraftPrPublishService service;
    private MockMvc mvc;
    private Authentication authentication;

    @BeforeEach
    void setUp() {
        service = mock(DraftPrPublishService.class);
        GitHubAppOAuthConfig oauth = new GitHubAppOAuthConfig(true, ORIGIN, "devflow-test",
                "Iv1.test", "synthetic-client-secret",
                "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        DraftPrPublishController controller = new DraftPrPublishController(service, oauth);
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setMessageConverters(new MappingJackson2HttpMessageConverter(
                        Jackson2ObjectMapperBuilder.json().build()))
                .build();
        AuthenticatedActor actor = mock(AuthenticatedActor.class);
        when(actor.userId()).thenReturn(actorId);
        authentication = mock(Authentication.class);
        when(authentication.isAuthenticated()).thenReturn(true);
        when(authentication.getPrincipal()).thenReturn(actor);
    }

    @Test
    void resumeRequiresExplicitJsonOriginCookiesAndCurrentActor() throws Exception {
        DraftPrPublishService.View view = new DraftPrPublishService.View(
                operationId, previewId, DraftPrOperation.Stage.SUCCEEDED, 17L,
                PULL_REQUEST_URL, true);
        when(service.resume(actorId, taskId, previewId, DIGEST, BROWSER, GRANT))
                .thenReturn(view);

        mvc.perform(resumeRequest("{\"digest\":\"" + DIGEST + "\"}")
                        .header("Origin", ORIGIN))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(jsonPath("$.stage").value("SUCCEEDED"))
                .andExpect(jsonPath("$.pullRequestNumber").value(17))
                .andExpect(jsonPath("$.pullRequestUrl").value(PULL_REQUEST_URL))
                .andExpect(jsonPath("$.succeeded").value(true));
        verify(service).resume(actorId, taskId, previewId, DIGEST, BROWSER, GRANT);
        org.mockito.Mockito.clearInvocations(service);

        mvc.perform(resumeRequest("{\"digest\":\"" + DIGEST + "\"}")
                        .header("Origin", "https://evil.example.org"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("DRAFT_PR_ACCESS_DENIED"));

        mvc.perform(resumeRequest("{\"digest\":\"" + "A".repeat(64) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        when(service.resume(actorId, taskId, previewId, DIGEST, BROWSER, null))
                .thenThrow(GitCiReadException.draftGrantRequired());
        mvc.perform(auth(post(url() + "/" + previewId + "/resume")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"digest\":\"" + DIGEST + "\"}"))
                        .header("Sec-Fetch-Site", "same-origin")
                        .cookie(new Cookie(COOKIE_BROWSER, BROWSER)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("DRAFT_PR_GRANT_REQUIRED"));

        verify(service).resume(actorId, taskId, previewId, DIGEST, BROWSER, null);
    }

    @Test
    void statusUsesReadOnlyRecoveryAdmissionOnlyWhenGrantCookiesArePresent() throws Exception {
        DraftPrPublishService.View view = new DraftPrPublishService.View(
                operationId, previewId, DraftPrOperation.Stage.SUCCEEDED, 17L,
                PULL_REQUEST_URL, true);
        when(service.status(actorId, taskId, previewId, BROWSER, GRANT)).thenReturn(view);

        mvc.perform(auth(get(url() + "/" + previewId + "/status"))
                        .header("Sec-Fetch-Site", "same-origin")
                        .cookie(new Cookie(COOKIE_BROWSER, BROWSER),
                                new Cookie(COOKIE_GRANT, GRANT)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.pullRequestUrl").value(PULL_REQUEST_URL))
                .andExpect(jsonPath("$.succeeded").value(true));

        verify(service).status(actorId, taskId, previewId, BROWSER, GRANT);
    }

    private MockHttpServletRequestBuilder resumeRequest(String body) {
        return auth(post(url() + "/" + previewId + "/resume")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
                .header("Sec-Fetch-Site", "same-origin")
                .cookie(new Cookie(COOKIE_BROWSER, BROWSER),
                        new Cookie(COOKIE_GRANT, GRANT));
    }

    private MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder builder) {
        return builder.with(request -> {
            request.setUserPrincipal(authentication);
            return request;
        });
    }

    private String url() {
        return "/api/v1/gitci/tasks/" + taskId + "/draft-pr-previews";
    }
}
