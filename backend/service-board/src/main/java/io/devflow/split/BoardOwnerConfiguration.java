package io.devflow.split;

import io.devflow.board.internal.TaskAttachmentController;
import io.devflow.board.internal.TaskAttachmentService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.internal.BacklogController;
import io.devflow.board.internal.BoardAnalyticsController;
import io.devflow.board.internal.BoardAutomationController;
import io.devflow.board.internal.BoardBulkActionController;
import io.devflow.board.internal.BoardApiException;
import io.devflow.board.internal.BoardController;
import io.devflow.board.internal.BoardCustomFieldController;
import io.devflow.board.internal.BoardExportController;
import io.devflow.board.internal.BoardFilterPresetController;
import io.devflow.board.internal.BoardLabelController;
import io.devflow.board.internal.BoardPresenceController;
import io.devflow.board.internal.BoardRecurringTaskController;
import io.devflow.board.internal.BoardReportsController;
import io.devflow.board.internal.BoardRestConfiguration;
import io.devflow.board.internal.BoardScheduleController;
import io.devflow.board.internal.BoardTaskTemplateController;
import io.devflow.board.internal.ColumnController;
import io.devflow.board.internal.PlannedTasksController;
import io.devflow.board.internal.SprintController;
import io.devflow.board.internal.TaskChecklistController;
import io.devflow.board.internal.TaskCommentReactionController;
import io.devflow.board.internal.TaskController;
import io.devflow.board.internal.TaskDiscoveryController;
import io.devflow.board.internal.TaskLinkController;
import io.devflow.board.internal.TaskWatcherController;
import io.devflow.common.security.AuthenticatedActor;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.filter.OncePerRequestFilter;

@Import({BoardRestConfiguration.class, BoardJobs.class})
class BoardOwnerConfiguration {
    private static final Set<Class<?>> CONTROLLERS = Set.of(
            BoardController.class, ColumnController.class, TaskController.class,
            TaskDiscoveryController.class, BoardAnalyticsController.class, BoardPresenceController.class,
            BoardLabelController.class, TaskLinkController.class, BoardCustomFieldController.class,
            BoardFilterPresetController.class, BoardTaskTemplateController.class, TaskChecklistController.class,
            SprintController.class, BacklogController.class, BoardScheduleController.class,
            BoardReportsController.class, BoardExportController.class, BoardRecurringTaskController.class,
            TaskCommentReactionController.class, TaskWatcherController.class,
            BoardAutomationController.class, BoardBulkActionController.class, PlannedTasksController.class,
            TaskAttachmentController.class);

    @Bean
    BoardOwnerAccess boardOwnerAccess(SplitRuntimeEndpoints endpoints, JdbcTemplate jdbc,
            ObjectProvider<BoardRealtimeRelay> realtime) {
        return new BoardOwnerAccess(endpoints, jdbc, board -> {
            var relay = realtime.getIfAvailable();
            return relay == null ? List.of() : relay.viewers(board);
        });
    }

    @Bean
    BoardRestConfiguration.CommitDeadline boardCommitDeadline(BoardOwnerAccess access) {
        return access::requireOpen;
    }

    @Bean
    BoardRestConfiguration.TaskOutbox boardTaskOutbox(DataSource dataSource, JdbcTemplate jdbc) {
        return new BoardTaskOutbox(dataSource, jdbc);
    }

    @Bean
    BoardRestConfiguration.MutationHints boardMutationHints(BoardMutationHintSink sink) {
        return sink::publish;
    }

    @Bean
    @ConditionalOnMissingBean(BoardMutationHintSink.class)
    BoardMutationHintSink discardBoardMutationHints() {
        return message -> {};
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static StaticMethodMatcherPointcutAdvisor boardPreflight(ObjectProvider<BoardOwnerAccess> accesses,
            ObjectProvider<TaskAttachmentService> attachments) {
        MethodInterceptor authorize = invocation -> {
            BoardOwnerAccess access = accesses.getObject();
            access.preflight(invocation.getArguments());
            // Only a member gets this far, so the answer about storage says nothing about another workspace.
            if (invocation.getThis() instanceof TaskAttachmentController) attachments.getObject().requireStorage();
            Object response;
            try {
                response = invocation.proceed();
            } catch (OptimisticLockingFailureException conflict) {
                throw BoardApiException.preconditionFailed();
            }
            var request = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
            if ("GET".equals(request.getMethod())) {
                access.release();
                access.requireOpen();
            }
            return response;
        };
        return new StaticMethodMatcherPointcutAdvisor(authorize) {
            @Override public boolean matches(Method method, Class<?> targetClass) {
                return CONTROLLERS.contains(targetClass) && method.getDeclaringClass().equals(targetClass);
            }
        };
    }

    @Bean
    FilterRegistrationBean<BoardExportPermit> boardExportPermit(SplitRuntimeEndpoints endpoints, ObjectMapper mapper) {
        var registration = new FilterRegistrationBean<>(new BoardExportPermit(request -> endpoints.verifySession(request,
                Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS)), mapper));
        registration.addUrlPatterns("/api/v1/boards/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 3);
        return registration;
    }

    @Bean
    FilterRegistrationBean<OncePerRequestFilter> boardAuthentication(SplitRuntimeEndpoints endpoints, ObjectMapper mapper) {
        var authentication = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                var decision = endpoints.verifySession(request,
                        Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS));
                response.setHeader("Cache-Control", "no-store");
                if (decision.status() != 200) {
                    response.setStatus(decision.status());
                    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                    mapper.writeValue(response.getOutputStream(), Map.of(
                            "type", "about:blank", "status", decision.status(), "code", decision.code()));
                    return;
                }
                var context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                        (AuthenticatedActor) decision::actorUserId, null, List.of()));
                request.setAttribute(BoardOwnerAccess.SESSION, decision);
                SecurityContextHolder.setContext(context);
                try {
                    chain.doFilter(request, response);
                } finally {
                    SecurityContextHolder.clearContext();
                }
            }
        };
        var registration = new FilterRegistrationBean<OncePerRequestFilter>(authentication);
        registration.addUrlPatterns("/api/v1/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
        return registration;
    }
}
