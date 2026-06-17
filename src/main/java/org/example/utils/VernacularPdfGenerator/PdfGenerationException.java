package org.example.utils.VernacularPdfGenerator;

import java.io.IOException;

public final class PdfGenerationException extends IOException {

    public PdfGenerationException(String message) {
        super(message);
    }

    public PdfGenerationException(String message, Throwable cause) {
        super(message, cause);
    }
}
