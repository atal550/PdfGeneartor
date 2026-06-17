package org.example.utils.VernacularPdfGenerator;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.safety.Safelist;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;

/**
 * <b>Rich-text HTML preparation for PDF generation.</b>
 *
 * <h2>Responsibilities</h2>
 * <ul>
 *   <li><b>HTML preparation</b> — builds/sanitizes HTML for Playwright vernacular rendering</li>
 *   <li><b>Compatibility API</b> — legacy rendering methods delegate to {@link VernacularPdfUtils}</li>
 * </ul>
 *
 * <h2>What this class does NOT own</h2>
 * <ul>
 *   <li>Public rendering entry points for new code — owned by {@link VernacularPdfUtils}</li>
 *   <li>Noto font loading/embedding — owned by {@link VernacularPdfUtils}</li>
 *   <li>Playwright CSS/font asset construction — owned by {@link VernacularPdfUtils}</li>
 *   <li>Chromium browser pool — owned by {@link PlaywrightWorkerPool}</li>
 *   <li>PDF rendering/stamping/watermark — owned by {@link VernacularPdfUtils}</li>
 * </ul>
 *
 * <h2>Shutdown (Spring Boot)</h2>
 * <pre>
 *   {@literal @}PreDestroy
 *   public void onShutdown() { VernacularPdfUtils.shutdown(); }
 * </pre>
 */
public class VernacularRichTextPdfUtils {

    private static final Logger logger = LoggerFactory.getLogger(VernacularRichTextPdfUtils.class);
    private static final int MAX_HTML_LENGTH = 2_000_000;
    private static final Safelist RICH_TEXT_SAFELIST = Safelist.relaxed()
        .addTags("figure", "figcaption", "span", "div", "sup", "sub", "thead", "tbody",
            "tfoot", "table", "tr", "th", "td", "style")
        .addAttributes(":all", "class", "style", "lang", "xml:lang", "dir")
        .addAttributes("td", "colspan", "rowspan")
        .addAttributes("th", "colspan", "rowspan")
        .addAttributes("a", "href", "title")
        .addProtocols("a", "href", "mailto", "tel", "https")
        .addAttributes("img", "src", "alt", "title")
        .addProtocols("img", "src", "data");


    public static RendererMetrics getRendererMetrics() {
        return VernacularPdfUtils.getRendererMetrics();
    }

    // =========================================================================
    // Font resources — retained only for compatibility helpers
    // =========================================================================

    /** Search roots for font files when not found on the classpath. */
    private static final List<String> FONT_RESOURCE_SEARCH_ROOTS = Arrays.asList(
        "/fonts/",
        "/resources/fonts/",
        "fonts/"
    );

    /** Cache of extracted font paths keyed by font resource name. */
    private static final ConcurrentMap<String, String> EXTRACTED_FONT_PATHS =
        new ConcurrentHashMap<>();

    private static final List<FontResource> FONT_RESOURCES;

    static {
        List<FontResource> resources = new ArrayList<>();
        resources.add(new FontResource("NotoSans-Regular.ttf",           "Noto Sans"));
        resources.add(new FontResource("NotoSansDevanagari-Regular.ttf", "Noto Sans Devanagari"));
        resources.add(new FontResource("NotoSansTamil-Regular.ttf",      "Noto Sans Tamil"));
        resources.add(new FontResource("NotoSansTelugu-Regular.ttf",     "Noto Sans Telugu"));
        FONT_RESOURCES = Collections.unmodifiableList(resources);
    }

    // Legacy compatibility: new rendering callers should use VernacularPdfUtils directly.

    // =========================================================================
    // Prepend / append string constants
    // =========================================================================

    /** Placeholder replaced at call time with the actual @page rule for custom bottom margin. */
    private static final String LETTER_HEAD_MARGIN_PLACEHOLDER = "__LETTER_HEAD_MARGIN__";

    /** Shared CKEditor document-editor wrapper open tags. */
    private static final String DOCUMENT_EDITOR_OPEN =
        "<div class=\"document-editor\"><div class=\"document-editor__editable-container\">"
        + "<div id=\"editor\" class=\"document-editor__editable ck ck-content"
        + " ck-editor__editable ck-rounded-corners ck-editor__editable_inline ck-blurred\">";
    private static final String DEFAULT_BODY_CLASS = "english";
    private static final int LETTER_HEAD_TOP_MARGIN_PX = 175;

