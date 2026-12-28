package io.devflow.board.internal;

import io.devflow.board.api.BoardPageResponse;
import io.devflow.board.api.BoardResponse;
import io.devflow.board.api.CreateBoardFromDraftRequest;
import io.devflow.board.api.CreateBoardRequest;
import io.devflow.board.internal.dto.PatchBoardRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated REST endpoints for Board lifecycle and workspace-scoped listing. */
@RestController
@RequestMapping("/api/v1")
public class BoardController {

    private final BoardManagementService boardService;
    private final BoardDraftSaveService draftSaveService;

    @Autowired
    public BoardController(BoardManagementService boardService, BoardDraftSaveService draftSaveService) {
        this.boardService = boardService;
        this.draftSaveService = draftSaveService;
    }

    BoardController(BoardManagementService boardService) {
        this(boardService, null);
    }

    @PostMapping("/boards")
    public ResponseEntity<BoardResponse> createBoard(@Valid @RequestBody CreateBoardRequest request) {
        BoardResponse board = boardService.createBoard(request);
        return ResponseEntity.created(URI.create("/api/v1/boards/" + board.id())).body(board);
    }

    @PostMapping("/workspaces/{workspaceId}/boards/from-draft")
    public ResponseEntity<BoardResponse> createBoardFromDraft(
            @PathVariable("workspaceId") UUID workspaceId,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateBoardFromDraftRequest request) {
        if (draftSaveService == null) throw BoardApiException.notFound();
        BoardDraftSaveService.Result result =
                draftSaveService.createBoardFromDraft(workspaceId, idempotencyKey, request);
        if (result.replayed()) {
            return ResponseEntity.ok(result.board());
        }
        return ResponseEntity.created(URI.create("/api/v1/boards/" + result.board().id())).body(result.board());
    }

    @GetMapping("/workspaces/{workspaceId}/boards")
    public BoardPageResponse listBoards(
            @PathVariable("workspaceId") UUID workspaceId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "includeArchived", defaultValue = "false") boolean includeArchived) {
        return boardService.listBoards(workspaceId, page, size, includeArchived);
    }

    @GetMapping("/boards/{boardId}")
    public BoardResponse getBoard(@PathVariable("boardId") UUID boardId) {
        return boardService.getBoard(boardId);
    }

    @PatchMapping("/boards/{boardId}")
    public BoardResponse updateBoard(
            @PathVariable("boardId") UUID boardId, @RequestBody PatchBoardRequest request) {
        return boardService.updateBoard(boardId, request);
    }

    @DeleteMapping("/boards/{boardId}")
    public ResponseEntity<Void> deleteBoard(@PathVariable("boardId") UUID boardId) {
        boardService.deleteBoard(boardId);
        return ResponseEntity.noContent().build();
    }
}
