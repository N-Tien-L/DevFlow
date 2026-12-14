package io.devflow.gitci.internal;

import jakarta.annotation.PostConstruct;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties("devflow.gitci.pull-request-app")
class GitHubPullRequestAppProperties {
    private boolean enabled;
    private String appId;
    private String privateKeyFile;
    private Map<UUID, Binding> bindings = Map.of();

    @PostConstruct
    void validate() {
        if (enabled && (appId == null || !appId.matches("[1-9][0-9]{0,18}")
                || privateKeyFile == null || privateKeyFile.isBlank()
                || bindings.values().stream().anyMatch(binding ->
                        binding.repositoryId() <= 0 || binding.installationId() <= 0))) {
            throw new IllegalStateException("Invalid GitHub PR App configuration");
        }
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getAppId() { return appId; }
    public void setAppId(String appId) { this.appId = appId; }
    public String getPrivateKeyFile() { return privateKeyFile; }
    public void setPrivateKeyFile(String privateKeyFile) { this.privateKeyFile = privateKeyFile; }
    public Map<UUID, Binding> getBindings() { return bindings; }
    public void setBindings(Map<UUID, Binding> bindings) { this.bindings = Map.copyOf(bindings); }

    record Binding(long repositoryId, long installationId) {}
}
