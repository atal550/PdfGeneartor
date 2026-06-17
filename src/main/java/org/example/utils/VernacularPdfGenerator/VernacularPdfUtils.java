package org.example.utils.VernacularPdfGenerator;

import com.lowagie.text.DocumentException;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import org.apache.commons.io.IOUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * <b>PDF rendering caller and internal rendering infrastructure.</b>
 *
 * <h2>Responsibilities — what this class owns</h2>
 * <ul>
 *   <li><b>Vernacular PDF rendering API</b> — Playwright/Chromium path</li>
 *   <li><b>PDF stamping and watermarking</b></li>
 *   <li><b>Content height measurement</b></li>
 * </ul>
 *
 * <h2>What this class does NOT own</h2>
 * <ul>
 *   <li>Rich-text HTML preparation (prepend strings)</li>
 * </ul>
 */
public class VernacularPdfUtils {

    private static final Logger logger = LoggerFactory.getLogger(VernacularPdfUtils.class);

    /**
     * Canonical URL of the full-page sanction letterhead background image.
     */
    static final String SANCTION_LETTER_HEAD_URL = "http://ofbtech.s3.amazonaws.com/oxyzo-fe-imgs/sanction_letter_head.jpg";

    /** Cached base64 data URI of the sanction letterhead — null until first use. */
    private static volatile String cachedLetterheadDataUri;

    /**
     * Returns the sanction letterhead as a base64 data: URI.
     * Fetches from S3 and caches the result for the JVM lifetime.
     */
    static String getLetterheadDataUri() {
        String cached = cachedLetterheadDataUri;
        if (cached != null) return cached;
        synchronized (VernacularPdfUtils.class) {
            if (cachedLetterheadDataUri != null) return cachedLetterheadDataUri;
            try {
                byte[] imageBytes = remoteBytes(SANCTION_LETTER_HEAD_URL);
                cachedLetterheadDataUri = "data:image/jpeg;base64,"
                    + Base64.getEncoder().encodeToString(compressLetterheadJpeg(imageBytes));
            } catch (Exception e) {
                logger.warn(PdfGeneratorLog.message("VernacularPdfUtils: could not fetch letterhead image {}: {}"),
                    SANCTION_LETTER_HEAD_URL, e.getMessage());
                cachedLetterheadDataUri = ""; // empty string = not available, skip silently
            }
            return cachedLetterheadDataUri;
        }
    }

    private static final String DEFAULT_FONT_STACK =
        "'Noto Sans', 'Noto Sans Devanagari', 'Noto Sans Tamil', 'Noto Sans Telugu', "
        + "'Noto Sans Gujarati', 'Noto Sans Bengali', 'Noto Sans Kannada', "
        + "'Noto Sans Malayalam', 'Noto Sans Gurmukhi', 'Noto Sans Oriya', "
        + "'Noto Sans Arabic', Helvetica, Arial, sans-serif";

    private static final String DEFAULT_DOCUMENT_LANGUAGE = "en-IN";
    private static final String HINDI_LANGUAGE            = "hi-IN";


    public static void shutdown() {
        PlaywrightWorkerPool.shutdown();
    }

    public static RendererMetrics getRendererMetrics() {
        return PlaywrightWorkerPool.getMetrics();
    }

    public static File generatePdf(String html, String pdfName) throws IOException {
        return renderPreparedPdf(html, pdfName, RenderOptions.NO_LETTERHEAD);
    }

    public static File generatePdfWithLetterHead(String html, String pdfName) throws IOException {
        return renderPreparedPdf(html, pdfName, RenderOptions.DEFAULT);
    }

    public static File generatePdfWithLetterHeadWithBottomMargin(
        String html, String pdfName, int bottomMarginInPx) throws IOException {
        return renderPreparedPdf(html, pdfName,
            RenderOptions.letterheadWithBottomMargin(bottomMarginInPx));
    }

    public static File generatePdfWithLetterHeadWithLessBottomMargin(
        String html, String pdfName) throws IOException {
        return renderPreparedPdf(html, pdfName, RenderOptions.LETTERHEAD_LESS_BOTTOM_MARGIN);
    }

