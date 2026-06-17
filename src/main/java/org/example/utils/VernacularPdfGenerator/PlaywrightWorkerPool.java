package org.example.utils.VernacularPdfGenerator;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Owns Playwright worker lifecycle, queueing, scheduling, and pool metrics.
 */
public final class PlaywrightWorkerPool {

    private static final Logger LOGGER = LoggerFactory.getLogger(PlaywrightWorkerPool.class);

    private static volatile PoolState activePool;
    private static final Object INIT_LOCK = new Object();
    private static volatile PdfRenderQueueFactory queueFactory = InMemoryPdfRenderQueue::new;

    private static final AtomicLong totalRendered = new AtomicLong();
    private static final AtomicLong totalFailures = new AtomicLong();
    private static final AtomicLong totalRenderMs = new AtomicLong();
    private static final AtomicInteger activeRenders = new AtomicInteger();
    private static final AtomicInteger consecutiveFailures = new AtomicInteger();
    private static final AtomicInteger poolRebuilds = new AtomicInteger();

    static {
        Runtime.getRuntime().addShutdownHook(
            new Thread(PlaywrightWorkerPool::shutdown, "playwright-pdf-shutdown"));
    }

    private PlaywrightWorkerPool() {}

    static byte[] submitAndWait(PdfRenderTask task) throws IOException {
        PoolState pool = ensureInitialized();
        if (consecutiveFailures.get() >= PdfGeneratorConfig.maxConsecutiveFailures()) {
            throw new PdfGenerationException(
                "PDF renderer circuit breaker is open after "
                    + consecutiveFailures.get() + " consecutive failures");
        }

        try {
            while (true) {
                if (!pool.accepting.get()) {
                    pool = ensureInitialized();
                    continue;
                }
                boolean offered = pool.queue.submit(task, PdfGeneratorConfig.acquireTimeoutMs());
                if (!offered) {
                    throw new PdfGenerationException(
                        "PDF pool exhausted: no worker available after "
                            + PdfGeneratorConfig.acquireTimeoutMs() + "ms. Active renders: "
                            + activeRenders.get() + ". Increase configured poolSize.");
                }
                break;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PdfGenerationException(
                "Interrupted waiting for PDF worker", e);
        }

        try {
            long waitMs = Math.max(1L, task.deadlineMs - System.currentTimeMillis() + 5_000L);
            boolean done = task.done.await(
                waitMs, TimeUnit.MILLISECONDS);
            if (!done) {
                task.cancelled.set(true);
                throw new PdfGenerationException(
                    "PDF render timed out");
            }
        } catch (InterruptedException e) {
            task.cancelled.set(true);
            Thread.currentThread().interrupt();
            throw new PdfGenerationException(
                "Interrupted waiting for PDF render", e);
        }

        Object result = task.result.get();
        if (result instanceof byte[]) {
            return (byte[]) result;
        }
        if (result instanceof IOException) {
            throw (IOException) result;
        }
        throw new PdfGenerationException("PDF render failed: " + result);
    }

    static void initialize() throws IOException {
        ensureInitialized();
    }

    static RendererMetrics getMetrics() {
        PoolState pool = activePool;
        return new RendererMetrics(
            totalRendered.get(), totalFailures.get(), totalRenderMs.get(),
            activeRenders.get(),
            pool != null ? pool.workers.size() : 0,
            PdfGeneratorConfig.poolSize(),
            consecutiveFailures.get(),
            poolRebuilds.get());
    }

    static void shutdown() {
        PoolState pool;
        synchronized (INIT_LOCK) {
            pool = activePool;
            activePool = null;
        }
        if (pool == null) return;
        LOGGER.info(PdfGeneratorLog.message("PlaywrightWorkerPool: shutting down {} worker(s)"), pool.workers.size());
        pool.accepting.set(false);
        pool.queue.failPending("PDF renderer is shutting down");
        stopWorkers(pool.workers);
        LOGGER.info(PdfGeneratorLog.message("PlaywrightWorkerPool: shut down cleanly"));
    }

    static void shutdownGracefullyForRestart() {
        PoolState pool;
        synchronized (INIT_LOCK) {
            pool = activePool;
            activePool = null;
        }
        if (pool == null) return;
        LOGGER.info(PdfGeneratorLog.message("PlaywrightWorkerPool: draining {} worker(s) for restart"),
            pool.workers.size());
        pool.accepting.set(false);
        monitorDetachedPool(pool, PdfGeneratorConfig.drainTimeoutMs());
    }

    public static void configureQueueFactory(PdfRenderQueueFactory factory) {
        if (factory == null) {
            throw new IllegalArgumentException("factory must not be null");
        }
        queueFactory = factory;
        shutdownGracefullyForRestart();
    }

    private static PoolState ensureInitialized()
        throws PdfGenerationException {
        PoolState pool = activePool;
        if (pool != null && pool.accepting.get()) return pool;
        synchronized (INIT_LOCK) {
            pool = activePool;
            if (pool != null && pool.accepting.get()) return pool;
            pool = initPool();
            activePool = pool;
            return pool;
        }
    }

    private static PoolState initPool() throws PdfGenerationException {
        int size = PdfGeneratorConfig.poolSize();
        if (size <= 0) {
            throw new PdfGenerationException(
                "poolSize must be greater than zero");
        }
        LOGGER.info(PdfGeneratorLog.message("PlaywrightWorkerPool: initialising {} worker(s)"), size);

        PdfRenderQueue queue = queueFactory.create(size * 5);
        if (queue == null) {
            throw new PdfGenerationException(
                "PdfRenderQueueFactory returned null queue");
        }
        AtomicBoolean accepting = new AtomicBoolean(true);
        CountDownLatch startLatch = new CountDownLatch(size);
        List<Worker> workerList = new ArrayList<>(size);

        for (int i = 0; i < size; i++) {
            Worker worker = new Worker(i, queue, accepting, startLatch);
            workerList.add(worker);
            worker.thread.start();
        }

        try {
            boolean allStarted = startLatch.await(
                PdfGeneratorConfig.startupTimeoutMs(), TimeUnit.MILLISECONDS);
            if (!allStarted) {
                stopWorkers(workerList);
                throw new PdfGenerationException(
                    "Playwright workers failed to start within "
                        + PdfGeneratorConfig.startupTimeoutMs() + "ms. Is Chromium installed? Run: "
                        + "mvn exec:java -e -Dexec.mainClass=com.microsoft.playwright.CLI "
                        + "-Dexec.args='install --with-deps chromium'");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PdfGenerationException(
                "Interrupted during Playwright pool startup", e);
        }

        for (Worker worker : workerList) {
            if (worker.startupError.get() != null) {
                stopWorkers(workerList);
                throw new PdfGenerationException(
                    "Worker " + worker.id + " failed to start: " + worker.startupError.get());
            }
        }

        LOGGER.info(PdfGeneratorLog.message("PlaywrightWorkerPool: {} worker(s) ready"), size);
        return new PoolState(workerList, queue, accepting);
    }

    private static final class PoolState {
        final List<Worker> workers;
        final PdfRenderQueue queue;
        final AtomicBoolean accepting;

        PoolState(List<Worker> workers, PdfRenderQueue queue,
            AtomicBoolean accepting) {
            this.workers = workers;
            this.queue = queue;
            this.accepting = accepting;
        }
    }

    private static final class Worker implements Runnable {
        final int id;
        final Thread thread;
        final PdfRenderQueue queue;
        final AtomicBoolean accepting;
        final CountDownLatch startLatch;
        final AtomicReference<String> startupError = new AtomicReference<>();

        private Playwright playwright;
        private Browser browser;

        Worker(int id, PdfRenderQueue queue, AtomicBoolean accepting,
            CountDownLatch startLatch) {
            this.id = id;
            this.queue = queue;
            this.accepting = accepting;
            this.startLatch = startLatch;
            this.thread = new Thread(this, "playwright-worker-" + id);
            this.thread.setDaemon(true);
        }

        @Override
        public void run() {
            try {
                startPlaywright();
                startLatch.countDown();
            } catch (Exception e) {
                LOGGER.error(PdfGeneratorLog.message("Worker {}: failed to start Chromium"), id, e);
                startupError.set(e.getMessage());
                startLatch.countDown();
                return;
            }

            try {
                processLoop();
            } finally {
                closePlaywright();
                LOGGER.info(PdfGeneratorLog.message("Worker {}: shut down"), id);
            }
        }

        private void processLoop() {
            while (true) {
                PdfRenderTask task;
                try {
                    task = queue.next(500L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (task == null) {
                    if (!accepting.get() && queue.isEmpty()) break;
                    continue;
                }

                if (task.cancelled.get() || System.currentTimeMillis() > task.deadlineMs) {
                    task.result.set(new PdfGenerationException(
                        "Task expired in queue"));
                    task.done.countDown();
                    continue;
                }

                activeRenders.incrementAndGet();
                long startMs = System.currentTimeMillis();
                try {
                    byte[] bytes = task.url == null
                        ? PlaywrightPageRenderer.renderHtmlPage(
                            browser, id, task.html, task.options, task.deadlineMs)
                        : PlaywrightPageRenderer.renderUrlPage(
                            browser, id, task.url, task.headers, task.timeoutToWaitMs,
                            task.options, task.deadlineMs);
                    long elapsedMs = System.currentTimeMillis() - startMs;
                    totalRendered.incrementAndGet();
                    totalRenderMs.addAndGet(elapsedMs);
                    consecutiveFailures.set(0);
                    LOGGER.info(PdfGeneratorLog.message("Worker {}: PDF rendered {}ms {}KB"),
                        id, elapsedMs, bytes.length / 1024);
                    task.result.set(bytes);
                } catch (Exception e) {
                    long elapsedMs = System.currentTimeMillis() - startMs;
                    totalFailures.incrementAndGet();
                    consecutiveFailures.incrementAndGet();
                    LOGGER.error(PdfGeneratorLog.message("Worker {}: render failed after {}ms"), id, elapsedMs, e);
                    task.result.set(e instanceof IOException
                        ? (IOException) e
                        : new PdfGenerationException("Render failed", e));
                    if (isBrowserCrash(e)
                        || consecutiveFailures.get() >= PdfGeneratorConfig.maxConsecutiveFailures()) {
                        restartPlaywright();
                    }
                } finally {
                    activeRenders.decrementAndGet();
                    task.done.countDown();
                }
            }
        }

        private void startPlaywright() {
            List<String> args = new ArrayList<>();
            args.add("--disable-dev-shm-usage");
            args.add("--disable-gpu");
            args.add("--font-render-hinting=none");
            args.add("--disable-extensions");
            args.add("--disable-background-networking");
            args.add("--disable-default-apps");
            if (PdfGeneratorConfig.disableSandbox()) {
                args.add("--no-sandbox");
                args.add("--disable-setuid-sandbox");
            }
            playwright = Playwright.create();
            browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                .setHeadless(true)
                .setArgs(args));
            browser.onDisconnected(b -> LOGGER.error(PdfGeneratorLog.message("Worker {}: browser disconnected"), id));
            LOGGER.info(PdfGeneratorLog.message("Worker {}: Chromium started"), id);
        }

        private void restartPlaywright() {
            LOGGER.warn(PdfGeneratorLog.message("Worker {}: restarting Chromium after crash"), id);
            poolRebuilds.incrementAndGet();
            closePlaywright();
            try {
                startPlaywright();
                consecutiveFailures.set(0);
            } catch (Exception e) {
                LOGGER.error(PdfGeneratorLog.message("Worker {}: failed to restart Chromium"), id, e);
                consecutiveFailures.set(PdfGeneratorConfig.maxConsecutiveFailures());
                throw new IllegalStateException("Worker " + id + " could not restart Chromium", e);
            }
        }

        private void closePlaywright() {
            if (browser != null) {
                try { browser.close(); } catch (Exception ignored) {}
                browser = null;
            }
            if (playwright != null) {
                try { playwright.close(); } catch (Exception ignored) {}
                playwright = null;
            }
        }

        private static boolean isBrowserCrash(Exception e) {
            if (!(e instanceof PlaywrightException)) return false;
            String message = e.getMessage();
            return message != null && (message.contains("Target closed")
                || message.contains("Browser closed")
                || message.contains("Connection closed"));
        }
    }

    private static void monitorDetachedPool(PoolState pool, long drainTimeoutMs) {
        Thread monitor = new Thread(() -> {
            long deadlineMs = System.currentTimeMillis() + drainTimeoutMs;
            while (System.currentTimeMillis() < deadlineMs) {
                if (allWorkersStopped(pool.workers)) {
                    LOGGER.info(PdfGeneratorLog.message("PlaywrightWorkerPool: detached pool drained cleanly"));
                    return;
                }
                try {
                    Thread.sleep(500L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            if (!allWorkersStopped(pool.workers)) {
                LOGGER.warn(PdfGeneratorLog.message(
                    "PlaywrightWorkerPool: detached pool did not drain within {}ms; force stopping {} worker(s)"),
                    drainTimeoutMs, pool.workers.size());
                pool.queue.failPending("PDF renderer drain timeout");
                stopWorkers(pool.workers);
            }
        }, "playwright-pdf-drain-monitor");
        monitor.setDaemon(true);
        monitor.start();
    }

    private static boolean allWorkersStopped(List<Worker> workerList) {
        for (Worker worker : workerList) {
            if (worker.thread.isAlive()) {
                return false;
            }
        }
        return true;
    }

    private static void stopWorkers(List<Worker> workerList) {
        for (Worker worker : workerList) {
            worker.thread.interrupt();
        }
        for (Worker worker : workerList) {
            try {
                worker.thread.join(5_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (worker.thread.isAlive()) {
                LOGGER.error(PdfGeneratorLog.message("Worker {} did not terminate within shutdown timeout"), worker.id);
            }
        }
    }
}
