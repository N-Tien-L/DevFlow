package io.devflow.board.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Bounds Task mutation JSON bodies, including chunked requests without Content-Length. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class TaskRequestSizeLimitFilter extends OncePerRequestFilter {

    private static final Pattern TASK_CREATE = Pattern.compile("^/api/v1/columns/[^/]+/tasks$");
    private static final Pattern TASK_ITEM = Pattern.compile("^/api/v1/tasks/[^/]+$");
    private static final Pattern TASK_MOVE = Pattern.compile("^/api/v1/tasks/[^/]+/move$");
    private static final Pattern TASK_SCHEDULE = Pattern.compile("^/api/v1/tasks/[^/]+/schedule$");
    private static final Pattern COLUMN_COLLECTION = Pattern.compile("^/api/v1/boards/[^/]+/columns$");
    private static final Pattern COLUMN_ITEM = Pattern.compile("^/api/v1/columns/[^/]+$");
    private static final Pattern TASK_COMMENT = Pattern.compile("^/api/v1/tasks/[^/]+/comments$");
    private static final Pattern TASK_LINKS = Pattern.compile("^/api/v1/tasks/[^/]+/links$");
    private static final Pattern LABEL_COLLECTION = Pattern.compile("^/api/v1/boards/[^/]+/labels$");
    private static final Pattern LABEL_ITEM = Pattern.compile("^/api/v1/boards/[^/]+/labels/[^/]+$");
    private static final Pattern TASK_CHECKLIST_COLLECTION = Pattern.compile("^/api/v1/tasks/[^/]+/checklist-items$");
    private static final Pattern TASK_CHECKLIST_ITEM = Pattern.compile("^/api/v1/tasks/[^/]+/checklist-items/[^/]+$");
    private static final Pattern TASK_WATCHERS = Pattern.compile("^/api/v1/tasks/[^/]+/watchers$");

    private static final Pattern TASK_COMMENT_ITEM = Pattern.compile("^/api/v1/tasks/[^/]+/comments/[^/]+$");
    private static final Pattern TASK_COMMENT_REACTIONS =
            Pattern.compile("^/api/v1/tasks/[^/]+/comments/[^/]+/reactions$");
    private static final Pattern TASK_ATTACHMENT_PRESIGN =
            Pattern.compile("^/api/v1/tasks/[^/]+/attachments/presign$");
    private static final Pattern TASK_ATTACHMENT_CONFIRM =
            Pattern.compile("^/api/v1/tasks/[^/]+/attachments$");
    private static final Pattern BOARD_FILTER_PRESETS =
            Pattern.compile("^/api/v1/boards/[^/]+/filter-presets$");
    private static final Pattern BOARD_BULK_ACTIONS =
            Pattern.compile("^/api/v1/boards/[^/]+/bulk-actions$");
    private static final Pattern PLANNED_TASKS =
            Pattern.compile("^/api/v1/boards/[^/]+/planned-tasks$");
    private static final Pattern BACKLOG_RANK =
            Pattern.compile("^/api/v1/boards/[^/]+/backlog/rank$");
    private static final Pattern SPRINT_COLLECTION =
            Pattern.compile("^/api/v1/boards/[^/]+/sprints$");
    private static final Pattern SPRINT_ITEM =
            Pattern.compile("^/api/v1/sprints/[^/]+$");
    private static final Pattern SPRINT_TASKS =
            Pattern.compile("^/api/v1/sprints/[^/]+/tasks$");
    private static final Pattern SPRINT_START =
            Pattern.compile("^/api/v1/sprints/[^/]+/start$");
    private static final Pattern SPRINT_COMPLETE =
            Pattern.compile("^/api/v1/sprints/[^/]+/complete$");
    private static final Pattern AUTOMATION_RULE_COLLECTION =
            Pattern.compile("^/api/v1/boards/[^/]+/automation-rules$");
    private static final Pattern AUTOMATION_RULE_ITEM =
            Pattern.compile("^/api/v1/boards/[^/]+/automation-rules/[^/]+$");
    private static final Pattern TASK_TEMPLATE_COLLECTION =
            Pattern.compile("^/api/v1/boards/[^/]+/task-templates$");
    private static final Pattern TASK_TEMPLATE_ITEM =
            Pattern.compile("^/api/v1/boards/[^/]+/task-templates/[^/]+$");
    private static final Pattern TASK_CREATE_FROM_TEMPLATE =
            Pattern.compile("^/api/v1/columns/[^/]+/tasks/from-template$");
    private static final Pattern RECURRING_TASK_COLLECTION =
            Pattern.compile("^/api/v1/boards/[^/]+/recurring-tasks$");
    private static final Pattern RECURRING_TASK_ITEM =
            Pattern.compile("^/api/v1/boards/[^/]+/recurring-tasks/[^/]+$");
    private static final Pattern BOARD_CUSTOM_FIELDS =
            Pattern.compile("^/api/v1/boards/[^/]+/custom-fields$");
    private static final Pattern BOARD_CUSTOM_FIELD_ITEM =
            Pattern.compile("^/api/v1/boards/[^/]+/custom-fields/[^/]+$");
    private static final Pattern TASK_CUSTOM_FIELDS =
            Pattern.compile("^/api/v1/tasks/[^/]+/custom-fields$");

    private final ObjectMapper objectMapper;
    private final int maxBytes;

    public TaskRequestSizeLimitFilter(
            ObjectMapper objectMapper,
            @Value("${devflow.board.tasks.max-request-bytes:65536}") int maxBytes) {
        if (maxBytes < 1) {
            throw new IllegalArgumentException("Task request body limit must be positive");
        }
        this.objectMapper = objectMapper;
        this.maxBytes = maxBytes;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String path = requestPath(request);
        String method = request.getMethod();
        boolean commentRequest = ("POST".equals(method) && TASK_COMMENT.matcher(path).matches())
                || ("PATCH".equals(method) && TASK_COMMENT_ITEM.matcher(path).matches());
        if (!commentRequest && !isTaskMutation(method, path)) {
            filterChain.doFilter(request, response);
            return;
        }
        int bodyLimit = commentRequest ? Math.min(maxBytes, 32_768) : maxBytes;
        if (request.getContentLengthLong() > bodyLimit) {
            writeTooLarge(request, response);
            return;
        }

        byte[] body = request.getInputStream().readNBytes(bodyLimit + 1);
        if (body.length > bodyLimit) {
            writeTooLarge(request, response);
            return;
        }
        filterChain.doFilter(new BoundedBodyRequest(request, body), response);
    }

    private static boolean isTaskMutation(String method, String path) {
        return ("POST".equals(method) && TASK_CREATE.matcher(path).matches())
                || (("PUT".equals(method) || "PATCH".equals(method) || "DELETE".equals(method))
                        && TASK_ITEM.matcher(path).matches())
                || ("PATCH".equals(method) && TASK_MOVE.matcher(path).matches())
                || ("PATCH".equals(method) && TASK_SCHEDULE.matcher(path).matches())
                || ("POST".equals(method) && COLUMN_COLLECTION.matcher(path).matches())
                || ("PATCH".equals(method) && COLUMN_ITEM.matcher(path).matches())
                || ("POST".equals(method) && TASK_LINKS.matcher(path).matches())
                || ("POST".equals(method) && LABEL_COLLECTION.matcher(path).matches())
                || ("PATCH".equals(method) && LABEL_ITEM.matcher(path).matches())
                || ("POST".equals(method) && TASK_CHECKLIST_COLLECTION.matcher(path).matches())
                || ("PATCH".equals(method) && TASK_CHECKLIST_ITEM.matcher(path).matches())
                || ("POST".equals(method) && TASK_WATCHERS.matcher(path).matches())
                || ("POST".equals(method) && TASK_ATTACHMENT_PRESIGN.matcher(path).matches())
                || ("POST".equals(method) && TASK_ATTACHMENT_CONFIRM.matcher(path).matches())
                || ("POST".equals(method) && BOARD_FILTER_PRESETS.matcher(path).matches())
                || ("POST".equals(method) && BOARD_BULK_ACTIONS.matcher(path).matches())
                || ("POST".equals(method) && PLANNED_TASKS.matcher(path).matches())
                || ("PATCH".equals(method) && BACKLOG_RANK.matcher(path).matches())
                || ("POST".equals(method) && SPRINT_COLLECTION.matcher(path).matches())
                || ("PATCH".equals(method) && SPRINT_ITEM.matcher(path).matches())
                || (("POST".equals(method) || "DELETE".equals(method)) && SPRINT_TASKS.matcher(path).matches())
                || ("POST".equals(method) && SPRINT_START.matcher(path).matches())
                || ("POST".equals(method) && SPRINT_COMPLETE.matcher(path).matches())
                || ("POST".equals(method) && AUTOMATION_RULE_COLLECTION.matcher(path).matches())
                || ("PATCH".equals(method) && AUTOMATION_RULE_ITEM.matcher(path).matches())
                || ("POST".equals(method) && TASK_TEMPLATE_COLLECTION.matcher(path).matches())
                || ("PATCH".equals(method) && TASK_TEMPLATE_ITEM.matcher(path).matches())
                || ("POST".equals(method) && TASK_CREATE_FROM_TEMPLATE.matcher(path).matches())
                || ("POST".equals(method) && RECURRING_TASK_COLLECTION.matcher(path).matches())
                || ("PATCH".equals(method) && RECURRING_TASK_ITEM.matcher(path).matches())
                || ("POST".equals(method) && BOARD_CUSTOM_FIELDS.matcher(path).matches())
                || ("PATCH".equals(method) && BOARD_CUSTOM_FIELD_ITEM.matcher(path).matches())
                || ("PUT".equals(method) && TASK_CUSTOM_FIELDS.matcher(path).matches())
                || ("POST".equals(method) && TASK_COMMENT_REACTIONS.matcher(path).matches());
    }

    private static String requestPath(HttpServletRequest request) {
        String path = request.getServletPath();
        if (path != null && !path.isBlank()) {
            return path;
        }
        return request.getRequestURI().substring(request.getContextPath().length());
    }

    private void writeTooLarge(HttpServletRequest request, HttpServletResponse response) throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.PAYLOAD_TOO_LARGE, "The task request exceeds the maximum allowed size.");
        problem.setType(java.net.URI.create("https://devflow.local/problems/payload-too-large"));
        problem.setTitle("Payload Too Large");
        problem.setInstance(java.net.URI.create(request.getRequestURI()));
        problem.setProperty("code", "PAYLOAD_TOO_LARGE");
        problem.setProperty("correlationId", BoardRequestContext.correlationId());
        problem.setProperty("timestamp", Instant.now().toString());
        response.setStatus(HttpStatus.PAYLOAD_TOO_LARGE.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getOutputStream(), problem);
    }

    private static final class BoundedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        private BoundedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream input = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return input.read();
                }

                @Override
                public boolean isFinished() {
                    return input.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    try {
                        if (!isFinished()) {
                            listener.onDataAvailable();
                        }
                        if (isFinished()) {
                            listener.onAllDataRead();
                        }
                    } catch (IOException exception) {
                        listener.onError(exception);
                    }
                }
            };
        }

        @Override
        public BufferedReader getReader() throws IOException {
            String encoding = getCharacterEncoding();
            Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }
    }
}
