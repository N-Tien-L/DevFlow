package io.devflow.board.internal;

import io.devflow.board.api.BoardPresenceResponse;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated REST snapshot endpoint for realtime board presence hydration (T-077). */
@RestController
@RequestMapping("/api/v1")
public class BoardPresenceController {

    private final BoardPresenceService presenceService;

    public BoardPresenceController(BoardPresenceService presenceService) {
        this.presenceService = presenceService;
    }

    @GetMapping("/boards/{boardId}/presence")
    public ResponseEntity<BoardPresenceResponse> getBoardPresence(@PathVariable("boardId") UUID boardId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(presenceService.getBoardPresence(boardId));
    }
}
