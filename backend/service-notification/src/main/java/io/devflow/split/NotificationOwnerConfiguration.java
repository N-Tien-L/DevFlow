package io.devflow.split;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.common.security.AuthenticatedActor;
import io.devflow.notification.internal.NotificationOwnerAnswers;
import io.devflow.notification.internal.NotificationException;
import io.devflow.notification.internal.NotificationRestConfiguration;
import io.devflow.notification.internal.NotificationRestConfiguration.CommitDeadline;
import io.devflow.notification.internal.NotificationRestConfiguration.WorkspaceBoardReads;
import io.devflow.notification.internal.NotificationRestConfiguration.WorkspaceWriteAccess;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.filter.OncePerRequestFilter;

@Import(NotificationRestConfiguration.class)
class NotificationOwnerConfiguration {
    private static final String CACHE_CONTROL = "Cache-Control";
    private static final String DEADLINE = NotificationOwnerConfiguration.class.getName() + ".deadline";

    @Bean
    ScopedReads notificationScopedReads(Environment env) {
        String keyFile = env.getProperty("devflow.split.internal-secret-file",
                System.getenv("SPLIT_INTERNAL_SECRET_FILE"));
        return new ScopedReads("notification", SplitRuntimeEndpoints.loadInternalHmacKey(keyFile), owner ->
                env.getProperty("devflow.split." + owner + "-reads-url", "http://" + owner + ":8083"));
    }

    @Bean
    ChatWebhookAccess chatWebhookAccess(SplitRuntimeEndpoints endpoints) {
        return new ChatWebhookAccess(endpoints);
    }

    @Bean
    AuthApi notificationAuthApi(ScopedReads reads, ChatWebhookAccess chat) {
        return new NotificationOwnerReads.Auth(reads, chat::workspaces);
    }

    @Bean
    NotificationOwnerAnswers notificationOwnerAnswers(ScopedReads reads) {
        return new NotificationEmailReads(reads, null);
    }

    @Bean
    WorkspaceBoardReads notificationBoardReads(ScopedReads reads) {
        return workspace -> new NotificationOwnerReads.Board(reads, workspace);
    }

    @Bean
    WorkspaceWriteAccess notificationWriteAccess(SplitRuntimeEndpoints endpoints) {
        return (user, workspace) -> {
            var request = currentRequest();
            var decision = endpoints.checkWorkspaceAccess(request, workspace, deadline());
            return switch (decision.status()) {
                case 200 -> {
                    if (!user.equals(decision.actorUserId())) {
                        throw new NotificationException(404, "Notification target not found.");
                    }
                    yield decision.expiresAt();
                }
                case 401 -> throw new NotificationException(401, decision.code(), "Authentication required.");
                case 403 -> throw new NotificationException(404, "Notification target not found.");
                default -> throw new NotificationException(503, decision.code(), "Auth is unavailable.", 5L);
            };
        };
    }

    @Bean
    CommitDeadline notificationCommitDeadline() {
        return () -> {
            var attributes = RequestContextHolder.getRequestAttributes();
            if (attributes != null && !(attributes.getAttribute(DEADLINE, RequestAttributes.SCOPE_REQUEST)
                    instanceof Instant deadline && Instant.now().isBefore(deadline))) {
                throw new NotificationException(503, "Notification request deadline expired.", 5L);
            }
        };
    }

    @Bean
    FilterRegistrationBean<OncePerRequestFilter> notificationAuthentication(SplitRuntimeEndpoints endpoints,
                                                                              ObjectMapper mapper) {
        var registration = new FilterRegistrationBean<OncePerRequestFilter>(new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                    FilterChain chain) throws ServletException, IOException {
                Instant deadline = Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS);
                var decision = endpoints.verifySession(request, deadline);
                if (decision.status() != 200) {
                    response.setStatus(decision.status());
                    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                    response.setHeader(CACHE_CONTROL, "no-store");
                    mapper.writeValue(response.getOutputStream(),
                            Map.of("type", "about:blank", "status", decision.status(), "code", decision.code()));
                    return;
                }
                var authenticated = UsernamePasswordAuthenticationToken.authenticated(
                        (AuthenticatedActor) decision::actorUserId, null, List.of());
                request.setAttribute(DEADLINE, decision.expiresAt());
                response.setHeader(CACHE_CONTROL, "no-store");
                chain.doFilter(new HttpServletRequestWrapper(request) {
                    @Override public Principal getUserPrincipal() { return authenticated; }
                }, new HttpServletResponseWrapper(response) {
                    // Controllers that set their own policy must replace the default, not add a second value.
                    @Override public void addHeader(String name, String value) {
                        if (CACHE_CONTROL.equalsIgnoreCase(name)) {
                            super.setHeader(name, value);
                        } else {
                            super.addHeader(name, value);
                        }
                    }
                });
            }
        });
        // Of the workspace routes the gateway sends only the chat webhooks here.
        registration.addUrlPatterns("/api/v1/notifications", "/api/v1/notifications/*", "/api/v1/workspaces/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
        return registration;
    }

    static Duration remainingBudget() {
        return Duration.between(Instant.now(), deadline());
    }

    static HttpServletRequest requestOutsideTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Notification owner decisions must precede local transactions");
        }
        return currentRequest();
    }

    static void extendDeadline(HttpServletRequest request, Instant decisionExpiresAt) {
        request.setAttribute(DEADLINE, decisionExpiresAt);
    }

    private static Instant deadline() {
        if (!(requestOutsideTransaction().getAttribute(DEADLINE) instanceof Instant deadline)) {
            throw new IllegalStateException("Missing Notification request deadline");
        }
        return deadline;
    }

    static HttpServletRequest currentRequest() {
        return ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
    }
}
