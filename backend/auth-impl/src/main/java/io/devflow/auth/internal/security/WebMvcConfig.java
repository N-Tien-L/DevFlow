package io.devflow.auth.internal.security;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Spring MVC configuration for registering per-endpoint rate limiting interceptors.
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final RateLimiterService rateLimiterService;

    public WebMvcConfig(RateLimiterService rateLimiterService) {
        this.rateLimiterService = rateLimiterService;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        register(registry, RateLimitProperties.REFRESH, "/api/v1/auth/refresh");
        register(registry, RateLimitProperties.LOGIN, "/api/v1/auth/login");
        register(registry, RateLimitProperties.REGISTER, "/api/v1/auth/register");
        register(registry, RateLimitProperties.VERIFY_EMAIL, "/api/v1/auth/verify-email");
        register(registry, RateLimitProperties.RESEND_VERIFICATION, "/api/v1/auth/resend-verification");
        register(registry, RateLimitProperties.FORGOT_PASSWORD, "/api/v1/auth/forgot-password");
        register(registry, RateLimitProperties.RESET_PASSWORD, "/api/v1/auth/reset-password");
        register(registry, RateLimitProperties.OAUTH_START, "/api/v1/auth/oauth/github/authorize",
                "/api/v1/auth/oauth/github/link", "/api/v1/auth/oauth/github/reauth",
                "/api/v1/auth/oauth/mobile/authorize");
        register(registry, RateLimitProperties.OAUTH_CALLBACK, "/api/v1/auth/oauth/github/callback");
        register(registry, RateLimitProperties.MFA_CHALLENGE_VERIFY, "/api/v1/auth/mfa/challenge/verify");
        register(registry, RateLimitProperties.MFA_SETTINGS, "/api/v1/auth/me/mfa");
        register(registry, RateLimitProperties.MFA_GITHUB, "/api/v1/auth/me/mfa/enrollment/github/authorize");
        register(registry, RateLimitProperties.MFA_ENROLLMENT, "/api/v1/auth/me/mfa/enrollment");
        register(registry, RateLimitProperties.MFA_CONFIRM, "/api/v1/auth/me/mfa/enrollment/confirm");
        register(registry, RateLimitProperties.MFA_REPLACE, "/api/v1/auth/me/mfa/recovery-codes/replace");
        register(registry, RateLimitProperties.SESSION_LIST_IP, "/api/v1/auth/me/sessions");
        register(registry, RateLimitProperties.SESSION_REVOKE_IP, "/api/v1/auth/me/sessions/{sessionId}");
        register(registry, RateLimitProperties.OAUTH_EXCHANGE, "/api/v1/auth/oauth/exchange",
                "/api/v1/auth/oauth/mobile/exchange", "/api/v1/auth/oauth/mobile/complete");
        register(registry, RateLimitProperties.LOGOUT, "/api/v1/auth/logout");
        register(registry, RateLimitProperties.INVITATION_PREVIEW, "/api/v1/auth/invitations/preview");
    }

    private void register(InterceptorRegistry registry, String policyName, String... paths) {
        registry.addInterceptor(new RateLimitingInterceptor(rateLimiterService, policyName))
                .addPathPatterns(paths);
    }
}
