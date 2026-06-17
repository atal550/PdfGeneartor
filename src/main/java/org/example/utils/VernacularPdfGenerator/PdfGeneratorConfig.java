package org.example.utils.VernacularPdfGenerator;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Central configuration for PDF generation.
 *
 * <p>The host application supplies values through
 * {@link #configure(PdfGeneratorConfigSnapshot)}. Defaults are used until then.
 *
 */
public final class PdfGeneratorConfig {

    private PdfGeneratorConfig() {}

    private static final AtomicReference<PdfGeneratorConfigSnapshot> CURRENT =
        new AtomicReference<>(validate(PdfGeneratorConfigSnapshot.defaults()));

    private static final String CONFIG_POOL_SIZE                = "poolSize";
    private static final String CONFIG_RENDER_TIMEOUT_MS        = "renderTimeoutMs";
    private static final String CONFIG_STARTUP_TIMEOUT_MS       = "startupTimeoutMs";
    private static final String CONFIG_ACQUIRE_TIMEOUT_MS       = "acquireTimeoutMs";
    private static final String CONFIG_DRAIN_TIMEOUT_MS         = "drainTimeoutMs";
    private static final String CONFIG_MAX_CONSECUTIVE_FAILURES = "maxConsecutiveFailures";
    private static final String CONFIG_PLAYWRIGHT_ENABLED       = "playWrightEnabled";


    public static final int    DEFAULT_POOL_SIZE                = 4;
    public static final long   DEFAULT_RENDER_TIMEOUT_MS        = 30_000L;
    public static final long   DEFAULT_STARTUP_TIMEOUT_MS       = 30_000L;
    public static final long   DEFAULT_ACQUIRE_TIMEOUT_MS       = 10_000L;
    public static final long   DEFAULT_DRAIN_TIMEOUT_EXTRA_MS   = 10_000L;
    public static final int    DEFAULT_MAX_CONSECUTIVE_FAILURES = 5;
    public static final boolean DEFAULT_PLAYWRIGHT_ENABLED      = true;
    public static final boolean DEFAULT_DISABLE_SANDBOX         = false;

    // =========================================================================
    // Accessors — single source of truth for all property reads
    // =========================================================================

    /**
     * Replaces the active PDF configuration.
     *
     * <p>If pool-affecting values change, the current Playwright pool is detached and drained.
     * In-flight PDF generations are allowed to complete; the next Playwright render creates a
     * fresh pool with the new values.
     */
    public static void configure(PdfGeneratorConfigSnapshot snapshot) {
        PdfGeneratorConfigSnapshot next = validate(snapshot);
        PdfGeneratorConfigSnapshot previous = CURRENT.getAndSet(next);
        if (requiresPlaywrightPoolRestart(previous, next)) {
            PlaywrightWorkerPool.shutdownGracefullyForRestart();
        }
    }

    /** Returns the current immutable configuration snapshot. */
    public static PdfGeneratorConfigSnapshot current() {
        return CURRENT.get();
    }

    /**
     * Number of concurrent browser workers in the Playwright pool.
     *
     * <p>Each worker owns one Chromium process and renders one PDF at a time.
     * This setting controls both process count and maximum parallel PDF renders.
     *
     * <p>Rule of thumb:
     * <ul>
     *   <li>Set to the number of vCPUs available to the pod/server.</li>
     *   <li>Each worker owns a Chromium process — load-test memory before sizing production.</li>
     *   <li>Requests beyond this limit queue up to {@link #DEFAULT_ACQUIRE_TIMEOUT_MS}ms,
     *       then fail with {@code PdfGenerationException}.</li>
     * </ul>
     *
     * <p>Example: {@code pool.size=4} → 4 PDFs render simultaneously, 5th waits.
     */
    public static int poolSize() {
        return current().poolSize();
    }

    /** Per-render timeout in milliseconds. */
    public static long renderTimeoutMs() {
        return current().renderTimeoutMs();
    }

    /** How long to wait for Chromium workers to start during readiness initialization. */
    public static long startupTimeoutMs() {
        return current().startupTimeoutMs();
    }

    /** How long to wait for a free context from the pool before failing. */
    public static long acquireTimeoutMs() {
        return current().acquireTimeoutMs();
    }

    /** Maximum graceful drain time before detached Playwright workers are force-stopped. */
    public static long drainTimeoutMs() {
        return current().drainTimeoutMs();
    }

    /** Number of consecutive failures before a worker restart and circuit-breaker protection. */
    public static int maxConsecutiveFailures() {
        return current().maxConsecutiveFailures();
    }

    /** Global kill switch for Playwright-backed PDF generation. */
    public static boolean playWrightEnabled() {
        return Boolean.TRUE.equals(current().playWrightEnabled());
    }

    /** Disable Chromium sandbox only when required by a constrained container runtime. */
    public static boolean disableSandbox() {
        return current().disableSandbox();
    }

    /** Dumps all current config values — useful for startup logging. */
    public static String dump() {
        return String.format(
            "PdfGeneratorConfig{poolSize=%d, renderTimeoutMs=%d, "
            + "startupTimeoutMs=%d, acquireTimeoutMs=%d, drainTimeoutMs=%d, "
            + "maxConsecutiveFailures=%d, playWrightEnabled=%s, disableSandbox=%s}",
            poolSize(), renderTimeoutMs(), startupTimeoutMs(),
            acquireTimeoutMs(), drainTimeoutMs(), maxConsecutiveFailures(),
            playWrightEnabled(), disableSandbox());
    }

    private static PdfGeneratorConfigSnapshot validate(PdfGeneratorConfigSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        requirePositive(CONFIG_POOL_SIZE, snapshot.poolSize());
        requirePositive(CONFIG_RENDER_TIMEOUT_MS, snapshot.renderTimeoutMs());
        requirePositive(CONFIG_STARTUP_TIMEOUT_MS, snapshot.startupTimeoutMs());
        requirePositive(CONFIG_ACQUIRE_TIMEOUT_MS, snapshot.acquireTimeoutMs());
        requirePositive(CONFIG_DRAIN_TIMEOUT_MS, snapshot.drainTimeoutMs());
        requirePositive(CONFIG_MAX_CONSECUTIVE_FAILURES, snapshot.maxConsecutiveFailures());
        if (snapshot.drainTimeoutMs() < snapshot.renderTimeoutMs()) {
            throw new IllegalArgumentException(
                CONFIG_DRAIN_TIMEOUT_MS + " must be greater than or equal to "
                    + CONFIG_RENDER_TIMEOUT_MS);
        }
        return new PdfGeneratorConfigSnapshot(
            snapshot.poolSize(),
            snapshot.renderTimeoutMs(),
            snapshot.startupTimeoutMs(),
            snapshot.acquireTimeoutMs(),
            snapshot.drainTimeoutMs(),
            snapshot.maxConsecutiveFailures(),
            snapshot.playWrightEnabled() != null
                ? snapshot.playWrightEnabled()
                : DEFAULT_PLAYWRIGHT_ENABLED,
            snapshot.disableSandbox());
    }

    private static boolean requiresPlaywrightPoolRestart(
        PdfGeneratorConfigSnapshot previous, PdfGeneratorConfigSnapshot next) {
        return previous.poolSize() != next.poolSize()
            || previous.startupTimeoutMs() != next.startupTimeoutMs()
            || !Objects.equals(previous.playWrightEnabled(), next.playWrightEnabled())
            || previous.disableSandbox() != next.disableSandbox();
    }

    private static void requirePositive(String property, int value) {
        if (value <= 0) {
            throw new IllegalArgumentException(property + " must be greater than zero");
        }
    }

    private static void requirePositive(String property, long value) {
        if (value <= 0) {
            throw new IllegalArgumentException(property + " must be greater than zero");
        }
    }
}
