package org.example.utils.VernacularPdfGenerator;

public interface PdfRenderQueue {

    /**
     * Submit a render task, blocking up to {@code acquireTimeoutMs} when the queue is full.
     *
     * @return {@code true} when accepted, {@code false} when capacity was not available in time
     */
    boolean submit(PdfRenderTask task, long acquireTimeoutMs) throws InterruptedException;

    /**
     * Return the next task for a worker, or {@code null} when no task is available within
     * {@code waitMs}. Worker threads call this repeatedly while the pool is alive.
     */
    PdfRenderTask next(long waitMs) throws InterruptedException;

    boolean isEmpty();

    /** Fail all currently queued but not-yet-running tasks. */
    void failPending(String message);
}