    public static File generatePdfForPreview(String html, String pdfName) throws IOException {
        return renderPreparedPdf(html, pdfName, RenderOptions.PREVIEW);
    }

    public static byte[] generatePdfBytes(String html) throws IOException {
        return renderPreparedPdfBytes(html, RenderOptions.NO_LETTERHEAD);
    }

    public static byte[] generatePdfBytesWithLetterHead(String html) throws IOException {
        return renderPreparedPdfBytes(html, RenderOptions.DEFAULT);
    }

    public static File createPdfFileForPdfPreview(String html, String pdfName)
        throws com.lowagie.text.DocumentException, IOException {
        return renderPreparedPdf(html, pdfName, RenderOptions.PREVIEW);
    }

    public static File createPdfFile(String html, String pdfName)
        throws com.lowagie.text.DocumentException, IOException {
        return renderPreparedPdf(html, pdfName, RenderOptions.NO_LETTERHEAD);
    }

    public static File createPdfFileWithLetterHead(String html, String pdfName)
        throws com.lowagie.text.DocumentException, IOException {
        return renderPreparedPdf(html, pdfName, RenderOptions.DEFAULT);
    }

    public static File createPdfFileWithLetterHeadWithBottomMargin(
        String html, String pdfName, int bottomMarginInPx)
        throws com.lowagie.text.DocumentException, IOException {
        return renderPreparedPdf(html, pdfName, RenderOptions.letterheadWithBottomMargin(bottomMarginInPx));
    }

    public static File createPdfFileWithLetterHeadWithLessBottomMargin(
        String html, String pdfName)
        throws  IOException {
        return renderPreparedPdf(html, pdfName, RenderOptions.LETTERHEAD_LESS_BOTTOM_MARGIN);
    }

    public static File createPdfFile(String html, String pdfName, String prependString)
        throws  IOException {
        RenderOptions options = prependString != null && prependString.contains("sanction_letter_head")
            ? RenderOptions.DEFAULT
            : RenderOptions.NO_LETTERHEAD;
        return renderPreparedPdf(html, pdfName, options);
    }

    public static File createPdfFileFromUrl(String url, String pdfName,
        Map<String, String> headers, long timeoutToWaitMs) throws IOException {
        return createPdfFileFromUrl(url, pdfName, headers, timeoutToWaitMs,
            RenderOptions.NO_LETTERHEAD);
    }

    public static File createPdfFileFromUrlWithLetterHead(String url, String pdfName,
        Map<String, String> headers, long timeoutToWaitMs) throws IOException {
        return createPdfFileFromUrl(url, pdfName, headers, timeoutToWaitMs,
            RenderOptions.DEFAULT);
    }

    public static File createPdfFileFromUrl(String url, String pdfName,
        Map<String, String> headers, long timeoutToWaitMs, RenderOptions options)
        throws IOException {
        byte[] bytes = createPdfBytesFromUrl(url, headers, timeoutToWaitMs, options);
        File pdf = new File(System.getProperty("user.dir"), pdfName);
        Files.write(pdf.toPath(), bytes);
        return pdf;
    }

    public static byte[] createPdfBytesFromUrl(String url, Map<String, String> headers,
        long timeoutToWaitMs) throws IOException {
        return createPdfBytesFromUrl(url, headers, timeoutToWaitMs, RenderOptions.NO_LETTERHEAD);
    }

    public static byte[] createPdfBytesFromUrlWithLetterHead(String url,
        Map<String, String> headers, long timeoutToWaitMs) throws IOException {
        return createPdfBytesFromUrl(url, headers, timeoutToWaitMs, RenderOptions.DEFAULT);
    }

    public static byte[] createPdfBytesFromUrl(String url, Map<String, String> headers,
        long timeoutToWaitMs, RenderOptions options) throws IOException {
        return generateUsingPlaywrightFromUrlBytes(url, headers, timeoutToWaitMs, options);
    }

