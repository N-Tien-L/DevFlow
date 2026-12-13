package io.devflow.board.internal;

import io.devflow.board.internal.BoardExportService.ExportedDocument;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated endpoints for formula-safe CSV and sanitized PDF board exports (T-076). */
@RestController
@RequestMapping("/api/v1")
public class BoardExportController {

    private static final MediaType TEXT_CSV_UTF8 = new MediaType("text", "csv", StandardCharsets.UTF_8);

    private final BoardExportService exportService;

    public BoardExportController(BoardExportService exportService) {
        this.exportService = exportService;
    }

    @GetMapping("/boards/{boardId}/export/csv")
    public ResponseEntity<byte[]> exportCsv(
            @PathVariable("boardId") UUID boardId,
            @RequestParam(name = "days", defaultValue = "14") int days,
            @RequestParam(name = "includeArchived", defaultValue = "false") boolean includeArchived) {
        ExportedDocument exported = exportService.exportCsv(boardId, days, includeArchived);
        return downloadResponse(exported, TEXT_CSV_UTF8);
    }

    @GetMapping("/boards/{boardId}/export/pdf")
    public ResponseEntity<byte[]> exportPdf(
            @PathVariable("boardId") UUID boardId,
            @RequestParam(name = "days", defaultValue = "14") int days,
            @RequestParam(name = "includeArchived", defaultValue = "false") boolean includeArchived) {
        ExportedDocument exported = exportService.exportPdf(boardId, days, includeArchived);
        return downloadResponse(exported, MediaType.APPLICATION_PDF);
    }

    private static ResponseEntity<byte[]> downloadResponse(ExportedDocument exported, MediaType mediaType) {
        return ResponseEntity.ok()
                .contentType(mediaType)
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(exported.filename()).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(exported.content());
    }
}
