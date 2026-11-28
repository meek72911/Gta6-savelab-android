package dev.savelab.android;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

final class TransferOperation {
    private final Set<Closeable> open = new LinkedHashSet<>();
    private volatile boolean canceled;
    private Thread thread;

    synchronized void begin() throws IOException {
        check();
        thread = Thread.currentThread();
    }

    synchronized void end() {
        thread = null;
    }

    synchronized Registration watch(Closeable resource) throws IOException {
        if (canceled) {
            resource.close();
            check();
        }
        open.add(resource);
        return new Registration(resource);
    }

    boolean isCanceled() {
        return canceled;
    }

    void check() throws IOException {
        if (canceled) {
            throw new IOException("Transfer canceled.");
        }
    }

    void cancel() {
        ArrayList<Closeable> resources;
        synchronized (this) {
            canceled = true;
            if (thread != null) {
                thread.interrupt();
            }
            resources = new ArrayList<>(open);
            open.clear();
        }
        for (Closeable resource : resources) {
            try {
                resource.close();
            } catch (IOException ignored) { }
        }
    }

    final class Registration implements AutoCloseable {
        private final Closeable resource;

        Registration(Closeable resource) {
            this.resource = resource;
        }

        @Override public void close() {
            synchronized (TransferOperation.this) {
                open.remove(resource);
            }
        }
    }
}
