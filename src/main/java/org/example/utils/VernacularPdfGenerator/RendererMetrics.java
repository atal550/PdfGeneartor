package org.example.utils.VernacularPdfGenerator;

/** Immutable PDF renderer metrics snapshot. */
public final class RendererMetrics {
    public final long totalRendered;
    public final long totalFailures;
    public final long totalRenderMs;
    public final int activeRenders;
    public final int workerCount;
    public final int poolSize;
    public final double avgRenderMs;
    public final int consecutiveFailures;
    public final int poolRebuilds;

    RendererMetrics(long totalRendered, long totalFailures, long totalRenderMs,
        int activeRenders, int workerCount, int poolSize,
        int consecutiveFailures, int poolRebuilds) {
        this.totalRendered = totalRendered;
        this.totalFailures = totalFailures;
        this.totalRenderMs = totalRenderMs;
        this.activeRenders = activeRenders;
        this.workerCount = workerCount;
        this.poolSize = poolSize;
        this.avgRenderMs = totalRendered > 0 ? (double) totalRenderMs / totalRendered : 0.0;
        this.consecutiveFailures = consecutiveFailures;
        this.poolRebuilds = poolRebuilds;
    }

    @Override
    public String toString() {
        return String.format(
            "RendererMetrics{rendered=%d, failures=%d, avgMs=%.0f, "
                + "active=%d, workers=%d/%d, consecutiveFailures=%d, rebuilds=%d}",
            totalRendered, totalFailures, avgRenderMs,
            activeRenders, workerCount, poolSize,
            consecutiveFailures, poolRebuilds);
    }
}
