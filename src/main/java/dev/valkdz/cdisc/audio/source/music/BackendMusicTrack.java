package dev.valkdz.cdisc.audio.source.music;

import dev.valkdz.cdisc.audio.player.AudioSourceManager;
import dev.valkdz.cdisc.audio.player.AudioTrack;
import dev.valkdz.cdisc.audio.player.AudioTrackInfo;
import dev.valkdz.cdisc.audio.player.HttpAudioTrack;
import dev.valkdz.cdisc.audio.player.HttpStream;
import dev.valkdz.cdisc.audio.player.Playback;
import dev.valkdz.cdisc.audio.source.hls.HlsVodAudioTrack;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;

public final class BackendMusicTrack extends AudioTrack {

    private static final long FRESH_MS = 5 * 60 * 1000L;
    private static final Duration DIRECT_ANSWER = Duration.ofSeconds(4);

    private final BackendMusicSourceManager sourceManager;
    private final BackendMusicSourceManager.Stream stream;
    private final String proxyUrl;
    private final long resolvedAt;

    BackendMusicTrack(AudioTrackInfo trackInfo, BackendMusicSourceManager sourceManager,
                      BackendMusicSourceManager.Stream stream, String proxyUrl) {
        this(trackInfo, sourceManager, stream, proxyUrl, System.currentTimeMillis());
    }

    private BackendMusicTrack(AudioTrackInfo trackInfo, BackendMusicSourceManager sourceManager,
                              BackendMusicSourceManager.Stream stream, String proxyUrl, long resolvedAt) {
        super(trackInfo);
        this.sourceManager = sourceManager;
        this.stream = stream;
        this.proxyUrl = proxyUrl;
        this.resolvedAt = resolvedAt;
    }

    @Override
    public void process(Playback playback) throws Exception {
        if (proxyUrl != null && sourceManager.directBlocked() && playProxied(playback)) return;
        BackendMusicSourceManager.Stream fresh = freshStream();

        if (fresh.hls()) {
            new HlsVodAudioTrack(trackInfo, sourceManager, fresh.url(), fresh.mimeType()).process(playback);
            return;
        }
        String proxy = fresh.proxyUrl();
        if (proxy == null) {
            new HttpAudioTrack(trackInfo, sourceManager, fresh.url(), fresh.mimeType()).process(playback);
            return;
        }
        if (sourceManager.directBlocked()) {
            playback.decode(new HttpStream(proxy, -1), fresh.mimeType());
            return;
        }

        // Some hosts are reset by the service's CDN, or never answered, so the link is opened
        // before decoding and given only seconds: the proxy is there either way.
        HttpStream direct = playback.register(new HttpStream(fresh.url(), -1).firstAnswerWithin(DIRECT_ANSWER));
        try {
            direct.contentType();
        } catch (IOException e) {
            if (playback.stopped()) throw e;
            direct.close();
            sourceManager.blockDirect(e);
            playback.decode(new HttpStream(proxy, -1), fresh.mimeType());
            return;
        }
        playback.decode(direct, fresh.mimeType());
    }

    // The proxy link never expires, so a search result or a queued track needs no lookup first. An HLS
    // track is answered with a redirect to its playlist, which only the lookup can play.
    private boolean playProxied(Playback playback) throws Exception {
        HttpStream proxied = playback.register(new HttpStream(proxyUrl, -1));
        String type;
        try {
            type = proxied.contentType();
        } catch (IOException e) {
            if (playback.stopped()) throw e;
            proxied.close();
            return false;
        }
        if (type != null && type.toLowerCase(java.util.Locale.ROOT).contains("mpegurl")) {
            proxied.close();
            return false;
        }
        playback.decode(proxied, type);
        return true;
    }

    // Both services sign their stream links with an expiry, so a queued or repeated track asks again.
    private BackendMusicSourceManager.Stream freshStream() {
        if (stream != null && System.currentTimeMillis() - resolvedAt <= FRESH_MS) return stream;
        return sourceManager.resolve(trackInfo.uri);
    }

    public record Download(String url, String mimeType, InputStream hls) {}

    public Download openForDownload() throws IOException {
        BackendMusicSourceManager.Stream fresh = freshStream();
        if (fresh.hls()) return new Download(null, "audio/mpeg", HlsVodAudioTrack.openWhole(fresh.url()));
        boolean viaProxy = fresh.proxyUrl() != null && sourceManager.directBlocked();
        return new Download(viaProxy ? fresh.proxyUrl() : fresh.url(), fresh.mimeType(), null);
    }

    @Override
    public AudioSourceManager getSourceManager() {
        return sourceManager;
    }

    @Override
    protected AudioTrack makeShallowClone() {
        return new BackendMusicTrack(trackInfo, sourceManager, stream, proxyUrl, resolvedAt);
    }
}