    /*
     * Keep the generated document aligned with the production Oxyzo rich-text template.
     * Playwright adds vernacular CSS separately while preserving the CKEditor layout.
     */
    private static final String PROD_COMPAT_PRINT_STYLE =
        ".document-editor{border-radius: 2px;max-height: 700px;display: flex;"
        + "flex-flow: column nowrap;margin-bottom: 60px;}"
        + ".document-editor__toolbar{z-index: 1;box-shadow: 0 0 5px hsla( 0, 0%, 0%, .2);"
        + "border-bottom: 1px solid #c4c4c4}"
        + ".document-editor__toolbar .ck-toolbar{border: 0;border-radius: 0}"
        + ".document-editor__editable-container{overflow-y: scroll}"
        + ".document-editor__editable-container .ck-editor__editable{width: 97%;"
        + "border-radius: 2px;background: white;box-sizing: border-box}"
        + ".document-editor .ck-content,.document-editor .ck-heading-dropdown .ck-list .ck-button__label{"
        + "font: 16px/1.6 \"Helvetica Neue\", Helvetica, Arial, sans-serif}"
        + ".document-editor .ck-heading-dropdown .ck-list .ck-button__label{"
        + "line-height: 40.7px;min-width: 6em}"
        + ".document-editor .ck-heading-dropdown .ck-list .ck-button:not(.ck-heading_paragraph) .ck-button__label{"
        + "transform: scale(0.8);transform-origin: left}"
        + ".document-editor .ck-content h2,.document-editor .ck-heading-dropdown .ck-heading_heading1 .ck-button__label{"
        + "font-size: 2.18em;font-weight: normal}"
        + ".document-editor .ck-content h2{line-height: 1.37em;padding-top: .342em;margin-bottom: .142em}"
        + ".document-editor .ck-content h3,.document-editor .ck-heading-dropdown .ck-heading_heading2 .ck-button__label{"
        + "font-size: 1.75em;font-weight: normal;color: hsl( 203, 100%, 50%)}"
        + ".document-editor .ck-heading-dropdown .ck-heading_heading2.ck-on .ck-button__label{color: #fff}"
        + ".document-editor .ck-content h3{line-height: 1.86em;padding-top: .171em;margin-bottom: .357em}"
        + ".document-editor .ck-content h4,.document-editor .ck-heading-dropdown .ck-heading_heading3 .ck-button__label{"
        + "font-size: 1.31em;font-weight: bold}"
        + ".document-editor .ck-content h4{line-height: 1.24em;padding-top: .286em;margin-bottom: .952em}"
        + ".document-editor .ck-content p{font-size: 14px;line-height: 18px;padding-top: 1px;"
        + "margin-bottom: 3px;margin-block-start: -3px}"
        + ".document-editor .ck-content blockquote{font-family: Georgia, serif;margin-left: 1.8em;margin-right: 1.8em}"
        + ".btn{font-weight: 400;border-radius: 2px;margin-top: 10px}"
        + ".btn{display: inline-block;margin-bottom: 0;text-align: center;vertical-align: middle;"
        + "-ms-touch-action: manipulation;touch-action: manipulation;cursor: pointer;background-image: none;"
        + "border: 1px solid transparent;white-space: nowrap;padding: 6px 12px;font-size: 14px;"
        + "line-height: 1.42857;border-radius: 4px;-webkit-user-select: none;-moz-user-select: none;"
        + "-ms-user-select: none;user-select: none}"
        + ".btn-info{color: #fff;background-color: #5bc0de;border-color: #46b8da}"
        + ".editor-bordered{border: 1px solid rgba(0, 0, 0, .15);width: 100%}"
        + "html{font-family: sans-serif;padding: 0;height: 100%}"
        + "body{margin: 0;font-size: 12px;height: 100%;color: #16325C}"
        + ".document-editor,.document-editor__editable-container{width: 100%;margin: 0;"
        + "padding: 0;overflow: visible;max-height: none;display: block}"
        + ".document-editor__editable-container .document-editor__editable.ck-editor__editable{"
        + "width: 100%;min-height: 0;padding: 0;border: 0;background: white;"
        + "box-shadow: none;margin: 0;box-sizing: border-box}"
        + "h2{margin: 0;padding: 5px 0;font-size: 11px;font-weight: bold;display: block;text-align: center}"
        + "table{width: 100%;margin: 20px 0;border-collapse: collapse;line-height: normal;border-spacing: 0;"
        + "empty-cells: show;table-layout: auto}"
        + "p{margin: 0;padding: 0}"
        + "table,th,td{font-size: 14px}"
        + "ul,li{font-size: 14px}"
        + "th,td{border: 1px solid #7d7878;padding: .4em;vertical-align: top;"
        + "background: white;margin: 0 auto;white-space: normal;word-wrap: break-word;}"
        + "td p,td span,td div,td li,th p,th span,th div,th li{white-space: normal;"
        + "word-wrap: break-word;text-align: left !important;}"
        + ".ck-content .table{margin: 1em auto;display: table}"
        + "figure.table,figure.table>table{width: 100%;border-collapse: collapse;"
        + "border-spacing: 0;empty-cells: show;table-layout: auto}"
        + "figure.table>table{border: 0;margin: 0}"
        + "figure.table th,figure.table td{border: 1px solid #7d7878;padding: .4em;"
        + "vertical-align: top;background: white;white-space: normal;word-wrap: break-word}"
        + "li{text-align: justify;margin: 10px 0;}"
        + ".figureDisplay{display: flex;}.left-half{flex: 1;padding: 1rem;}"
        + ".right-half{flex: 1;padding: 1rem;}";

    // -------------------------------------------------------------------------
    // Full prepend strings — %s is retained for legacy body class substitution.
    // -------------------------------------------------------------------------

    /** No letterhead — used for in-browser preview; standard @page margins. */
    public static final String PREPEND_STRING_FOR_PDF_PREVIEW =
        "<html><head>"
        + "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\" />"
        + "<style>"
        + "ol { counter-reset: item }li{ display: block }"
        + "li:before { content: counters(item, \".\") \" \"; counter-increment: item }"
        + "html{padding: 0;height: 100%}body{margin: 0;height: 100%; }"
        + "figure.table>table tr{page-break-inside: avoid !important;}"
        + "figure.table{width: 100%;border-collapse: collapse;line-height: normal;"
        + "font-size: 11px;border-top: 1px solid #333;border-bottom: 1px solid #333;"
        + "-fs-table-paginate: paginate;border-spacing: 0px;}"
        + "@page{size:A4; margin: 100px 50px 300px;}"
        + "</style>"
        + "<style>"
        + ".document-editor{border: 1px solid var(--ck-color-base-border);border-radius: var(--ck-border-radius);}"
        + ".document-editor__toolbar{display: flex;position: relative;border-bottom: 1px solid var(--ck-color-toolbar-border);}"
        + ".document-editor__toolbar .ck-toolbar{flex-grow: 1;width: 0;border-top-right-radius: 0;border-bottom-right-radius: 0;border-bottom-left-radius: 0;}"
        + ".document-editor__editable-container{padding: calc( 2 * var(--ck-spacing-large) );background: var(--ck-color-base-foreground);}"
        + ".document-editor__editable-container .document-editor__editable.ck-editor__editable{width: 21cm;min-height: 29.7cm;padding: 1cm 2cm;border: 1px solid hsl( 0,0%,82.7% );background: hsl( 0,0%,100% );box-shadow: 0 2px 8px hsla( 220,37%,13%,0.16 );margin: 0 auto;}"
        + ".ck.ck-toolbar .ck.ck-toolbar__separator{background: transparent;}"
        + PROD_COMPAT_PRINT_STYLE
        + "</style>"
        + "</head><body class=\"%s\">"
        + DOCUMENT_EDITOR_OPEN;

    /** No letterhead — standard @page margins. */
    public static final String PREPEND_STRING =
        "<html><head>"
        + "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\" />"
        + "<style>"
        + "ol { counter-reset: item }li{ display: block }"
        + "li:before { content: counters(item, \".\") \" \"; counter-increment: item }"
        + "html{padding: 0;height: 100%}body{margin: 0;height: 100%; }"
        + "figure.table>table tr{page-break-inside: avoid !important;}"
        + "figure.table{width: 100%;border-collapse: collapse;line-height: normal;"
        + "font-size: 11px;border-top: 1px solid #333;border-bottom: 1px solid #333;"
        + "-fs-table-paginate: paginate;border-spacing: 0px;}"
        + "@page{size:A4;margin: 100px 50px 300px;}"
        + "</style>"
        + "<style>"
        + ".document-editor{border: 1px solid var(--ck-color-base-border);border-radius: var(--ck-border-radius);}"
        + ".document-editor__toolbar{display: flex;position: relative;border-bottom: 1px solid var(--ck-color-toolbar-border);}"
        + ".document-editor__toolbar .ck-toolbar{flex-grow: 1;width: 0;border-top-right-radius: 0;border-bottom-right-radius: 0;border-bottom-left-radius: 0;}"
        + ".document-editor__editable-container{padding: calc( 2 * var(--ck-spacing-large) );background: var(--ck-color-base-foreground);}"
        + ".document-editor__editable-container .document-editor__editable.ck-editor__editable{width: 21cm;min-height: 29.7cm;padding: 1cm 2cm;border: 1px solid hsl( 0,0%,82.7% );background: hsl( 0,0%,100% );box-shadow: 0 2px 8px hsla( 220,37%,13%,0.16 );margin: 0 auto;}"
        + ".ck.ck-toolbar .ck.ck-toolbar__separator{background: transparent;}"
        + PROD_COMPAT_PRINT_STYLE
        + "</style>"
        + "</head><body class=\"%s\">"
        + DOCUMENT_EDITOR_OPEN;

