package dev.valkdz.cdisc.audio.player;

import dev.valkdz.cdisc.audio.media.MediaInput;

import java.io.IOException;

public final class PreloadingInput extends MediaInput {

    private static final int STEP = 64 * 1024;
    private static final long WAIT_AHEAD = 512L * 1024;
    private static final long WAIT_SLICE_MS = 50L;

    private static volatile long limitBytes;

    private final MediaInput source;
    private final long length;
    private final Object sourceLock = new Object();
    private final Object progress = new Object();
    private volatile byte[] cache;
    private volatile int filled;
    private volatile boolean loading = true;
    private volatile boolean closed;
    private long position;

    private PreloadingInput(MediaInput source, int capacity, long length) {
        this.source = source;
        this.length = length;
        this.cache = new byte[capacity];
        Thread.ofVirtual().name("cdisc-preload").start(this::load);
    }

    public static void setLimitBytes(long bytes) {
        limitBytes = Math.max(0, bytes);
    }

    public static MediaInput wrap(MediaInput input) {
        long limit = limitBytes;
        if (limit <= 0 || input instanceof PreloadingInput || !input.canSeek()) return input;
        long length = input.length();
        if (length <= 0 || input.position() != 0) return input;
        return new PreloadingInput(input, (int) Math.min(Math.min(limit, length), Integer.MAX_VALUE - 8), length);
    }

    // The source is shared with the reader, which may pull it elsewhere between steps.
    private void load() {
        try {
            while (!closed) {
                byte[] target = cache;
                if (target == null || filled >= target.length) break;
                int taken;
                synchronized (sourceLock) {
                    if (closed) break;
                    if (source.position() != filled) source.seek(filled);
                    taken = source.read(target, filled, Math.min(STEP, target.length - filled));
                }
                if (taken < 0) break;
                filled += taken;
                synchronized (progress) {
                    progress.notifyAll();
                }
            }
        } catch (IOException | RuntimeException ignored) {
        } finally {
            loading = false;
            synchronized (progress) {
                progress.notifyAll();
            }
        }
    }

    @Override
    public int read(byte[] buffer, int offset, int count) throws IOException {
        if (count == 0) return 0;
        if (closed) throw new IOException("The stream was closed");
        if (position >= length) return -1;

        byte[] held = cache;
        if (held != null && position < held.length && awaitCached(held.length)) {
            int taken = (int) Math.min(count, filled - position);
            System.arraycopy(held, (int) position, buffer, offset, taken);
            position += taken;
            return taken;
        }
        synchronized (sourceLock) {
            if (source.position() != position) source.seek(position);
            int taken = source.read(buffer, offset, count);
            if (taken > 0) position += taken;
            return taken;
        }
    }

    private boolean awaitCached(int capacity) throws IOException {
        synchronized (progress) {
            while (filled <= position) {
                if (!loading || position - filled > WAIT_AHEAD || position >= capacity) return false;
                try {
                    progress.wait(WAIT_SLICE_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while waiting for the preload", e);
                }
                if (closed) throw new IOException("The stream was closed");
            }
        }
        return true;
    }

    @Override
    public long skip(long count) {
        long taken = Math.max(0, Math.min(count, length - position));
        position += taken;
        return taken;
    }

    @Override
    public long position() {
        return position;
    }

    @Override
    public long length() {
        return length;
    }

    @Override
    public boolean canSeek() {
        return true;
    }

    @Override
    public void seek(long target) {
        position = Math.max(0, Math.min(target, length));
    }

    @Override
    public void close() throws IOException {
        closed = true;
        cache = null;
        source.close();
        synchronized (progress) {
            progress.notifyAll();
        }
    }
}
