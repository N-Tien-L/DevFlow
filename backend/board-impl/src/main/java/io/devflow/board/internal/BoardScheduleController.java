package io.devflow.board.internal;

import io.devflow.board.api.BoardScheduleResponse;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated read-only endpoint returning scheduled board tasks and column WIP metadata. */
@RestController
@RequestMapping("/api/v1/boards/{boardId}")
public class BoardScheduleController {

    private final BoardScheduleService scheduleService;

    public BoardScheduleController(BoardScheduleService scheduleService) {
        this.scheduleService = scheduleService;
    }

    @GetMapping("/schedule")
    public BoardScheduleResponse getSchedule(
            @PathVariable("boardId") UUID boardId,
            @RequestParam(name = "from", required = false) String from,
            @RequestParam(name = "to", required = false) String to) {
        return scheduleService.getSchedule(boardId, from, to);
    }
}
