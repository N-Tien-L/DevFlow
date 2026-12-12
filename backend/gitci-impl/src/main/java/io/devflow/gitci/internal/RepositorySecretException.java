package io.devflow.gitci.internal;

/** Self-serve secret material cannot be read or produced safely; callers must fail closed. */
final class RepositorySecretException extends RuntimeException {
    RepositorySecretException(String message) {
        super(message);
    }

    RepositorySecretException(String message, Throwable cause) {
        super(message, cause);
    }
}