    static File renderPreparedPdf(String html, String pdfName, RenderOptions options)
        throws IOException {
        return generateUsingPlaywright(html, pdfName, options);
    }

    static byte[] renderPreparedPdfBytes(String html, RenderOptions options) throws IOException {
        return generateUsingPlaywrightBytes(html, options);
    }

    private static final List<String> CLASSPATH_FONT_NAMES = Arrays.asList(
        "NotoSansDevanagari-Regular.ttf", "NotoSans-Regular.ttf",
        "NotoSansTamil-Regular.ttf",      "NotoSansTelugu-Regular.ttf",
        "NotoSansGujarati-Regular.ttf",   "NotoSansBengali-Regular.ttf",
        "NotoSansKannada-Regular.ttf",    "NotoSansMalayalam-Regular.ttf",
        "NotoSansGurmukhi-Regular.ttf",   "NotoSansOriya-Regular.ttf",
        // Arabic: accept both naming conventions (NotoSansArabic and NotoNaskhArabic)
        "NotoSansArabic-Regular.ttf",     "NotoNaskhArabic-Regular.ttf"
    );

    private static volatile List<FontSource> cachedFontSources;
    /** Cached style blocks keyed by the font subset needed for a document. */
    private static final ConcurrentMap<String, String> CACHED_STYLE_BLOCKS =
        new ConcurrentHashMap<>();

    public static File generateUsingPlaywright(String html, String pdfName, RenderOptions options)
        throws IOException {
        File pdf = new File(System.getProperty("user.dir"), pdfName);
        byte[] bytes = generateUsingPlaywrightBytes(html, options);
        Files.write(pdf.toPath(), bytes);
        return pdf;
    }

    public static byte[] generateUsingPlaywrightBytes(String html, RenderOptions options)
        throws IOException {
        Objects.requireNonNull(html, "html");
        Objects.requireNonNull(options, "options");
        requirePlaywrightEnabled();
        return PlaywrightWorkerPool.submitAndWait(PdfRenderTask.forHtml(
            html, options, System.currentTimeMillis() + PdfGeneratorConfig.renderTimeoutMs()));
    }

    public static File generateUsingPlaywrightFromUrl(String url, String pdfName,
        Map<String, String> headers, long timeoutToWaitMs, RenderOptions options)
        throws IOException {
        File pdf = new File(System.getProperty("user.dir"), pdfName);
        byte[] bytes = generateUsingPlaywrightFromUrlBytes(url, headers, timeoutToWaitMs, options);
        Files.write(pdf.toPath(), bytes);
        return pdf;
    }

    public static byte[] generateUsingPlaywrightFromUrlBytes(String url,
        Map<String, String> headers, long timeoutToWaitMs, RenderOptions options)
        throws IOException {
        Objects.requireNonNull(url, "url");
        Objects.requireNonNull(options, "options");
        requirePlaywrightEnabled();
        if (url.isBlank()) {
            throw new IllegalArgumentException("url must not be blank");
        }
        if (timeoutToWaitMs < 0) {
            throw new IllegalArgumentException("timeoutToWaitMs must be >= 0");
        }
        long renderTimeoutMs = Math.max(
            PdfGeneratorConfig.renderTimeoutMs(),
            timeoutToWaitMs + 5_000L);
        return PlaywrightWorkerPool.submitAndWait(PdfRenderTask.forUrl(
            url, headers, timeoutToWaitMs, options, System.currentTimeMillis() + renderTimeoutMs));
    }

    private static void requirePlaywrightEnabled() throws PdfGenerationException {
        if (!PdfGeneratorConfig.playWrightEnabled()) {
            throw new PdfGenerationException("Playwright PDF generation is disabled by config");
        }
    }

    static void renderPdf(File pdfFile, String pdfHtml) throws IOException {
        Files.write(pdfFile.toPath(), generateUsingPlaywrightBytes(pdfHtml, RenderOptions.NO_LETTERHEAD));
    }