    /** With letterhead background image — standard @page margins. */
    public static final String PREPEND_STRING_WITH_LETTER_HEAD =
        "<html><head>"
        + "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\" />"
        + "<style>"
        + "ol { counter-reset: item }li{ display: block }"
        + "li:before { content: counters(item, \".\") \" \"; counter-increment: item }"
        + "html{padding: 0;height: 100%}body{margin: 0;height: 100%; font-family: Helvetica, Arial, 'Noto Sans Devanagari', 'Noto Sans Tamil', 'Noto Sans Telugu', 'Noto Sans Gujarati', 'Noto Sans Bengali', 'Noto Sans Kannada', 'Noto Sans Malayalam', 'Noto Sans Gurmukhi', 'Noto Sans Oriya', 'Noto Sans Arabic', Sans-Serif;}"
        + "body.hindi{font-family: 'Noto Sans Devanagari';}"
        + "body.tamil{font-family: 'Noto Sans Tamil';}"
        + "body.telugu{font-family: 'Noto Sans Telugu';}"
        + "body.gujarati{font-family: 'Noto Sans Gujarati';}"
        + "body.bengali{font-family: 'Noto Sans Bengali';}"
        + "body.kannada{font-family: 'Noto Sans Kannada';}"
        + "body.malayalam{font-family: 'Noto Sans Malayalam';}"
        + "body.gurmukhi{font-family: 'Noto Sans Gurmukhi';}"
        + "body.oriya{font-family: 'Noto Sans Oriya';}"
        + "body.arabic{font-family: 'Noto Sans Arabic';}"
        + "body.english{font-family: Helvetica, Arial, Sans-Serif;}"
        + "figure.table>table tr{page-break-inside: avoid !important;}"
        + "figure.table{width: 100%;border-collapse: collapse;line-height: normal;"
        + "font-size: 11px;border-top: 1px solid #333;border-bottom: 1px solid #333;"
        + "-fs-table-paginate: paginate;border-spacing: 0px;}"
        + "@page{size:A4;margin: " + LETTER_HEAD_TOP_MARGIN_PX + "px 50px 300px;"
        + "background-image: url(\"http://ofbtech.s3.amazonaws.com/oxyzo-fe-imgs/sanction_letter_head.jpg\");"
        + " background-repeat: no-repeat; background-position: center; background-size: 100%;}"
        + "</style>"
        + "<style>"
        + ".document-editor{border: 1px solid var(--ck-color-base-border);border-radius: var(--ck-border-radius);}"
        + ".document-editor__toolbar{display: flex;position: relative;border-bottom: 1px solid var(--ck-color-toolbar-border);}"
        + ".document-editor__toolbar .ck-toolbar{flex-grow: 1;width: 0;border-top-right-radius: 0;border-bottom-right-radius: 0;border-bottom-left-radius: 0;}"
        + ".document-editor__editable-container{padding: calc( 2 * var(--ck-spacing-large) );background: var(--ck-color-base-foreground);}"
        + ".document-editor__editable-container .document-editor__editable.ck-editor__editable{width: 21cm;min-height: 29.7cm;padding: 1cm 2cm;border: 1px solid hsl( 0,0%,82.7% );background: hsl( 0,0%,100% );box-shadow: 0 2px 8px hsla( 220,37%,13%,0.16 );margin: 0 auto;}"
        + ".ck.ck-toolbar .ck.ck-toolbar__separator{background: transparent;}"
        + PROD_COMPAT_PRINT_STYLE
        + "</style>"
        + "</head><body class=\"%s\">"
        + DOCUMENT_EDITOR_OPEN;

    /**
     * Derived from {@link #PREPEND_STRING_WITH_LETTER_HEAD} with the margin rule replaced by
     * {@link #LETTER_HEAD_MARGIN_PLACEHOLDER} so callers can inject a custom bottom margin.
     */
    public static final String PREPEND_STRING_WITH_LETTER_HEAD_WITH_CUSTOM_BOTTOM_MARGIN =
        PREPEND_STRING_WITH_LETTER_HEAD.replace(
            "margin: " + LETTER_HEAD_TOP_MARGIN_PX + "px 50px 300px", LETTER_HEAD_MARGIN_PLACEHOLDER);

    static String buildLetterHeadPrependWithBottomMargin(int bottomMarginInPx) {
        String pageRule = "@page{size:A4;margin: " + LETTER_HEAD_TOP_MARGIN_PX + "px 50px "
            + bottomMarginInPx + "px;"
            + "background-image: url(\"" + VernacularPdfUtils.SANCTION_LETTER_HEAD_URL + "\");"
            + " background-repeat: no-repeat; background-position: center; background-size: 100%;}";
        return PREPEND_STRING_WITH_LETTER_HEAD_WITH_CUSTOM_BOTTOM_MARGIN
            .replace(LETTER_HEAD_MARGIN_PLACEHOLDER, pageRule);
    }

