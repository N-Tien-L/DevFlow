package io.devflow.board.api;

/** One histogram bucket in a Cycle Time or Lead Time duration report. */
public record DurationHistogramBucket(
        String label,
        double minHours,
        Double maxHours,
        long count) {
}
