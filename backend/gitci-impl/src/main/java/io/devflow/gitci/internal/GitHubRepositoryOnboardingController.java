package io.devflow.gitci.internal;

import io.devflow.gitci.api.CreatedGitHubRepositoryResponse;
import io.devflow.gitci.api.GitHubRepositoryConnectionCheckResponse;
import io.devflow.gitci.api.GitHubRepositoryConnectionListResponse;
import io.devflow.gitci.api.RegisterGitHubRepositoryRequest;
import io.devflow.gitci.api.RotatedGitHubRepositorySecretResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authenticated self-serve GitHub repository onboarding. Secrets appear only in the create and
 * rotate responses, which are explicitly non-cacheable.
 */
@RestController
@RequestMapping("/api/v1/gitci/workspaces/{workspaceId}/repositories")
class GitHubRepositoryOnboardingController {
    private final GitHubRepositoryOnboardingService service;

    GitHubRepositoryOnboardingController(GitHubRepositoryOnboardingService service) {
        this.service = service;
    }

    @GetMapping
    GitHubRepositoryConnectionListResponse list(@PathVariable("workspaceId") UUID workspaceId) {
        return service.list(workspaceId);
    }

    @PostMapping
    ResponseEntity<CreatedGitHubRepositoryResponse> register(
            @PathVariable("workspaceId") UUID workspaceId,
            @Valid @RequestBody RegisterGitHubRepositoryRequest request) {
        CreatedGitHubRepositoryResponse created = service.register(workspaceId, request);
        return ResponseEntity.created(URI.create(
                        "/api/v1/gitci/workspaces/" + workspaceId + "/repositories/" + created.repository().id()))
                .cacheControl(CacheControl.noStore())
                .body(created);
    }

    @PostMapping("/{repositoryId}/rotate-secret")
    ResponseEntity<RotatedGitHubRepositorySecretResponse> rotate(
            @PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("repositoryId") UUID repositoryId) {
        RotatedGitHubRepositorySecretResponse rotated = service.rotate(workspaceId, repositoryId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(rotated);
    }

    @PostMapping("/{repositoryId}/test")
    ResponseEntity<GitHubRepositoryConnectionCheckResponse> test(
            @PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("repositoryId") UUID repositoryId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.check(workspaceId, repositoryId));
    }

    @DeleteMapping("/{repositoryId}")
    ResponseEntity<Void> disconnect(
            @PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("repositoryId") UUID repositoryId) {
        service.disconnect(workspaceId, repositoryId);
        return ResponseEntity.noContent().build();
    }
}