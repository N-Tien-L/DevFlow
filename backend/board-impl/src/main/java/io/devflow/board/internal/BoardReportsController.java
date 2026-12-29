package io.devflow.board.internal;

import io.devflow.board.api.BurndownReportResponse;
import io.devflow.board.api.CfdReportResponse;
import io.devflow.board.api.DurationReportResponse;
import io.devflow.board.api.WorkloadReportResponse;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated read-only endpoints for Cycle Time, Lead Time, CFD, Burndown, and Workload reports. */
@RestController
@RequestMapping("/api/v1/boards/{boardId}/reports")
public class BoardReportsController {

    private final BoardReportsService reportsService;

    public BoardReportsController(BoardReportsService reportsService) {
        this.reportsService = reportsService;
    }

    @GetMapping("/cycle-time")
    public DurationReportResponse getCycleTime(
            @PathVariable("boardId") UUID boardId,
            @RequestParam(name = "days", defaultValue = "30") int days,
            @RequestParam(name = "sprintId", required = false) UUID sprintId) {
        return reportsService.getCycleTime(boardId, days, sprintId);
    }

    @GetMapping("/lead-time")
    public DurationReportResponse getLeadTime(
            @PathVariable("boardId") UUID boardId,
            @RequestParam(name = "days", defaultValue = "30") int days,
            @RequestParam(name = "sprintId", required = false) UUID sprintId) {
        return reportsService.getLeadTime(boardId, days, sprintId);
    }

    @GetMapping("/cfd")
    public CfdReportResponse getCfd(
            @PathVariable("boardId") UUID boardId,
            @RequestParam(name = "days", defaultValue = "14") int days,
            @RequestParam(name = "sprintId", required = false) UUID sprintId) {
        return reportsService.getCfd(boardId, days, sprintId);
    }

    @GetMapping("/burndown")
    public BurndownReportResponse getBurndown(
            @PathVariable("boardId") UUID boardId,
            @RequestParam(name = "sprintId", required = false) UUID sprintId) {
        return reportsService.getBurndown(boardId, sprintId);
    }

    @GetMapping("/workload")
    public WorkloadReportResponse getWorkload(
            @PathVariable("boardId") UUID boardId,
            @RequestParam(name = "sprintId", required = false) UUID sprintId,
            @RequestParam(name = "maxTasks", defaultValue = "5") int maxTasks,
            @RequestParam(name = "maxPoints", defaultValue = "13") int maxPoints) {
        return reportsService.getWorkload(boardId, sprintId, maxTasks, maxPoints);
    }
}
