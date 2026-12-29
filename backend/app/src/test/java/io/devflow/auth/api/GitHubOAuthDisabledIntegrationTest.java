package io.devflow.auth.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.security.JwtTokenProvider;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** T-049: with GitHub sign-in disabled (the default) the provider is reported off and every OAuth endpoint is 404. */
@SpringBootTest
@AutoConfigureMockMvc
class GitHubOAuthDisabledIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Test
    void providersReportGitHubDisabled() throws Exception {
        mockMvc.perform(get("/api/v1/auth/providers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.github.enabled").value(false));
    }

    @Test
    void everyOAuthEndpointIsNotFound() throws Exception {
        UserEntity user = new UserEntity("disabled-" + System.nanoTime() + "@example.test", "x", "Disabled");
        user.activate(Instant.now());
        user = userRepository.saveAndFlush(user);
        String bearer = "Bearer " + jwtTokenProvider.generateAccessToken(user.getId(), user.getEmail(), 0);

        mockMvc.perform(post("/api/v1/auth/oauth/github/authorize")).andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/auth/oauth/github/link").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/auth/oauth/github/reauth").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/auth/oauth/github/callback").param("code", "c").param("state", "s"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/auth/oauth/exchange").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"abc\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/auth/oauth/mobile/authorize").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"codeChallenge\":\"" + "A".repeat(43) + "\",\"codeChallengeMethod\":\"S256\","
                                + "\"redirectUri\":\"devflow://oauth/github/callback\","
                                + "\"state\":\"state-1234567890123456\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/auth/oauth/mobile/exchange").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"abc\",\"codeVerifier\":\"" + "a".repeat(43) + "\"}"))
                .andExpect(status().isNotFound());
    }
}
