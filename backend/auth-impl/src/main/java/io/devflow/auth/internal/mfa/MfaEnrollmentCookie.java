package io.devflow.auth.internal.mfa;

import io.devflow.auth.internal.oauth.GitHubOAuthProperties;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

@Component
public class MfaEnrollmentCookie {

    public static final String NAME = "devflow_mfa_enrollment";
    public static final String PATH = "/api/v1/auth/me/mfa/enrollment";

    private final GitHubOAuthProperties github;

    MfaEnrollmentCookie(GitHubOAuthProperties github) {
        this.github = github;
    }

    public ResponseCookie issue(String proof) {
        return cookie(proof, github.getReauthTtl().toSeconds());
    }

    ResponseCookie clear() {
        return cookie("", 0);
    }

    private ResponseCookie cookie(String value, long maxAge) {
        return ResponseCookie.from(NAME, value)
                .httpOnly(true)
                .secure(github.isSecureCookie())
                .sameSite("Strict")
                .path(PATH)
                .maxAge(maxAge)
                .build();
    }
}
