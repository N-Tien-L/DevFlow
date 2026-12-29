package io.devflow.board.internal.storage;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * S3-compatible object storage abstraction supporting local MinIO and production Cloudflare R2 (T-067).
 *
 * <p>Implementations MUST NEVER be invoked inside an active database transaction or while holding a monitor
 * ({@code synchronized}) per T-050 concurrency rules.
 */
public interface ObjectStorageClient {

    /**
     * Throws {@link ObjectStorageException} when storage cannot be used now. Signing a URL needs no call to
     * storage, so split Board asks this first to refuse an attachment route before anything is written.
     */
    default void requireAvailable() {
    }

    PresignedUpload presignPut(String objectKey, String contentType, long byteSize, Duration ttl);

    ObjectHeaderRead headAndReadHeader(String objectKey, int maxHeaderBytes);

    /**
     * Atomically promotes a validated staging object to its permanent key only if its ETag still matches
     * {@code expectedETag}, setting the server-verified {@code contentType}.
     */
    void copyObject(String sourceKey, String destinationKey, String expectedETag, String contentType);

    PresignedDownload presignGet(String objectKey, String contentType, String contentDisposition, Duration ttl);

    /** Idempotent object removal: missing objects (404 / NoSuchKey) count as deleted. */
    void deleteObject(String objectKey);

    record PresignedUpload(String url, Instant expiresAt, Map<String, String> requiredHeaders) {
        public PresignedUpload {
            requiredHeaders = requiredHeaders == null ? Map.of() : Map.copyOf(requiredHeaders);
        }
    }

    record PresignedDownload(String url, Instant expiresAt) {
    }

    record ObjectHeaderRead(long contentLength, String contentType, String eTag, byte[] headerBytes) {
        public ObjectHeaderRead {
            headerBytes = headerBytes == null ? new byte[0] : headerBytes.clone();
        }

        @Override
        public byte[] headerBytes() {
            return headerBytes.clone();
        }
    }
}
