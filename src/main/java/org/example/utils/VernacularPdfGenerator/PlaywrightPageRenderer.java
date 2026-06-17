package org.example.utils.VernacularPdfGenerator;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.Margin;
import com.microsoft.playwright.options.Media;
import com.microsoft.playwright.options.WaitUntilState;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Performs page-level Playwright rendering on the worker thread that owns the browser.
 */
final class PlaywrightPageRenderer {

    private static final Logger LOGGER = LoggerFactory.getLogger(PlaywrightPageRenderer.class);

    private PlaywrightPageRenderer() {}

    static byte[] renderHtmlPage(Browser browser, int workerId, String html,
        RenderOptions options, long deadlineMs) throws IOException {
        long remaining = deadlineMs - System.currentTimeMillis();
        if (remaining <= 0) {
            throw new PdfGenerationException(
                "Deadline exceeded before render started");
        }

        AtomicBoolean pageCrashed = new AtomicBoolean(false);
        try (BrowserContext context = browser.newContext(
            new Browser.NewContextOptions().setJavaScriptEnabled(false))) {
            Page page = context.newPage();
            try {
                page.onCrash(p -> {
                    pageCrashed.set(true);
                    LOGGER.error(PdfGeneratorLog.message("Worker {}: page crashed"), workerId);
                });

                page.route("**/*", route -> {
                    String url = route.request().url();
                    if (url.startsWith("data:")) {
                        route.resume();
                    } else {
                        LOGGER.debug(PdfGeneratorLog.message("Worker {}: blocked request to {}"), workerId, url);
                        route.abort();
                    }
                });

                page.setDefaultTimeout(remaining);
                page.setContent(html, new Page.SetContentOptions()
                    .setWaitUntil(WaitUntilState.DOMCONTENTLOADED)
                    .setTimeout(remaining));

                if (pageCrashed.get()) {
                    throw new PdfGenerationException(
                        "Page crashed during content load");
                }

                page.emulateMedia(new Page.EmulateMediaOptions().setMedia(Media.PRINT));
                Page.PdfOptions pdfOptions = createPdfOptions(options);
                if (options.addLetterhead) {
                    applyLetterhead(pdfOptions);
                }
                return page.pdf(pdfOptions);
            } finally {
                try { page.close(); } catch (Exception ignored) {}
            }
        }
    }

    static byte[] renderUrlPage(Browser browser, int workerId, String url,
        Map<String, String> headers, long timeoutToWaitMs, RenderOptions options,
        long deadlineMs) throws IOException {
        long remaining = deadlineMs - System.currentTimeMillis();
        if (remaining <= 0) {
            throw new PdfGenerationException(
                "Deadline exceeded before URL render started");
        }

        AtomicBoolean pageCrashed = new AtomicBoolean(false);
        Browser.NewContextOptions contextOptions = new Browser.NewContextOptions();
        if (!headers.isEmpty()) {
            contextOptions.setExtraHTTPHeaders(headers);
        }
        try (BrowserContext context = browser.newContext(contextOptions)) {
            Page page = context.newPage();
            try {
                page.onCrash(p -> {
                    pageCrashed.set(true);
                    LOGGER.error(PdfGeneratorLog.message("Worker {}: page crashed"), workerId);
                });

                page.setDefaultTimeout(remaining);
                page.navigate(url, new Page.NavigateOptions()
                    .setWaitUntil(WaitUntilState.NETWORKIDLE)
                    .setTimeout(remaining));
                if (pageCrashed.get()) {
                    throw new PdfGenerationException(
                        "Page crashed during URL load");
                }
                waitBeforePrinting(timeoutToWaitMs, deadlineMs);
                page.emulateMedia(new Page.EmulateMediaOptions().setMedia(Media.PRINT));

                Page.PdfOptions pdfOptions = createPdfOptions(options);
                if (options.addLetterhead) {
                    applyLetterhead(pdfOptions);
                }
                return page.pdf(pdfOptions);
            } finally {
                try { page.close(); } catch (Exception ignored) {}
            }
        }
    }

    private static void waitBeforePrinting(long timeoutToWaitMs, long deadlineMs)
        throws IOException {
        if (timeoutToWaitMs <= 0) return;
        long remaining = deadlineMs - System.currentTimeMillis();
        if (remaining <= 0) {
            throw new PdfGenerationException(
                "Deadline exceeded before print wait");
        }
        long waitMs = Math.min(timeoutToWaitMs, remaining);
        try {
            Thread.sleep(waitMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PdfGenerationException(
                "Interrupted while waiting before PDF render", e);
        }
    }

    private static Page.PdfOptions createPdfOptions(RenderOptions options) {
        return new Page.PdfOptions()
            .setFormat("A4")
            .setPrintBackground(true)
            .setMargin(new Margin()
                .setTop(options.topMargin)
                .setBottom(options.bottomMargin)
                .setLeft(options.leftMargin)
                .setRight(options.rightMargin));
    }

    private static void applyLetterhead(Page.PdfOptions pdfOptions) {
        pdfOptions
            .setDisplayHeaderFooter(true)
            .setHeaderTemplate(VernacularPdfUtils.buildLetterheadHeaderTemplate())
            .setFooterTemplate(VernacularPdfUtils.buildLetterheadFooterTemplate());
    }
}
