package io.devflow.board.internal.storage;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Deterministic in-memory {@link ObjectStorageClient} used by fast H2 API integration tests ({@code mode=memory}).
 *
 * <p>Simulates presigned PUT/GET URLs with strict TTL expiry, ETag-guarded copy &amp; header reads, idempotent
 * deletes, transient failure injection, and enforces T-050's non-transactional invocation check.
 */
public class InMemoryObjectStorageClient implements ObjectStorageClient {

    private final Clock clock;
    private final Map<String, StoredObject> objects = new ConcurrentHashMap<>();
    private final Map<String, PutGrant> putGrants = new ConcurrentHashMap<>();
    private final Map<String, GetGrant> getGrants = new ConcurrentHashMap<>();
    private final AtomicBoolean unavailable = new AtomicBoolean(false);
    private final AtomicInteger failNextDeletes = new AtomicInteger(0);

    public InMemoryObjectStorageClient(Clock clock) {
        this.clock = clock;
    }

    @Override
    public void requireAvailable() {
        checkAvailable();
    }

    @Override
    public PresignedUpload presignPut(String objectKey, String contentType, long byteSize, Duration ttl) {
        S3ObjectStorageClient.assertNotInTransaction();
        checkAvailable();
        String token = UUID.randomUUID().toString();
        Instant expiresAt = clock.instant().plus(ttl);
        String url = "https://storage.devflow.test/upload/" + token;
        putGrants.put(url, new PutGrant(objectKey, contentType, byteSize, expiresAt));
        return new PresignedUpload(url, expiresAt, Map.of("Content-Type", contentType));
    }

    @Override
    public ObjectHeaderRead headAndReadHeader(String objectKey, int maxHeaderBytes) {
        S3ObjectStorageClient.assertNotInTransaction();
        checkAvailable();
        StoredObject stored = objects.get(objectKey);
        if (stored == null) {
            throw new ObjectNotFoundException("Object not found: " + objectKey);
        }
        int prefixLen = Math.min(stored.bytes().length, Math.max(0, maxHeaderBytes));
        byte[] prefix = Arrays.copyOf(stored.bytes(), prefixLen);
        return new ObjectHeaderRead(stored.bytes().length, stored.contentType(), stored.eTag(), prefix);
    }

    @Override
    public void copyObject(String sourceKey, String destinationKey, String expectedETag, String contentType) {
        S3ObjectStorageClient.assertNotInTransaction();
        checkAvailable();
        StoredObject source = objects.get(sourceKey);
        if (source == null) {
            throw new ObjectNotFoundException("Source object not found: " + sourceKey);
        }
        if (expectedETag != null && !expectedETag.isBlank() && !expectedETag.equals(source.eTag())) {
            throw new ObjectPreconditionFailedException("Source object ETag changed before copy.");
        }
        objects.put(destinationKey, new StoredObject(contentType, newETag(), source.bytes().clone()));
    }

    @Override
    public PresignedDownload presignGet(
            String objectKey, String contentType, String contentDisposition, Duration ttl) {
        S3ObjectStorageClient.assertNotInTransaction();
        checkAvailable();
        String token = UUID.randomUUID().toString();
        Instant expiresAt = clock.instant().plus(ttl);
        String url = "https://storage.devflow.test/download/" + token;
        getGrants.put(url, new GetGrant(objectKey, contentType, contentDisposition, expiresAt));
        return new PresignedDownload(url, expiresAt);
    }

    @Override
    public void deleteObject(String objectKey) {
        S3ObjectStorageClient.assertNotInTransaction();
        checkAvailable();
        if (failNextDeletes.getAndUpdate(v -> v > 0 ? v - 1 : 0) > 0) {
            throw new ObjectStorageUnavailableException("Simulated transient delete failure.");
        }
        objects.remove(objectKey);
    }

    /** Simulates browser PUT to a presigned upload URL, enforcing TTL expiry. */
    public void uploadViaPresignedUrl(String uploadUrl, String contentType, byte[] bytes) {
        PutGrant grant = putGrants.get(uploadUrl);
        if (grant == null) {
            throw new IllegalArgumentException("Unknown presigned PUT URL");
        }
        if (clock.instant().isAfter(grant.expiresAt())) {
            throw new IllegalStateException("Presigned PUT URL has expired");
        }
        objects.put(grant.objectKey(), new StoredObject(contentType, newETag(), bytes.clone()));
    }

    /** Simulates browser GET from a presigned download URL, enforcing TTL expiry. */
    public DownloadedObject downloadViaPresignedUrl(String downloadUrl) {
        GetGrant grant = getGrants.get(downloadUrl);
        if (grant == null) {
            throw new IllegalArgumentException("Unknown presigned GET URL");
        }
        if (clock.instant().isAfter(grant.expiresAt())) {
            throw new IllegalStateException("Presigned GET URL has expired");
        }
        StoredObject stored = objects.get(grant.objectKey());
        if (stored == null) {
            throw new ObjectNotFoundException("Object missing from memory storage");
        }
        return new DownloadedObject(stored.bytes().clone(), grant.contentType(), grant.contentDisposition());
    }

    /** Directly stores an object (useful for simulating size mismatch or spoofed content). */
    public void putObjectDirect(String objectKey, String contentType, byte[] bytes) {
        objects.put(objectKey, new StoredObject(contentType, newETag(), bytes.clone()));
    }

    public boolean exists(String objectKey) {
        return objects.containsKey(objectKey);
    }

    public int objectCount() {
        return objects.size();
    }

    public void setUnavailable(boolean unavailable) {
        this.unavailable.set(unavailable);
    }

    public void failNextDeletes(int count) {
        this.failNextDeletes.set(Math.max(0, count));
    }

    public void clear() {
        objects.clear();
        putGrants.clear();
        getGrants.clear();
        unavailable.set(false);
        failNextDeletes.set(0);
    }

    private void checkAvailable() {
        if (unavailable.get()) {
            throw new ObjectStorageUnavailableException("Simulated object storage outage.");
        }
    }

    private static String newETag() {
        return "\"" + UUID.randomUUID() + "\"";
    }

    public record DownloadedObject(byte[] bytes, String contentType, String contentDisposition) {
    }

    private record StoredObject(String contentType, String eTag, byte[] bytes) {
    }

    private record PutGrant(String objectKey, String contentType, long byteSize, Instant expiresAt) {
    }

    private record GetGrant(String objectKey, String contentType, String contentDisposition, Instant expiresAt) {
    }
}
