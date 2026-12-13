package io.devflow.board.internal;

import io.devflow.board.api.BoardAutomationExecutionResponse;
import io.devflow.board.api.BoardAutomationRuleResponse;
import io.devflow.board.api.CreateAutomationRuleRequest;
import io.devflow.board.internal.dto.PatchAutomationRuleRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated REST endpoints for board automation rules and execution logs (T-075). */
@RestController
@RequestMapping("/api/v1")
public class BoardAutomationController {

    private final BoardAutomationService automationService;
    private final TaskMutationRequestGuard mutationGuard;

    public BoardAutomationController(
            BoardAutomationService automationService,
            TaskMutationRequestGuard mutationGuard) {
        this.automationService = automationService;
        this.mutationGuard = mutationGuard;
    }

    @GetMapping("/boards/{boardId}/automation-rules")
    public List<BoardAutomationRuleResponse> listRules(@PathVariable("boardId") UUID boardId) {
        return automationService.listRules(boardId);
    }

    @GetMapping("/boards/{boardId}/automation-rules/executions")
    public List<BoardAutomationExecutionResponse> listExecutions(@PathVariable("boardId") UUID boardId) {
        return automationService.listExecutions(boardId);
    }

    @PostMapping("/boards/{boardId}/automation-rules")
    public ResponseEntity<BoardAutomationRuleResponse> createRule(
            @PathVariable("boardId") UUID boardId,
            @Valid @RequestBody CreateAutomationRuleRequest request) {
        mutationGuard.authorizeMutation();
        BoardAutomationRuleResponse created = automationService.createRule(boardId, request);
        return ResponseEntity.created(
                URI.create("/api/v1/boards/" + boardId + "/automation-rules/" + created.id())).body(created);
    }

    @PatchMapping("/boards/{boardId}/automation-rules/{ruleId}")
    public BoardAutomationRuleResponse updateRule(
            @PathVariable("boardId") UUID boardId,
            @PathVariable("ruleId") UUID ruleId,
            @RequestBody PatchAutomationRuleRequest request) {
        mutationGuard.authorizeMutation();
        return automationService.updateRule(boardId, ruleId, request);
    }

    @DeleteMapping("/boards/{boardId}/automation-rules/{ruleId}")
    public ResponseEntity<Void> deleteRule(
            @PathVariable("boardId") UUID boardId,
            @PathVariable("ruleId") UUID ruleId) {
        mutationGuard.authorizeMutation();
        automationService.deleteRule(boardId, ruleId);
        return ResponseEntity.noContent().build();
    }
}
