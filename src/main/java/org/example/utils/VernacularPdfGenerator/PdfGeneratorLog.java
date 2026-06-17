package org.example.utils.VernacularPdfGenerator;

final class PdfGeneratorLog {

    static final String MARKER = "PDF_GENERATOR";

    private PdfGeneratorLog() {}

    static String message(String message) {
        return MARKER + " " + message;
    }
}
