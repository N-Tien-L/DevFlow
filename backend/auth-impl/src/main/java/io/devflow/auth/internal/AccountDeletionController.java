package io.devflow.auth.internal;

import io.devflow.auth.api.DeleteAccountRequest;
import io.devflow.auth.internal.security.UserPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Account deletion for the monolith. Split Auth does not load it: erasure across services is deferred (T-085). */
@RestController
@RequestMapping("/api/v1/auth")
class AccountDeletionController {

    private final AccountDeletionService accountDeletionService;

    AccountDeletionController(AccountDeletionService accountDeletionService) {
        this.accountDeletionService = accountDeletionService;
    }

    /**
     * Permanently deletes the caller's account after re-checking the password (T-009). Answers 204, or 202 while
     * other services still erase their part; 403 for a
     * wrong password, 409 while the caller still owns workspaces with other members.
     */
    @DeleteMapping("/me")
    public ResponseEntity<Void> deleteAccount(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody DeleteAccountRequest request,
            HttpServletRequest servletRequest) {
        boolean erased = accountDeletionService.deleteAccount(principal.getId(), request, servletRequest.getRemoteAddr());
        return erased ? ResponseEntity.noContent().build() : ResponseEntity.accepted().build();
    }
}