    public static int addTextToBottomInAllPage(String sourceFileLocationOnLocal,
        String targetFileLocationOnLocal, String text) throws DocumentException, IOException {
        return PdfPostProcessor.addTextToBottomInAllPage(
            sourceFileLocationOnLocal, targetFileLocationOnLocal, text);
    }

    public static int addTextToBottomInAllPageUsingPlaywright(String sourceFileLocationOnLocal,
        String targetFileLocationOnLocal, String text) throws DocumentException, IOException {
        return PdfPostProcessor.addTextToBottomInAllPage(
            sourceFileLocationOnLocal, targetFileLocationOnLocal, text);
    }

    public static void stampPdfWithTextWatermark(String src, String dest, String text)
        throws IOException, DocumentException {
        PdfPostProcessor.stampPdfWithTextWatermark(src, dest, text);
    }

    public static void stampPdfWithTextWatermarkUsingPlaywright(String src, String dest, String text)
        throws IOException, DocumentException {
        PdfPostProcessor.stampPdfWithTextWatermark(src, dest, text);
    }

    // =========================================================================
    // HTML/CSS assets used by the upper rich-text preparation layer
    // =========================================================================

    /**
     * Wraps a raw HTML body fragment in a complete document with:
     * base64 Noto @font-face, CSS base styles, letterhead, NFC normalization,
     * language hints, nested-table marking.
     *
     * <p>Available to the upper rich-text layer for vernacular-aware document building.
     */
    /** Prepares HTML with letterhead (default). */
    // HTML assembly lives in the upper rich-text layer.
    // VernacularPdfUtils supplies the reusable CSS/font/asset pieces for that HTML.

    // =========================================================================
    // Private — HTML / CSS building
    // =========================================================================

    static String getCachedStyleBlock(String htmlBody, RenderOptions options) {
        List<FontSource> fontSources = selectFontSources(htmlBody);
        StringBuilder cacheKey = new StringBuilder();
        cacheKey.append(options.bodyFontSize).append('|');
        for (FontSource fontSource : fontSources) {
            cacheKey.append(fontSource.alias()).append('|');
        }
        return CACHED_STYLE_BLOCKS.computeIfAbsent(
            cacheKey.toString(), ignored -> buildVernacularStyleBlock(fontSources, options));
    }

