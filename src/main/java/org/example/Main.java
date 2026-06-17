package org.example;

import org.example.utils.VernacularPdfGenerator.*;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class Main {

    private static final int DEFAULT_LOAD_TEST_COUNT = 1_000;
    private static final Path DEFAULT_LOAD_TEST_OUTPUT_DIR = Path.of("load-test-output");

    public static void main(String[] args) throws IOException {
        try {
            if (isLoadTest(args)) {
                runLoadTest(args);
                return;
            }
            String html = getHtml(args);
            generateWithPlaywright(html);
//            testPdfGenerationFromUrl();
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            VernacularPdfUtils.shutdown();
        }
    }


    public static void testPdfGenerationFromUrl() throws IOException {
        String url = "https://admin.oxyzo.in/ofe/application/903780806659413553/underwriting-report?snapshot=true";
        File file = VernacularPdfUtils.generateUsingPlaywrightFromUrl(url, "abc.pdf",
                Map.of("x-ofb-token", "ca847a6d5a522948e2e85f8e90d1cbb3"),
                30000,
                RenderOptions.NO_LETTERHEAD);
        System.out.println(file.getAbsoluteFile());
    }

    /**
     * Playwright load test.
     *
     * <p>Usage:
     * <pre>
     *   Main --load-test [count] [outputDir] [htmlPath] [concurrency]
     * </pre>
     *
     * <p>Defaults: count=1000, outputDir=load-test-output, htmlPath=test.html,
     * concurrency=current PDF pool size. Every generated PDF is written immediately
     * to the output directory, so the test exercises rendering, byte allocation, and disk writes.
     */
    private static void runLoadTest(String[] args) throws IOException {
        int count = parsePositiveInt(args, 1, DEFAULT_LOAD_TEST_COUNT, "count");
        Path outputDir = args.length > 2 ? Path.of(args[2]) : DEFAULT_LOAD_TEST_OUTPUT_DIR;
        Path htmlPath = args.length > 3 ? Path.of(args[3]) : Path.of("test.html");
        int concurrency = parsePositiveInt(args, 4, PdfGeneratorConfig.poolSize(), "concurrency");

        PdfGeneratorConfig.configure(new PdfGeneratorConfigSnapshot(
            concurrency,
            PdfGeneratorConfig.renderTimeoutMs(),
            PdfGeneratorConfig.startupTimeoutMs(),
            PdfGeneratorConfig.acquireTimeoutMs(),
            PdfGeneratorConfig.drainTimeoutMs(),
            PdfGeneratorConfig.maxConsecutiveFailures(),
            PdfGeneratorConfig.playWrightEnabled(),
            PdfGeneratorConfig.disableSandbox()
        ));

        Files.createDirectories(outputDir);
        String html = Files.readString(htmlPath.toAbsolutePath(), StandardCharsets.UTF_8);

        System.out.println("\n=== Playwright Load Test ===");
        System.out.printf("count=%d, concurrency=%d, outputDir=%s, html=%s%n",
                count, concurrency, outputDir.toAbsolutePath(), htmlPath.toAbsolutePath());
        System.out.println("Config: " + PdfGeneratorConfig.dump());
        printMemory("before");

        AtomicInteger completed = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();
        AtomicLong totalBytes = new AtomicLong();
        AtomicLong totalRenderMillis = new AtomicLong();
        AtomicLong peakHeapBytes = new AtomicLong(usedHeapBytes());

        ExecutorService executor = Executors.newFixedThreadPool(concurrency);
        long testStartNanos = System.nanoTime();
        List<Future<Void>> futures = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            final int sequence = i;
            futures.add(executor.submit(renderLoadTestPdf(
                    html, outputDir, sequence, completed, failed, totalBytes, totalRenderMillis, peakHeapBytes)));
        }

        executor.shutdown();
        for (Future<Void> future : futures) {
            try {
                future.get();
            } catch (Exception e) {
                failed.incrementAndGet();
                System.err.println("Load test task failed: " + e.getMessage());
            }
        }
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                System.err.println("Executor did not terminate within 30 seconds");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting for load test completion", e);
        }

        long wallMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - testStartNanos);
        int success = completed.get();
        double avgRenderMillis = success == 0 ? 0 : totalRenderMillis.get() / (double) success;
        double throughput = wallMillis == 0 ? 0 : success * 1000.0 / wallMillis;

        System.out.println("\n=== Load Test Summary ===");
        System.out.printf(Locale.ROOT, "success=%d, failed=%d, wallMs=%d, throughput=%.2f pdf/s%n",
                success, failed.get(), wallMillis, throughput);
        System.out.printf(Locale.ROOT, "avgRenderMs=%.2f, totalBytes=%d, avgBytes=%d%n",
                avgRenderMillis, totalBytes.get(), success == 0 ? 0 : totalBytes.get() / success);
        System.out.printf("peakHeap=%s, finalHeap=%s%n",
                formatBytes(peakHeapBytes.get()), formatBytes(usedHeapBytes()));
        System.out.println("Renderer metrics: " + VernacularPdfUtils.getRendererMetrics());

        if (failed.get() > 0) {
            throw new IOException("Load test completed with " + failed.get() + " failure(s)");
        }
    }

    private static Callable<Void> renderLoadTestPdf(
            String html,
            Path outputDir,
            int sequence,
            AtomicInteger completed,
            AtomicInteger failed,
            AtomicLong totalBytes,
            AtomicLong totalRenderMillis,
            AtomicLong peakHeapBytes) {
        return () -> {
            long startNanos = System.nanoTime();
            try {
                byte[] pdf = VernacularRichTextPdfUtils.createPdfBytesWithLetterHead(html);
                Path output = outputDir.resolve(String.format(Locale.ROOT, "load-%06d.pdf", sequence));
                Files.write(output, pdf);
                long renderMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
                totalBytes.addAndGet(pdf.length);
                totalRenderMillis.addAndGet(renderMillis);
                updatePeakHeap(peakHeapBytes);
                int done = completed.incrementAndGet();
                if (done == 1 || done % 25 == 0) {
                    System.out.printf(Locale.ROOT,
                            "progress=%d, lastMs=%d, lastBytes=%d, heap=%s, metrics=%s%n",
                            done, renderMillis, pdf.length, formatBytes(usedHeapBytes()),
                            VernacularPdfUtils.getRendererMetrics());
                }
            } catch (Exception e) {
                failed.incrementAndGet();
                System.err.printf("PDF %06d failed: %s%n", sequence, e.getMessage());
                throw e;
            }
            return null;
        };
    }

    private static void generateWithPlaywright(String html) throws IOException {
        System.out.println("\n=== Vernacular Playwright ===");
        long start = System.currentTimeMillis();
        try {
            VernacularRichTextPdfUtils.createPdfFileWithLetterHead(html, "output-playwright.pdf");
            System.out.printf("Playwright: done in %dms → output-playwright.pdf%n",
                    System.currentTimeMillis() - start);
        } catch (Exception e) {
            System.err.println("Playwright failed: " + e.getMessage());
            throw e;
        }
        System.out.println("\nMetrics: " + VernacularPdfUtils.getRendererMetrics());
    }

    private static String getHtml(String[] args) throws IOException {
        Path htmlPath = args.length > 0 ? Path.of(args[0]) : Path.of("test.html");
        return Files.readString(htmlPath.toAbsolutePath(), StandardCharsets.UTF_8);
    }

    private static boolean isLoadTest(String[] args) {
        return args.length > 0 && "--load-test".equals(args[0]);
    }

    private static int parsePositiveInt(String[] args, int index, int defaultValue, String name) {
        if (args.length <= index) {
            return defaultValue;
        }
        try {
            int value = Integer.parseInt(args[index]);
            if (value <= 0) {
                throw new IllegalArgumentException(name + " must be greater than zero");
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be a positive integer: " + args[index], e);
        }
    }

    private static void printMemory(String label) {
        Runtime runtime = Runtime.getRuntime();
        System.out.printf("%sHeap used=%s, committed=%s, max=%s%n",
                label == null || label.isBlank() ? "" : label + " ",
                formatBytes(usedHeapBytes()),
                formatBytes(runtime.totalMemory()),
                formatBytes(runtime.maxMemory()));
    }

    private static long usedHeapBytes() {
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    private static void updatePeakHeap(AtomicLong peakHeapBytes) {
        long current = usedHeapBytes();
        long previous;
        do {
            previous = peakHeapBytes.get();
            if (current <= previous) {
                return;
            }
        } while (!peakHeapBytes.compareAndSet(previous, current));
    }

    private static String formatBytes(long bytes) {
        double mib = bytes / (1024.0 * 1024.0);
        return String.format(Locale.ROOT, "%.2fMiB", mib);
    }
}
