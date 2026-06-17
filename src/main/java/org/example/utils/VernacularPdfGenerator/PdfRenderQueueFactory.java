package org.example.utils.VernacularPdfGenerator;

@FunctionalInterface
public interface PdfRenderQueueFactory {
    /**
     * Creates a queue for one Playwright worker pool.
     *
     * @param capacity recommended bounded capacity for the implementation
     */
    PdfRenderQueue create(int capacity);
}