    /** With letterhead — reduced bottom margin for documents with a letterfoot. */
    public static final String PREPEND_STRING_WITH_LETTER_HEAD_WITH_LESS_BOTTOM_MARGIN =
        "<html><head>"
        + "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\" />"
        + "<style>"
        + "ol { counter-reset: item }li{ display: block }"
        + "li:before { content: counters(item, \".\") \" \"; counter-increment: item }"
        + "html{padding: 0;height: 100%}body{margin: 0;height: 100%; font-family: Helvetica, Arial, 'Noto Sans Devanagari', 'Noto Sans Tamil', 'Noto Sans Telugu', 'Noto Sans Gujarati', 'Noto Sans Bengali', 'Noto Sans Kannada', 'Noto Sans Malayalam', 'Noto Sans Gurmukhi', 'Noto Sans Oriya', 'Noto Sans Arabic', Sans-Serif;}"
        + "body.hindi{font-family: 'Noto Sans Devanagari';}"
        + "body.tamil{font-family: 'Noto Sans Tamil';}"
        + "body.telugu{font-family: 'Noto Sans Telugu';}"
        + "body.gujarati{font-family: 'Noto Sans Gujarati';}"
        + "body.bengali{font-family: 'Noto Sans Bengali';}"
        + "body.kannada{font-family: 'Noto Sans Kannada';}"
        + "body.malayalam{font-family: 'Noto Sans Malayalam';}"
        + "body.gurmukhi{font-family: 'Noto Sans Gurmukhi';}"
        + "body.oriya{font-family: 'Noto Sans Oriya';}"
        + "body.arabic{font-family: 'Noto Sans Arabic';}"
        + "body.english{font-family: Helvetica, Arial, Sans-Serif;}"
        + "figure.table>table tr{page-break-inside: avoid !important;}"
        + "figure.table{width: 100%;border-collapse: collapse;line-height: normal;"
        + "font-size: 11px;border-top: 1px solid #333;border-bottom: 1px solid #333;"
        + "-fs-table-paginate: paginate;border-spacing: 0px;}"
        + "@page{size:A4;margin: 120px 50px 50px;"
        + "background-image: url(\"http://ofbtech.s3.amazonaws.com/oxyzo-fe-imgs/sanction_letter_head.jpg\");"
        + " background-repeat: no-repeat; background-position: center; background-size: 100%;}"
        + "</style>"
        + "<style>"
        + ".document-editor{border: 1px solid var(--ck-color-base-border);border-radius: var(--ck-border-radius);}"
        + ".document-editor__toolbar{display: flex;position: relative;border-bottom: 1px solid var(--ck-color-toolbar-border);}"
        + ".document-editor__toolbar .ck-toolbar{flex-grow: 1;width: 0;border-top-right-radius: 0;border-bottom-right-radius: 0;border-bottom-left-radius: 0;}"
        + ".document-editor__editable-container{padding: calc( 2 * var(--ck-spacing-large) );background: var(--ck-color-base-foreground);}"
        + ".document-editor__editable-container .document-editor__editable.ck-editor__editable{width: 21cm;min-height: 29.7cm;padding: 1cm 2cm;border: 1px solid hsl( 0,0%,82.7% );background: hsl( 0,0%,100% );box-shadow: 0 2px 8px hsla( 220,37%,13%,0.16 );margin: 0 auto;}"
        + ".ck.ck-toolbar .ck.ck-toolbar__separator{background: transparent;}"
        + PROD_COMPAT_PRINT_STYLE
        + "</style>"
        + "</head><body class=\"%s\">"
        + DOCUMENT_EDITOR_OPEN;

    /** Retail variant — no letterhead, tighter page margins. */
    public static final String RETAIL_PREPEND_STRING =
        "<html><head>"
        + "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\" />"
        + "<style>"
        + "ol { counter-reset: item }li{ display: block }"
        + "li:before { content: counters(item, \".\") \" \"; counter-increment: item }"
        + "html{padding: 0;height: 100%}body{margin: 0;height: 100%; }"
        + "figure.table>table tr{page-break-inside: avoid !important;}"
        + "figure.table{width: 100%;border-collapse: collapse;line-height: normal;"
        + "font-size: 11px;border-top: 1px solid #333;border-bottom: 1px solid #333;"
        + "-fs-table-paginate: paginate;border-spacing: 0px;}"
        + "@page{size:A4;margin: 100px 50px 300px;}"
        + "</style>"
        + "<style>"
        + ".document-editor{border: 1px solid var(--ck-color-base-border);border-radius: var(--ck-border-radius);}"
        + ".document-editor__toolbar{display: flex;position: relative;border-bottom: 1px solid var(--ck-color-toolbar-border);}"
        + ".document-editor__toolbar .ck-toolbar{flex-grow: 1;width: 0;border-top-right-radius: 0;border-bottom-right-radius: 0;border-bottom-left-radius: 0;}"
        + ".document-editor__editable-container{padding: calc( 2 * var(--ck-spacing-large) );background: var(--ck-color-base-foreground);}"
        + ".document-editor__editable-container .document-editor__editable.ck-editor__editable{width: 21cm;min-height: 29.7cm;padding: 1cm 2cm;border: 1px solid hsl( 0,0%,82.7% );background: hsl( 0,0%,100% );box-shadow: 0 2px 8px hsla( 220,37%,13%,0.16 );margin: 0 auto;}"
        + ".ck.ck-toolbar .ck.ck-toolbar__separator{background: transparent;}"
        + PROD_COMPAT_PRINT_STYLE
        + "</style>"
        + "</head><body class=\"%s\">"
        + DOCUMENT_EDITOR_OPEN;

    /** Retail variant with letterhead. */
    public static final String RETAIL_PREPEND_STRING_WITH_LETTER_HEAD =
        "<html><head>"
        + "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\" />"
        + "<style>"
        + "ol { counter-reset: item }li{ display: block }"
        + "li:before { content: counters(item, \".\") \" \"; counter-increment: item }"
        + "html{padding: 0;height: 100%}body{margin: 0;height: 100%; font-family: Helvetica, Arial, 'Noto Sans Devanagari', 'Noto Sans Tamil', 'Noto Sans Telugu', 'Noto Sans Gujarati', 'Noto Sans Bengali', 'Noto Sans Kannada', 'Noto Sans Malayalam', 'Noto Sans Gurmukhi', 'Noto Sans Oriya', 'Noto Sans Arabic', Sans-Serif;}"
        + "body.hindi{font-family: 'Noto Sans Devanagari';}"
        + "body.tamil{font-family: 'Noto Sans Tamil';}"
        + "body.telugu{font-family: 'Noto Sans Telugu';}"
        + "body.gujarati{font-family: 'Noto Sans Gujarati';}"
        + "body.bengali{font-family: 'Noto Sans Bengali';}"
        + "body.kannada{font-family: 'Noto Sans Kannada';}"
        + "body.malayalam{font-family: 'Noto Sans Malayalam';}"
        + "body.gurmukhi{font-family: 'Noto Sans Gurmukhi';}"
        + "body.oriya{font-family: 'Noto Sans Oriya';}"
        + "body.arabic{font-family: 'Noto Sans Arabic';}"
        + "body.english{font-family: Helvetica, Arial, Sans-Serif;}"
        + "figure.table>table tr{page-break-inside: avoid !important;}"
        + "figure.table{width: 100%;border-collapse: collapse;line-height: normal;"
        + "font-size: 11px;border-top: 1px solid #333;border-bottom: 1px solid #333;"
        + "-fs-table-paginate: paginate;border-spacing: 0px;}"
        + "@page{size:A4;margin: 100px 50px 300px;"
        + "background-image: url(\"http://ofbtech.s3.amazonaws.com/oxyzo-fe-imgs/sanction_letter_head.jpg\");"
        + " background-repeat: no-repeat; background-position: center; background-size: 100%;}"
        + "</style>"
        + "<style>"
        + ".document-editor{border: 1px solid var(--ck-color-base-border);border-radius: var(--ck-border-radius);}"
        + ".document-editor__toolbar{display: flex;position: relative;border-bottom: 1px solid var(--ck-color-toolbar-border);}"
        + ".document-editor__toolbar .ck-toolbar{flex-grow: 1;width: 0;border-top-right-radius: 0;border-bottom-right-radius: 0;border-bottom-left-radius: 0;}"
        + ".document-editor__editable-container{padding: calc( 2 * var(--ck-spacing-large) );background: var(--ck-color-base-foreground);}"
        + ".document-editor__editable-container .document-editor__editable.ck-editor__editable{width: 21cm;min-height: 29.7cm;padding: 1cm 2cm;border: 1px solid hsl( 0,0%,82.7% );background: hsl( 0,0%,100% );box-shadow: 0 2px 8px hsla( 220,37%,13%,0.16 );margin: 0 auto;}"
        + ".ck.ck-toolbar .ck.ck-toolbar__separator{background: transparent;}"
        + PROD_COMPAT_PRINT_STYLE
        + "</style>"
        + "</head><body class=\"%s\">"
        + DOCUMENT_EDITOR_OPEN;

