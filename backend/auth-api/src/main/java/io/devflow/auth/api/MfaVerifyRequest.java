package io.devflow.auth.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Exactly one explicitly selected factor and its code. */
public record MfaVerifyRequest(
        @NotBlank @Size(max = 128) String challenge,
        @NotNull Factor factor,
        @NotBlank @Size(max = 32) String code
) {
    public enum Factor { TOTP, RECOVERY_CODE }

    @Override
    public String toString() {
        return "MfaVerifyRequest[factor=" + factor + "]";
    }
}
