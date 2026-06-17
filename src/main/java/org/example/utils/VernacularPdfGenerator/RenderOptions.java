package org.example.utils.VernacularPdfGenerator;

/**
 * Options controlling how a PDF is rendered via the strategy path.
 * Passed from the upper rich-text layer to the lower PDF rendering layer.
 */
public final class RenderOptions {


    static final int LETTERHEAD_TOP_MARGIN_PX = 189;
    static final int LETTERHEAD_BOTTOM_MARGIN_PX = 189;
    static final int LETTERHEAD_SIDE_MARGIN_PX = 50;
    public static final int LETTERHEAD_HEADER_TEMPLATE_HEIGHT_PX = 132;
    public static final int LETTERHEAD_FOOTER_TEMPLATE_HEIGHT_PX = 170;
    static final String PLAYWRIGHT_BODY_FONT_SIZE = "10.25pt";

    public static final RenderOptions DEFAULT =
        new RenderOptions(true, px(LETTERHEAD_TOP_MARGIN_PX), px(LETTERHEAD_BOTTOM_MARGIN_PX),
            px(LETTERHEAD_SIDE_MARGIN_PX), px(LETTERHEAD_SIDE_MARGIN_PX), PLAYWRIGHT_BODY_FONT_SIZE);

    public static final RenderOptions NO_LETTERHEAD =
        new RenderOptions(false, "18mm", "15mm", "15mm", "15mm", PLAYWRIGHT_BODY_FONT_SIZE);

    public static final RenderOptions PREVIEW =
        new RenderOptions(false, "0", "0", "0", "0", PLAYWRIGHT_BODY_FONT_SIZE);

    public static final RenderOptions LETTERHEAD_LESS_BOTTOM_MARGIN =
        new RenderOptions(true, px(LETTERHEAD_TOP_MARGIN_PX), px(LETTERHEAD_BOTTOM_MARGIN_PX),
            px(LETTERHEAD_SIDE_MARGIN_PX), px(LETTERHEAD_SIDE_MARGIN_PX), PLAYWRIGHT_BODY_FONT_SIZE);

    public final boolean addLetterhead;
    public final String topMargin;
    public final String bottomMargin;
    public final String leftMargin;
    public final String rightMargin;
    public final String bodyFontSize;

    private RenderOptions(boolean addLetterhead, String topMargin,
        String bottomMargin, String leftMargin, String rightMargin, String bodyFontSize) {
        this.addLetterhead = addLetterhead;
        this.topMargin     = requireMargin(topMargin, "topMargin");
        this.bottomMargin  = requireMargin(bottomMargin, "bottomMargin");
        this.leftMargin    = requireMargin(leftMargin, "leftMargin");
        this.rightMargin   = requireMargin(rightMargin, "rightMargin");
        this.bodyFontSize  = requireMargin(bodyFontSize, "bodyFontSize");
    }

    public static RenderOptions letterheadWithBottomMargin(int bottomMarginInPx) {
        if (bottomMarginInPx < 0) {
            throw new IllegalArgumentException("bottomMarginInPx must be >= 0");
        }
        return new RenderOptions(true, px(LETTERHEAD_TOP_MARGIN_PX), px(bottomMarginInPx),
            px(LETTERHEAD_SIDE_MARGIN_PX), px(LETTERHEAD_SIDE_MARGIN_PX), PLAYWRIGHT_BODY_FONT_SIZE);
    }

    static String px(int value) {
        return value + "px";
    }

    private static String requireMargin(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
