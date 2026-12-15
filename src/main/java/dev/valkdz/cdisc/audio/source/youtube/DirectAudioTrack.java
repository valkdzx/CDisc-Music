package dev.valkdz.cdisc.audio.source.youtube;

import dev.valkdz.cdisc.audio.player.AudioSourceManager;
import dev.valkdz.cdisc.audio.player.AudioTrack;
import dev.valkdz.cdisc.audio.player.AudioTrackInfo;
import dev.valkdz.cdisc.audio.player.HttpAudioTrack;
import dev.valkdz.cdisc.audio.player.HttpStream;
import dev.valkdz.cdisc.audio.player.Playback;

import java.util.concurrent.Callable;

public final class DirectAudioTrack extends HttpAudioTrack {

    // A piece reaching past the preview's cut, at about a megabyte, is refused whole.
    private static final long PREVIEW_CHUNK = 256L * 1024;

    private final AudioSourceManager sourceManager;
    private final String url;
    private final String mimeType;
    private final long contentLength;
    private final Callable<String> refresh;
    private final String previewUrl;
    private final long usableAt;

    public DirectAudioTrack(AudioTrackInfo trackInfo, AudioSourceManager sourceManager, String url,
                            String mimeType, long contentLength, Callable<String> refresh) {
        this(trackInfo, sourceManager, url, mimeType, contentLength, refresh, null, 0);
    }

    DirectAudioTrack(AudioTrackInfo trackInfo, AudioSourceManager sourceManager, String url, String mimeType,
                     long contentLength, Callable<String> refresh, String previewUrl, long usableAt) {
        super(trackInfo, sourceManager, url, mimeType, contentLength, refresh, null);
        this.sourceManager = sourceManager;
        this.url = url;
        this.mimeType = mimeType;
        this.contentLength = contentLength;
        this.refresh = refresh;
        this.previewUrl = previewUrl;
        this.usableAt = usableAt;
    }

    @Override
    public void process(Playback playback) throws Exception {
        if (previewUrl == null || System.currentTimeMillis() >= usableAt) {
            super.process(playback);
            return;
        }
        HttpStream preview = new HttpStream(previewUrl, contentLength, PREVIEW_CHUNK, null);
        playback.decode(new PrerollStream(preview, stream(), usableAt), mimeType);
    }

    @Override
    protected AudioTrack makeShallowClone() {
        return new DirectAudioTrack(trackInfo, sourceManager, url, mimeType, contentLength, refresh,
                previewUrl, usableAt);
    }
}
