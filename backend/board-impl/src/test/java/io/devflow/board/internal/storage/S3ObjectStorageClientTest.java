package io.devflow.board.internal.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CopyObjectResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.MetadataDirective;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

class S3ObjectStorageClientTest {

    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-13T04:00:00Z"), ZoneOffset.UTC);

    @Test
    void retriesTransientS3FailuresUpToMaxAttemptsAndSucceeds() {
        S3Client s3 = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        AtomicInteger calls = new AtomicInteger();

        when(s3.headObject(any(HeadObjectRequest.class))).thenAnswer(inv -> {
            if (calls.incrementAndGet() < 3) {
                throw SdkClientException.create("Connection reset");
            }
            return HeadObjectResponse.builder().contentLength(8L).contentType("image/png").eTag("\"etag-1\"").build();
        });
        byte[] header = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        when(s3.getObjectAsBytes(any(GetObjectRequest.class))).thenReturn(
                ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), header));

        S3ObjectStorageClient client = newClient(s3, presigner, 3, 10);
        ObjectStorageClient.ObjectHeaderRead result = client.headAndReadHeader("staging/workspaces/w/tasks/t/a", 4096);

        assertThat(result.contentLength()).isEqualTo(8L);
        assertThat(result.eTag()).isEqualTo("\"etag-1\"");
        assertThat(result.headerBytes()).containsExactly(header);
        assertThat(calls.get()).isEqualTo(3);

        ArgumentCaptor<GetObjectRequest> getCaptor = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(s3).getObjectAsBytes(getCaptor.capture());
        assertThat(getCaptor.getValue().ifMatch()).isEqualTo("\"etag-1\"");
    }

    @Test
    void copyObjectUsesCopySourceIfMatchAndMaps412WithoutRetryingOrTrippingCircuitBreaker() {
        S3Client s3 = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(s3.copyObject(any(CopyObjectRequest.class)))
                .thenReturn(CopyObjectResponse.builder().build())
                .thenThrow(S3Exception.builder().statusCode(412).message("PreconditionFailed").build());

        CircuitBreaker cb = CircuitBreaker.of("test-copy", CircuitBreakerConfig.custom()
                .slidingWindowSize(4)
                .minimumNumberOfCalls(2)
                .failureRateThreshold(50f)
                .ignoreExceptions(ObjectNotFoundException.class, ObjectPreconditionFailedException.class)
                .build());
        Retry retry = Retry.of("test-copy", RetryConfig.custom()
                .maxAttempts(3)
                .waitDuration(Duration.ofMillis(1))
                .retryExceptions(ObjectStorageUnavailableException.class)
                .build());
        S3ObjectStorageClient client = new S3ObjectStorageClient(s3, presigner, "bucket", retry, cb, FIXED_CLOCK);

        client.copyObject("staging/k", "k", "\"etag-42\"", "image/png");
        ArgumentCaptor<CopyObjectRequest> captor = ArgumentCaptor.forClass(CopyObjectRequest.class);
        verify(s3).copyObject(captor.capture());
        assertThat(captor.getValue().sourceKey()).isEqualTo("staging/k");
        assertThat(captor.getValue().destinationKey()).isEqualTo("k");
        assertThat(captor.getValue().copySourceIfMatch()).isEqualTo("\"etag-42\"");
        assertThat(captor.getValue().contentType()).isEqualTo("image/png");
        assertThat(captor.getValue().metadataDirective()).isEqualTo(MetadataDirective.REPLACE);

        assertThatThrownBy(() -> client.copyObject("staging/k", "k", "\"stale\"", "image/png"))
                .isInstanceOf(ObjectPreconditionFailedException.class);
        verify(s3, times(2)).copyObject(any(CopyObjectRequest.class));
        assertThat(cb.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void headAndReadHeaderFailsClosedWhenETagIsBlankForNonEmptyObject() {
        S3Client s3 = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(s3.headObject(any(HeadObjectRequest.class))).thenReturn(
                HeadObjectResponse.builder().contentLength(64L).contentType("image/png").eTag("   ").build());

        S3ObjectStorageClient client = newClient(s3, presigner, 2, 10);

        assertThatThrownBy(() -> client.headAndReadHeader("staging/workspaces/w/tasks/t/a", 4096))
                .isInstanceOf(ObjectStorageUnavailableException.class)
                .hasMessageContaining("ETag");
        verify(s3, never()).getObjectAsBytes(any(GetObjectRequest.class));
    }

    @Test
    void doesNotRetryNotFoundAndDoesNotTripCircuitBreaker() {
        S3Client s3 = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(s3.headObject(any(HeadObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().statusCode(404).message("NoSuchKey").build());

        CircuitBreaker cb = CircuitBreaker.of("test-notfound", CircuitBreakerConfig.custom()
                .slidingWindowSize(4)
                .minimumNumberOfCalls(2)
                .failureRateThreshold(50f)
                .ignoreExceptions(ObjectNotFoundException.class)
                .build());
        Retry retry = Retry.of("test-notfound", RetryConfig.custom()
                .maxAttempts(3)
                .waitDuration(Duration.ofMillis(1))
                .retryExceptions(ObjectStorageUnavailableException.class)
                .build());

        S3ObjectStorageClient client = new S3ObjectStorageClient(s3, presigner, "bucket", retry, cb, FIXED_CLOCK);

        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> client.headAndReadHeader("missing-key", 4096))
                    .isInstanceOf(ObjectNotFoundException.class);
        }
        verify(s3, times(3)).headObject(any(HeadObjectRequest.class));
        assertThat(cb.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void opensCircuitBreakerAfterRepeatedTransientOutages() {
        S3Client s3 = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(s3.headObject(any(HeadObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(503).message("SlowDown").build());

        CircuitBreaker cb = CircuitBreaker.of("test-open", CircuitBreakerConfig.custom()
                .slidingWindowSize(4)
                .minimumNumberOfCalls(2)
                .failureRateThreshold(50f)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .ignoreExceptions(ObjectNotFoundException.class)
                .build());
        Retry retry = Retry.of("test-open", RetryConfig.custom()
                .maxAttempts(2)
                .waitDuration(Duration.ofMillis(1))
                .retryExceptions(ObjectStorageUnavailableException.class)
                .build());

        S3ObjectStorageClient client = new S3ObjectStorageClient(s3, presigner, "bucket", retry, cb, FIXED_CLOCK);

        assertThatThrownBy(() -> client.headAndReadHeader("k1", 4096))
                .isInstanceOf(ObjectStorageUnavailableException.class);
        assertThat(cb.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        // Next call fails immediately via open circuit breaker without invoking S3 again.
        int callsBefore = org.mockito.Mockito.mockingDetails(s3).getInvocations().size();
        assertThatThrownBy(() -> client.headAndReadHeader("k2", 4096))
                .isInstanceOf(ObjectStorageUnavailableException.class);
        assertThat(org.mockito.Mockito.mockingDetails(s3).getInvocations().size()).isEqualTo(callsBefore);
    }

    @Test
    void deleteObjectTreatsNoSuchKeyAsIdempotentSuccess() {
        S3Client s3 = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(s3.deleteObject(any(DeleteObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().statusCode(404).message("gone").build())
                .thenReturn(DeleteObjectResponse.builder().build());

        S3ObjectStorageClient client = newClient(s3, presigner, 2, 10);
        client.deleteObject("already-gone");
        client.deleteObject("still-present");

        verify(s3, times(2)).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void rejectsCallsMadeInsideAnActiveDatabaseTransaction() {
        S3Client s3 = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        S3ObjectStorageClient client = newClient(s3, presigner, 2, 10);

        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> client.deleteObject("workspaces/w/tasks/t/a"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("active database transaction");
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void failsClosedWhenS3CredentialsAreMissing() {
        StorageProperties props = new StorageProperties();
        props.setEnabled(true);
        props.setMode("s3");
        props.setAccessKey("");
        props.setSecretKey("");

        Retry retry = Retry.ofDefaults("test-creds");
        CircuitBreaker cb = CircuitBreaker.ofDefaults("test-creds");
        assertThatThrownBy(() -> new S3ObjectStorageClient(props, retry, cb, FIXED_CLOCK))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("devflow.storage.access-key");
    }

    private static S3ObjectStorageClient newClient(
            S3Client s3, S3Presigner presigner, int maxAttempts, int minCalls) {
        Retry retry = Retry.of("test-retry", RetryConfig.custom()
                .maxAttempts(maxAttempts)
                .waitDuration(Duration.ofMillis(1))
                .retryExceptions(ObjectStorageUnavailableException.class)
                .build());
        CircuitBreaker cb = CircuitBreaker.of("test-cb", CircuitBreakerConfig.custom()
                .slidingWindowSize(minCalls)
                .minimumNumberOfCalls(minCalls)
                .failureRateThreshold(50f)
                .ignoreExceptions(ObjectNotFoundException.class)
                .build());
        return new S3ObjectStorageClient(s3, presigner, "devflow-attachments", retry, cb, FIXED_CLOCK);
    }
}
