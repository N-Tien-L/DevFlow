package io.devflow.board.internal.storage;

import java.time.Duration;

/** Fail-closed storage client bound when {@code devflow.storage.enabled=false}. */
public final class DisabledObjectStorageClient implements ObjectStorageClient {

    @Override
    public void requireAvailable() {
        throw new ObjectStorageUnavailableException("Attachment object storage is disabled.");
    }

    @Override
    public PresignedUpload presignPut(String objectKey, String contentType, long byteSize, Duration ttl) {
        S3ObjectStorageClient.assertNotInTransaction();
        throw new ObjectStorageUnavailableException("Attachment object storage is disabled.");
    }

    @Override
    public ObjectHeaderRead headAndReadHeader(String objectKey, int maxHeaderBytes) {
        S3ObjectStorageClient.assertNotInTransaction();
        throw new ObjectStorageUnavailableException("Attachment object storage is disabled.");
    }

    @Override
    public void copyObject(String sourceKey, String destinationKey, String expectedETag, String contentType) {
        S3ObjectStorageClient.assertNotInTransaction();
        throw new ObjectStorageUnavailableException("Attachment object storage is disabled.");
    }

    @Override
    public PresignedDownload presignGet(
            String objectKey, String contentType, String contentDisposition, Duration ttl) {
        S3ObjectStorageClient.assertNotInTransaction();
        throw new ObjectStorageUnavailableException("Attachment object storage is disabled.");
    }

    @Override
    public void deleteObject(String objectKey) {
        S3ObjectStorageClient.assertNotInTransaction();
        throw new ObjectStorageUnavailableException("Attachment object storage is disabled.");
    }
}
