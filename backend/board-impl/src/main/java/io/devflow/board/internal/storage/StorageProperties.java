package io.devflow.board.internal.storage;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Environment-driven configuration for S3-compatible attachment storage (T-067). */
@ConfigurationProperties(prefix = "devflow.storage")
public class StorageProperties {

    private boolean enabled = true;
    private String mode = "s3";
    private String endpoint = "http://localhost:9000";
    private String publicEndpoint = "http://localhost:9000";
    private String bucket = "devflow-attachments";
    private String region = "auto";
    private String accessKey = "";
    private String secretKey = "";
    private boolean pathStyleAccess = true;
    private Duration connectTimeout = Duration.ofSeconds(2);
    private Duration readTimeout = Duration.ofSeconds(5);
    private long presignTtlSeconds = 300;
    private long maxFileBytes = 10_485_760L;
    private int maxAttachmentsPerTask = 20;
    private long workspaceQuotaBytes = 262_144_000L;
    private RateLimit rateLimit = new RateLimit();
    private Cleanup cleanup = new Cleanup();

    public void validate() {
        if (presignTtlSeconds < 1 || presignTtlSeconds > 3600) {
            throw new IllegalArgumentException("devflow.storage.presign-ttl-seconds must be between 1 and 3600");
        }
        if (maxFileBytes < 1) {
            throw new IllegalArgumentException("devflow.storage.max-file-bytes must be positive");
        }
        if (maxAttachmentsPerTask < 1) {
            throw new IllegalArgumentException("devflow.storage.max-attachments-per-task must be positive");
        }
        if (workspaceQuotaBytes < maxFileBytes) {
            throw new IllegalArgumentException(
                    "devflow.storage.workspace-quota-bytes must be >= devflow.storage.max-file-bytes");
        }
        if (connectTimeout == null || connectTimeout.isNegative() || connectTimeout.isZero()) {
            throw new IllegalArgumentException("devflow.storage.connect-timeout must be positive");
        }
        if (readTimeout == null || readTimeout.isNegative() || readTimeout.isZero()) {
            throw new IllegalArgumentException("devflow.storage.read-timeout must be positive");
        }
        if (rateLimit.capacity < 1 || rateLimit.refillSeconds < 1) {
            throw new IllegalArgumentException("devflow.storage.rate-limit settings must be positive");
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public String getPublicEndpoint() {
        return publicEndpoint;
    }

    public void setPublicEndpoint(String publicEndpoint) {
        this.publicEndpoint = publicEndpoint;
    }

    public String getBucket() {
        return bucket;
    }

    public void setBucket(String bucket) {
        this.bucket = bucket;
    }

    public String getRegion() {
        return region;
    }

    public void setRegion(String region) {
        this.region = region;
    }

    public String getAccessKey() {
        return accessKey;
    }

    public void setAccessKey(String accessKey) {
        this.accessKey = accessKey;
    }

    public String getSecretKey() {
        return secretKey;
    }

    public void setSecretKey(String secretKey) {
        this.secretKey = secretKey;
    }

    public boolean isPathStyleAccess() {
        return pathStyleAccess;
    }

    public void setPathStyleAccess(boolean pathStyleAccess) {
        this.pathStyleAccess = pathStyleAccess;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Duration getReadTimeout() {
        return readTimeout;
    }

    public void setReadTimeout(Duration readTimeout) {
        this.readTimeout = readTimeout;
    }

    public long getPresignTtlSeconds() {
        return presignTtlSeconds;
    }

    public void setPresignTtlSeconds(long presignTtlSeconds) {
        this.presignTtlSeconds = presignTtlSeconds;
    }

    public Duration presignTtl() {
        return Duration.ofSeconds(presignTtlSeconds);
    }

    public long getMaxFileBytes() {
        return maxFileBytes;
    }

    public void setMaxFileBytes(long maxFileBytes) {
        this.maxFileBytes = maxFileBytes;
    }

    public int getMaxAttachmentsPerTask() {
        return maxAttachmentsPerTask;
    }

    public void setMaxAttachmentsPerTask(int maxAttachmentsPerTask) {
        this.maxAttachmentsPerTask = maxAttachmentsPerTask;
    }

    public long getWorkspaceQuotaBytes() {
        return workspaceQuotaBytes;
    }

    public void setWorkspaceQuotaBytes(long workspaceQuotaBytes) {
        this.workspaceQuotaBytes = workspaceQuotaBytes;
    }

    public RateLimit getRateLimit() {
        return rateLimit;
    }

    public void setRateLimit(RateLimit rateLimit) {
        this.rateLimit = rateLimit;
    }

    public Cleanup getCleanup() {
        return cleanup;
    }

    public void setCleanup(Cleanup cleanup) {
        this.cleanup = cleanup;
    }

    public static final class RateLimit {
        private long capacity = 30;
        private long refillSeconds = 60;

        public long getCapacity() {
            return capacity;
        }

        public void setCapacity(long capacity) {
            this.capacity = capacity;
        }

        public long getRefillSeconds() {
            return refillSeconds;
        }

        public void setRefillSeconds(long refillSeconds) {
            this.refillSeconds = refillSeconds;
        }
    }

    public static final class Cleanup {
        private boolean workerEnabled = true;
        private Duration retryDelay = Duration.ofMinutes(1);
        private Duration pendingSweepDelay = Duration.ofMinutes(2);

        public boolean isWorkerEnabled() {
            return workerEnabled;
        }

        public void setWorkerEnabled(boolean workerEnabled) {
            this.workerEnabled = workerEnabled;
        }

        public Duration getRetryDelay() {
            return retryDelay;
        }

        public void setRetryDelay(Duration retryDelay) {
            this.retryDelay = retryDelay;
        }

        public Duration getPendingSweepDelay() {
            return pendingSweepDelay;
        }

        public void setPendingSweepDelay(Duration pendingSweepDelay) {
            this.pendingSweepDelay = pendingSweepDelay;
        }
    }
}
