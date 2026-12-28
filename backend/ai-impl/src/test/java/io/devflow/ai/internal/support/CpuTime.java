package io.devflow.ai.internal.support;

import java.lang.management.ManagementFactory;
import java.time.Duration;

/** Times linear-time checks by the CPU they use, because other test JVMs share the CPU of a CI machine. */
public final class CpuTime {
    private CpuTime() {
    }

    /**
     * The least CPU time the calling thread needs for {@code work} in three passes. The first pass also warms up the
     * JIT. Work that takes more than linear time is slow in every pass.
     */
    public static Duration least(Runnable work) {
        var threads = ManagementFactory.getThreadMXBean();
        long least = Long.MAX_VALUE;
        for (int pass = 0; pass < 3; pass++) {
            long start = threads.getCurrentThreadCpuTime();
            work.run();
            least = Math.min(least, threads.getCurrentThreadCpuTime() - start);
        }
        return Duration.ofNanos(least);
    }
}
