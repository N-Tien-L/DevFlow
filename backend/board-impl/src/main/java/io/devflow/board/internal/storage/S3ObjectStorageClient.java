package io.devflow.board.internal.storage;

import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.retries.DefaultRetryStrategy;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.MetadataDirective;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

/**
 * AWS SDK v2 S3-compatible object storage client for local MinIO and production Cloudflare R2 (T-067).
 *
 * <p>Uses {@code url-connection-client} with explicit connect/read timeouts, disables SDK-level retries in favor
 * of Resilience4j retry + circuit breaker, separates internal {@code endpoint} from browser-reachable
 * {@code public-endpoint} for presigning, pins header reads &amp; staging promotion with ETag {@code If-Match},
 * and fails fast if accidentally invoked inside an active DB transaction.
 */
public class S3ObjectStorageClient implements ObjectStorageClient, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(S3ObjectStorageClient.class);

    private final S3Client s3Client;
    private final S3Presigner s3Presigner;
    private final String bucket;
    private final Retry retry;
    private final CircuitBreaker circuitBreaker;
    private final Clock clock;

    public S3ObjectStorageClient(
            StorageProperties properties,
            Retry retry,
            CircuitBreaker circuitBreaker,
            Clock clock) {
        Objects.requireNonNull(properties, "properties must not be null");
        requireNonBlank(properties.getEndpoint(), "devflow.storage.endpoint");
        requireNonBlank(properties.getBucket(), "devflow.storage.bucket");
        requireNonBlank(properties.getAccessKey(), "devflow.storage.access-key");
        requireNonBlank(properties.getSecretKey(), "devflow.storage.secret-key");

        Region region = Region.of(StringUtils.hasText(properties.getRegion()) ? properties.getRegion().trim() : "auto");
        StaticCredentialsProvider credentials = StaticCredentialsProvider.create(
                AwsBasicCredentials.create(properties.getAccessKey(), properties.getSecretKey()));
        S3Configuration s3Config = S3Configuration.builder()
                .pathStyleAccessEnabled(properties.isPathStyleAccess())
                .chunkedEncodingEnabled(false)
                .build();

        URI internalEndpoint = URI.create(properties.getEndpoint().trim());
        URI publicEndpoint = URI.create(StringUtils.hasText(properties.getPublicEndpoint())
                ? properties.getPublicEndpoint().trim()
                : properties.getEndpoint().trim());

        this.s3Client = S3Client.builder()
                .endpointOverride(internalEndpoint)
                .region(region)
                .credentialsProvider(credentials)
                .serviceConfiguration(s3Config)
                .httpClientBuilder(UrlConnectionHttpClient.builder()
                        .connectionTimeout(properties.getConnectTimeout())
                        .socketTimeout(properties.getReadTimeout()))
                .overrideConfiguration(config -> config
                        // Resilience4j owns retry policy so retries are never multiplied.
                        .retryStrategy(DefaultRetryStrategy.standardStrategyBuilder().maxAttempts(1).build())
                        .apiCallAttemptTimeout(properties.getConnectTimeout().plus(properties.getReadTimeout())))
                .build();

        this.s3Presigner = S3Presigner.builder()
                .endpointOverride(publicEndpoint)
                .region(region)
                .credentialsProvider(credentials)
                .serviceConfiguration(s3Config)
                .build();

        this.bucket = properties.getBucket().trim();
        this.retry = Objects.requireNonNull(retry, "retry must not be null");
        this.circuitBreaker = Objects.requireNonNull(circuitBreaker, "circuitBreaker must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    S3ObjectStorageClient(
            S3Client s3Client,
            S3Presigner s3Presigner,
            String bucket,
            Retry retry,
            CircuitBreaker circuitBreaker,
            Clock clock) {
        this.s3Client = Objects.requireNonNull(s3Client, "s3Client must not be null");
        this.s3Presigner = Objects.requireNonNull(s3Presigner, "s3Presigner must not be null");
        this.bucket = Objects.requireNonNull(bucket, "bucket must not be null");
        this.retry = Objects.requireNonNull(retry, "retry must not be null");
        this.circuitBreaker = Objects.requireNonNull(circuitBreaker, "circuitBreaker must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public void requireAvailable() {
        assertNotInTransaction();
        // One attempt and no retry: the request waiting for this has a short deadline.
        try {
            CircuitBreaker.decorateSupplier(circuitBreaker, () -> invokeS3("headBucket",
                    () -> s3Client.headBucket(HeadBucketRequest.builder().bucket(bucket).build()))).get();
        } catch (CallNotPermittedException | ObjectNotFoundException exception) {
            throw new ObjectStorageUnavailableException("Object storage is temporarily unavailable.", exception);
        }
    }

    @Override
    public PresignedUpload presignPut(String objectKey, String contentType, long byteSize, Duration ttl) {
        assertNotInTransaction();
        try {
            PutObjectRequest putRequest = PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey)
                    .contentType(contentType)
                    .contentLength(byteSize)
                    .build();
            PutObjectPresignRequest presignRequest = PutObjectPresignRequest.builder()
                    .signatureDuration(ttl)
                    .putObjectRequest(putRequest)
                    .build();
            PresignedPutObjectRequest presigned = s3Presigner.presignPutObject(presignRequest);
            Instant expiresAt = presigned.expiration() != null ? presigned.expiration() : clock.instant().plus(ttl);
            return new PresignedUpload(
                    presigned.url().toString(),
                    expiresAt,
                    Map.of("Content-Type", contentType));
        } catch (SdkException | IllegalArgumentException exception) {
            log.warn("Failed to presign PUT for object storage; exceptionType={}",
                    exception.getClass().getSimpleName());
            throw new ObjectStorageUnavailableException("Could not generate upload URL.", exception);
        }
    }

    @Override
    public ObjectHeaderRead headAndReadHeader(String objectKey, int maxHeaderBytes) {
        assertNotInTransaction();
        if (maxHeaderBytes < 1) {
            throw new IllegalArgumentException("maxHeaderBytes must be positive");
        }
        HeadObjectResponse head = executeResilient("headObject", () -> s3Client.headObject(
                HeadObjectRequest.builder()
                        .bucket(bucket)
                        .key(objectKey)
                        .build()));
        long contentLength = head.contentLength() == null ? 0L : head.contentLength();
        String eTag = head.eTag();
        if (contentLength <= 0L) {
            return new ObjectHeaderRead(0L, head.contentType(), eTag, new byte[0]);
        }
        if (!StringUtils.hasText(eTag)) {
            throw new ObjectStorageUnavailableException("Object storage did not return an ETag for uploaded object.");
        }

        long endByte = Math.min(contentLength - 1L, maxHeaderBytes - 1L);
        String rangeHeader = "bytes=0-" + endByte;
        byte[] headerBytes = executeResilient("getObjectHeader", () -> {
            GetObjectRequest getRequest = GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey)
                    .range(rangeHeader)
                    .ifMatch(eTag)
                    .build();
            ResponseBytes<GetObjectResponse> response = s3Client.getObjectAsBytes(getRequest);
            return response.asByteArray();
        });
        return new ObjectHeaderRead(contentLength, head.contentType(), eTag, headerBytes);
    }

    @Override
    public void copyObject(String sourceKey, String destinationKey, String expectedETag, String contentType) {
        assertNotInTransaction();
        executeResilient("copyObject", () -> {
            CopyObjectRequest.Builder builder = CopyObjectRequest.builder()
                    .sourceBucket(bucket)
                    .sourceKey(sourceKey)
                    .destinationBucket(bucket)
                    .destinationKey(destinationKey)
                    .contentType(contentType)
                    .metadataDirective(MetadataDirective.REPLACE);
            if (StringUtils.hasText(expectedETag)) {
                builder.copySourceIfMatch(expectedETag);
            }
            s3Client.copyObject(builder.build());
            return null;
        });
    }

    @Override
    public PresignedDownload presignGet(
            String objectKey, String contentType, String contentDisposition, Duration ttl) {
        assertNotInTransaction();
        try {
            GetObjectRequest getRequest = GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey)
                    .responseContentType(contentType)
                    .responseContentDisposition(contentDisposition)
                    .build();
            GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                    .signatureDuration(ttl)
                    .getObjectRequest(getRequest)
                    .build();
            PresignedGetObjectRequest presigned = s3Presigner.presignGetObject(presignRequest);
            Instant expiresAt = presigned.expiration() != null ? presigned.expiration() : clock.instant().plus(ttl);
            return new PresignedDownload(presigned.url().toString(), expiresAt);
        } catch (SdkException | IllegalArgumentException exception) {
            log.warn("Failed to presign GET for object storage; exceptionType={}",
                    exception.getClass().getSimpleName());
            throw new ObjectStorageUnavailableException("Could not generate download URL.", exception);
        }
    }

    @Override
    public void deleteObject(String objectKey) {
        assertNotInTransaction();
        try {
            executeResilient("deleteObject", () -> {
                s3Client.deleteObject(DeleteObjectRequest.builder()
                        .bucket(bucket)
                        .key(objectKey)
                        .build());
                return null;
            });
        } catch (ObjectNotFoundException ignored) {
            // S3 deletion is idempotent: missing objects count as deleted.
        }
    }

    @Override
    public void destroy() {
        try {
            s3Presigner.close();
        } catch (RuntimeException exception) {
            log.warn("Failed to close S3Presigner cleanly; exceptionType={}", exception.getClass().getSimpleName());
        }
        try {
            s3Client.close();
        } catch (RuntimeException exception) {
            log.warn("Failed to close S3Client cleanly; exceptionType={}", exception.getClass().getSimpleName());
        }
    }

    private <T> T executeResilient(String operation, Supplier<T> action) {
        Supplier<T> guarded = Retry.decorateSupplier(
                retry,
                CircuitBreaker.decorateSupplier(circuitBreaker, () -> invokeS3(operation, action)));
        try {
            return guarded.get();
        } catch (CallNotPermittedException exception) {
            log.warn("Object storage circuit breaker open operation={}", operation);
            throw new ObjectStorageUnavailableException("Object storage is temporarily unavailable.", exception);
        }
    }

    private <T> T invokeS3(String operation, Supplier<T> action) {
        try {
            return action.get();
        } catch (NoSuchKeyException exception) {
            throw new ObjectNotFoundException("Object does not exist in storage.", exception);
        } catch (S3Exception exception) {
            if (exception.statusCode() == 404) {
                throw new ObjectNotFoundException("Object does not exist in storage.", exception);
            }
            if (exception.statusCode() == 412) {
                throw new ObjectPreconditionFailedException("Object ETag precondition failed.", exception);
            }
            log.warn("Object storage S3 error operation={} status={} exceptionType={}",
                    operation, exception.statusCode(), exception.getClass().getSimpleName());
            throw new ObjectStorageUnavailableException("Object storage request failed.", exception);
        } catch (SdkException exception) {
            log.warn("Object storage client error operation={} exceptionType={}",
                    operation, exception.getClass().getSimpleName());
            throw new ObjectStorageUnavailableException("Object storage is unreachable.", exception);
        }
    }

    static void assertNotInTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "ObjectStorageClient must not be called inside an active database transaction (T-050)");
        }
    }

    private static void requireNonBlank(String value, String propertyName) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalStateException(
                    "Missing required storage configuration property: " + propertyName);
        }
    }
}
