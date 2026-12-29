package io.devflow.auth.internal.exception;

import org.springframework.http.HttpStatus;

/**
 * A client error with a fixed HTTP status and a stable {@code code} for the SPA (T-049). The message is shown to
 * the user, so it never contains tokens, codes or other users' data.
 */
public class AuthProblemException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public AuthProblemException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }
}