    static String buildVernacularStyleBlock(List<FontSource> fontSources, RenderOptions options) {
        StringBuilder css = new StringBuilder("<style>");

        for (FontSource fontSource : fontSources) {
            css.append("@font-face{font-family:'")
               .append(escapeCss(fontSource.alias()))
               .append("';src:url('")
               .append(resolveFontCssSource(fontSource))
               .append("');font-display:block;}");
        }

        css.append(
            "html,body,table,tbody,tr,td,th,p,span,div,strong,u,li,ol,ul,a,"
            + "figure,figcaption,blockquote{"
            + "font-family:" + DEFAULT_FONT_STACK + " !important;}"
        );
        css.append(
            "[lang='hi-IN']{font-family:'Noto Sans Devanagari' !important;}"
            + "[lang='ta-IN']{font-family:'Noto Sans Tamil' !important;}"
            + "[lang='te-IN']{font-family:'Noto Sans Telugu' !important;}"
            + "[lang='gu-IN']{font-family:'Noto Sans Gujarati' !important;}"
            + "[lang='bn-IN']{font-family:'Noto Sans Bengali' !important;}"
            + "[lang='kn-IN']{font-family:'Noto Sans Kannada' !important;}"
            + "[lang='ml-IN']{font-family:'Noto Sans Malayalam' !important;}"
            + "[lang='pa-IN']{font-family:'Noto Sans Gurmukhi' !important;}"
            + "[lang='or-IN']{font-family:'Noto Sans Oriya' !important;}"
            + "[lang='ar']{font-family:'Noto Sans Arabic' !important;}"
        );
        css.append("*{box-sizing:border-box;}");
        css.append("body{margin:0;font-size:" + options.bodyFontSize
            + " !important;height:100%;color:#16325C;}");
        css.append("p{font-size:14px;line-height:18px;padding-top:1px;margin:0 0 3px 0;text-align:justify;orphans:3;widows:3;}");
        css.append("table{width:100%;border-collapse:collapse;line-height:normal;}");
        css.append("table,th,td{font-size:14px;}");
        css.append("ul,li{font-size:14px;}");
        css.append("li{text-align:justify;margin:10px 0;}");
        css.append(".pdf-page-break{page-break-before:always;}");

        css.append(
            "figure.table{display:table !important;width:100% !important;margin:1em auto !important;"
            + "border-collapse:collapse;line-height:normal;font-size:11px;"
            + "border:0;border-spacing:0;}"
            + "figure.table>table{width:100% !important;border-collapse:collapse;border-spacing:0;"
            + "border:1px solid #7d7878;}"
            + "figure.table>table>tbody>tr{break-inside:avoid;page-break-inside:avoid;}"
            + "figure.table>table>tbody>tr>td{vertical-align:top;min-width:2em;padding:.4em;"
            + "border:1px solid #7d7878;background:white;margin:0 auto;}"
            + "figure.table figure.table{margin:0 !important;}"
        );
        css.append(
            "table.pdf-nested-table{width:100% !important;table-layout:fixed;"
            + "border-collapse:collapse;margin:0 !important;}"
            + "table.pdf-nested-table td{vertical-align:top;min-width:2em;padding:.4em;"
            + "border:1px solid #7d7878;}"
        );
        css.append("figure.table ol,figure.table ul{margin:2px 0;padding-left:18px;}");
        css.append(
            ".pdf-letterhead{display:block;width:100%;margin:0 0 10px 0;"
            + "padding:0 0 6px 0;border-bottom:2px solid #16325C;}"
            + ".pdf-letterhead img{display:block;height:28px;width:auto;}"
            + ".pdf-letterhead table{width:100%;border-collapse:collapse;border:0 !important;margin:0;}"
            + ".pdf-letterhead td{border:0 !important;padding:0;vertical-align:middle;"
            + "background:transparent !important;}"
            + ".pdf-letterhead .brand{font:700 13px/1.4 " + DEFAULT_FONT_STACK + ";"
            + "text-align:right;color:#16325C;}"
        );
        css.append(
            "@media print{"
            + "p,li,blockquote{orphans:3;widows:3;}"
            + "h1,h2,h3,h4,h5,h6{break-after:avoid;page-break-after:avoid;}"
            + "tr{break-inside:avoid;page-break-inside:avoid;}"
            + "figure.table{break-inside:auto;page-break-inside:auto;}"
            + "table{page-break-inside:auto;}"
            + "body{-webkit-print-color-adjust:exact;print-color-adjust:exact;}"
            + "}"
        );
        css.append("</style>");
        return css.toString();
    }

    /**
     * Builds the letterhead HTML for the Playwright (Chromium) path.
     *
     * <p>Chromium does not support {@code @page{background-image}} in print mode.
     * Instead Playwright passes this S3-backed image through the PDF header template.
     *
     * <p>If the image cannot be fetched, the div is omitted silently.
     */
    public static String buildLetterheadHeaderTemplate() {
        String letterheadUri = getLetterheadDataUri();
        String container = "<div style=\"width:100%;height:"
            + RenderOptions.LETTERHEAD_HEADER_TEMPLATE_HEIGHT_PX
            + "px;overflow:hidden;margin:0;padding:0;\">";
        if (letterheadUri == null || letterheadUri.isEmpty()) {
            return container + "</div>";
        }
        return container
            + "<img src=\"" + letterheadUri + "\" alt=\"OfBusiness letterhead\" "
            + "style=\"width:100%;display:block;margin:0;padding:0;border:0;\"/>"
            + "</div>";
    }

