package io.devflow.auth.internal.mfa;

import io.devflow.auth.internal.exception.AuthProblemException;
import org.springframework.http.HttpStatus;

final class MfaProblems {

    private MfaProblems() {}

    static AuthProblemException unavailable() {
        return new AuthProblemException(HttpStatus.SERVICE_UNAVAILABLE, "MFA_UNAVAILABLE",
                "Multi-factor authentication is temporarily unavailable.");
    }

    static AuthProblemException invalidCode() {
        return new AuthProblemException(HttpStatus.UNAUTHORIZED, "INVALID_MFA_CODE",
                "The authenticator code is invalid or has already been used.");
    }

    static AuthProblemException invalidEnrollment() {
        return new AuthProblemException(HttpStatus.BAD_REQUEST, "MFA_ENROLLMENT_INVALID",
                "This authenticator setup is no longer available.");
    }

    static AuthProblemException alreadyEnabled() {
        return new AuthProblemException(HttpStatus.CONFLICT, "MFA_ALREADY_ENABLED",
                "Multi-factor authentication is already enabled.");
    }
}
