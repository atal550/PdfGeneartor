package org.example.utils.VernacularPdfGenerator;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

public final class InMemoryPdfRenderQueue implements PdfRenderQueue {

    private final BlockingQueue<PdfRenderTask> queue;

    public InMemoryPdfRenderQueue(int capacity) {
        this.queue = new ArrayBlockingQueue<>(capacity);
    }

    @Override
    public boolean submit(PdfRenderTask task, long acquireTimeoutMs) throws InterruptedException {
        return queue.offer(task, acquireTimeoutMs, TimeUnit.MILLISECONDS);
    }

    @Override
    public PdfRenderTask next(long waitMs) throws InterruptedException {
        return queue.poll(waitMs, TimeUnit.MILLISECONDS);
    }

    @Override
    public boolean isEmpty() {
        return queue.isEmpty();
    }

    @Override
    public void failPending(String message) {
        PdfRenderTask task;
        while ((task = queue.poll()) != null) {
            task.fail(message);
        }
    }
}
