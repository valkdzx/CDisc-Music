package dev.valkdz.cdisc.audio.source.youtube;

import dev.valkdz.cdisc.audio.player.AudioSourceManager;
import dev.valkdz.cdisc.audio.player.AudioTrack;
import dev.valkdz.cdisc.audio.player.AudioTrackInfo;
import dev.valkdz.cdisc.audio.player.HttpAudioTrack;
import dev.valkdz.cdisc.util.Json;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class CustomYoutubeApiResolver {

    private static final Logger LOGGER = Logger.getLogger("CDisc");
    private static final AudioSourceManager SOURCE = AudioSourceManager.named("http");

    private static final Pattern VIDEO_ID_IN_URL = Pattern.compile(
            "(?:v=|youtu\\.be/|/embed/|/shorts/)([A-Za-z0-9_-]{11})");
    private static final Pattern BARE_VIDEO_ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    private static final Pattern OWN_STREAM_ID = Pattern.compile("/audio/([A-Za-z0-9_-]{11})");

    private final String baseUrl;
    private final HttpClient http;
    private final HttpClient noRedirects;
    private final boolean proxy;

    private volatile Consumer<Info> observer;

    private final ExecutorService ioExecutor = idleExiting(4, "cdisc-api-resolver-io");

    // Separate from ioExecutor: a container probe blocks there, and the client still
    // needs a thread of its own to hand the response over.
    private final ExecutorService httpExecutor = idleExiting(2, "cdisc-api-resolver-http");

    // A reload builds a new resolver and drops the old one unclosed, so idle threads must end themselves.
    private static ExecutorService idleExiting(int threads, String name) {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(threads, threads, 60, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), r -> {
                    Thread t = new Thread(r, name);
                    t.setDaemon(true);
                    return t;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    public CustomYoutubeApiResolver(String baseUrl, boolean proxy) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.proxy = proxy;
        this.http = dev.valkdz.cdisc.util.NetProxy.apply(HttpClient.newBuilder())
                .connectTimeout(Duration.ofSeconds(4))
                .executor(httpExecutor)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.noRedirects = dev.valkdz.cdisc.util.NetProxy.apply(HttpClient.newBuilder())
                .connectTimeout(Duration.ofSeconds(4))
                .executor(httpExecutor)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public record Info(String videoId, String title, String author, String contentType,
                       long lengthMs, String watchUrl, String artworkUrl, boolean live,
                       boolean playable, String reason, Set<String> countries) {

        public Boolean allowedIn(String region) {
            if (region == null || countries == null || countries.isEmpty()) return null;
            return countries.contains(region.toUpperCase(Locale.ROOT));
        }
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void shutdown() {
        ioExecutor.shutdownNow();
        httpExecutor.shutdownNow();
    }

    public String streamUrlFor(String videoId) {
        return baseUrl + "/audio/" + videoId + (proxy ? "?proxy=true" : "?redirect=true");
    }

    public String proxyStreamUrlFor(String videoId) {
        return baseUrl + "/audio/" + videoId + "?proxy=true";
    }

    public String extractIdFromOwnStreamUrl(String url) {
        if (url == null || !url.startsWith(baseUrl)) return null;
        Matcher m = OWN_STREAM_ID.matcher(url);
        return m.find() ? m.group(1) : null;
    }

    public void setObserver(Consumer<Info> observer) {
        this.observer = observer;
    }

    public record Hit(String videoId, String title, String author, long lengthMs) {}

    public CompletableFuture<List<Hit>> searchAsync(String query, int limit) {
        return getJson("/search?q=" + URLEncoder.encode(query, StandardCharsets.UTF_8)
                + "&limit=" + limit)
                .thenApply(json -> {
                    List<Hit> hits = new ArrayList<>();
                    if (json == null) return hits;

                    for (Json found : json.get("results").values()) {
                        String videoId = found.get("id").text();
                        if (videoId == null) continue;

                        hits.add(new Hit(videoId,
                                found.get("title").text(),
                                found.get("channel").text(),
                                found.get("duration").asLong(0) * 1000L));
                    }
                    return hits;
                })
                .exceptionally(e -> {
                    LOGGER.log(Level.WARNING, "[CDisc] custom-api search failed for " + query, e);
                    return List.of();
                });
    }

    public CompletableFuture<Info> infoAsync(String videoId) {
        return getJson("/get-info/" + videoId)
                .thenApply(json -> {
                    if (json == null) return null;
                    Info info = parseInfo(videoId, json);
                    Consumer<Info> watcher = observer;
                    if (watcher != null) watcher.accept(info);
                    return info;
                })
                .exceptionally(e -> {
                    LOGGER.log(Level.WARNING, "[CDisc] custom-api get-info failed for "
                            + videoId, e);
                    return null;
                });
    }

    public AudioTrack resolve(String identifier) {
        try {
            return resolveAsync(identifier).join();
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "[CDisc] custom-api resolve failed for " + identifier, e);
            return null;
        }
    }

    public CompletableFuture<AudioTrack> resolveAsync(String identifier) {
        return videoIdAsync(identifier).thenCompose(videoId -> {
            if (videoId == null) return CompletableFuture.completedFuture(null);

            CompletableFuture<Info> info = infoAsync(videoId);
            CompletableFuture<String> location = locationAsync(streamUrlFor(videoId));

            return info.thenCombineAsync(location,
                    (read, target) -> trackFor(videoId, read, target), ioExecutor);
        });
    }

    public AudioTrack trackFor(String videoId, Info info) {
        return trackFor(videoId, info, locationAsync(streamUrlFor(videoId)).join());
    }

    public AudioTrack trackFor(String videoId, Info info, String location) {
        String streamUrl = location != null ? location : streamUrlFor(videoId);
        return new HttpAudioTrack(trackInfo(videoId, streamUrl, info), SOURCE, streamUrl,
                info == null ? null : info.contentType());
    }

    // The stream URL 302s to googlevideo, whose address carries the length that bounded range
    // reads need, so the target has to be known before the track is built.
    private CompletableFuture<String> locationAsync(String streamUrl) {
        if (proxy) return CompletableFuture.completedFuture(streamUrl);

        URI target = URI.create(streamUrl);
        HttpRequest request = dev.valkdz.cdisc.audio.player.BackendKeys.apply(HttpRequest.newBuilder(target), target)
                .timeout(Duration.ofSeconds(6))
                .method("HEAD", HttpRequest.BodyPublishers.noBody())
                .build();

        return noRedirects.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                .thenApply(response -> response.statusCode() / 100 == 3
                        ? response.headers().firstValue("location").orElse(null)
                        : (response.statusCode() == 200 ? streamUrl : null))
                .exceptionally(ignored -> null);
    }

    private AudioTrackInfo trackInfo(String videoId, String streamUrl, Info info) {
        boolean live = info != null && info.live();
        long length = info == null || info.lengthMs() <= 0 || live
                ? AudioTrackInfo.UNKNOWN_LENGTH : info.lengthMs();

        return new AudioTrackInfo(
                info != null && info.title() != null ? info.title() : "Unknown",
                info != null && info.author() != null ? info.author() : "Unknown",
                length,
                streamUrl,
                live,
                info != null && info.watchUrl() != null
                        ? info.watchUrl() : "https://www.youtube.com/watch?v=" + videoId,
                info == null ? null : info.artworkUrl(),
                null);
    }

    private static Info parseInfo(String videoId, Json json) {
        Json audio = json.get("audio");
        String contentType = audio.get("content_type").text();
        if (contentType == null) contentType = json.get("content_type").text();

        Json playability = json.get("playability");
        String status = playability.get("status").text();

        Set<String> countries = new HashSet<>();
        for (Json country : json.get("available_countries").values()) {
            String code = country.text();
            if (code != null) countries.add(code.toUpperCase(Locale.ROOT));
        }

        return new Info(
                videoId,
                json.get("title").text(),
                json.get("author").text(),
                contentType,
                json.get("length_seconds").asLong(0) * 1000L,
                json.get("watch_url").text(),
                json.get("thumbnail_url").text(),
                json.get("is_live").asBoolean(false),
                status == null || "OK".equals(status),
                playability.get("reason").text(),
                countries);
    }

    public String extractVideoId(String identifier) {
        Matcher m = VIDEO_ID_IN_URL.matcher(identifier);
        if (m.find()) return m.group(1);

        return BARE_VIDEO_ID.matcher(identifier).matches() ? identifier : null;
    }

    private CompletableFuture<String> videoIdAsync(String identifier) {
        if (!identifier.startsWith("ytsearch:")) {
            return CompletableFuture.completedFuture(extractVideoId(identifier));
        }

        String query = identifier.substring("ytsearch:".length());
        return getJson("/search?q=" + URLEncoder.encode(query, StandardCharsets.UTF_8) + "&limit=1")
                .thenApply(search -> {
                    if (search == null) return null;
                    List<Json> results = search.get("results").values();
                    return results.isEmpty() ? null : results.get(0).get("id").text();
                });
    }

    private CompletableFuture<Json> getJson(String path) {
        URI target = URI.create(baseUrl + path);
        HttpRequest request = dev.valkdz.cdisc.audio.player.BackendKeys.apply(HttpRequest.newBuilder(target), target)
                .timeout(Duration.ofSeconds(6))
                .GET()
                .build();

        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenApply(response -> {
                    if (response.statusCode() != 200) return null;
                    try {
                        return Json.parse(response.body());
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
    }
}