    public static String buildLetterheadFooterTemplate() {
        String letterheadUri = getLetterheadDataUri();
        String container = "<div style=\"width:100%;height:"
            + RenderOptions.LETTERHEAD_FOOTER_TEMPLATE_HEIGHT_PX
            + "px;overflow:hidden;margin:0;padding:0;position:relative;\">";
        if (letterheadUri == null || letterheadUri.isEmpty()) {
            return container + "</div>";
        }
        return container
            + "<img src=\"" + letterheadUri + "\" alt=\"OfBusiness letterhead footer\" "
            + "style=\"position:absolute;left:0;bottom:0;width:100%;display:block;margin:0;padding:0;border:0;\"/>"
            + "</div>";
    }

    private static String escapeCss(String value) {
        return value.replace("\\", "\\\\").replace("'", "\\'");
    }

    private static byte[] remoteBytes(String url) throws IOException {
        URLConnection connection = new URL(url).openConnection();
        connection.setConnectTimeout(3_000);
        connection.setReadTimeout(5_000);
        try (InputStream input = connection.getInputStream()) {
            return IOUtils.toByteArray(input);
        }
    }

    /** Max pixel width of the embedded letterhead — ~150dpi across an A4 page width. */
    private static final int LETTERHEAD_MAX_WIDTH_PX = 1240;
    private static final float LETTERHEAD_JPEG_QUALITY = 0.75f;

