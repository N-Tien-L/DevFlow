package io.devflow.auth.internal.workspace;

import io.devflow.auth.api.AuditLogPageResponse;
import io.devflow.auth.internal.security.UserPrincipal;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST API for unified workspace audit list and export (T-064).
 */
@RestController
@RequestMapping("/api/v1/audit-logs")
public class WorkspaceAuditController {

    private final WorkspaceAuditService auditService;

    public WorkspaceAuditController(WorkspaceAuditService auditService) {
        this.auditService = auditService;
    }

    @GetMapping
    public ResponseEntity<AuditLogPageResponse> list(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(name = "workspaceId", required = false) String workspaceId,
            @RequestParam(name = "source", required = false) String source,
            @RequestParam(name = "actor", required = false) String actor,
            @RequestParam(name = "action", required = false) String action,
            @RequestParam(name = "from", required = false) String from,
            @RequestParam(name = "to", required = false) String to,
            @RequestParam(name = "cutoff", required = false) String cutoff,
            @RequestParam(name = "page", required = false) String page) {
        return ResponseEntity.ok(auditService.list(
                principal.getId(), workspaceId, source, actor, action, from, to, cutoff, page));
    }

    @GetMapping("/export")
    public void export(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(name = "workspaceId", required = false) String workspaceId,
            @RequestParam(name = "format", required = false) String format,
            @RequestParam(name = "source", required = false) String source,
            @RequestParam(name = "actor", required = false) String actor,
            @RequestParam(name = "action", required = false) String action,
            @RequestParam(name = "from", required = false) String from,
            @RequestParam(name = "to", required = false) String to,
            @RequestParam(name = "cutoff", required = false) String cutoff,
            @RequestParam(name = "page", required = false) String page,
            HttpServletResponse response) throws IOException {
        try (WorkspaceAuditService.ExportBuffer buffer = auditService.export(
                principal.getId(), workspaceId, format, source, actor, action, from, to, cutoff, page)) {
            response.setStatus(HttpStatus.OK.value());
            response.setHeader(HttpHeaders.CONTENT_TYPE, buffer.contentType());
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    "attachment; filename=\"" + buffer.filename() + "\"");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.getOutputStream().write(buffer.content());
            response.getOutputStream().flush();
        }
    }
}
