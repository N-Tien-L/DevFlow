package io.devflow.ai.internal.analysis;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.ai.api.CiAnalysisSettingsRequest;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.auth.api.AuthApi;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CiAnalysisSettingsServiceTest {

    @Test
    void anUnreadableRoleWritesNothing() {
        var auth = mock(AuthApi.class);
        when(auth.findWorkspacesForUser(any())).thenThrow(new IllegalStateException("Auth is down"));
        var store = mock(CiAnalysisStore.class);
        var service = new CiAnalysisSettingsService(store, mock(CiAnalysisFence.class), mock(WorkspaceMembershipChecker.class),
                auth,
                new AiProperties());

        assertThatThrownBy(() -> service.save(UUID.randomUUID(), UUID.randomUUID(),
                new CiAnalysisSettingsRequest(false, 5, "en")))
                .isInstanceOf(AiApiException.class)
                .extracting("status.value").isEqualTo(503);
        verifyNoInteractions(store);
    }
}