    /**
     * Downscales and re-encodes the letterhead JPEG before base64 embedding.
     *
     * <p>The letterhead data URI is stamped into every page's header and footer
     * template by Chromium, so its encoded size dominates the final PDF size.
     * Returns the original bytes if re-encoding fails or does not shrink the image.
     */
    private static byte[] compressLetterheadJpeg(byte[] original) {
        try {
            BufferedImage source = ImageIO.read(new ByteArrayInputStream(original));
            if (source == null) return original;
            BufferedImage target;
            if (source.getWidth() > LETTERHEAD_MAX_WIDTH_PX) {
                int height = Math.max(1, Math.round(
                    source.getHeight() * (LETTERHEAD_MAX_WIDTH_PX / (float) source.getWidth())));
                target = new BufferedImage(LETTERHEAD_MAX_WIDTH_PX, height, BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = target.createGraphics();
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.drawImage(source, 0, 0, LETTERHEAD_MAX_WIDTH_PX, height, null);
                graphics.dispose();
            } else if (source.getType() != BufferedImage.TYPE_INT_RGB) {
                target = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = target.createGraphics();
                graphics.drawImage(source, 0, 0, null);
                graphics.dispose();
            } else {
                target = source;
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(LETTERHEAD_JPEG_QUALITY);
            try (ImageOutputStream imageOutput = ImageIO.createImageOutputStream(output)) {
                writer.setOutput(imageOutput);
                writer.write(null, new IIOImage(target, null, null), param);
            } finally {
                writer.dispose();
            }
            byte[] compressed = output.toByteArray();
            return compressed.length > 0 && compressed.length < original.length ? compressed : original;
        } catch (Exception e) {
            logger.warn(PdfGeneratorLog.message(
                "VernacularPdfUtils: letterhead compression failed, using original image: {}"), e.getMessage());
            return original;
        }
    }

    private static String resolveFontCssSource(FontSource fontSource) {
        if (fontSource.bytes() != null) {
            return "data:font/ttf;base64,"
                + Base64.getEncoder().encodeToString(fontSource.bytes());
        }
        if (fontSource.source().startsWith("/")) {
            return Paths.get(fontSource.source()).toUri().toString();
        }
        return fontSource.source();
    }

    // =========================================================================
    // Private — language annotation
    // =========================================================================

    public static void annotateLanguageHints(org.jsoup.nodes.Element root) {
        for (org.jsoup.nodes.Element element : root.getAllElements()) {
            String language = vernacularLanguage(element.ownText());
            if (language != null) {
                element.attr("lang", language);
                element.attr("xml:lang", language);
            }
        }
    }

    static void markNestedTables(org.jsoup.nodes.Element root) {
        for (org.jsoup.nodes.Element table : root.select("table table")) {
            table.addClass("pdf-nested-table");
        }
    }

    /**
     * Pads non-rectangular tables so every row spans the same number of grid columns.
     *
     * <p>CKEditor content often emits rows with differing cell counts (e.g. a
     * {@code colspan} on one row only). Chromium's auto table layout then renders the
     * short rows with a borderless hole on the right. Extending the last cell's colspan
     * restores the prod-equivalent grid. Tables using {@code rowspan} are left
     * untouched because their short rows are legitimate.
     */
    static void normalizeTableGrids(org.jsoup.nodes.Element root) {
        for (org.jsoup.nodes.Element table : root.select("table")) {
            List<org.jsoup.nodes.Element> rows = directRows(table);
            if (rows.isEmpty() || hasRowspan(rows)) continue;
            int maxColumns = 0;
            for (org.jsoup.nodes.Element row : rows) {
                maxColumns = Math.max(maxColumns, gridColumns(row));
            }
            for (org.jsoup.nodes.Element row : rows) {
                int deficit = maxColumns - gridColumns(row);
                if (deficit <= 0) continue;
                org.jsoup.nodes.Element lastCell = lastCell(row);
                if (lastCell != null) {
                    lastCell.attr("colspan", String.valueOf(cellSpan(lastCell, "colspan") + deficit));
                }
            }
        }
    }

    private static List<org.jsoup.nodes.Element> directRows(org.jsoup.nodes.Element table) {
        return table.select("> tbody > tr, > thead > tr, > tfoot > tr, > tr");
    }

    private static boolean hasRowspan(List<org.jsoup.nodes.Element> rows) {
        for (org.jsoup.nodes.Element row : rows) {
            for (org.jsoup.nodes.Element cell : row.children()) {
                if (isCell(cell) && cellSpan(cell, "rowspan") > 1) return true;
            }
        }
        return false;
    }

    private static int gridColumns(org.jsoup.nodes.Element row) {
        int columns = 0;
        for (org.jsoup.nodes.Element cell : row.children()) {
            if (isCell(cell)) columns += cellSpan(cell, "colspan");
        }
        return columns;
    }

    private static org.jsoup.nodes.Element lastCell(org.jsoup.nodes.Element row) {
        org.jsoup.nodes.Element last = null;
        for (org.jsoup.nodes.Element cell : row.children()) {
            if (isCell(cell)) last = cell;
        }
        return last;
    }

    private static boolean isCell(org.jsoup.nodes.Element element) {
        return "td".equals(element.tagName()) || "th".equals(element.tagName());
    }

    private static int cellSpan(org.jsoup.nodes.Element cell, String attribute) {
        try {
            return Math.max(1, Integer.parseInt(cell.attr(attribute).trim()));
        } catch (NumberFormatException ignored) {
            return 1;
        }
    }

    static String vernacularLanguage(String value) {
        if (value == null || value.trim().isEmpty()) return null;
        for (int offset = 0; offset < value.length();) {
            int codePoint = value.codePointAt(offset);
            String language = languageForScript(Character.UnicodeScript.of(codePoint));
            if (language != null) return language;
            offset += Character.charCount(codePoint);
        }
        return null;
    }

    // =========================================================================
    // Private — font resolution
    // =========================================================================

    private static List<FontSource> resolveFontSources() {
        List<FontSource> result = cachedFontSources;
        if (result != null) return result;
        synchronized (VernacularPdfUtils.class) {
            if (cachedFontSources != null) return cachedFontSources;
            List<FontSource> resolved = new ArrayList<>();
            for (String fontName : CLASSPATH_FONT_NAMES) {
                String resourcePath = "/fonts/" + fontName;
                URL resourceUrl = VernacularPdfUtils.class.getResource(resourcePath);
                try (InputStream is = VernacularPdfUtils.class.getResourceAsStream(resourcePath)) {
                    if (is == null) continue;
                    byte[] bytes = IOUtils.toByteArray(is);
                    String src = resourceUrl != null ? resourceUrl.toExternalForm() : resourcePath;
                    resolved.add(new FontSource(src, resolveFontAlias(fontName), bytes));
                } catch (IOException e) {
                    logger.warn(PdfGeneratorLog.message("Unable to load classpath font {}"), resourcePath, e);
                }
            }

            if (resolved.isEmpty()) {
                logger.warn(PdfGeneratorLog.message("No Noto fonts found. Add TTF files to src/main/resources/fonts/"));
            } else {
                logger.info(PdfGeneratorLog.message("Resolved {} font source(s)"), resolved.size());
            }
            cachedFontSources = Collections.unmodifiableList(resolved);
            return cachedFontSources;
        }
    }

    private static List<FontSource> selectFontSources(String htmlBody) {
        Set<String> requiredAliases = new LinkedHashSet<>();
        requiredAliases.add("Noto Sans");
        String value = htmlBody == null ? "" : htmlBody;
        for (int offset = 0; offset < value.length();) {
            int codePoint = value.codePointAt(offset);
            String alias = fontAliasForScript(Character.UnicodeScript.of(codePoint));
            if (alias != null) requiredAliases.add(alias);
            offset += Character.charCount(codePoint);
        }

        List<FontSource> selected = new ArrayList<>();
        for (FontSource fontSource : resolveFontSources()) {
            if (requiredAliases.contains(fontSource.alias())) selected.add(fontSource);
        }
        return selected;
    }

    private static String fontAliasForScript(Character.UnicodeScript script) {
        switch (script) {
            case DEVANAGARI: return "Noto Sans Devanagari";
            case TAMIL:      return "Noto Sans Tamil";
            case TELUGU:     return "Noto Sans Telugu";
            case GUJARATI:   return "Noto Sans Gujarati";
            case BENGALI:    return "Noto Sans Bengali";
            case KANNADA:    return "Noto Sans Kannada";
            case MALAYALAM:  return "Noto Sans Malayalam";
            case GURMUKHI:   return "Noto Sans Gurmukhi";
            case ORIYA:      return "Noto Sans Oriya";
            case ARABIC:     return "Noto Sans Arabic";
            default:         return null;
        }
    }

    private static String languageForScript(Character.UnicodeScript script) {
        switch (script) {
            case DEVANAGARI: return HINDI_LANGUAGE;
            case TAMIL:      return "ta-IN";
            case TELUGU:     return "te-IN";
            case GUJARATI:   return "gu-IN";
            case BENGALI:    return "bn-IN";
            case KANNADA:    return "kn-IN";
            case MALAYALAM:  return "ml-IN";
            case GURMUKHI:   return "pa-IN";
            case ORIYA:      return "or-IN";
            case ARABIC:     return "ar";
            default:         return null;
        }
    }

    private static String resolveFontAlias(String fontFileName) {
        switch (fontFileName.toLowerCase()) {
            case "notosansdevanagari-regular.ttf": return "Noto Sans Devanagari";
            case "notosanstamil-regular.ttf":      return "Noto Sans Tamil";
            case "notosanstelugu-regular.ttf":     return "Noto Sans Telugu";
            case "notosansgujarati-regular.ttf":   return "Noto Sans Gujarati";
            case "notosansbengali-regular.ttf":    return "Noto Sans Bengali";
            case "notosanskannada-regular.ttf":    return "Noto Sans Kannada";
            case "notosansmalayalam-regular.ttf":  return "Noto Sans Malayalam";
            case "notosansgurmukhi-regular.ttf":   return "Noto Sans Gurmukhi";
            case "notosansoriya-regular.ttf":      return "Noto Sans Oriya";
            case "notosansarabic-regular.ttf":      return "Noto Sans Arabic";
            case "notonaskharabic-regular.ttf":    return "Noto Sans Arabic"; // alternate filename
            case "notosans-regular.ttf":           return "Noto Sans";
            default:                               return fontFileName;
        }
    }

    // =========================================================================
    // Private — FontSource
    // =========================================================================

    private record FontSource(String source, String alias, byte[] bytes) {
        private FontSource {
            Objects.requireNonNull(source);
            Objects.requireNonNull(alias);
        }
    }
}
