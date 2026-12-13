package io.devflow.board.internal.storage;

/** Base unchecked exception for object storage operations (T-067). */
public abstract class ObjectStorageException extends RuntimeException {

    protected ObjectStorageException(String message) {
        super(message);
    }

    protected ObjectStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