    /** Closing tags that mirror the {@code DOCUMENT_EDITOR_OPEN} open tags. */
    public static final String POST_STRING = "</div></div></div></body></html>";

    // =========================================================================
    // Legacy @page / body rule normalization
    // =========================================================================

    /**
     * Pattern matching a legacy {@code body { font-family: ... }} rule that may appear in
     * prepend strings generated by older clients. Matched group 1 is the full body rule.
     */
    private static final Pattern LEGACY_BODY_RULE_PATTERN =
        Pattern.compile("body\\s*\\{[^}]*font-family\\s*:[^}]*\\}", Pattern.CASE_INSENSITIVE);

    /** Replacement body rule used when normalizing legacy prepend strings. */
    private static final String NORMALIZED_BODY_RULE =
        "body{font-family:'Noto Sans','Noto Sans Devanagari','Noto Sans Tamil','Noto Sans Telugu',"
        + "Helvetica,Arial,sans-serif;}";

    /**
     * Normalizes legacy font rules in a prepend string.
     *
     * <p>Older prepend strings may carry a hard-coded {@code body { font-family: Helvetica, Arial }}
     * rule which overrides Noto fonts needed for Indic scripts. This method replaces any such
     * rule with one that includes the full Noto font stack.
     *
     * @param prependString the prepend string to normalize; may be {@code null}
     * @return normalized string, or the original if no legacy rule is found
     */
    // Package-private compatibility helper, not part of the public API.
    static String normalizePrependString(String prependString) {
        if (prependString == null || prependString.isEmpty()) return prependString;
        return LEGACY_BODY_RULE_PATTERN.matcher(prependString).replaceFirst(NORMALIZED_BODY_RULE);
    }

    // =========================================================================
    // Indic script font helpers
    // =========================================================================

    /**
     * Wraps contiguous runs of Indic (and other non-Latin) text in {@code <span>} elements
     * with the appropriate {@code font-family} style.
     *
     * @param html a complete HTML document string
     * @return the same document with Indic text wrapped in font-family spans
     */
    // Package-private compatibility helper, not part of the public API.
    static String applySupportedScriptFonts(String html) {
        if (html == null || html.isEmpty()) return html;
        Document doc = Jsoup.parse(html);
        wrapSupportedScriptText(doc.body());
        doc.outputSettings().syntax(Document.OutputSettings.Syntax.xml);
        return doc.outerHtml();
    }

    /**
     * Recursively visits every element and wraps text nodes that contain supported
     * non-Latin scripts in font-specific spans.
     */
    private static void wrapSupportedScriptText(Element root) {
        List<Element> elements = new ArrayList<>(root.getAllElements());
        for (Element element : elements) {
            List<Node> childNodes = new ArrayList<>(element.childNodes());
            for (Node node : childNodes) {
                if (node instanceof TextNode) {
                    wrapTextNode((TextNode) node);
                }
            }
        }
    }

    /**
     * Splits a text node into runs by script and replaces it with font-wrapped spans
     * where the script requires a non-default font.
     */
    private static void wrapTextNode(TextNode textNode) {
        String text = textNode.getWholeText();
        if (text == null || text.isEmpty()) return;

        List<TextRun> runs = splitTextRuns(text);
        if (runs.size() == 1 && runs.get(0).scriptFont == ScriptFont.DEFAULT) {
            // No wrapping needed — all text uses the default font
            return;
        }

        // Replace the text node with wrapped spans
        Node parentNode = textNode.parent();
        if (!(parentNode instanceof Element)) return;
        Element parent = (Element) parentNode;

        int siblingIndex = textNode.siblingIndex();
        textNode.remove();

        int insertionIndex = siblingIndex;
        for (TextRun run : runs) {
            Node replacement = createReplacementNode(run);
            if (insertionIndex >= parent.childNodeSize()) {
                parent.appendChild(replacement instanceof Element
                    ? (Element) replacement
                    : new TextNode(run.text));
            } else {
                parent.childNode(insertionIndex).before(replacement.outerHtml());
            }
            insertionIndex++;
        }
    }

    /**
     * Creates a replacement node for a text run.
     * Runs that need a non-default font are wrapped in a {@code <span>};
     * neutral runs are left as plain text nodes.
     */
    private static Node createReplacementNode(TextRun run) {
        if (run.scriptFont == ScriptFont.DEFAULT || run.scriptFont == ScriptFont.NEUTRAL) {
            return new TextNode(run.text);
        }
        Element span = new Element("span");
        span.attr("style", "font-family:'" + run.scriptFont.fontFamily + "';");
        span.text(run.text);
        return span;
    }

    /**
     * Detects the dominant supported script in the document and returns the matching
     * prepend body class (e.g. {@code "hindi"} for Devanagari-majority content).
     * Falls back to {@link #DEFAULT_BODY_CLASS} for Latin-only documents.
     */
    static String detectBodyClass(String html) {
        if (html == null || html.isEmpty()) return DEFAULT_BODY_CLASS;
        Map<ScriptFont, Integer> counts = new EnumMap<>(ScriptFont.class);
        for (int offset = 0; offset < html.length();) {
            int codePoint = html.codePointAt(offset);
            ScriptFont font = resolveScriptFont(codePoint);
            if (font != ScriptFont.DEFAULT && font != ScriptFont.NEUTRAL) {
                counts.merge(font, 1, Integer::sum);
            }
            offset += Character.charCount(codePoint);
        }
        return counts.entrySet().stream()
            .max(Map.Entry.comparingByValue())
            .map(entry -> bodyClassFor(entry.getKey()))
            .orElse(DEFAULT_BODY_CLASS);
    }

