package io.devflow.split;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.common.security.AuthenticatedActor;
import io.devflow.gitci.internal.GitCiRestConfiguration;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import io.devflow.split.gitci.SplitGitHubWebhookService;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Schedules only the two webhook cleanups that {@link GitCiRestConfiguration} lists. */
@Import(GitCiRestConfiguration.class)
@EnableScheduling
class GitCiOwnerConfiguration {
    private static final long WRITE_BUDGET_MS = 10_000;

    @Bean
    GitCiOwnerAccess gitCiOwnerAccess(SplitRuntimeEndpoints endpoints, Environment env) {
        String keyFile = env.getProperty("devflow.split.internal-secret-file", System.getenv("SPLIT_INTERNAL_SECRET_FILE"));
        var reads = new ScopedReads("gitci", SplitRuntimeEndpoints.loadInternalHmacKey(keyFile),
                owner -> env.getProperty("devflow.split." + owner + "-reads-url", "http://" + owner + ":8083"));
        return new GitCiOwnerAccess(endpoints, reads);
    }

    @Bean
    GitCiOwnerBoardReads gitCiOwnerBoardReads(GitCiOwnerAccess access) {
        return new GitCiOwnerBoardReads(access);
    }

    @Bean
    GitHubWebhookEndpoint gitHubWebhookEndpoint(ObjectProvider<SplitGitHubWebhookService> service, Environment env,
            ObjectMapper mapper, MeterRegistry meters) {
        return new GitHubWebhookEndpoint(service.getIfAvailable(),
                env.getProperty("devflow.gitci.repository-onboarding.public-base-url"), mapper, meters);
    }

    @Bean
    GitCiRestConfiguration.PublicReceiver gitCiPublicReceiver(GitHubWebhookEndpoint webhook) {
        return webhook::available;
    }

    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("gitci-job-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(10);
        return scheduler;
    }

    @Bean
    GitCiRestConfiguration.RepositoryKey gitCiRepositoryKey(Environment env) {
        byte[] key = GitciApplication.loadRepositoryKey(env.getProperty("devflow.split.gitci-key-file",
                System.getenv("SPLIT_GITCI_KEY_FILE")));
        String base64 = key == null ? null : Base64.getEncoder().encodeToString(key);
        return () -> base64;
    }

    @Bean
    FilterRegistrationBean<OncePerRequestFilter> gitCiAuthentication(SplitRuntimeEndpoints endpoints, ObjectMapper mapper,
            GitHubWebhookEndpoint webhook) {
        var authentication = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                if (GitHubWebhookEndpoint.PATH.equals(request.getRequestURI())) {
                    // GitHub has no session. The gateway still has to prove that it passed this request on.
                    var gateway = endpoints.verifyGateway(request, Instant.now().plusMillis(WRITE_BUDGET_MS));
                    if (gateway.status() != 200) {
                        problem(mapper, response, gateway.status(), gateway.code());
                        return;
                    }
                    String delivery = correlation(request);
                    response.setHeader(SplitAuthHeaders.HEADER_CORRELATION_ID, delivery);
                    MDC.put("correlationId", delivery);
                    try {
                        webhook.receive(request, response);
                    } finally {
                        MDC.remove("correlationId");
                    }
                    return;
                }
                long millis = "GET".equals(request.getMethod()) ? SplitAuthHeaders.INTERNAL_BUDGET_MS : WRITE_BUDGET_MS;
                var session = endpoints.verifySession(request, Instant.now().plusMillis(millis));
                if (session.status() != 200) {
                    problem(mapper, response, session.status(), session.code());
                    return;
                }

                var context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                        (AuthenticatedActor) session::actorUserId, null, List.of()));
                request.setAttribute(GitCiOwnerAccess.REQUEST_ACCESS, new GitCiOwnerAccess.RequestAccess(session));
                String correlation = correlation(request);
                response.setHeader(SplitAuthHeaders.HEADER_CORRELATION_ID, correlation);
                response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
                MDC.put("correlationId", correlation);
                SecurityContextHolder.setContext(context);
                try {
                    chain.doFilter(request, new HttpServletResponseWrapper(response) {
                        @Override
                        public void addHeader(String name, String value) {
                            if (HttpHeaders.CACHE_CONTROL.equalsIgnoreCase(name)) {
                                super.setHeader(name, value);
                            } else {
                                super.addHeader(name, value);
                            }
                        }
                    });
                } finally {
                    SecurityContextHolder.clearContext();
                    MDC.remove("correlationId");
                    MDC.remove("userId");
                }
            }
        };
        var registration = new FilterRegistrationBean<OncePerRequestFilter>(authentication);
        registration.addUrlPatterns("/api/v1/gitci/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
        return registration;
    }

    private static String correlation(HttpServletRequest request) {
        String value = request.getHeader(SplitAuthHeaders.HEADER_CORRELATION_ID);
        if (value != null) {
            try {
                return UUID.fromString(value).toString();
            } catch (IllegalArgumentException invalid) {
                // Replace client values that cannot be used as correlation IDs.
            }
        }
        return UUID.randomUUID().toString();
    }

    private static void problem(ObjectMapper json, HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        json.writeValue(response.getOutputStream(), Map.of("type", "about:blank", "status", status, "code", code));
    }
}
