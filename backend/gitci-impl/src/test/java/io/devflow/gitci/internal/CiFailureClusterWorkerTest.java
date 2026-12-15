package io.devflow.gitci.internal;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.ai.api.AiServiceApi;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CiFailureClusterWorkerTest {
    @ParameterizedTest
    @CsvSource({"false,true", "true,false", "true,true"})
    void purgesOnlyWhenClusteringAndRetentionAreEnabled(boolean enabled, boolean retentionEnabled) {
        var store = mock(CiFailureClusterStore.class);
        var database = mock(CiClusterDatabase.class);
        when(database.postgres()).thenReturn(true);
        var worker = new CiFailureClusterWorker(store, database, mock(AiServiceApi.class),
                new SimpleMeterRegistry(), enabled, retentionEnabled);
        try {
            worker.purge();
            if (enabled && retentionEnabled) {
                verify(store).purge();
            } else {
                verifyNoInteractions(store);
            }
        } finally {
            worker.close();
        }
    }
}
