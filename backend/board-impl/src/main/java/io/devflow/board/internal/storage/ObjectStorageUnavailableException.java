package io.devflow.board.internal.storage;

/** Raised when object storage is unreachable, misconfigured, disabled, or returns transient 5xx errors. */
public final class ObjectStorageUnavailableException extends ObjectStorageException {

    public ObjectStorageUnavailableException(String message) {
        super(message);
    }

    public ObjectStorageUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