    private static String bodyClassFor(ScriptFont scriptFont) {
        switch (scriptFont) {
            case DEVANAGARI: return "hindi";
            case TAMIL:      return "tamil";
            case TELUGU:     return "telugu";
            case GUJARATI:   return "gujarati";
            case BENGALI:    return "bengali";
            case KANNADA:    return "kannada";
            case MALAYALAM:  return "malayalam";
            case GURMUKHI:   return "gurmukhi";
            case ORIYA:      return "oriya";
            case ARABIC:     return "arabic";
            default:         return DEFAULT_BODY_CLASS;
        }
    }

    /**
     * Splits a string into runs of characters that share the same {@link ScriptFont}.
     */
    static List<TextRun> splitTextRuns(String text) {
        List<TextRun> runs = new ArrayList<>();
        if (text == null || text.isEmpty()) return runs;

        StringBuilder currentRun = new StringBuilder();
        ScriptFont currentFont = null;

        for (int offset = 0; offset < text.length(); ) {
            int codePoint = text.codePointAt(offset);
            ScriptFont font = resolveScriptFont(codePoint);
            if (currentFont == null) {
                currentFont = font;
            } else if (font != currentFont && font != ScriptFont.NEUTRAL) {
                runs.add(new TextRun(currentRun.toString(), currentFont));
                currentRun = new StringBuilder();
                currentFont = font;
            }
            currentRun.appendCodePoint(codePoint);
            offset += Character.charCount(codePoint);
        }
        if (!currentRun.isEmpty()) {
            runs.add(new TextRun(currentRun.toString(), currentFont == null ? ScriptFont.DEFAULT : currentFont));
        }
        return runs;
    }

    /**
     * Resolves the {@link ScriptFont} for a single Unicode code point.
     */
    static ScriptFont resolveScriptFont(int codePoint) {
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        switch (script) {
            case DEVANAGARI: return ScriptFont.DEVANAGARI;
            case TAMIL:      return ScriptFont.TAMIL;
            case TELUGU:     return ScriptFont.TELUGU;
            case GUJARATI:   return ScriptFont.GUJARATI;
            case BENGALI:    return ScriptFont.BENGALI;
            case KANNADA:    return ScriptFont.KANNADA;
            case MALAYALAM:  return ScriptFont.MALAYALAM;
            case GURMUKHI:   return ScriptFont.GURMUKHI;
            case ORIYA:      return ScriptFont.ORIYA;
            case ARABIC:     return ScriptFont.ARABIC;
            case LATIN:
            case COMMON:     return ScriptFont.NEUTRAL;
            default:         return ScriptFont.DEFAULT;
        }
    }

    // =========================================================================
    // Font extraction compatibility helpers.
    // =========================================================================

    /**
     * Returns the filesystem path for a font resource, extracting it to a temp file
     * if necessary. Results are cached in {@link #EXTRACTED_FONT_PATHS}.
     *
     * @param fontResource the font resource descriptor
     * @return absolute path to the font file on disk
     * @throws IOException if the font cannot be extracted
     */
    static String getExtractedFontPath(FontResource fontResource) throws IOException {
        return EXTRACTED_FONT_PATHS.computeIfAbsent(fontResource.fileName, name -> {
            try {
                return extractFontToTempFile(fontResource);
            } catch (IOException e) {
                throw new RuntimeException("Failed to extract font: " + name, e);
            }
        });
    }

