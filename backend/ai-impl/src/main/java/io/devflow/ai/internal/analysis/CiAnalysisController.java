package io.devflow.ai.internal.analysis;

import io.devflow.ai.api.CiAnalysisResponse;
import io.devflow.ai.api.CiAnalysisSettings;
import io.devflow.ai.api.CiAnalysisSettingsRequest;
import io.devflow.ai.api.CiAnalysisStates;
import io.devflow.ai.internal.security.AiActorProvider;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ai")
public class CiAnalysisController {

    private final CiAnalysisService analyses;
    private final CiAnalysisSettingsService settings;
    private final AiActorProvider actorProvider;

    public CiAnalysisController(CiAnalysisService analyses, CiAnalysisSettingsService settings,
            AiActorProvider actorProvider) {
        this.analyses = analyses;
        this.settings = settings;
        this.actorProvider = actorProvider;
    }

    @GetMapping("/tasks/{taskId}/ci-analysis")
    public CiAnalysisResponse read(@PathVariable("taskId") UUID taskId) {
        return analyses.read(actorProvider.requireUserId(), taskId);
    }

    @PostMapping("/tasks/{taskId}/ci-analysis")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public CiAnalysisResponse request(@PathVariable("taskId") UUID taskId) {
        return analyses.request(actorProvider.requireUserId(), taskId);
    }

    @GetMapping("/workspaces/{workspaceId}/ci-analysis-states")
    public CiAnalysisStates states(@PathVariable("workspaceId") UUID workspaceId,
            @RequestParam(name = "pipelineIds") List<UUID> pipelineIds) {
        return analyses.states(actorProvider.requireUserId(), workspaceId, pipelineIds);
    }

    @GetMapping("/workspaces/{workspaceId}/ci-analysis-settings")
    public CiAnalysisSettings readSettings(@PathVariable("workspaceId") UUID workspaceId) {
        return settings.read(actorProvider.requireUserId(), workspaceId);
    }

    @PutMapping("/workspaces/{workspaceId}/ci-analysis-settings")
    public CiAnalysisSettings saveSettings(@PathVariable("workspaceId") UUID workspaceId,
            @RequestBody @Valid CiAnalysisSettingsRequest request) {
        return settings.save(actorProvider.requireUserId(), workspaceId, request);
    }
}
