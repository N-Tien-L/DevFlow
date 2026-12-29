package io.devflow.board.internal.storage;

/** Raised when an object's ETag changed mid-operation (HTTP 412 Precondition Failed, T-067). */
public final class ObjectPreconditionFailedException extends ObjectStorageException {

    public ObjectPreconditionFailedException(String message) {
        super(message);
    }

    public ObjectPreconditionFailedException(String message, Throwable cause) {
        super(message, cause);
    }
}
