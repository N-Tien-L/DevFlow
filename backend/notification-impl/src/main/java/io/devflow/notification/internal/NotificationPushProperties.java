package io.devflow.notification.internal;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Deployment configuration for mobile Expo Push delivery ({@code devflow.notification.push.*}).
 *
 * <p>Disabled by default so local runs and tests never make outbound HTTP requests. {@link #toString()}
 * intentionally omits {@code accessToken} so credentials are never written to logs.
 */
@Validated
@ConfigurationProperties("devflow.notification.push")
public class NotificationPushProperties {
    private boolean enabled = false;
    @NotBlank
    private String apiUrl = "https://exp.host/--/api/v2/push/send";
    private String accessToken = "";
    @NotNull
    private Duration connectTimeout = Duration.ofSeconds(2);
    @NotNull
    private Duration readTimeout = Duration.ofSeconds(5);
    @Min(1) @Max(100)
    private int maxDevicesPerUser = 10;
    @Min(1) @Max(5)
    private int maxAttempts = 3;
    @NotNull
    private Duration initialBackoff = Duration.ofMillis(500);
    @Min(1) @Max(365)
    private int revokedRetentionDays = 30;
    @NotBlank
    private String cleanupCron = "0 50 3 * * *";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getApiUrl() {
        return apiUrl;
    }

    public void setApiUrl(String apiUrl) {
        this.apiUrl = apiUrl;
    }

    public String getAccessToken() {
        return accessToken;
    }

    public void setAccessToken(String accessToken) {
        this.accessToken = accessToken == null ? "" : accessToken;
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

    public int getMaxDevicesPerUser() {
        return maxDevicesPerUser;
    }

    public void setMaxDevicesPerUser(int maxDevicesPerUser) {
        this.maxDevicesPerUser = maxDevicesPerUser;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public Duration getInitialBackoff() {
        return initialBackoff;
    }

    public void setInitialBackoff(Duration initialBackoff) {
        this.initialBackoff = initialBackoff;
    }

    public int getRevokedRetentionDays() {
        return revokedRetentionDays;
    }

    public void setRevokedRetentionDays(int revokedRetentionDays) {
        this.revokedRetentionDays = revokedRetentionDays;
    }

    public String getCleanupCron() {
        return cleanupCron;
    }

    public void setCleanupCron(String cleanupCron) {
        this.cleanupCron = cleanupCron;
    }

    @Override
    public String toString() {
        return "NotificationPushProperties[enabled=" + enabled
                + ", apiUrl=" + apiUrl
                + ", accessToken=" + (accessToken == null || accessToken.isBlank() ? "absent" : "configured")
                + ", connectTimeout=" + connectTimeout
                + ", readTimeout=" + readTimeout
                + ", maxDevicesPerUser=" + maxDevicesPerUser
                + ", maxAttempts=" + maxAttempts
                + ", initialBackoff=" + initialBackoff
                + ", revokedRetentionDays=" + revokedRetentionDays
                + "]";
    }
}
