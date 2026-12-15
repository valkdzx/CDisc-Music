package dev.valkdz.cdisc.audio.source.youtube;

import dev.valkdz.cdisc.audio.media.MediaInput;
import dev.valkdz.cdisc.audio.player.HttpStream;

import java.io.IOException;

// The preview link serves the file's first megabyte at once, while the full link is refused
// until the pre-roll could have been watched; reading moves over to it at the same byte.
final class PrerollStream extends MediaInput {

    private final HttpStream preview;
    private final HttpStream full;
    private final long usableAt;
    private HttpStream current;

    PrerollStream(HttpStream preview, HttpStream full, long usableAt) {
        this.preview = preview;
        this.full = full;
        this.usableAt = usableAt;
        this.current = preview;
    }

    @Override
    public int read(byte[] buffer, int offset, int count) throws IOException {
        if (current == preview && System.currentTimeMillis() >= usableAt) moveOver();
        if (current == preview) {
            try {
                return preview.read(buffer, offset, count);
            } catch (IOException cut) {
                waitForFull();
                moveOver();
            }
        }
        return full.read(buffer, offset, count);
    }

    private void moveOver() throws IOException {
        long at = preview.position();
        preview.close();
        full.seek(at);
        current = full;
    }

    private void waitForFull() throws IOException {
        long left = usableAt - System.currentTimeMillis();
        if (left <= 0) return;
        try {
            Thread.sleep(left);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting out a pre-roll", e);
        }
    }

    @Override
    public long position() {
        return current.position();
    }

    @Override
    public long length() {
        return full.length();
    }

    @Override
    public boolean canSeek() {
        return full.canSeek();
    }

    @Override
    public void seek(long target) throws IOException {
        current.seek(target);
    }

    @Override
    public void close() {
        preview.close();
        full.close();
    }
}
