package org.example.utils.VernacularPdfGenerator;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfRenderingRegressionTest {

    @AfterEach
    void resetQueueFactory() {
        PlaywrightWorkerPool.configureQueueFactory(InMemoryPdfRenderQueue::new);
        VernacularPdfUtils.shutdown();
    }

    @Test
    void vernacularHtmlEmbedsPackagedFontsAndKeepsLetterheadOutOfBody() {
        String html = VernacularRichTextPdfUtils.buildPlaywrightHtml(
            List.of("<p>कृपया ध्यान दें</p>"), RenderOptions.DEFAULT);

        assertTrue(html.contains("data:font/ttf;base64,"));
        assertEquals(2, countOccurrences(html, "data:font/ttf;base64,"));
        assertFalse(html.contains("pdf-sanction-letterhead"));
        assertTrue(html.contains("lang=\"hi-IN\""));
        assertFalse(html.contains("s3-ap-southeast-1.amazonaws.com"));
    }

    @Test
    void playwrightLetterheadUsesHeaderAndFooterTemplates() {
        String headerTemplate = VernacularPdfUtils.buildLetterheadHeaderTemplate();
        String footerTemplate = VernacularPdfUtils.buildLetterheadFooterTemplate();

        assertTrue(headerTemplate.contains("<div"));
        assertTrue(footerTemplate.contains("<div"));
        assertTrue(headerTemplate.contains("height:" + RenderOptions.LETTERHEAD_HEADER_TEMPLATE_HEIGHT_PX + "px"));
        assertTrue(footerTemplate.contains("height:" + RenderOptions.LETTERHEAD_FOOTER_TEMPLATE_HEIGHT_PX + "px"));
        assertFalse(headerTemplate.contains("pdf-sanction-letterhead"));
        assertFalse(footerTemplate.contains("pdf-sanction-letterhead"));
    }

    @Test
    void letterheadMarginsReserveTemplateAndSafetyGap() {
        assertEquals(RenderOptions.px(RenderOptions.LETTERHEAD_TOP_MARGIN_PX), RenderOptions.DEFAULT.topMargin);
        assertEquals(RenderOptions.px(RenderOptions.LETTERHEAD_BOTTOM_MARGIN_PX), RenderOptions.DEFAULT.bottomMargin);
        assertTrue(RenderOptions.LETTERHEAD_TOP_MARGIN_PX
            > RenderOptions.LETTERHEAD_HEADER_TEMPLATE_HEIGHT_PX);
        assertTrue(RenderOptions.LETTERHEAD_BOTTOM_MARGIN_PX
            > RenderOptions.LETTERHEAD_FOOTER_TEMPLATE_HEIGHT_PX);
        assertEquals(RenderOptions.DEFAULT.bottomMargin, RenderOptions.LETTERHEAD_LESS_BOTTOM_MARGIN.bottomMargin);
    }

    @Test
    void printCssContainsPaginationGuards() {
        String html = VernacularRichTextPdfUtils.buildPlaywrightHtml(
            List.of("<p>कृपया ध्यान दें</p>"), RenderOptions.NO_LETTERHEAD);

        assertTrue(html.contains("font-size:" + RenderOptions.PLAYWRIGHT_BODY_FONT_SIZE));
        assertTrue(html.contains(
            "font-size:" + RenderOptions.PLAYWRIGHT_BODY_FONT_SIZE + " !important"));
        assertFalse(html.contains("p,li,blockquote{break-inside:avoid"));
        assertTrue(html.contains("tr{break-inside:avoid"));
        assertTrue(html.contains("orphans:3"));
        assertTrue(html.contains("widows:3"));
    }

    @Test
    void previewAndCustomMarginOptionsArePreserved() {
        assertFalse(RenderOptions.PREVIEW.addLetterhead);
        assertEquals("0", RenderOptions.PREVIEW.bottomMargin);
        assertEquals("120px", RenderOptions.letterheadWithBottomMargin(120).bottomMargin);
    }

    @Test
    void fontEmbeddingUsesOnlyScriptsPresentInDocument() {
        String html = VernacularRichTextPdfUtils.buildPlaywrightHtml(
            List.of("<p>कृपया தமிழ்</p>"), RenderOptions.DEFAULT);

        assertEquals(3, countOccurrences(html, "data:font/ttf;base64,"));
        assertTrue(html.contains("lang=\"hi-IN\"") || html.contains("lang=\"ta-IN\""));
    }

    @Test
    void sanitizationRemovesExternalResourceUrlsWithoutCorruptingEntities() {
        String sanitized = VernacularRichTextPdfUtils.sanitizeBodyFragment(
            "<style>@import url('https://example.com/a.css');"
                + "p{background:url(https://example.com/a.png)}</style>"
                + "<p style=\"background:url(https://example.com/b.png)\">"
                + "₹ &#8377; &amp; कृपया</p>"
                + "<img src=\"https://example.com/c.png\"/>");

        assertFalse(sanitized.contains("https://example.com"), sanitized);
        assertTrue(sanitized.contains("₹"));
        assertTrue(sanitized.contains("&amp;"));
        assertTrue(sanitized.contains("कृपया"));
    }

    @Test
    void inMemoryQueueFactoryCreatesUsableQueue() throws InterruptedException {
        PdfRenderQueue queue = new InMemoryPdfRenderQueue(1);
        PdfRenderTask task = PdfRenderTask.forHtml(
            "<p>कृपया ध्यान दें</p>", RenderOptions.NO_LETTERHEAD, System.currentTimeMillis() + 1_000L);

        assertTrue(queue.submit(task, 1L));
        assertFalse(queue.submit(PdfRenderTask.forHtml("<p>queued</p>", RenderOptions.NO_LETTERHEAD,
            System.currentTimeMillis() + 1_000L), 1L));
        assertEquals(task, queue.next(1L));
        assertTrue(queue.isEmpty());
    }

    @Test
    void publicQueueFactoryHookAcceptsCustomFactory() {
        PlaywrightWorkerPool.configureQueueFactory(capacity -> {
            assertTrue(capacity > 0);
            return new InMemoryPdfRenderQueue(capacity);
        });

        assertNotNull(VernacularPdfUtils.getRendererMetrics());
    }

    private static int countOccurrences(String value, String token) {
        return (value.length() - value.replace(token, "").length()) / token.length();
    }
}
