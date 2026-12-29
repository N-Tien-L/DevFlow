package io.devflow.board.internal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.board.api.BoardResponse;
import io.devflow.board.api.ColumnResponse;
import io.devflow.board.api.ColumnStatusCategory;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Controller + {@link BoardApiControllerAdvice} contract tests for {@code POST /api/v1/workspaces/{workspaceId}/boards/from-draft}. */
class BoardDraftSaveControllerTest {

    private static final UUID WORKSPACE_ID = UUID.fromString("10000000-0000-0000-0000-000000000010");
    private static final UUID BOARD_ID = UUID.fromString("20000000-0000-0000-0000-000000000020");
    private static final String PATH = "/api/v1/workspaces/" + WORKSPACE_ID + "/boards/from-draft";

    private static final String VALID_BODY = """
            {
              "name": "Sprint Alpha",
              "columns": [
                { "name": "To Do", "statusCategory": "TODO" },
                { "name": "Done", "statusCategory": "DONE" }
              ],
              "tasks": [
                { "columnIndex": 0, "title": "Setup CI", "description": "Configure Gradle pipeline" }
              ]
            }
            """;

    private BoardManagementService boardService;
    private BoardDraftSaveService draftSaveService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        boardService = mock(BoardManagementService.class);
        draftSaveService = mock(BoardDraftSaveService.class);
        mvc = MockMvcBuilders.standaloneSetup(new BoardController(boardService, draftSaveService))
                .setControllerAdvice(new BoardApiControllerAdvice())
                .build();
    }

    @Test
    void returns201CreatedWithLocationOnInitialSave() throws Exception {
        BoardResponse response = sampleBoardResponse();
        when(draftSaveService.createBoardFromDraft(eq(WORKSPACE_ID), isNull(), any()))
                .thenReturn(new BoardDraftSaveService.Result(response, false));

        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.LOCATION, "/api/v1/boards/" + BOARD_ID))
                .andExpect(jsonPath("$.id").value(BOARD_ID.toString()))
                .andExpect(jsonPath("$.columns.length()").value(2));
    }

    @Test
    void returns200OkOnIdempotentReplay() throws Exception {
        String key = UUID.randomUUID().toString();
        BoardResponse response = sampleBoardResponse();
        when(draftSaveService.createBoardFromDraft(eq(WORKSPACE_ID), eq(key), any()))
                .thenReturn(new BoardDraftSaveService.Result(response, true));

        mvc.perform(post(PATH)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
                .andExpect(jsonPath("$.id").value(BOARD_ID.toString()));

        verify(draftSaveService).createBoardFromDraft(eq(WORKSPACE_ID), eq(key), any());
    }

    @Test
    void returns400ValidationErrorWhenIdempotencyKeyHeaderIsMalformed() throws Exception {
        when(draftSaveService.createBoardFromDraft(eq(WORKSPACE_ID), eq("not-a-uuid"), any()))
                .thenThrow(BoardApiException.badRequest("VALIDATION_ERROR", "Idempotency-Key header must be a valid UUID."));

        mvc.perform(post(PATH)
                        .header("Idempotency-Key", "not-a-uuid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void returns400OnBeanValidationViolations() throws Exception {
        String invalidBody = """
                {
                  "name": " ",
                  "columns": [{ "name": "Only One", "statusCategory": "TODO" }],
                  "tasks": []
                }
                """;

        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(invalidBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void mapsConflictForbiddenRateLimitedAndUnauthenticatedToProblemDetail() throws Exception {
        when(draftSaveService.createBoardFromDraft(eq(WORKSPACE_ID), any(), any()))
                .thenThrow(BoardApiException.conflict("IDEMPOTENCY_KEY_CONFLICT", "Payload mismatch"));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_CONFLICT"));

        when(draftSaveService.createBoardFromDraft(eq(WORKSPACE_ID), any(), any()))
                .thenThrow(BoardApiException.rateLimited(42));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "42"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));

        when(draftSaveService.createBoardFromDraft(eq(WORKSPACE_ID), any(), any()))
                .thenThrow(BoardApiException.forbidden());
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));

        when(draftSaveService.createBoardFromDraft(eq(WORKSPACE_ID), any(), any()))
                .thenThrow(BoardApiException.authenticationRequired());
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
    }

    private static BoardResponse sampleBoardResponse() {
        Instant now = Instant.parse("2026-12-16T10:00:00Z");
        return new BoardResponse(
                BOARD_ID,
                WORKSPACE_ID,
                "Sprint Alpha",
                null,
                false,
                now,
                now,
                List.of(
                        new ColumnResponse(UUID.randomUUID(), BOARD_ID, "To Do", 0, ColumnStatusCategory.TODO, now, now, null),
                        new ColumnResponse(UUID.randomUUID(), BOARD_ID, "Done", 1, ColumnStatusCategory.DONE, now, now, null)));
    }
}
