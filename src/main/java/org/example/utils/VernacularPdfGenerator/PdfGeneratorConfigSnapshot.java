package org.example.utils.VernacularPdfGenerator;

/**
 * Immutable externally supplied PDF generator configuration.
 *
 * <p>Spring or any other host application can build this from application properties,
 * database values, or a dynamic config service, then pass it to
 * {@link PdfGeneratorConfig#configure(PdfGeneratorConfigSnapshot)}.
 */
public record PdfGeneratorConfigSnapshot(
    int poolSize,
    long renderTimeoutMs,
    long startupTimeoutMs,
    long acquireTimeoutMs,
    long drainTimeoutMs,
    int maxConsecutiveFailures,
    Boolean playWrightEnabled,
    boolean disableSandbox
) {

    public static PdfGeneratorConfigSnapshot defaults() {
        long renderTimeoutMs = PdfGeneratorConfig.DEFAULT_RENDER_TIMEOUT_MS;
        return new PdfGeneratorConfigSnapshot(
            PdfGeneratorConfig.DEFAULT_POOL_SIZE,
            renderTimeoutMs,
            PdfGeneratorConfig.DEFAULT_STARTUP_TIMEOUT_MS,
            PdfGeneratorConfig.DEFAULT_ACQUIRE_TIMEOUT_MS,
            renderTimeoutMs + PdfGeneratorConfig.DEFAULT_DRAIN_TIMEOUT_EXTRA_MS,
            PdfGeneratorConfig.DEFAULT_MAX_CONSECUTIVE_FAILURES,
            PdfGeneratorConfig.DEFAULT_PLAYWRIGHT_ENABLED,
            PdfGeneratorConfig.DEFAULT_DISABLE_SANDBOX
        );
    }
}
