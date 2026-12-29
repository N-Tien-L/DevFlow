package io.devflow.gitci.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Deployment-managed key material for self-serve repository webhook secrets.
 *
 * <p>The key is a base64 (standard or URL-safe) 256-bit value supplied from a dedicated deployment
 * secret. Legacy property-backed bindings keep working when it is absent; self-serve registration and
 * rotation fail closed instead. Never log this object.
 */
@Component
@ConfigurationProperties(prefix = "devflow.gitci.repository-secrets")
public class RepositorySecretProperties {
    private String key;
    private int currentKeyVersion = 1;
    private int retentionDays = 30;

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

    public int getRetentionDays() {
        return retentionDays;
    }

    public void setRetentionDays(int retentionDays) {
        this.retentionDays = retentionDays;
    }
}