package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.EmbeddingResult;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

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

    @ParameterizedTest
    @ValueSource(ints = {1, 64, 384, 1536})
    void normalizesAndRightZeroPadsVariableDimensionVectors(int dimensions) {
        float[] raw = new float[dimensions];
        raw[0] = 3.0f;
        if (dimensions > 1) raw[1] = 4.0f;
        var vector = CiFailureClusterWorker.validatedVector(
                new EmbeddingResult("OK", "openai_compatible:bge-small:v2:" + dimensions, raw));
        assertThat(vector).isNotNull();
        assertThat(vector.dimensions()).isEqualTo(dimensions);
        assertThat(vector.unitValues()).hasSize(dimensions);
        double expectedFirst = dimensions == 1 ? 1.0 : 0.6;
        assertThat(vector.unitValues()[0]).isCloseTo(expectedFirst, within(1e-6));
        if (dimensions > 1) {
            assertThat(vector.unitValues()[1]).isCloseTo(0.8, within(1e-6));
        }

        String literal = vector.value();
        assertThat(literal).startsWith("[").endsWith("]");
        String[] parts = literal.substring(1, literal.length() - 1).split(",", -1);
        assertThat(parts).hasSize(1536);
        assertThat(Double.parseDouble(parts[0])).isCloseTo(expectedFirst, within(1e-6));
        for (int i = dimensions; i < 1536; i++) {
            assertThat(Double.parseDouble(parts[i])).isZero();
        }
    }

    @Test
    void rejectsOutOfRangeNonFiniteAndZeroNormVectors() {
        assertThat(CiFailureClusterWorker.validatedVector(null)).isNull();
        assertThat(CiFailureClusterWorker.validatedVector(EmbeddingResult.unavailable())).isNull();
        assertThat(CiFailureClusterWorker.validatedVector(new EmbeddingResult("OK", "bad key", new float[] {1f}))).isNull();
        assertThat(CiFailureClusterWorker.validatedVector(new EmbeddingResult("OK", "m:1", new float[0]))).isNull();
        assertThat(CiFailureClusterWorker.validatedVector(new EmbeddingResult("OK", "m:1", new float[1537]))).isNull();
        assertThat(CiFailureClusterWorker.validatedVector(new EmbeddingResult("OK", "m:1", new float[] {0f, 0f}))).isNull();
        assertThat(CiFailureClusterWorker.validatedVector(new EmbeddingResult("OK", "m:1", new float[] {1e-13f, 0f}))).isNull();
        assertThat(CiFailureClusterWorker.validatedVector(new EmbeddingResult("OK", "m:1", new float[] {Float.NaN}))).isNull();
        assertThat(CiFailureClusterWorker.validatedVector(new EmbeddingResult("OK", "m:1", new float[] {Float.POSITIVE_INFINITY}))).isNull();
        assertThat(CiFailureClusterWorker.validatedVector(new EmbeddingResult("OK", "m:1", new float[] {Float.NEGATIVE_INFINITY}))).isNull();
        assertThat(CiFailureClusterWorker.validatedVector(new EmbeddingResult("OK", "m:1", new float[] {Float.MAX_VALUE}))).isNotNull();
    }
}