    /**
     * Extracts a font resource to a temporary file and returns its absolute path.
     */
    private static String extractFontToTempFile(FontResource fontResource) throws IOException {
        try (InputStream is = openFontResource(fontResource)) {
            if (is == null) {
                throw new IOException("Font resource not found: " + fontResource.fileName);
            }
            Path tempFile = Files.createTempFile("pdf-font-", "-" + fontResource.fileName);
            tempFile.toFile().deleteOnExit();
            Files.copy(is, tempFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            logger.debug(PdfGeneratorLog.message("Extracted font {} to {}"), fontResource.fileName, tempFile);
            return tempFile.toAbsolutePath().toString();
        }
    }

    /**
     * Opens an {@link InputStream} for a font resource, searching
     * {@link #FONT_RESOURCE_SEARCH_ROOTS} in order.
     *
     * @return input stream, or {@code null} if the font is not found on the classpath
     */
    private static InputStream openFontResource(FontResource fontResource) {
        for (String root : FONT_RESOURCE_SEARCH_ROOTS) {
            InputStream is = VernacularRichTextPdfUtils.class.getResourceAsStream(root + fontResource.fileName);
            if (is != null) return is;
        }
        logger.warn(PdfGeneratorLog.message("Font not found on classpath: {}"), fontResource.fileName);
        return null;
    }

    // =========================================================================
    // Core HTML rendering
    // =========================================================================

    /**
     * Builds the full PDF HTML document by joining prepend, body, and append strings.
     * Retained for compatibility with older tests; production rendering uses
     * {@link #buildPlaywrightHtml(List, RenderOptions)}.
     */
    static String buildPdfHtml(String html, String prependString, String appendString) {
        String resolvedPrepend = prependString.contains("%s")
            ? prependString.replace("%s", detectBodyClass(html))
            : prependString;
        String pdfHtml = resolvedPrepend + toWrappedXHTML(html) + appendString;
        pdfHtml = pdfHtml.replace("&nbsp;", "&#160;");
        pdfHtml = pdfHtml.replace("&#xa0;", "&#160;");
        pdfHtml = pdfHtml.replace("&#xA0;", "&#160;");
        pdfHtml = pdfHtml.replaceAll("&(?!(amp|nbsp|quot|lt|gt|#160))", "&amp;");
        pdfHtml = pdfHtml.replaceAll("<br.*?>", "<br />");
        return pdfHtml;
    }

    /**
     * Builds the HTML document for Playwright (Chromium) rendering.
     *
     * <p>Joins multiple body fragments with page breaks, then wraps the combined
     * body in a complete XHTML document with:
     * <ul>
     *   <li>Noto @font-face declarations (base64-embedded, no system fonts needed)</li>
     *   <li>Base CSS for Indic script font selection and document layout</li>
     *   <li>No body letterhead; Playwright applies letterhead through PDF header/footer templates</li>
     *   <li>NFC Unicode normalization</li>
     *   <li>Language hints on Indic text elements</li>
     * </ul>
     *
     * <p>This is the only active HTML preparation path in the vernacular generator.
     */
    public static String buildPlaywrightHtml(List<String> bodies, RenderOptions options) {
        StringBuilder combined = new StringBuilder();
        for (int i = 0; i < bodies.size(); i++) {
            if (i > 0) combined.append("<div style=\"page-break-before:always;\"></div>");
            combined.append(bodies.get(i) == null ? "" : bodies.get(i));
        }
        String normalized = combined.toString() == null ? "" :
            java.text.Normalizer.normalize(combined.toString(), java.text.Normalizer.Form.NFC);
        org.jsoup.nodes.Document doc = org.jsoup.Jsoup.parseBodyFragment(normalized);
        doc.outputSettings()
            .syntax(org.jsoup.nodes.Document.OutputSettings.Syntax.xml)
            .charset(java.nio.charset.StandardCharsets.UTF_8);
        org.jsoup.nodes.Element htmlEl = doc.selectFirst("html");
        doc.head().prependElement("meta").attr("charset", "UTF-8");
        doc.head().append(VernacularPdfUtils.getCachedStyleBlock(normalized, options));
        if (htmlEl != null) {
            htmlEl.attr("lang", "en-IN");
            htmlEl.attr("xml:lang", "en-IN");
        }
        doc.body().attr("lang", "en-IN");
        doc.body().attr("xml:lang", "en-IN");
        VernacularPdfUtils.annotateLanguageHints(doc.body());
        VernacularPdfUtils.markNestedTables(doc.body());
        VernacularPdfUtils.normalizeTableGrids(doc.body());
        return doc.outerHtml();
    }


//
    /**
     * Returns raw bytes — no letterhead. Preferred for S3 / HTTP streaming.
     */
    public static byte[] createPdfBytes(String html) throws IOException {
        return VernacularPdfUtils.renderPreparedPdfBytes(
            prepareHtmlForVernacularPdf(html, RenderOptions.NO_LETTERHEAD, PREPEND_STRING, POST_STRING),
            RenderOptions.NO_LETTERHEAD);
    }


    public static byte[] createPdfBytesWithLetterHead(String html) throws IOException {
        return VernacularPdfUtils.renderPreparedPdfBytes(
            prepareHtmlForVernacularPdf(html, RenderOptions.DEFAULT, PREPEND_STRING_WITH_LETTER_HEAD, POST_STRING),
            RenderOptions.DEFAULT);
    }

    // =========================================================================
    // Production API — unchanged signatures, Playwright-only implementation.
    // =========================================================================

    public static File createPdfFileForPdfPreview(String html, String pdfName)
        throws com.lowagie.text.DocumentException, IOException {
        return VernacularPdfUtils.renderPreparedPdf(
            prepareHtmlForVernacularPdf(html, RenderOptions.PREVIEW, PREPEND_STRING_FOR_PDF_PREVIEW, POST_STRING),
            pdfName,
            RenderOptions.PREVIEW);
    }

    public static File createPdfFile(String html, String pdfName)
        throws com.lowagie.text.DocumentException, IOException {
        return VernacularPdfUtils.renderPreparedPdf(
            prepareHtmlForVernacularPdf(html, RenderOptions.NO_LETTERHEAD, PREPEND_STRING, POST_STRING),
            pdfName,
            RenderOptions.NO_LETTERHEAD);
    }

    public static File createPdfFileWithLetterHead(String html, String pdfName)
        throws com.lowagie.text.DocumentException, IOException {
        return VernacularPdfUtils.renderPreparedPdf(
            prepareHtmlForVernacularPdf(html, RenderOptions.DEFAULT, PREPEND_STRING_WITH_LETTER_HEAD, POST_STRING),
            pdfName,
            RenderOptions.DEFAULT);
    }

    public static File createPdfFileWithLetterHeadWithBottomMargin(
        String html, String pdfName, int bottomMarginInPx)
        throws com.lowagie.text.DocumentException, IOException {
        RenderOptions options = RenderOptions.letterheadWithBottomMargin(bottomMarginInPx);
        return VernacularPdfUtils.renderPreparedPdf(
            prepareHtmlForVernacularPdf(html, options, buildLetterHeadPrependWithBottomMargin(bottomMarginInPx), POST_STRING),
            pdfName,
            options);
    }

    public static File createPdfFileWithLetterHeadWithLessBottomMargin(
        String html, String pdfName)
        throws com.lowagie.text.DocumentException, IOException {
        return VernacularPdfUtils.renderPreparedPdf(
            prepareHtmlForVernacularPdf(html, RenderOptions.LETTERHEAD_LESS_BOTTOM_MARGIN,
                PREPEND_STRING_WITH_LETTER_HEAD_WITH_LESS_BOTTOM_MARGIN, POST_STRING),
            pdfName,
            RenderOptions.LETTERHEAD_LESS_BOTTOM_MARGIN);
    }

    /**
     * Core production method.
     *
     * <p>The {@code prependString} is analysed to detect whether
     * letterhead is requested (presence of {@code background-image} in the CSS), then
     * {@link #buildPlaywrightHtml(List, RenderOptions)} prepares the document with Noto fonts
     * and language hints. Playwright applies letterhead through PDF header/footer templates.
     */
    public static File createPdfFile(String html, String pdfName, String prependString, String appendString)
        throws com.lowagie.text.DocumentException, IOException {
        RenderOptions options = prependString != null && prependString.contains("sanction_letter_head")
            ? RenderOptions.DEFAULT
            : RenderOptions.NO_LETTERHEAD;
        return VernacularPdfUtils.renderPreparedPdf(
            prepareHtmlForVernacularPdf(html, options, prependString, appendString),
            pdfName,
            options);
    }

    private static String prepareHtmlForVernacularPdf(
        String html, RenderOptions options, String prependString, String appendString) {
        return buildPlaywrightHtml(List.of(sanitizeBodyFragment(html)), options);
    }


    /**
     * Full-document sanitization retained for compatibility.
     */
    private static String sanitizeFullDocument(String html) {
        Document document = Jsoup.parse(html == null ? "" : html);
        scrubUnsafeResources(document);
        document.outputSettings().syntax(Document.OutputSettings.Syntax.xml);
        return document.outerHtml();
    }

    /**
     * Body-fragment sanitization for the strategy path.
     */
    static String sanitizeBodyFragment(String html) {
        if (html == null) return "";
        if (html.length() > MAX_HTML_LENGTH) {
            throw new IllegalArgumentException("HTML input exceeds " + MAX_HTML_LENGTH + " characters");
        }
        Document document = Jsoup.parseBodyFragment(html);
        scrubUnsafeResources(document);
        String cleaned = Jsoup.clean(document.body().html(), "", RICH_TEXT_SAFELIST,
            new Document.OutputSettings().syntax(Document.OutputSettings.Syntax.xml));
        return toXHTML(cleaned);
    }

    private static String toXHTML(String html) {
        Document document = Jsoup.parse(html == null ? "" : html);
        document.outputSettings().syntax(Document.OutputSettings.Syntax.xml);
        return document.html();
    }

    private static String toWrappedXHTML(String html) {
        Document document = Jsoup.parse(html == null ? "" : html);
        splitLargeFullWidthListRows(document);
        wrapSupportedScriptText(document.body());
        document.outputSettings().syntax(Document.OutputSettings.Syntax.xml);
        return document.html();
    }

    private static void splitLargeFullWidthListRows(Document document) {
        for (Element row : new ArrayList<>(document.select("figure.table > table > tbody > tr"))) {
            List<Element> cells = row.children().stream()
                .filter(child -> "td".equals(child.tagName()) || "th".equals(child.tagName()))
                .toList();
            if (cells.size() != 1) {
                continue;
            }

            Element cell = cells.get(0);
            if (!isFullWidthCell(cell) || cell.text().length() < 700) {
                continue;
            }

            int splitIndex = firstDirectListChildIndex(cell);
            if (splitIndex <= 0) {
                continue;
            }

            Element nextRow = new Element("tr");
            Element nextCell = new Element(cell.tagName());
            cell.attributes().forEach(attribute -> nextCell.attr(attribute.getKey(), attribute.getValue()));

            List<Node> nodesToMove = new ArrayList<>(cell.childNodes().subList(splitIndex, cell.childNodeSize()));
            for (Node node : nodesToMove) {
                nextCell.appendChild(node);
            }
            nextRow.appendChild(nextCell);
            row.after(nextRow);
        }
    }

    private static boolean isFullWidthCell(Element cell) {
        String colspan = cell.attr("colspan");
        if (colspan == null || colspan.isBlank()) {
            return false;
        }
        try {
            return Integer.parseInt(colspan.trim()) >= 2;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static int firstDirectListChildIndex(Element cell) {
        List<Node> childNodes = cell.childNodes();
        for (int i = 0; i < childNodes.size(); i++) {
            Node node = childNodes.get(i);
            if (node instanceof Element) {
                String tagName = ((Element) node).tagName();
                if ("ol".equals(tagName) || "ul".equals(tagName)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static void scrubUnsafeResources(Document document) {
        for (Element element : document.select("[src]")) {
            if (!element.attr("src").stripLeading().toLowerCase().startsWith("data:")) {
                element.removeAttr("src");
            }
        }
        for (Element link : document.select("link[href]")) {
            if (!link.attr("href").stripLeading().toLowerCase().startsWith("data:")) {
                link.removeAttr("href");
            }
        }
        for (Element element : document.getAllElements()) {
            if (element.hasAttr("style")) {
                element.attr("style", removeExternalCssUrls(element.attr("style")));
            }
        }
        for (Element style : document.select("style")) {
            style.text(removeExternalCssUrls(style.data()));
        }
    }

    private static String removeExternalCssUrls(String css) {
        String trustedLetterheadToken = "__TRUSTED_SANCTION_LETTER_HEAD_URL__";
        String protectedCss = css
            .replace("url(\"" + VernacularPdfUtils.SANCTION_LETTER_HEAD_URL + "\")", trustedLetterheadToken)
            .replace("url('" + VernacularPdfUtils.SANCTION_LETTER_HEAD_URL + "')", trustedLetterheadToken)
            .replace("url(" + VernacularPdfUtils.SANCTION_LETTER_HEAD_URL + ")", trustedLetterheadToken);
        return protectedCss
            .replaceAll("(?is)@import\\s+[^;]+;?", "")
            .replaceAll("(?is)url\\((?!\\s*['\"]?data:)[^)]+\\)", "none")
            .replace(trustedLetterheadToken, "url(\"" + VernacularPdfUtils.SANCTION_LETTER_HEAD_URL + "\")");
    }

    // =========================================================================
    // Inner classes / enums
    // =========================================================================

    /**
     * Descriptor for a font file used by compatibility font helpers.
     */
    static final class FontResource {
        /** The font file name (e.g. {@code "NotoSans-Regular.ttf"}). */
        final String fileName;
        /** The CSS font-family name (e.g. {@code "Noto Sans"}). */
        final String fontFamily;

        FontResource(String fileName, String fontFamily) {
            this.fileName   = Objects.requireNonNull(fileName,   "fileName");
            this.fontFamily = Objects.requireNonNull(fontFamily, "fontFamily");
        }

        @Override
        public String toString() {
            return "FontResource{fileName='" + fileName + "', fontFamily='" + fontFamily + "'}";
        }
    }

    /**
     * A contiguous run of text that shares the same {@link ScriptFont}.
     */
    static final class TextRun {
        /** The text content of this run. */
        final String text;
        /** The script font required by this run. */
        final ScriptFont scriptFont;

        TextRun(String text, ScriptFont scriptFont) {
            this.text       = text;
            this.scriptFont = scriptFont;
        }

        @Override
        public String toString() {
            return "TextRun{scriptFont=" + scriptFont + ", text='" + text + "'}";
        }
    }

    /**
     * Unicode-script-to-font mapping used when wrapping vernacular text in font-family spans.
     *
     * <p>{@code DEFAULT} means "use whatever the containing element's font is" (Latin / unknown).
     * {@code NEUTRAL} means punctuation or common characters that inherit from surrounding context.
     */
    public enum ScriptFont {
        /** Default / unrecognised script — no wrapping applied. */
        DEFAULT(null),
        /** Common / punctuation characters — inherit from surroundings. */
        NEUTRAL(null),
        /** Devanagari script (Hindi, Marathi, Sanskrit…). */
        DEVANAGARI("Noto Sans Devanagari"),
        /** Tamil script. */
        TAMIL("Noto Sans Tamil"),
        /** Telugu script. */
        TELUGU("Noto Sans Telugu"),
        /** Gujarati script. */
        GUJARATI("Noto Sans Gujarati"),
        /** Bengali script. */
        BENGALI("Noto Sans Bengali"),
        /** Kannada script. */
        KANNADA("Noto Sans Kannada"),
        /** Malayalam script. */
        MALAYALAM("Noto Sans Malayalam"),
        /** Gurmukhi script. */
        GURMUKHI("Noto Sans Gurmukhi"),
        /** Oriya script. */
        ORIYA("Noto Sans Oriya"),
        /** Arabic script. */
        ARABIC("Noto Sans Arabic");

        /** CSS font-family value, or {@code null} for DEFAULT/NEUTRAL. */
        public final String fontFamily;

        ScriptFont(String fontFamily) {
            this.fontFamily = fontFamily;
        }
    }
}
