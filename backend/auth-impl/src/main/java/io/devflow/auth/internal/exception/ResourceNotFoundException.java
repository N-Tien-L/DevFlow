package io.devflow.auth.internal.exception;

/**
 * Thrown when a requested resource (user, workspace, etc.) is not found.
 */
public class ResourceNotFoundException extends RuntimeException {

    public static final String DEFAULT_CODE = "RESOURCE_NOT_FOUND";

    private final String code;

    public ResourceNotFoundException(String message) {
        this(DEFAULT_CODE, message);
    }

    public ResourceNotFoundException(String code, String message) {
        super(message);
        this.code = code == null || code.isBlank() ? DEFAULT_CODE : code;
    }

    public String getCode() {
        return code;
    }
}
