package io.devflow.ai.api;

public record EmbeddingResult(String status, String modelKey, float[] values) {
    public EmbeddingResult {
        values = values == null ? new float[0] : values.clone();
    }

    @Override public float[] values() { return values.clone(); }

    public static EmbeddingResult unavailable() {
        return new EmbeddingResult("UNAVAILABLE", null, null);
    }
}
