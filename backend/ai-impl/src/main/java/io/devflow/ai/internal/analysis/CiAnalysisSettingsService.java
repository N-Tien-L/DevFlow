package io.devflow.ai.internal.analysis;

import io.devflow.ai.api.CiAnalysisSettings;
import io.devflow.ai.api.CiAnalysisSettingsRequest;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Every member reads the settings of the workspace; an owner or admin changes them. */
@Service
public class CiAnalysisSettingsService {

    private static final Set<String> MANAGERS = Set.of("OWNER", "ADMIN");
    private static final Logger log = LoggerFactory.getLogger(CiAnalysisSettingsService.class);

    private final CiAnalysisStore store;
    private final CiAnalysisFence fence;
    private final WorkspaceMembershipChecker membership;
    private final AuthApi authApi;
    private final AiProperties properties;
    private final Clock clock = Clock.systemUTC();
    private final AiRateLimiter writes = new AiRateLimiter(30, Duration.ofMinutes(1), new SimpleMeterRegistry());

    @Autowired
    public CiAnalysisSettingsService(CiAnalysisStore store, CiAnalysisFence fence,
            WorkspaceMembershipChecker membership, AuthApi authApi, AiProperties properties) {
        this.store = store;
        this.fence = fence;
        this.membership = membership;
        this.authApi = authApi;
        this.properties = properties;
    }

    public CiAnalysisSettings read(UUID userId, UUID workspaceId) {
        membership.requireMember(userId, workspaceId);
        return view(workspaceId, manager(userId, workspaceId));
    }

    public CiAnalysisSettings save(UUID userId, UUID workspaceId, CiAnalysisSettingsRequest request) {
        writes.check(userId, "ci_analysis_settings");
        membership.requireMember(userId, workspaceId);
        if (!manager(userId, workspaceId)) {
            throw AiApiException.workspaceAdminRequired();
        }
        store.inTransaction(() -> {
            if (!fence.writable(workspaceId)) {
                throw AiApiException.forbidden();
            }
            store.saveSettings(workspaceId, new CiAnalysisStore.Settings(request.enabled(), request.dailyLimit(),
                    request.language()), clock.instant());
            return null;
        });
        log.info("CI analysis settings saved userId={} workspaceId={} enabled={} dailyLimit={} language={}", userId,
                workspaceId, request.enabled(), request.dailyLimit(), request.language());
        return view(workspaceId, true);
    }

    private CiAnalysisSettings view(UUID workspaceId, boolean canEdit) {
        var settings = store.settings(workspaceId);
        return new CiAnalysisSettings(properties.getAutoAnalysis().isEnabled(), settings.enabled(),
                settings.dailyLimit(), settings.language(),
                store.used(workspaceId, LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC)), canEdit);
    }

    /** An unreadable role is an error, never a yes. */
    private boolean manager(UUID userId, UUID workspaceId) {
        String role;
        try {
            role = authApi.findWorkspacesForUser(userId).stream()
                    .filter(workspace -> workspaceId.equals(workspace.id()))
                    .map(WorkspaceSummary::role)
                    .findFirst().orElse(null);
        } catch (RuntimeException failure) {
            log.error("Workspace role could not be read workspaceId={} exceptionType={}", workspaceId,
                    failure.getClass().getSimpleName());
            throw AiApiException.membershipCheckUnavailable();
        }
        return role != null && MANAGERS.contains(role);
    }
}
