package io.devflow.board.internal.storage;

/** Raised when an expected object key does not exist in object storage (404 / NoSuchKey). */
public final class ObjectNotFoundException extends ObjectStorageException {

    public ObjectNotFoundException(String message) {
        super(message);
    }

    public ObjectNotFoundException(String message, Throwable cause) {
        super(message, cause);
    }
}
