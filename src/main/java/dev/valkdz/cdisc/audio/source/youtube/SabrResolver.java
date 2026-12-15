package dev.valkdz.cdisc.audio.source.youtube;

import dev.valkdz.cdisc.audio.player.AudioSourceManager;
import dev.valkdz.cdisc.audio.player.AudioTrack;
import dev.valkdz.cdisc.audio.player.AudioTrackInfo;
import dev.valkdz.cdisc.audio.player.Http;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SabrResolver {

    private static final Pattern VIDEO_ID = Pattern.compile(
            "(?:youtube\\.com/(?:watch\\?(?:.*&)?v=|shorts/|embed/|live/)|youtu\\.be/)([A-Za-z0-9_-]{11})");

    private static final Pattern BARE_ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");

    private final HttpClient http;
    private final boolean sabr;
    public static final String VISION_SOURCE = "youtube-visionos";
    public static final String EMBEDDED_SOURCE = "youtube-embedded";
    public static final String ACCOUNT_SOURCE = "youtube-account";

    private static final int SESSION_ATTEMPTS = 3;

    public enum Plan {
        VISION_THEN_EMBED("visionos"), VISION_ONLY("visionos-only"), EMBED_ONLY("embedded"), ACCOUNT("oauth");

        private final String key;

        Plan(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }

        public static Plan of(String key) {
            for (Plan plan : values()) {
                if (plan.key.equals(key)) return plan;
            }
            return null;
        }
    }

    private final Map<String, Plan> plans = new ConcurrentHashMap<>();

    private final SabrSourceManager sourceManager = new SabrSourceManager();
    private final SabrSourceManager visionSource = new SabrSourceManager(VISION_SOURCE);
    private final SabrSourceManager embeddedSource = new SabrSourceManager(EMBEDDED_SOURCE);
    private final SabrSourceManager accountSource = new SabrSourceManager(ACCOUNT_SOURCE);
    private final YoutubeCipher ownCipher;
    private final EmbeddedPlayer embedded;
    private final Supplier<InnerTubePlayer.ClientIdentity> identity;
    private final YoutubeAccount account;

    private final RemoteCipher remoteCipher;

    private static final long VISITOR_DATA_TTL_MS = 60 * 60 * 1000L;
    private static final long VISITOR_RENEW_AHEAD_MS = 5 * 60 * 1000L;
    private final java.util.concurrent.atomic.AtomicBoolean renewing =
            new java.util.concurrent.atomic.AtomicBoolean();

    private String mintedVisitorData;
    private long mintedVisitorDataUntil;
    private volatile String verifiedVisitor;
    private static final long ACCOUNT_FIRST_MS = 10 * 60 * 1000L;
    private static final long AD_WAIT_CAP_MS = 30_000L;
    private static final long AD_WAIT_MARGIN_MS = 1_000L;
    private volatile long accountFirstUntil;
    private volatile String accountProblem;
    private volatile String region;

    public SabrResolver(Supplier<InnerTubePlayer.ClientIdentity> identity, String remoteCipherUrl,
                        String remoteCipherPassword, boolean sabr, YoutubeAccount account) {
        this.identity = identity;
        this.sabr = sabr;
        this.account = account;
        this.remoteCipher = isBlank(remoteCipherUrl) ? null : new RemoteCipher(remoteCipherUrl, remoteCipherPassword);
        this.http = dev.valkdz.cdisc.util.NetProxy.apply(HttpClient.newBuilder())
                .connectTimeout(Duration.ofSeconds(10))

                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpClient pages = dev.valkdz.cdisc.util.NetProxy.apply(HttpClient.newBuilder())
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.ownCipher = new YoutubeCipher(pages);
        this.embedded = new EmbeddedPlayer(pages, ownCipher);
    }

    public static String videoIdOf(String identifier) {
        if (identifier == null) return null;
        if (BARE_ID.matcher(identifier).matches()) return identifier;

        Matcher matcher = VIDEO_ID.matcher(identifier);
        return matcher.find() ? matcher.group(1) : null;
    }

    public AudioTrack resolve(String identifier, String discTitle, String discAuthor)
            throws IOException {
        return resolve(identifier, discTitle, discAuthor, false);
    }

    public AudioTrack resolve(String identifier, String discTitle, String discAuthor,
                              boolean namesWin) throws IOException {
        return resolve(identifier, discTitle, discAuthor, namesWin, null);
    }

    public String planOf(String videoId) {
        Plan plan = videoId == null ? null : plans.get(videoId);
        return plan == null ? null : plan.key();
    }

    public AudioTrack resolve(String identifier, String discTitle, String discAuthor,
                              boolean namesWin, String planKey) throws IOException {
        String videoId = videoIdOf(identifier);
        if (videoId == null) return null;

        Plan plan = Plan.of(planKey);
        boolean accountTried = (plan == Plan.ACCOUNT || System.currentTimeMillis() < accountFirstUntil)
                && accountUsable();
        if (accountTried) {
            CompletableFuture<InnerTubePlayer.PlayerResponse> names = isBlank(discTitle) || isBlank(discAuthor)
                    ? CompletableFuture.supplyAsync(() -> visionAnswer(videoId)) : null;
            AudioTrack viaAccount = resolveAccount(videoId, discTitle, discAuthor, namesWin,
                    plan != Plan.ACCOUNT, names);
            if (viaAccount != null) return viaAccount;
        }
        if (plan == Plan.EMBED_ONLY) {
            AudioTrack fromEmbed = resolveEmbedded(videoId, discTitle, discAuthor, namesWin);
            if (fromEmbed != null) plans.put(videoId, Plan.EMBED_ONLY);
            return fromEmbed;
        }

        PlaybackRefused refused = null;
        AudioTrack direct;
        try {
            direct = resolveDirect(videoId, discTitle, discAuthor, namesWin);
        } catch (PlaybackRefused e) {
            refused = e;
            direct = null;
        }

        if (direct != null) return direct;

        // A bot check is aimed at this server's address, and a signed-in request is let through it.
        if (!accountTried && refused != null && (refused.needsAccount() || refused.botCheck()) && accountUsable()) {
            AudioTrack viaAccount = resolveAccount(videoId, pick(discTitle, refused.title(), null),
                    pick(discAuthor, refused.author(), null), namesWin, true, null);
            // A bot check refuses every video from this address, so the next ones skip VISIONOS for a while.
            if (viaAccount != null && refused.botCheck()) {
                accountFirstUntil = System.currentTimeMillis() + ACCOUNT_FIRST_MS;
            }
            if (viaAccount != null) return viaAccount;
        }

        if (plan != Plan.VISION_ONLY && (refused == null || !refused.regional())) {
            try {
                AudioTrack fromEmbed = resolveEmbedded(videoId, discTitle, discAuthor, namesWin);
                if (fromEmbed != null) {
                    plans.put(videoId, refused != null ? Plan.EMBED_ONLY : Plan.VISION_THEN_EMBED);
                    return fromEmbed;
                }
            } catch (PlaybackRefused e) {
                if (refused == null) refused = e;
            } catch (Exception ignored) {
            }
        }

        if (!sabr) {
            if (refused != null) throw refused;
            return null;
        }

        InnerTubePlayer.PlayerResponse response = new InnerTubePlayer(http, identity.get()).fetch(videoId);

        if (!response.isPlayable()) {
            // The WEB client can be refused where VISIONOS was not, so the earlier
            // verdict is the one worth reporting when it carried a reason.
            throw refused != null && refused.regional()
                    ? refused : new PlaybackRefused(videoId, response);
        }

        if (response.live()) {
            return liveTrack(videoId, response, identity, sourceManager, discTitle, discAuthor, namesWin);
        }

        if (isBlank(response.serverAbrStreamingUrl()) || response.ustreamerConfig() == null) {
            return null;
        }

        Optional<InnerTubePlayer.AudioFormat> best = response.bestAudio();
        if (best.isEmpty()) return null;

        InnerTubePlayer.AudioFormat format = best.get();
        long durationMs = response.durationMs() > 0 ? response.durationMs() : format.durationMs();

        AudioTrackInfo info = trackInfo(videoId, response, discTitle, discAuthor,
                durationMs, namesWin);

        return new SabrAudioTrack(info, sourceManager, format.mimeType(),
                opener(response, format, durationMs));
    }

    private AudioTrack resolveDirect(String videoId, String discTitle, String discAuthor,
                                     boolean namesWin) throws PlaybackRefused {
        for (int attempt = 0; attempt < SESSION_ATTEMPTS; attempt++) {
            InnerTubePlayer.PlayerResponse response;
            String visitor;
            try {
                visitor = visitorData();
                response = new InnerTubePlayer(
                        http, InnerTubePlayer.ClientIdentity.visionOs(visitor)).fetch(videoId);
            } catch (Exception e) {
                return null;
            }

            if (!response.isPlayable()) throw new PlaybackRefused(videoId, response);

            try {
                if (response.live()) {
                    plans.put(videoId, Plan.VISION_ONLY);
                    return liveTrack(videoId, response, this::visionIdentity, visionSource,
                            discTitle, discAuthor, namesWin);
                }

                Optional<InnerTubePlayer.AudioFormat> best = response.bestAudio();
                if (best.isEmpty() || !best.get().hasDirectUrl()) return null;

                InnerTubePlayer.AudioFormat format = best.get();
                String url = descramble(format.directUrl(), format);

                // Some visitor sessions get links googlevideo refuses past the first bytes; the
                // fault is the session's, so one request for the middle clears it for every video.
                boolean verified = visitor != null && visitor.equals(verifiedVisitor);
                if (!verified && !servesMiddle(url, format.contentLength())) {
                    forgetVisitor();
                    continue;
                }
                if (visitor != null) verifiedVisitor = visitor;

                plans.put(videoId, response.playableInEmbed() ? Plan.VISION_THEN_EMBED : Plan.VISION_ONLY);
                long durationMs = response.durationMs() > 0 ? response.durationMs() : format.durationMs();
                return new DirectAudioTrack(
                        trackInfo(videoId, response, discTitle, discAuthor, durationMs, namesWin),
                        visionSource, url, format.mimeType(), format.contentLength(),
                        () -> freshVisionUrl(videoId, format.itag()));
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    private String freshVisionUrl(String videoId, int itag) throws IOException {
        forgetVisitor();
        InnerTubePlayer.PlayerResponse response = new InnerTubePlayer(
                http, InnerTubePlayer.ClientIdentity.visionOs(visitorDataOrNull())).fetch(videoId);

        for (InnerTubePlayer.AudioFormat format : response.audioFormats()) {
            if (format.itag() == itag && format.hasDirectUrl()) {
                return descramble(format.directUrl(), format);
            }
        }
        throw new IOException("YouTube no longer offers format " + itag + " of " + videoId);
    }

    private AudioTrack resolveEmbedded(String videoId, String discTitle, String discAuthor,
                                       boolean namesWin) throws IOException {
        EmbeddedPlayer.Answer answer = embedded.fetch(videoId);
        InnerTubePlayer.PlayerResponse response = answer.response();

        if (!response.isPlayable()) throw new PlaybackRefused(videoId, response);
        if (response.live()) return null;

        Optional<InnerTubePlayer.AudioFormat> best = bestLinked(answer);
        if (best.isEmpty()) return null;

        InnerTubePlayer.AudioFormat format = best.get();
        String url = answer.urlOf(format, ownCipher);
        if (url == null || !servesMiddle(url, format.contentLength())) return null;

        long durationMs = response.durationMs() > 0 ? response.durationMs() : format.durationMs();
        return new DirectAudioTrack(
                trackInfo(videoId, response, discTitle, discAuthor, durationMs, namesWin),
                embeddedSource, url, format.mimeType(), format.contentLength(),
                () -> freshEmbeddedUrl(videoId, format.itag()));
    }

    private String freshEmbeddedUrl(String videoId, int itag) throws IOException {
        EmbeddedPlayer.Answer answer = embedded.fetch(videoId);

        for (InnerTubePlayer.AudioFormat format : answer.response().audioFormats()) {
            if (format.itag() != itag) continue;
            String url = answer.urlOf(format, ownCipher);
            if (url != null) return url;
        }
        throw new IOException("the embedded player no longer offers format " + itag + " of " + videoId);
    }

    private static Optional<InnerTubePlayer.AudioFormat> bestLinked(EmbeddedPlayer.Answer answer) {
        return answer.response().audioFormats().stream()
                .filter(format -> format.hasDirectUrl() || answer.ciphers().containsKey(format.itag()))
                .max(Comparator.comparing(InnerTubePlayer.AudioFormat::mainTrack)
                        .thenComparing(InnerTubePlayer.AudioFormat::isOpus)
                        .thenComparingInt(InnerTubePlayer.AudioFormat::bitrate));
    }

    private boolean accountUsable() {
        return account != null && account.usable();
    }

    private record AccountAnswer(EmbeddedPlayer.Answer answer, long usableAt, EmbeddedPlayer.Answer preview) {
    }

    // Asked twice at once, the second time as a preview: its links serve the same file's
    // first megabyte straight away, which plays while the full link waits out the ad.
    private AccountAnswer askAccount(String videoId, int variant, boolean withPreview) throws IOException {
        String playerId = ownCipher.currentPlayerId();
        InnerTubePlayer player = new InnerTubePlayer(http, account.identity(accountStamp(playerId), variant));
        CompletableFuture<dev.valkdz.cdisc.util.Json> previewed = withPreview
                ? CompletableFuture.supplyAsync(() -> {
                    try {
                        return player.fetchJson(videoId, true);
                    } catch (IOException e) {
                        return null;
                    }
                })
                : CompletableFuture.completedFuture(null);
        dev.valkdz.cdisc.util.Json root = player.fetchJson(videoId, false);
        long usableAt = System.currentTimeMillis() + adWaitMs(root);
        dev.valkdz.cdisc.util.Json preview = previewed.join();
        return new AccountAnswer(EmbeddedPlayer.answerOf(root, playerId), usableAt,
                preview == null ? null : EmbeddedPlayer.answerOf(preview, playerId));
    }

    private static void sitUntil(long usableAt) throws IOException {
        long left = usableAt - System.currentTimeMillis();
        if (left <= 0) return;
        try {
            Thread.sleep(left);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting out a pre-roll", e);
        }
    }

    private String previewUrl(EmbeddedPlayer.Answer preview, InnerTubePlayer.AudioFormat format) {
        if (preview == null) return null;
        for (InnerTubePlayer.AudioFormat twin : preview.response().audioFormats()) {
            if (twin.itag() != format.itag() || twin.contentLength() != format.contentLength()
                    || twin.lastModified() != format.lastModified()) continue;
            try {
                return accountUrl(preview, twin);
            } catch (IOException e) {
                return null;
            }
        }
        return null;
    }

    // Since about 2026-12-01 the CDN answers 403 to a link handed out with a pre-roll
    // until the ad could have been watched or skipped.
    private static long adWaitMs(dev.valkdz.cdisc.util.Json root) {
        long waitMs = 0;
        for (dev.valkdz.cdisc.util.Json placement : root.path("adPlacements")) {
            dev.valkdz.cdisc.util.Json renderer = placement.path("adPlacementRenderer");
            String kind = renderer.path("config").path("adPlacementConfig").path("kind").asText(null);
            dev.valkdz.cdisc.util.Json ad = renderer.path("renderer").path("instreamVideoAdRenderer");
            if (!"AD_PLACEMENT_KIND_START".equals(kind) || ad.isMissingNode()) continue;
            long skip = ad.path("skipOffsetMilliseconds").asLong(-1);
            waitMs += skip >= 0 ? skip : adLengthSeconds(ad.path("playerVars").asText("")) * 1000L;
        }
        return waitMs <= 0 ? 0 : Math.min(waitMs, AD_WAIT_CAP_MS) + AD_WAIT_MARGIN_MS;
    }

    private static long adLengthSeconds(String playerVars) {
        for (String pair : playerVars.split("&")) {
            if (!pair.startsWith("length_seconds=")) continue;
            try {
                return Long.parseLong(pair.substring("length_seconds=".length()));
            } catch (NumberFormatException e) {
                return 0;
            }
        }
        return 0;
    }

    // The TV answer carries no title or author, so a load without the disc's names asks VISIONOS
    // for them meanwhile: it names a video even while refusing to play it.
    private InnerTubePlayer.PlayerResponse visionAnswer(String videoId) {
        try {
            return new InnerTubePlayer(http, visionIdentity()).fetch(videoId);
        } catch (IOException e) {
            return null;
        }
    }

    // Direct links only: the TV client's SABR stream is not used. A video whose links googlevideo
    // refuses (it happens to ordinary ones) is checked once, when the plan is not yet known.
    private AudioTrack resolveAccount(String videoId, String discTitle, String discAuthor, boolean namesWin,
                                      boolean verify, CompletableFuture<InnerTubePlayer.PlayerResponse> names) {
        StringBuilder why = new StringBuilder();
        for (int variant = 0; variant < YoutubeAccount.VARIANTS; variant++) {
            AccountTry tried = tryAccount(videoId, variant, verify);
            if (tried.format() != null) {
                return accountTrack(videoId, discTitle, discAuthor, namesWin, names, tried, variant);
            }
            if (why.length() > 0) why.append("; ");
            why.append(YoutubeAccount.variantName(variant)).append(": ").append(tried.why());
            if (tried.refused()) break;
        }
        return accountFailed(videoId, why.toString());
    }

    private record AccountTry(EmbeddedPlayer.Answer answer, InnerTubePlayer.AudioFormat format, String url,
                              String previewUrl, long usableAt, boolean refused, String why) {
        static AccountTry refused(String why) {
            return new AccountTry(null, null, null, null, 0, true, why);
        }

        static AccountTry next(String why) {
            return new AccountTry(null, null, null, null, 0, false, why);
        }
    }

    // A refusal moves on to the next variant too: one TV can be told "The page needs to be
    // reloaded" for a video another plays, which reads exactly like the video being refused.
    private AccountTry tryAccount(String videoId, int variant, boolean verify) {
        try {
            AccountAnswer asked = askAccount(videoId, variant, true);
            EmbeddedPlayer.Answer answer = asked.answer();
            InnerTubePlayer.PlayerResponse response = answer.response();
            if (response.live()) return AccountTry.refused("it is live");
            if (!response.isPlayable()) {
                return AccountTry.next("YouTube said " + response.playabilityStatus() + " — "
                        + response.playabilityReason() + " (as " + account.versionClaimed() + ", sts "
                        + accountStamp(answer.playerId()) + ")");
            }

            Optional<InnerTubePlayer.AudioFormat> best = bestLinked(answer);
            if (best.isEmpty()) return AccountTry.next("YouTube gave it no audio link");

            InnerTubePlayer.AudioFormat format = best.get();
            String url = accountUrl(answer, format);
            if (url == null) return AccountTry.next("its audio link couldn't be unscrambled");
            String preview = asked.usableAt() > System.currentTimeMillis() ? previewUrl(asked.preview(), format) : null;
            if (preview == null) {
                sitUntil(asked.usableAt());
                if (verify && !servesMiddle(url, format.contentLength())) {
                    return AccountTry.next("googlevideo refused its link from this address; "
                            + "proxy.ip-version in sources.yml can try the other IP version");
                }
            }
            return new AccountTry(answer, format, url, preview, asked.usableAt(), false, null);
        } catch (IOException e) {
            return AccountTry.next(String.valueOf(e.getMessage()));
        }
    }

    private AudioTrack accountTrack(String videoId, String discTitle, String discAuthor, boolean namesWin,
                                    CompletableFuture<InnerTubePlayer.PlayerResponse> names,
                                    AccountTry tried, int variant) {
        InnerTubePlayer.PlayerResponse response = tried.answer().response();
        InnerTubePlayer.AudioFormat format = tried.format();
        plans.put(videoId, Plan.ACCOUNT);
        InnerTubePlayer.PlayerResponse named = names == null ? null
                : names.completeOnTimeout(null, 3, java.util.concurrent.TimeUnit.SECONDS).join();
        if (named != null) {
            discTitle = pick(discTitle, named.title(), null);
            discAuthor = pick(discAuthor, named.author(), null);
        }
        long durationMs = response.durationMs() > 0 ? response.durationMs() : format.durationMs();
        return new DirectAudioTrack(
                trackInfo(videoId, response, discTitle, discAuthor, durationMs, namesWin),
                accountSource, tried.url(), format.mimeType(), format.contentLength(),
                () -> freshAccountUrl(videoId, format.itag(), variant), tried.previewUrl(), tried.usableAt());
    }

    private AudioTrack accountFailed(String videoId, String why) {
        accountProblem = videoId + ": " + why;
        return null;
    }

    public String takeAccountProblem() {
        String said = accountProblem;
        accountProblem = null;
        return said;
    }

    private String freshAccountUrl(String videoId, int itag, int variant) throws IOException {
        AccountAnswer asked = askAccount(videoId, variant, false);
        sitUntil(asked.usableAt());
        EmbeddedPlayer.Answer answer = asked.answer();

        for (InnerTubePlayer.AudioFormat format : answer.response().audioFormats()) {
            if (format.itag() != itag) continue;
            String url = accountUrl(answer, format);
            if (url != null) return url;
        }
        throw new IOException("the YouTube account no longer gets format " + itag + " of " + videoId);
    }

    // Only the remote cipher can undo the tcl build's links, so without one the TV keeps
    // to player_ias, whose stamp it is refused for now and then.
    private int accountStamp(String playerId) throws IOException {
        return remoteCipher == null ? ownCipher.signatureTimestamp(playerId) : ownCipher.tvSignatureTimestamp(playerId);
    }

    private String accountUrl(EmbeddedPlayer.Answer answer, InnerTubePlayer.AudioFormat format) throws IOException {
        if (remoteCipher == null) return answer.urlOf(format, ownCipher);
        return answer.urlOf(format, remoteCipher, YoutubeCipher.tvPlayerUrl(answer.playerId()));
    }

    private boolean servesMiddle(String url, long contentLength) {
        if (contentLength <= 0) return true;

        long from = contentLength / 2;
        try {
            java.net.http.HttpResponse<InputStream> response = Http.open(url, from, Math.min(contentLength - 1, from + 1023));
            response.body().close();
            return response.statusCode() == 206 || response.statusCode() == 200;
        } catch (IOException e) {
            return true;
        }
    }

    private synchronized void forgetVisitor() {
        mintedVisitorData = null;
    }

    private InnerTubePlayer.ClientIdentity visionIdentity() {
        return InnerTubePlayer.ClientIdentity.visionOs(visitorDataOrNull());
    }

    private AudioTrack liveTrack(String videoId, InnerTubePlayer.PlayerResponse response,
                                 Supplier<InnerTubePlayer.ClientIdentity> who,
                                 AudioSourceManager source,
                                 String discTitle, String discAuthor, boolean namesWin) {
        Optional<InnerTubePlayer.AudioFormat> best = response.bestLiveAudio();
        if (best.isEmpty()) return null;

        AtomicReference<String> known = new AtomicReference<>(
                descramble(best.get().directUrl(), best.get()));

        return new LiveAudioTrack(
                trackInfo(videoId, response, discTitle, discAuthor, 0, namesWin),
                source,
                () -> {
                    String first = known.getAndSet(null);
                    return first != null ? first : freshLiveUrl(videoId, who.get());
                });
    }

    private String freshLiveUrl(String videoId, InnerTubePlayer.ClientIdentity who) {
        try {
            InnerTubePlayer.PlayerResponse response = new InnerTubePlayer(http, who).fetch(videoId);
            InnerTubePlayer.AudioFormat format = response.bestLiveAudio().orElseThrow(
                    () -> new IOException("YouTube no longer offers an MP4 audio stream for " + videoId));

            return descramble(format.directUrl(), format);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private synchronized String visitorData() throws IOException, InterruptedException {
        long now = System.currentTimeMillis();
        if (mintedVisitorData == null || now > mintedVisitorDataUntil) {
            accept(new dev.valkdz.cdisc.audio.source.youtube.VisitorRenewal().mintPage(15), now);
        } else if (now > mintedVisitorDataUntil - VISITOR_RENEW_AHEAD_MS) {
            renewLater();
        }
        return mintedVisitorData;
    }

    // Minted before the old one runs out, so no track waits on the page that mints it.
    private void renewLater() {
        if (!renewing.compareAndSet(false, true)) return;
        new dev.valkdz.cdisc.audio.source.youtube.VisitorRenewal().mintPageAsync(15)
                .thenAccept(page -> accept(page, System.currentTimeMillis()))
                .whenComplete((ignored, error) -> renewing.set(false));
    }

    private synchronized void accept(dev.valkdz.cdisc.audio.source.youtube.VisitorRenewal.Page page, long now) {
        mintedVisitorData = page.visitorData();
        mintedVisitorDataUntil = now + VISITOR_DATA_TTL_MS;
        if (page.region() != null) region = page.region();
    }

    public String region() {
        return region;
    }

    public void warmUp() {
        ownCipher.warmUp();
        if (account != null) account.warmUp();
        new dev.valkdz.cdisc.audio.source.youtube.VisitorRenewal().mintPageAsync(15)
                .thenAccept(page -> accept(page, System.currentTimeMillis()))
                .exceptionally(ignored -> null);

    }

    public String visitorDataOrNull() {
        try {
            return visitorData();
        } catch (Exception e) {
            return null;
        }
    }

    private AudioTrackInfo trackInfo(String videoId, InnerTubePlayer.PlayerResponse response,
                                     String discTitle, String discAuthor, long durationMs,
                                     boolean namesWin) {
        return new AudioTrackInfo(
                namesWin ? pick(discTitle, response.title(), "Unknown title")
                        : pick(response.title(), discTitle, "Unknown title"),
                namesWin ? pick(discAuthor, response.author(), "Unknown artist")
                        : pick(response.author(), discAuthor, "Unknown artist"),
                response.live() ? AudioTrackInfo.UNKNOWN_LENGTH : durationMs,
                videoId,
                response.live(),
                "https://www.youtube.com/watch?v=" + videoId);
    }

    private Supplier<SabrSeekableInputStream> opener(InnerTubePlayer.PlayerResponse response,
                                                     InnerTubePlayer.AudioFormat format,
                                                     long durationMs) {
        return () -> new SabrSeekableInputStream(format.contentLength(), () -> {
            InnerTubePlayer.ClientIdentity current = identity.get();

            SabrMessages.RequestState state = new SabrMessages.RequestState();
            state.format = format.formatId();
            state.videoFormat = response.cheapestVideo()
                    .map(InnerTubePlayer.AudioFormat::formatId).orElse(null);
            state.ustreamerConfig = response.ustreamerConfig();
            state.poToken = decodeToken(current.poToken());
            state.clientName = current.nameId();
            state.clientVersion = current.version();
            state.osName = current.osName();
            state.osVersion = current.osVersion();

            return new SabrInputStream(http, response.serverAbrStreamingUrl(),
                    durationMs, state, current.userAgent(),
                    target -> descramble(target, format));
        });
    }

    private String descramble(String url, InnerTubePlayer.AudioFormat format) {
        String n = queryParam(url, "n");
        if (n == null) return url;

        String playerId = null;
        try {
            playerId = ownCipher.currentPlayerId();
            return ownCipher.resolve(playerId, url, null, null);
        } catch (Exception ignored) {
        }

        if (remoteCipher == null || playerId == null) return url;
        try {
            return remoteCipher.resolve(url, "https://www.youtube.com/s/player/" + playerId
                    + "/player_ias.vflset/en_US/base.js", n);
        } catch (Exception e) {
            return url;
        }
    }

    private static String queryParam(String url, String key) {
        int start = url.indexOf('?');
        if (start < 0) return null;

        for (String pair : url.substring(start + 1).split("&")) {
            if (pair.startsWith(key + "=")) return pair.substring(key.length() + 1);
        }
        return null;
    }

    private static byte[] decodeToken(String poToken) {
        if (isBlank(poToken)) return null;

        try {
            String padded = poToken.length() % 4 == 0
                    ? poToken
                    : poToken + "=".repeat(4 - poToken.length() % 4);
            return java.util.Base64.getUrlDecoder().decode(padded);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String pick(String first, String second, String fallback) {
        if (!isBlank(first)) return first;
        if (!isBlank(second)) return second;
        return fallback;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
