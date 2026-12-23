package rikka.shizuku.server;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** One bounded execFast request. Never queue work on a Binder thread. */
final class CommandCapture implements AutoCloseable {
    static final int MAX_CONCURRENT = 4;
    private static final Semaphore SLOTS = new Semaphore(MAX_CONCURRENT);

    final Process process;
    final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    final ByteArrayOutputStream stderr = new ByteArrayOutputStream();

    private final CountDownLatch readers = new CountDownLatch(2);
    private final AtomicInteger owners = new AtomicInteger(1);
    private final int limit;
    private boolean closed;

    private CommandCapture(Process process, int limit) {
        this.process = process;
        this.limit = limit;
    }

    static CommandCapture start(String[] cmd, String[] env, File dir, int limit) throws IOException {
        if (!SLOTS.tryAcquire()) {
            throw new IllegalStateException("Too many concurrent execFast requests");
        }
        CommandCapture capture;
        try {
            capture = new CommandCapture(Runtime.getRuntime().exec(cmd, env, dir), limit);
        } catch (IOException | RuntimeException | Error e) {
            SLOTS.release();
            throw e;
        }
        try {
            capture.process.getOutputStream().close();
            capture.startReader(capture.process.getInputStream(), capture.stdout, "shevery-exec-out");
            capture.startReader(capture.process.getErrorStream(), capture.stderr, "shevery-exec-err");
            return capture;
        } catch (IOException | RuntimeException | Error e) {
            capture.close();
            throw e;
        }
    }

    private void startReader(InputStream stream, ByteArrayOutputStream output, String name) {
        Thread thread = new Thread(() -> {
            try (InputStream in = stream) {
                byte[] buf = new byte[8192];
                int remaining = limit;
                int n;
                while ((n = in.read(buf)) != -1) {
                    // Closing at the limit breaks the writer's pipe and can change its exit code.
                    if (remaining > 0) {
                        int keep = Math.min(n, remaining);
                        output.write(buf, 0, keep);
                        remaining -= keep;
                    }
                }
            } catch (IOException ignored) {
                // Timeout and cancellation close both streams.
            } finally {
                releaseOwner();
                readers.countDown();
            }
        }, name);
        thread.setDaemon(true);
        owners.incrementAndGet();
        try {
            thread.start();
        } catch (RuntimeException | Error e) {
            releaseOwner();
            throw e;
        }
    }

    boolean waitForLegacy(long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (true) {
            try {
                process.exitValue();
                return true;
            } catch (IllegalThreadStateException running) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) return false;
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(25)));
            }
        }
    }

    void awaitOutput() throws InterruptedException {
        // Descendants may inherit the pipes even after the command exits.
        readers.await(1, TimeUnit.SECONDS);
    }

    private void releaseOwner() {
        // A blocked reader must still count against the limit after the IPC reply.
        if (owners.decrementAndGet() == 0) SLOTS.release();
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        try {
            process.exitValue();
        } catch (IllegalThreadStateException running) {
            process.destroy();
        } finally {
            closePipe(process.getInputStream());
            closePipe(process.getErrorStream());
            releaseOwner();
        }
    }

    private static void closePipe(InputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
        }
    }
}
