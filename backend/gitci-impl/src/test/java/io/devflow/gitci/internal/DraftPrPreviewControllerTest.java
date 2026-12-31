package io.devflow.gitci.internal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.common.security.AuthenticatedActor;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class DraftPrPreviewControllerTest {
    private static final String BROWSER = "b".repeat(43);
    private static final String GRANT = "g".repeat(43);
    private static final String COOKIE_BROWSER = "__Host-df-app-browser";
    private static final String COOKIE_GRANT = "__Host-df-app-grant";
    private static final String ORIGIN = "https://devflow.example.org";

    private final UUID actorId = UUID.randomUUID();
    private final UUID taskId = UUID.randomUUID();
    private final UUID pipelineId = UUID.randomUUID();
    private final UUID previewId = UUID.randomUUID();
    private DraftPrPreviewService service;
    private MockMvc mvc;
    private Authentication authentication;

    @BeforeEach
    void setUp() {
        service = mock(DraftPrPreviewService.class);
        GitHubAppOAuthConfig oauth = new GitHubAppOAuthConfig(true, ORIGIN, "devflow-test", "Iv1.test",
                "synthetic-client-secret", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        DraftPrPreviewController controller = new DraftPrPreviewController(service, oauth);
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
    void returnsNoStoreJsonWithDiffEscapedAsAStringValue() throws Exception {
        String diff = "diff --git a/x b/x\n-old </script> \"q\"\n+new & value\n";
        DraftPrPreviewResult result = new DraftPrPreviewResult(previewId, "a".repeat(64), diff,
                List.of("src/a.txt"), "main", "b".repeat(40), Instant.parse("2026-12-20T00:10:00Z"));
        when(service.create(actorId, taskId, pipelineId, BROWSER, GRANT)).thenReturn(result);

        mvc.perform(post(url())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pipelineId\":\"" + pipelineId + "\"}")
                        .with(request -> {
                            request.setUserPrincipal(authentication);
                            return request;
                        })
                        .header("Origin", ORIGIN)
                        .header("Sec-Fetch-Site", "same-origin")
                        .cookie(new jakarta.servlet.http.Cookie(COOKIE_BROWSER, BROWSER))
                        .cookie(new jakarta.servlet.http.Cookie(COOKIE_GRANT, GRANT)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(jsonPath("$.id").value(previewId.toString()))
                .andExpect(jsonPath("$.digest").value("a".repeat(64)))
                .andExpect(jsonPath("$.diff").value(diff))
                .andExpect(jsonPath("$.files[0]").value("src/a.txt"))
                .andExpect(jsonPath("$.branch").value("main"))
                .andExpect(jsonPath("$.baseSha").value("b".repeat(40)))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\\n")));
        verify(service).create(actorId, taskId, pipelineId, BROWSER, GRANT);
    }

    @Test
    void rejectsMissingAuthenticationCrossSiteOriginAmbiguousCookiesAndExtraFields() throws Exception {
        mvc.perform(post(url())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pipelineId\":\"" + pipelineId + "\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", "no-store"));

        mvc.perform(authenticated(post(url()), "{\"pipelineId\":\"" + pipelineId + "\"}")
                        .header("Origin", "https://evil.example.org")
                        .header("Sec-Fetch-Site", "same-origin")
                        .cookie(new jakarta.servlet.http.Cookie(COOKIE_BROWSER, BROWSER))
                        .cookie(new jakarta.servlet.http.Cookie(COOKIE_GRANT, GRANT)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("DRAFT_PR_ACCESS_DENIED"));

        mvc.perform(authenticated(post(url()), "{\"pipelineId\":\"" + pipelineId + "\"}")
                        .header("Sec-Fetch-Site", "same-origin")
                        .cookie(new jakarta.servlet.http.Cookie(COOKIE_BROWSER, BROWSER))
                        .cookie(new jakarta.servlet.http.Cookie(COOKIE_BROWSER, BROWSER))
                        .cookie(new jakarta.servlet.http.Cookie(COOKIE_GRANT, GRANT)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("DRAFT_PR_GRANT_REQUIRED"));

        mvc.perform(authenticated(post(url()), "{\"pipelineId\":\"" + pipelineId + "\",\"extra\":true}")
                        .header("Sec-Fetch-Site", "same-origin")
                        .cookie(new jakarta.servlet.http.Cookie(COOKIE_BROWSER, BROWSER))
                        .cookie(new jakarta.servlet.http.Cookie(COOKIE_GRANT, GRANT)))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verify(service, never()).create(any(UUID.class), any(UUID.class), any(UUID.class),
                any(String.class), any(String.class));
    }

    @Test
    void mapsControlledErrorsAndRetryAfterWithNoStore() throws Exception {
        when(service.create(actorId, taskId, pipelineId, BROWSER, GRANT))
                .thenThrow(GitCiReadException.rateLimited(37));

        mvc.perform(authenticated(post(url()), "{\"pipelineId\":\"" + pipelineId + "\"}")
                        .header("Sec-Fetch-Site", "same-origin")
                        .cookie(new jakarta.servlet.http.Cookie(COOKIE_BROWSER, BROWSER))
                        .cookie(new jakarta.servlet.http.Cookie(COOKIE_GRANT, GRANT)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Retry-After", "37"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));

        doThrow(DraftPrPreviewException.unusable()).when(service)
                .create(actorId, taskId, pipelineId, BROWSER, GRANT);
        mvc.perform(authenticated(post(url()), "{\"pipelineId\":\"" + pipelineId + "\"}")
                        .header("Sec-Fetch-Site", "same-origin")
                        .cookie(new jakarta.servlet.http.Cookie(COOKIE_BROWSER, BROWSER))
                        .cookie(new jakarta.servlet.http.Cookie(COOKIE_GRANT, GRANT)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("DRAFT_PATCH_UNUSABLE"));
    }

    @Test
    void cancellationRequiresOwnerScopeAndReportsOperationConflict() throws Exception {
        mvc.perform(authenticated(post(url() + "/" + previewId + "/cancel"), "")
                        .header("Sec-Fetch-Site", "same-origin"))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", "no-store"));
        verify(service).cancel(actorId, taskId, previewId);

        doThrow(DraftPrPreviewException.conflict()).when(service).cancel(actorId, taskId, previewId);
        mvc.perform(authenticated(post(url() + "/" + previewId + "/cancel"), "")
                        .header("Sec-Fetch-Site", "same-origin"))
                .andExpect(status().isConflict())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("DRAFT_PR_CONFLICT"));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder authenticated(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder, String body) {
        return builder.contentType(MediaType.APPLICATION_JSON).content(body)
                .with(request -> {
                    request.setUserPrincipal(authentication);
                    return request;
                });
    }

    private String url() {
        return "/api/v1/gitci/tasks/" + taskId + "/draft-pr-previews";
    }
}
