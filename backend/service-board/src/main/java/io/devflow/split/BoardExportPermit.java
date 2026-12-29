package io.devflow.split;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.internal.BoardAnalyticsRateLimiter;
import io.devflow.board.internal.BoardApiException;
import io.devflow.split.SplitRuntimeEndpoints.OwnerDecision;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

/**
 * One export renders at a time: two large ones do not fit in the heap together. Each user may run or wait for
 * one only, and start a few a minute, so nobody can keep the others from their turn.
 */
final class BoardExportPermit extends OncePerRequestFilter {
    private static final Pattern EXPORT_PATH = Pattern.compile("/api/v1/boards/[^/]+/export/.*");
    private static final int EXPORTS_PER_MINUTE = 12;
    private static final int WAIT_SECONDS = 4;
    private static final int RETRY_SECONDS = 2;

    private final Semaphore permit = new Semaphore(1, true);
    private final Set<UUID> active = ConcurrentHashMap.newKeySet();
    private final BoardAnalyticsRateLimiter limiter = new BoardAnalyticsRateLimiter(EXPORTS_PER_MINUTE, 60);
    private final Function<HttpServletRequest, OwnerDecision> sessions;
    private final ObjectMapper mapper;

    BoardExportPermit(Function<HttpServletRequest, OwnerDecision> sessions, ObjectMapper mapper) {
        this.sessions = sessions;
        this.mapper = mapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !EXPORT_PATH.matcher(UrlPathHelper.defaultInstance.getPathWithinApplication(request)).matches();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        UUID actor = ((OwnerDecision) request.getAttribute(BoardOwnerAccess.SESSION)).actorUserId();
        if (!active.add(actor)) {
            refuse(response, 429, "RATE_LIMIT_EXCEEDED", RETRY_SECONDS);
            return;
        }
        try {
            try {
                limiter.check(actor);
            } catch (BoardApiException limited) {
                refuse(response, 429, "RATE_LIMIT_EXCEEDED", limited.retryAfterSeconds());
                return;
            }
            runInTurn(request, response, chain, actor);
        } finally {
            active.remove(actor);
        }
    }

    private void runInTurn(HttpServletRequest request, HttpServletResponse response, FilterChain chain, UUID actor)
            throws ServletException, IOException {
        boolean acquired = false;
        try {
            acquired = permit.tryAcquire(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        if (!acquired) {
            refuse(response, 429, "RATE_LIMIT_EXCEEDED", RETRY_SECONDS);
            return;
        }
        try {
            // The first decision may have run out while waiting.
            OwnerDecision live = sessions.apply(request);
            if (live.status() != 200 || !actor.equals(live.actorUserId())) {
                refuse(response, live.status() == 200 ? 401 : live.status(),
                        live.status() == 200 ? "AUTHENTICATION_REQUIRED" : live.code(), 0);
                return;
            }
            request.setAttribute(BoardOwnerAccess.SESSION, live);
            chain.doFilter(request, response);
        } finally {
            permit.release();
        }
    }

    private void refuse(HttpServletResponse response, int status, String code, long retryAfter) throws IOException {
        response.setStatus(status);
        response.setHeader("Cache-Control", "no-store");
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        if (status != 429) {
            mapper.writeValue(response.getOutputStream(), Map.of("type", "about:blank", "status", status, "code", code));
            return;
        }
        response.setHeader("Retry-After", String.valueOf(retryAfter));
        mapper.writeValue(response.getOutputStream(), Map.of("type", "about:blank", "status", status, "code", code,
                "detail", "Too many exports at once. Try again shortly.", "retryAfterSeconds", retryAfter));
    }
}
