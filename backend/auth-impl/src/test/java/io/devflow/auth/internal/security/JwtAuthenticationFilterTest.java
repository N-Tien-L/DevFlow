package io.devflow.auth.internal.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.IOException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@DisplayName("JwtAuthenticationFilter Tests")
class JwtAuthenticationFilterTest {

    private JwtTokenProvider tokenProvider;
    private SessionRevocationService sessionRevocationService;
    private JwtAuthenticationFilter filter;
    private FilterChain filterChain;

    private final UUID testUserId = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private final String testEmail = "test@devflow.io";

    @BeforeEach
    void setUp() {
        JwtProperties jwtProperties = new JwtProperties();
        jwtProperties.setSecret("404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970");
        jwtProperties.setAccessTokenExpirationMs(3600000L);
        jwtProperties.setRefreshTokenExpirationMs(604800000L);
        jwtProperties.setIssuer("devflow-test");

        tokenProvider = new JwtTokenProvider(jwtProperties);
        sessionRevocationService = mock(SessionRevocationService.class);
        filter = new JwtAuthenticationFilter(tokenProvider, sessionRevocationService, new ObjectMapper());
        filterChain = mock(FilterChain.class);

        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("An access token issued before the last password change is ignored")
    void accessTokenRevokedByPasswordChangeIsIgnored() throws ServletException, IOException {
        String token = tokenProvider.generateAccessToken(testUserId, testEmail);
        when(sessionRevocationService.isRevoked(eq(testUserId), anyInt())).thenReturn(true);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);

        filter.doFilter(request, new MockHttpServletResponse(), filterChain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(filterChain).doFilter(any(), any());
    }

    @Test
    @DisplayName("A personal access token is never treated as a JWT")
    void personalAccessTokenIsIgnored() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer dfp_0123456789ab" + "A".repeat(43));

        filter.doFilter(request, new MockHttpServletResponse(), filterChain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verifyNoInteractions(sessionRevocationService);
    }

    @Test
    @DisplayName("A failed revocation lookup answers 503 without authenticating or continuing the chain")
    void revocationLookupFailureAnswers503() throws ServletException, IOException {
        String token = tokenProvider.generateAccessToken(testUserId, testEmail);
        when(sessionRevocationService.isRevoked(eq(testUserId), anyInt()))
                .thenThrow(new org.springframework.jdbc.CannotGetJdbcConnectionException("pool exhausted"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader("Retry-After")).isEqualTo("30");
        assertThat(response.getContentAsString()).contains("AUTHENTICATION_UNAVAILABLE").doesNotContain("pool");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verifyNoInteractions(filterChain);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Should authenticate request when valid Bearer access token is provided")
    void doFilterInternal_withValidAccessToken_shouldSetAuthentication() throws ServletException, IOException {
        String token = tokenProvider.generateAccessToken(testUserId, testEmail);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilterInternal(request, response, filterChain);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNotNull();
        assertThat(auth.isAuthenticated()).isTrue();
        assertThat(auth.getPrincipal()).isInstanceOf(UserPrincipal.class);

        UserPrincipal principal = (UserPrincipal) auth.getPrincipal();
        assertThat(principal.getId()).isEqualTo(testUserId);
        assertThat(principal.getEmail()).isEqualTo(testEmail);
        assertThat(principal.getSessionId()).isNull();

        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("Should populate UserPrincipal.sessionId when access token includes sid claim")
    void doFilterInternal_withSidClaim_shouldPopulateSessionId() throws ServletException, IOException {
        UUID sid = UUID.randomUUID();
        String token = tokenProvider.generateAccessToken(testUserId, testEmail, 0, sid);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilterInternal(request, response, filterChain);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNotNull();
        UserPrincipal principal = (UserPrincipal) auth.getPrincipal();
        assertThat(principal.getSessionId()).isEqualTo(sid);
        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("Should not authenticate request when refresh token is provided instead of access token")
    void doFilterInternal_withRefreshToken_shouldNotAuthenticate() throws ServletException, IOException {
        String refreshToken = tokenProvider.generateRefreshToken(testUserId, testEmail);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + refreshToken);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilterInternal(request, response, filterChain);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNull();

        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("Should not authenticate request when token is invalid or malformed")
    void doFilterInternal_withInvalidToken_shouldNotAuthenticate() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer invalid.token.value");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilterInternal(request, response, filterChain);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNull();

        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("Should not authenticate request when Authorization header is missing")
    void doFilterInternal_withoutAuthHeader_shouldNotAuthenticate() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilterInternal(request, response, filterChain);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNull();

        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("Should not authenticate request when Authorization header does not use Bearer scheme")
    void doFilterInternal_withNonBearerHeader_shouldNotAuthenticate() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Basic dXNlcjpwYXNz");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilterInternal(request, response, filterChain);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNull();

        verify(filterChain).doFilter(request, response);
    }
}
