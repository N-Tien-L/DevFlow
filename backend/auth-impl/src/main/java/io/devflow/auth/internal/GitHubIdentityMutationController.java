package io.devflow.auth.internal;

import io.devflow.auth.api.OAuthStartResponse;
import io.devflow.auth.internal.oauth.GitHubIdentityService;
import io.devflow.auth.internal.security.UserPrincipal;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Web-only identity mutations. Native OAuth confirmation has its own controller method. */
@RestController
@RequestMapping("/api/v1/auth")
class GitHubIdentityMutationController {
    private final GitHubOAuthController oauth;
    private final GitHubIdentityService identityService;

    GitHubIdentityMutationController(GitHubOAuthController oauth, GitHubIdentityService identityService) {
        this.oauth = oauth;
        this.identityService = identityService;
    }

    @PostMapping("/oauth/github/link")
    public ResponseEntity<OAuthStartResponse> link(@AuthenticationPrincipal UserPrincipal principal) {
        oauth.requireEnabled();
        return oauth.started(identityService.startLink(principal.getId()));
    }

    @DeleteMapping("/identities/github")
    public ResponseEntity<Void> unlink(@AuthenticationPrincipal UserPrincipal principal) {
        identityService.unlink(principal.getId());
        return ResponseEntity.noContent().build();
    }
}
