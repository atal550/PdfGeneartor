package org.example.utils.VernacularPdfGenerator;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class PdfRenderTask {
    final String html;
    final String url;
    final Map<String, String> headers;
    final long timeoutToWaitMs;
    final RenderOptions options;
    final AtomicReference<Object> result;
    final long deadlineMs;
    final CountDownLatch done = new CountDownLatch(1);
    final AtomicBoolean cancelled = new AtomicBoolean(false);

    private PdfRenderTask(String html, String url, Map<String, String> headers,
        long timeoutToWaitMs, RenderOptions options, AtomicReference<Object> result,
        long deadlineMs) {
        this.html = html;
        this.url = url;
        this.headers = headers;
        this.timeoutToWaitMs = timeoutToWaitMs;
        this.options = options;
        this.result = result;
        this.deadlineMs = deadlineMs;
    }

    static PdfRenderTask forHtml(String html, RenderOptions options, long deadlineMs) {
        return new PdfRenderTask(html, null, Collections.emptyMap(), 0L, options,
            new AtomicReference<>(), deadlineMs);
    }

    static PdfRenderTask forUrl(String url, Map<String, String> headers,
        long timeoutToWaitMs, RenderOptions options, long deadlineMs) {
        Map<String, String> safeHeaders = headers == null || headers.isEmpty()
            ? Collections.emptyMap()
            : Map.copyOf(headers);
        return new PdfRenderTask(null, url, safeHeaders, timeoutToWaitMs, options,
            new AtomicReference<>(), deadlineMs);
    }

    public String html() {
        return html;
    }

    public String url() {
        return url;
    }

    public Map<String, String> headers() {
        return headers;
    }

    public long timeoutToWaitMs() {
        return timeoutToWaitMs;
    }

    public RenderOptions options() {
        return options;
    }

    public long deadlineMs() {
        return deadlineMs;
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    public void fail(String message) {
        cancelled.set(true);
        result.set(new PdfGenerationException(message));
        done.countDown();
    }
}
