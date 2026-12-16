package io.devflow.notification.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Deployment configuration for workspace chat webhook destinations (T-063).
 *
 * <p>Platform host patterns are <strong>never</strong> hard-coded in Java (design D6a): the maps start
 * empty and are filled from {@code devflow.notification.webhooks.allowed-hosts.*} in
 * {@code application.yml}, so an operator can extend a provider's host families without a release.
 * The key is a base64-encoded 256-bit deployment secret; when it is absent or malformed the cipher
 * reports {@link #available()} false and writes fail closed. Never log this object: {@link #toString()}
 * omits the key.
 *
 * <p>Registered through {@code @EnableConfigurationProperties} in {@link NotificationConfiguration},
 * matching {@link NotificationProperties}.
 */
@ConfigurationProperties(prefix = "devflow.notification.webhooks")
public class NotificationWebhookProperties {
    private String key;
    private int currentKeyVersion = 1;
    private boolean hostAllowListEnabled = true;
    private boolean workerEnabled = true;
    private int retentionDays = 30;
    private String retentionCron = "0 45 3 * * *";
    private Map<String, List<String>> allowedHosts = new LinkedHashMap<>();

    /** True when a usable 256-bit key and a positive key version are configured. */
    public boolean available() {
        return ChatWebhookCipher.parseKey(key) != null && currentKeyVersion >= 1;
    }

    /** Configured host patterns for a provider; empty when the operator configured none (fail closed). */
    public List<String> allowedHostsFor(ChatWebhookPlatform platform) {
        List<String> patterns = allowedHosts.get(platform.configKey());
        return patterns == null ? List.of() : List.copyOf(patterns);
    }

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public int getCurrentKeyVersion() {
        return currentKeyVersion;
    }

    public void setCurrentKeyVersion(int currentKeyVersion) {
        this.currentKeyVersion = currentKeyVersion;
    }

    public boolean isHostAllowListEnabled() {
        return hostAllowListEnabled;
    }

    public void setHostAllowListEnabled(boolean hostAllowListEnabled) {
        this.hostAllowListEnabled = hostAllowListEnabled;
    }

    public boolean isWorkerEnabled() {
        return workerEnabled;
    }

    public void setWorkerEnabled(boolean workerEnabled) {
        this.workerEnabled = workerEnabled;
    }

    public int getRetentionDays() {
        return retentionDays;
    }

    public void setRetentionDays(int retentionDays) {
        this.retentionDays = retentionDays;
    }

    public String getRetentionCron() {
        return retentionCron;
    }

    public void setRetentionCron(String retentionCron) {
        this.retentionCron = retentionCron;
    }

    public Map<String, List<String>> getAllowedHosts() {
        return allowedHosts;
    }

    public void setAllowedHosts(Map<String, List<String>> allowedHosts) {
        this.allowedHosts = allowedHosts == null ? new LinkedHashMap<>() : allowedHosts;
    }

    @Override
    public String toString() {
        return "NotificationWebhookProperties[key=" + (key == null || key.isBlank() ? "absent" : "configured")
                + ", currentKeyVersion=" + currentKeyVersion
                + ", hostAllowListEnabled=" + hostAllowListEnabled
                + ", workerEnabled=" + workerEnabled
                + ", retentionDays=" + retentionDays
                + ", allowedHosts=" + allowedHosts.keySet().stream()
                        .map(value -> value.toLowerCase(Locale.ROOT)).sorted().toList()
                + "]";
    }
}
