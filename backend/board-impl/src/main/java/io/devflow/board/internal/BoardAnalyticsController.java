package io.devflow.board.internal;

import io.devflow.board.api.BoardActivityPageResponse;
import io.devflow.board.api.BoardProgressResponse;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated read-only endpoints for Board Progress Dashboard and Board/Task Activity History. */
@RestController
@RequestMapping("/api/v1")
public class BoardAnalyticsController {

    private final BoardAnalyticsService analyticsService;

    public BoardAnalyticsController(BoardAnalyticsService analyticsService) {
        this.analyticsService = analyticsService;
    }

    @GetMapping("/boards/{boardId}/progress")
    public BoardProgressResponse getBoardProgress(
            @PathVariable("boardId") UUID boardId,
            @RequestParam(name = "days", defaultValue = "14") int days) {
        return analyticsService.getBoardProgress(boardId, days);
    }

    @GetMapping("/boards/{boardId}/activity")
    public BoardActivityPageResponse listBoardActivity(
            @PathVariable("boardId") UUID boardId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return analyticsService.listBoardActivity(boardId, page, size);
    }

    @GetMapping("/tasks/{taskId}/activity")
    public BoardActivityPageResponse listTaskActivity(
            @PathVariable("taskId") UUID taskId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return analyticsService.listTaskActivity(taskId, page, size);
    }
}
