package dev.valkdz.cdisc.jukebox;

import dev.valkdz.cdisc.Main;
import dev.valkdz.cdisc.api.NowPlaying;
import dev.valkdz.cdisc.api.event.PlaybackStopEvent;
import dev.valkdz.cdisc.api.event.TrackStartEvent;
import dev.valkdz.cdisc.audio.player.AudioEventAdapter;
import dev.valkdz.cdisc.audio.player.AudioLoadResultHandler;
import dev.valkdz.cdisc.audio.player.AudioPlayer;
import dev.valkdz.cdisc.audio.player.AudioPlaylist;
import dev.valkdz.cdisc.audio.player.AudioTrack;
import dev.valkdz.cdisc.audio.player.AudioTrackEndReason;
import dev.valkdz.cdisc.audio.player.AudioTrackInfo;
import dev.valkdz.cdisc.audio.player.LoadException;
import dev.valkdz.cdisc.audio.source.DiscordSource;
import dev.valkdz.cdisc.audio.source.TrackLoader;
import dev.valkdz.cdisc.audio.source.youtube.CustomYoutubeApiResolver;
import dev.valkdz.cdisc.config.Config;
import dev.valkdz.cdisc.disc.ItemUtils;
import dev.valkdz.cdisc.disc.LoadDiagnosis;
import dev.valkdz.cdisc.disc.SearchQuery;
import dev.valkdz.cdisc.disc.SearchResults;
import dev.valkdz.cdisc.feature.library.TrackLibrary;
import dev.valkdz.cdisc.feature.horn.GoatHorns;
import dev.valkdz.cdisc.feature.karaoke.BeatMatch;
import dev.valkdz.cdisc.feature.karaoke.TrackVersions;
import dev.valkdz.cdisc.feature.local.LocalMusicLibrary;
import dev.valkdz.cdisc.feature.local.LocalTrackSettings;
import dev.valkdz.cdisc.feature.lyrics.SyncedLyrics;
import dev.valkdz.cdisc.feature.speaker.SpeakerGroup;
import dev.valkdz.cdisc.feature.speaker.SpeakerSettings;
import dev.valkdz.cdisc.integration.metrics.CDiscMetrics;
import dev.valkdz.cdisc.jukebox.queue.DiscQueue;
import dev.valkdz.cdisc.jukebox.queue.PlayedPolicy;
import dev.valkdz.cdisc.jukebox.queue.QueueStore;
import dev.valkdz.cdisc.jukebox.queue.RepeatMode;
import dev.valkdz.cdisc.util.Tasks;
import dev.valkdz.cdisc.util.TimeUtils;
import dev.valkdz.cdisc.voice.VoiceBackend;
import dev.valkdz.cdisc.voice.VoiceSession;
import dev.valkdz.cdisc.voice.anchor.AnchorManager;
import dev.valkdz.cdisc.voice.anchor.SoundAnchor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Jukebox;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.LongUnaryOperator;

public class PlaybackManager {
    private final Main plugin;
    private final TrackLoader trackLoader;
    private final NowPlayingBroadcaster broadcaster;

    // Track-end callbacks read both of these on a track thread while the main thread writes them.
    private final Map<Block, List<AudioSession>> sessions = new ConcurrentHashMap<>();
    private final Map<Block, Integer> generation = new ConcurrentHashMap<>();
    // Never reused, even per block: a stop drops the entry, and a load still running for the
    // stopped session must not find the next one holding its number.
    private final AtomicInteger generations = new AtomicInteger();
    private final Map<Block, Integer> failedInRow = new ConcurrentHashMap<>();

    private final Map<Block, SoundAnchor> anchors = new ConcurrentHashMap<>();

    // Callbacks run long after the track was loaded, so they hold a ref rather
    // than the Block they were created with.
    private final Map<Block, BlockRef> blockRefs = new ConcurrentHashMap<>();
    private final AnchorManager anchorManager;

    private final Map<Block, RepeatMode> repeatModes = new ConcurrentHashMap<>();

    private final Map<Block, DiscQueue> queues = new ConcurrentHashMap<>();

    private final Map<Block, Integer> savedRevisions = new ConcurrentHashMap<>();

    private final QueueStore queueStore;
    private Tasks.Handle queueSaveTask;
    private Tasks.Handle chestHoldTask;

    private final java.util.Set<Block> shuffled = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private final Map<Block, Integer> beaconRangeLevel = new ConcurrentHashMap<>();
    private final org.bukkit.NamespacedKey beaconKey;

    private VoiceBackend voiceBackend;
    private float distance;

    private Consumer<Block> onSessionEnded;

    private static final long CROSSFADE_PRELOAD_MS = 10_000L;

    public PlaybackManager(Main plugin) {
        this.plugin = plugin;
        this.trackLoader = new TrackLoader(plugin);
        this.broadcaster = new NowPlayingBroadcaster(plugin);
        this.anchorManager = new AnchorManager(plugin);
        this.queueStore = new QueueStore(plugin);
        this.beaconKey = new org.bukkit.NamespacedKey(plugin, "beacon_range");
    }

    public void startQueuePersistence() {
        queueStore.load();
        queueSaveTask = Tasks.globalTimer(plugin, () -> saveQueues(true), 100L, 40L);
        if (ChestPlaylist.supported()) {
            chestHoldTask = Tasks.globalTimer(plugin, this::holdChestPlaylists,
                    ChestPlaylist.HOLD_PERIOD_TICKS, ChestPlaylist.HOLD_PERIOD_TICKS);
        }
    }

    // A chest above swaps the record out once the vanilla song runs out, and that disc is also
    // the queue's current slot; the vanilla song is kept from ending while CDisc plays.
    private void holdChestPlaylists() {
        JukeboxListener listener = plugin.getJukeboxListener();
        if (listener == null) return;
        for (Block block : activeBlocks()) {
            Tasks.region(plugin, block, () -> {
                if (hasActiveSession(block) && ChestPlaylist.feeds(block)) listener.holdVanillaSong(block);
            });
        }
    }

    private void handOverToChest(Block block, boolean failed) {
        if (!ChestPlaylist.feeds(block) || !(block.getState() instanceof Jukebox jukebox)) return;
        ItemStack record = jukebox.getRecord();
        if (!ItemUtils.isCdiscDisc(record)) return;

        DiscQueue queue = queues.get(block);
        int slot = queue == null ? -1 : slotHolding(queue, record);
        if (slot >= 0) {
            queue.setSlot(slot, null);
            if (queue.getCurrentIndex() == slot) queue.setCurrentIndex(-1);
            dropQueueIfEmpty(block, queue);
            refreshQueueGuis(block);
        }
        // Left in, a disc that will not load is replayed by the chest playlist without end.
        if (failed) jukebox.eject();
    }

    private static int slotHolding(DiscQueue queue, ItemStack record) {
        int current = queue.getCurrentIndex();
        if (current >= 0 && record.isSimilar(queue.getSlot(current))) return current;
        for (int i = DiscQueue.CAPACITY - 1; i >= 0; i--) {
            if (record.isSimilar(queue.getSlot(i))) return i;
        }
        return -1;
    }

    private void dropQueueIfEmpty(Block block, DiscQueue queue) {
        if (!queue.isEmpty()) return;
        queues.remove(block);
        queueStore.forget(block);
        queueStore.clearBlock(block);
        savedRevisions.remove(block);
    }

    public void saveQueues(boolean async) {
        evictSpentQueues();
        boolean migrated = queueStore.migratePending();
        if (!migrated && !queuesChanged()) return;

        queueStore.save(queues, async);

        savedRevisions.clear();
        for (Map.Entry<Block, DiscQueue> entry : queues.entrySet()) {
            savedRevisions.put(entry.getKey(), entry.getValue().getRevision());
        }
    }

    private boolean queuesChanged() {
        if (savedRevisions.size() != queues.size()) return true;
        for (Map.Entry<Block, DiscQueue> entry : queues.entrySet()) {
            Integer saved = savedRevisions.get(entry.getKey());
            if (saved == null || saved != entry.getValue().getRevision()) return true;
        }
        return false;
    }

    private void evictSpentQueues() {
        queues.entrySet().removeIf(entry -> {
            DiscQueue queue = entry.getValue();
            if (!queue.isEmpty() || queue.getCurrentIndex() >= 0) return false;
            if (queue.getPolicy() != dev.valkdz.cdisc.jukebox.queue.PlayedPolicy.NOTHING) return false;
            if (!queue.isCrossfade()) return false;

            Block block = entry.getKey();
            if (hasActiveSession(block)) return false;

            if (plugin.getJukeboxViewers() != null && plugin.getJukeboxViewers().isClaimed(block)) return false;
            if (plugin.getQueueGuiManager() != null && plugin.getQueueGuiManager().hasViewer(block)) return false;

            // Its copy inside the jukebox outlives this map, so let it go only once that is gone.
            if (!queueStore.clearBlock(block)) return false;

            savedRevisions.remove(block);
            return true;
        });
    }

    private static Block here(BlockRef ref, Block fallback) {
        return ref == null ? fallback : ref.get();
    }

    private static final class BlockRef {
        private volatile Block block;

        BlockRef(Block block) {
            this.block = block;
        }

        Block get() {
            return block;
        }
    }

    public AnchorManager getAnchorManager() {
        return anchorManager;
    }

    private org.bukkit.Location audibleOrigin(Block block) {
        SoundAnchor anchor = anchors.get(block);
        if (anchor != null && anchor.isAlive()) {
            return anchor.entity().getLocation();
        }
        return block.getLocation().add(0.5, 0.5, 0.5);
    }

    public SoundAnchor getAnchor(Block block) {
        return anchors.get(block);
    }

    private void removeAnchor(Block block) {
        SoundAnchor anchor = anchors.remove(block);
        if (anchor != null) anchor.remove();
    }

    private record SpeakerOutput(SoundAnchor anchor, VoiceSession session) {
    }

    private final Map<Block, Map<Block, SpeakerOutput>> speakerOutputs = new ConcurrentHashMap<>();

    private void attachSpeakers(Block main, AudioSession session) {
        SpeakerGroup group = plugin.getSpeakerGroupManager().groupAt(main);
        if (group == null || !group.isMain(main.getLocation())) return;

        Map<Block, SpeakerOutput> attached =
                speakerOutputs.computeIfAbsent(main, k -> new ConcurrentHashMap<>());
        for (org.bukkit.Location location : group.speakers()) {
            org.bukkit.World world = location.getWorld();
            if (world == null) continue;

            Tasks.inRegion(plugin, location, () -> attachSpeaker(main, session, group, location, attached));
        }
    }

    private void attachSpeaker(Block main, AudioSession session, SpeakerGroup group,
                               org.bukkit.Location location, Map<Block, SpeakerOutput> attached) {
        org.bukkit.World world = location.getWorld();
        if (!world.isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)) return;

        Block speaker = location.getBlock();
        if (speaker.getType() != Material.JUKEBOX) {

            plugin.getSpeakerGroupManager().removeSpeaker(group, speaker);
            return;
        }

        SoundAnchor anchor = anchorManager.createFor(speaker);
        VoiceSession output = voiceBackend.createSyncedEntitySession(
                anchor.entity(), effectiveDistance(main));
        if (output == null) {
            anchor.remove();
            return;
        }
        session.addSpeakerOutput(output);
        attached.put(speaker, new SpeakerOutput(anchor, output));
    }

    private void detachSpeakers(Block main) {
        Map<Block, SpeakerOutput> attached = speakerOutputs.remove(main);
        if (attached == null) return;
        attached.values().forEach(output -> output.anchor().remove());
    }

    public void attachSpeakerLive(Block main, Block speaker) {
        List<AudioSession> list = sessions.get(main);
        if (list == null || list.isEmpty() || voiceBackend == null) return;
        if (!Tasks.owns(speaker.getLocation())) {
            Tasks.region(plugin, speaker, () -> attachSpeakerLive(main, speaker));
            return;
        }
        if (speaker.getType() != Material.JUKEBOX) return;

        Map<Block, SpeakerOutput> attached =
                speakerOutputs.computeIfAbsent(main, k -> new ConcurrentHashMap<>());
        if (attached.containsKey(speaker)) return;

        SoundAnchor anchor = anchorManager.createFor(speaker);
        VoiceSession output = voiceBackend.createSyncedEntitySession(
                anchor.entity(), effectiveDistance(main));
        if (output == null) {
            anchor.remove();
            return;
        }
        AudioSession session = list.get(0);
        session.addSpeakerOutput(output);

        session.getVoiceSession().setSynced(true);
        attached.put(speaker, new SpeakerOutput(anchor, output));

        applySpeakerSettings(main);
    }

    public void applySpeakerSettings(Block main) {
        List<AudioSession> list = sessions.get(main);
        if (list == null || list.isEmpty()) return;

        SpeakerSettings mainSettings = SpeakerSettings.of(main);
        for (AudioSession session : list) {
            session.getVoiceSession().applySpeakerSettings(mainSettings);
        }
        applyCarrierVolume(main, mainSettings);

        Map<Block, SpeakerOutput> attached = speakerOutputs.get(main);
        if (attached == null) return;
        for (Map.Entry<Block, SpeakerOutput> entry : attached.entrySet()) {
            entry.getValue().session().applySpeakerSettings(SpeakerSettings.of(entry.getKey()));
        }
    }

    public void applyCarrierVolume(Block main, SpeakerSettings settings) {
        if (plugin.getPortableJukeboxManager() == null) return;

        List<AudioSession> list = sessions.get(main);
        if (list == null || list.isEmpty()) return;

        dev.valkdz.cdisc.feature.portable.PortableJukeboxManager.Carry carry =
                plugin.getPortableJukeboxManager().carryOfBlock(main);
        if (carry == null) return;

        Player carrier = Bukkit.getPlayer(carry.carrier());
        if (carrier == null) return;

        int volume = dev.valkdz.cdisc.config.PlayerPrefs
                .effectiveLocalVolume(carrier, settings.volume());
        for (AudioSession session : list) {
            session.getVoiceSession().setDirectVolume(volume);
        }
    }

    public void applyCarrierVolume(Block main) {
        applyCarrierVolume(main, SpeakerSettings.of(main));
    }

    public void applySpeakerSettings(Block main, Block speaker) {
        if (main.equals(speaker)) {
            List<AudioSession> list = sessions.get(main);
            if (list == null) return;
            SpeakerSettings settings = SpeakerSettings.of(main);
            for (AudioSession session : list) {
                session.getVoiceSession().applySpeakerSettings(settings);
            }
            return;
        }

        Map<Block, SpeakerOutput> attached = speakerOutputs.get(main);
        if (attached == null) return;
        SpeakerOutput output = attached.get(speaker);
        if (output != null) {
            output.session().applySpeakerSettings(SpeakerSettings.of(speaker));
        }
    }

    public void detachSpeakerLive(Block main, Block speaker) {
        Map<Block, SpeakerOutput> attached = speakerOutputs.get(main);
        if (attached == null) return;
        SpeakerOutput output = attached.remove(speaker);
        if (output == null) return;

        List<AudioSession> list = sessions.get(main);
        if (list != null && !list.isEmpty()) {
            AudioSession session = list.get(0);
            session.removeSpeakerOutput(output.session());
        }
        output.anchor().remove();
        if (attached.isEmpty()) speakerOutputs.remove(main);
    }

    public void setVoiceBackend(VoiceBackend backend, float distance) {
        this.voiceBackend = backend;
        this.distance = distance;
    }

    public VoiceSession createFollowingSession(org.bukkit.entity.Entity anchor, float distance) {
        return voiceBackend == null ? null : voiceBackend.createEntitySession(anchor, distance);
    }

    public boolean hasVoiceBackend() {
        return voiceBackend != null;
    }

    public TrackLoader getTrackLoader() {
        return trackLoader;
    }

    // Stands in for the disc when a track goes into the player's library; compared by identity.
    private static final ItemStack TO_LIBRARY = new ItemStack(Material.PAPER);

    public void addToLibrary(Player player, String query) {
        createDisc(player, TO_LIBRARY, query);
    }

    public void addPickedToLibrary(Player player, AudioTrack track, String address) {
        writePickedTrack(player, TO_LIBRARY, track, address, null);
    }

    private static SearchResults.Kind kindFor(ItemStack item) {
        return item == TO_LIBRARY ? SearchResults.Kind.LIBRARY : SearchResults.Kind.DISC;
    }

    public void createDisc(Player player, ItemStack item, String query) {
        SearchQuery parsed = SearchQuery.parse(query);

        if (LocalMusicLibrary.isLocalQuery(parsed.text())) {
            createLocalDisc(player, item, parsed);
            return;
        }

        String resolved = trackLoader.resolveQuery(parsed.text());
        if (resolved == null) {
            player.sendMessage("§c" + plugin.getMessageManager().get(player, "lavaplayer.track.invalid_query"));
            return;
        }

        if (TrackLoader.isSearch(resolved)) {
            int ceiling = plugin.cdiscConfig().getSearchMaxResults(
                    TrackLoader.sourceIdOf(parsed.text()));
            int wanted = parsed.requestedResults() == SearchQuery.UNSET
                    ? plugin.cdiscConfig().getSearchDefaultResults()
                    : parsed.requestedResults();
            search(player, item, parsed.text(), resolved, Math.min(wanted, ceiling), parsed.version());
            return;
        }

        loadForDisc(player, item, parsed.text(), resolved, parsed.version());
    }

    private void createLocalDisc(Player player, ItemStack item, SearchQuery parsed) {
        LocalMusicLibrary library = plugin.getLocalMusic();
        if (!library.isEnabled()) {
            player.sendMessage("§c" + plugin.getMessageManager().get(player, "local.disabled"));
            return;
        }

        String name = LocalMusicLibrary.stripPrefix(parsed.text());
        String exact = library.find(name);
        if (exact != null) {
            if (!library.mayUse(player, exact)) {
                player.sendMessage("§c" + plugin.getMessageManager().get(player, "local.no_permission"));
                return;
            }
            writeLocalDisc(player, item, exact, parsed.version());
            return;
        }

        int ceiling = plugin.cdiscConfig().getSearchMaxResults("local");
        int wanted = parsed.requestedResults() == SearchQuery.UNSET
                ? plugin.cdiscConfig().getSearchDefaultResults()
                : parsed.requestedResults();

        List<String> hits = library.search(name, Math.min(wanted, ceiling),
                entry -> library.mayUse(player, entry));
        if (hits.isEmpty()) {
            String key = library.index().isEmpty() ? "local.empty" : "local.not_found";
            player.sendMessage("§c" + plugin.getMessageManager().get(player, key));
            return;
        }
        if (hits.size() == 1) {
            writeLocalDisc(player, item, hits.get(0), parsed.version());
            return;
        }
        showLocalResults(player, item, parsed.text(), hits, parsed.version());
    }

    private void writeLocalDisc(Player player, ItemStack item, String relative, String version) {
        File file = plugin.getLocalMusic().fileFor(relative);
        if (file == null) {

            player.sendMessage("§c" + plugin.getMessageManager().get(player, "local.not_found"));
            return;
        }
        loadForDisc(player, item, LocalMusicLibrary.PREFIX + relative, file.getAbsolutePath(), version);
    }

    private void showLocalResults(Player player, ItemStack item, String query, List<String> relatives, String version) {
        LocalMusicLibrary library = plugin.getLocalMusic();
        AudioTrack[] loaded = new AudioTrack[relatives.size()];
        AtomicInteger remaining = new AtomicInteger(relatives.size());

        Runnable finish = () -> {
            List<SearchResults.Entry> entries = new ArrayList<>();
            for (int i = 0; i < loaded.length; i++) {
                if (loaded[i] == null) continue;
                String relative = relatives.get(i);
                entries.add(new SearchResults.Entry(
                        loaded[i],
                        library.titleFor(relative, loaded[i].getInfo().title),
                        LocalMusicLibrary.PREFIX + relative));
            }
            Tasks.entity(plugin, player, () -> {
                if (entries.isEmpty()) {
                    player.sendMessage("§c" + plugin.getMessageManager()
                            .get(player, "lavaplayer.track.notfound"));
                } else {
                    plugin.getSearchResults().show(player, query, entries, kindFor(item), version);
                }
            });
        };

        for (int i = 0; i < relatives.size(); i++) {
            int slot = i;
            File file = plugin.getLocalMusic().fileFor(relatives.get(i));
            if (file == null) {
                if (remaining.decrementAndGet() == 0) finish.run();
                continue;
            }
            trackLoader.loadItem(file.getAbsolutePath(), new AudioLoadResultHandler() {
                @Override public void trackLoaded(AudioTrack track) {
                    loaded[slot] = track;
                    done();
                }

                @Override public void playlistLoaded(AudioPlaylist playlist) {
                    if (!playlist.getTracks().isEmpty()) loaded[slot] = playlist.getTracks().get(0);
                    done();
                }

                @Override public void noMatches() {
                    done();
                }

                @Override public void loadFailed(LoadException e) {
                    done();
                }

                private void done() {
                    if (remaining.decrementAndGet() == 0) finish.run();
                }
            });
        }
    }

    private void loadForDisc(Player player, ItemStack item, String query, String resolved, String version) {
        trackLoader.loadForDisc(resolved, new AudioLoadResultHandler() {
            @Override public void trackLoaded(AudioTrack track) {
                writeToDisc(player, item, track, query, resolved, version);
            }

            // The disc keeps the track's own address: an album link would play nothing back.
            @Override public void playlistLoaded(AudioPlaylist playlist) {
                if (playlist.getTracks().isEmpty()) return;
                AudioTrack first = playlist.getSelectedTrack() != null
                        ? playlist.getSelectedTrack() : playlist.getTracks().get(0);
                String address = addressOf(first, query);
                writeToDisc(player, item, first, address, address, version);

                int rest = playlist.getTracks().size() - 1;
                if (rest > 0) {
                    Tasks.entity(plugin, player, () ->
                            player.sendMessage("§e" + plugin.getMessageManager()
                                    .get(player, "playlist.truncated", String.valueOf(rest))));
                }
            }

            @Override public void noMatches() {

                String hint = LoadDiagnosis.explain(plugin, player, query);
                Tasks.entity(plugin, player, () -> {
                    player.sendMessage("§c" + plugin.getMessageManager().get(player, "lavaplayer.track.notfound"));
                    if (hint != null) player.sendMessage("§7" + hint);
                });
            }

            @Override public void loadFailed(LoadException e) {
                Tasks.entity(plugin, player, () ->
                        player.sendMessage("§c" + plugin.getMessageManager()
                                .get(player, "lavaplayer.track.error", String.valueOf(e.getMessage()))));
            }
        });
    }

    private final java.util.concurrent.atomic.AtomicLong lastOperatorWarning =
            new java.util.concurrent.atomic.AtomicLong();

    private static final long OPERATOR_WARNING_GAP_MS = 10 * 60 * 1000L;

    private void warnOperators(AudioTrack track) {
        if (!trackLoader.isYoutubeIdentifier(track.getInfo().uri)) return;

        Config config = plugin.cdiscConfig();
        if (config.getYoutubeCustomApi()) return;
        if (!config.getPOtoken().isEmpty() && !config.getVisitorData().isEmpty()) return;

        long now = System.currentTimeMillis();
        long last = lastOperatorWarning.get();
        if (now - last < OPERATOR_WARNING_GAP_MS) return;
        if (!lastOperatorWarning.compareAndSet(last, now)) return;

        String url = config.getYoutubeSetupGuideUrl();

        Tasks.global(plugin, () -> {
            for (Player op : Bukkit.getOnlinePlayers()) {
                if (!dev.valkdz.cdisc.permission.Perms.isAdmin(op)) continue;

                Tasks.onEntity(plugin, op, () -> {
                    op.sendMessage("§c" + plugin.getMessageManager()
                            .get(op, "diagnose.youtube_operator"));
                    op.sendMessage("§7" + plugin.getMessageManager()
                            .get(op, url.isEmpty()
                                    ? "diagnose.youtube_operator_where"
                                    : "diagnose.youtube_operator_link", url));
                });
            }
        });
    }

    private void search(Player player, ItemStack item, String query, String resolved, int limit,
                        String version) {
        CompletableFuture<List<CustomYoutubeApiResolver.Hit>> alsoAsked =
                trackLoader.searchBackend(TrackLoader.searchTextOf(resolved), limit);

        trackLoader.loadItem(resolved, new AudioLoadResultHandler() {
            @Override public void trackLoaded(AudioTrack track) {

                writeToDisc(player, item, track, addressOf(track, query), resolved, version);
            }

            @Override public void playlistLoaded(AudioPlaylist playlist) {
                offerBoth(player, item, query, limit, playlist.getTracks(), alsoAsked, version, this);
            }

            @Override public void noMatches() {
                offerBoth(player, item, query, limit, List.of(), alsoAsked, version, this);
            }

            @Override public void loadFailed(LoadException e) {
                Tasks.entity(plugin, player, () ->
                        player.sendMessage("§c" + plugin.getMessageManager()
                                .get(player, "lavaplayer.track.error", String.valueOf(e.getMessage()))));
            }
        });
    }

    private void offerBoth(Player player, ItemStack item, String query, int limit,
                           List<AudioTrack> local,
                           CompletableFuture<List<CustomYoutubeApiResolver.Hit>> alsoAsked,
                           String version, AudioLoadResultHandler handler) {

        Offer offer = offerable(player, item, local, limit);

        List<SearchResults.Entry> shown = new ArrayList<>(offer.tracks().stream()
                .map(found -> new SearchResults.Entry(
                        found, found.getInfo().title, addressOf(found, query)))
                .toList());

        Set<String> already = new java.util.HashSet<>();
        for (AudioTrack found : local) already.add(found.getInfo().identifier);

        for (CustomYoutubeApiResolver.Hit hit : alsoAsked.join()) {
            if (shown.size() >= limit) break;
            if (!already.add(hit.videoId())) continue;
            if (plugin.getPermissions().trackRejection(player, false, hit.lengthMs()) != null) continue;

            // Not readable from this address, so picking it must not retry the direct path.
            trackLoader.routeThroughBackend(hit.videoId());
            shown.add(SearchResults.Entry.remote(hit.title(),
                    "https://www.youtube.com/watch?v=" + hit.videoId(),
                    hit.author(), hit.lengthMs()));
        }

        if (shown.isEmpty()) {
            if (offer.refusal() != null) {
                refuse(player, offer.refusal());
                return;
            }
            String hint = LoadDiagnosis.explain(plugin, player, query);
            Tasks.entity(plugin, player, () -> {
                player.sendMessage("§c" + plugin.getMessageManager().get(player, "lavaplayer.track.notfound"));
                if (hint != null) player.sendMessage("§7" + hint);
            });
            return;
        }

        if (shown.size() == 1 && shown.get(0).track() != null) {
            handler.trackLoaded(shown.get(0).track());
            return;
        }

        Tasks.entity(plugin, player, () ->
                plugin.getSearchResults().show(player, query, shown, kindFor(item), version));
    }

    private record Offer(List<AudioTrack> tracks, String refusal) {
    }

    private Offer offerable(Player player, ItemStack item, List<AudioTrack> results, int limit) {
        List<AudioTrack> allowed = new ArrayList<>();
        String refusal = null;
        boolean horn = GoatHorns.isHorn(item);

        for (AudioTrack found : results) {
            String why = !horn && TrackLoader.isPreviewOnly(found) ? "lavaplayer.track.preview_only"
                    : plugin.getPermissions().trackRejection(
                            player, found.getInfo().isStream, found.getInfo().length);
            if (why == null) {
                allowed.add(found);
                if (allowed.size() >= limit) break;
            } else if (refusal == null) {
                refusal = why;
            }
        }
        return new Offer(allowed, refusal);
    }

    private void refuse(Player player, String refusal) {
        String key = refusal == null ? "lavaplayer.track.notfound"
                : refusal.equals("perms.track_too_long") ? "perms.search_all_too_long"
                : refusal;
        String limit = TimeUtils.format(plugin.getPermissions().maxTrackSeconds() * 1000L);
        Tasks.entity(plugin, player, () ->
                player.sendMessage("§c" + plugin.getMessageManager().get(player, key, limit)));
    }

    public void writePickedTrack(Player player, ItemStack item, AudioTrack track, String address,
                                 String version) {
        if (track == null) {
            loadForDisc(player, item, address, address, version);
            return;
        }
        writeToDisc(player, item, track, address, address, version);
    }

    private String addressOf(AudioTrack track, String query) {

        String local = plugin.getLocalMusic().addressOf(track);
        if (local != null) return local;

        String uri = track.getInfo().uri;
        return uri == null || uri.isBlank() ? query : uri;
    }

    private static boolean usable(String tag) {
        return tag != null && !tag.isBlank()
                && !tag.equals(AudioTrackInfo.UNKNOWN_TITLE)
                && !tag.equals(AudioTrackInfo.UNKNOWN_ARTIST);
    }

    private void writeToDisc(Player player, ItemStack item, AudioTrack track,
                             String query, String resolved, String version) {

        if (GoatHorns.isHorn(item)) {
            String refusal = GoatHorns.refusal(plugin, player, track.getInfo());
            if (refusal != null) {
                Tasks.entity(plugin, player, () -> player.sendMessage("§c" + refusal));
                return;
            }
        }

        // A horn keeps at most a few seconds, which the preview covers.
        if (!GoatHorns.isHorn(item) && TrackLoader.isPreviewOnly(track)) {
            Tasks.entity(plugin, player, () -> player.sendMessage("§c" + plugin.getMessageManager()
                    .get(player, "lavaplayer.track.preview_only")));
            return;
        }

        String rejection = LocalMusicLibrary.isLocalQuery(query) || GoatHorns.isHorn(item) ? null
                : plugin.getPermissions().trackRejection(
                        player, track.getInfo().isStream, track.getInfo().length);
        if (rejection != null) {
            int maxSeconds = plugin.getPermissions().maxTrackSeconds();
            Tasks.entity(plugin, player, () ->
                    player.sendMessage("§c" + plugin.getMessageManager()
                            .get(player, rejection, TimeUtils.format(maxSeconds * 1000L))));
            return;
        }

        String twitchChannel = trackLoader.twitchChannelOf(query);

        String localFile = LocalMusicLibrary.stripPrefix(query);

        String discordFile = trackLoader.discordTitleOf(query);

        String author;
        if (twitchChannel != null) {
            author = "Twitch";
        } else if (discordFile != null) {
            author = usable(track.getInfo().author)
                    ? track.getInfo().author : DiscordSource.ARTIST;
        } else {
            author = track.getInfo().author != null ? track.getInfo().author : "Unknown";
        }

        String title;
        if (twitchChannel != null) {
            title = twitchChannel;
        } else if (localFile != null) {
            title = plugin.getLocalMusic().titleFor(localFile, track.getInfo().title);
        } else if (discordFile != null) {
            title = usable(track.getInfo().title) ? track.getInfo().title : discordFile;
        } else {
            title = track.getInfo().title != null ? track.getInfo().title : "No name";
        }
        if (localFile != null) {
            LocalTrackSettings.Shown shown = plugin.getLocalMusic().shown(query, title, author);
            title = shown.title();
            author = shown.author();
        }
        String authorN = Normalizer.normalize(author, Normalizer.Form.NFC);
        String titleN = Normalizer.normalize(title, Normalizer.Form.NFC);
        storeLater(player, item, track, query, null, titleN, authorN, null, resolved, version);
    }

    private void storeLater(Player player, ItemStack item, AudioTrack track, String query,
                            String fallback, String title, String author, String fetch,
                            String resolved, String version) {
        String videoId = dev.valkdz.cdisc.audio.source.youtube.SabrResolver.videoIdOf(resolved);
        if (videoId == null) {
            videoId = dev.valkdz.cdisc.audio.source.youtube.SabrResolver.videoIdOf(track.getInfo().identifier);
        }

        boolean substituted = trackLoader.wasSubstituted(resolved, track);
        String notice = trackLoader.reuploaded(resolved) ? "age_substituted" : "region_substituted";

        trackLoader.hintLater(videoId, track).whenComplete((hint, ex) ->
                Tasks.entity(plugin, player, () -> {
                    if (substituted) {
                        player.sendMessage("§e" + plugin.getMessageManager()
                                .get(player, "lavaplayer.track." + notice));
                    }
                    stored(player, item, track, query, fallback, title, author, fetch, hint, version);
                }));
    }

    private void stored(Player player, ItemStack captured, AudioTrack track, String query, String fallback,
                        String title, String author, String fetch, ItemUtils.Hint hint, String version) {
        if (captured == TO_LIBRARY) {
            boolean live = track.getInfo().isStream;
            long length = hint != null && hint.lengthMs() > 0 ? hint.lengthMs() : track.getInfo().length;
            TrackLibrary.Track entry = new TrackLibrary.Track(query, fallback, title, author, fetch,
                    live || length == Long.MAX_VALUE ? 0 : Math.max(0, length), live, System.currentTimeMillis(), null);
            plugin.getLibraryGuiManager().announce(player, plugin.getTrackLibrary().add(player.getUniqueId(), entry), entry);
            return;
        }
        ItemStack item = writable(player, captured);
        if (item == null) {
            String hold = plugin.cdiscConfig().isGoatHornEnabled() ? "horn.hold" : "cdisc.hold_disc";
            player.sendMessage("§c" + plugin.getMessageManager().get(player, hold));
            return;
        }

        dev.valkdz.cdisc.api.event.DiscCreateEvent event = new dev.valkdz.cdisc.api.event.DiscCreateEvent(
                player, item, fallback != null ? fallback : query, title, author, track.getInfo().length);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) return;

        ItemUtils.saveTrackToDisc(player, item, query, fallback, title, author, fetch, hint,
                GoatHorns.isHorn(item) ? null : version);
        long length = track.getInfo().length;
        if (!GoatHorns.isHorn(item)) {
            player.sendMessage("§a" + plugin.getMessageManager()
                    .track(player, "lavaplayer.track.loaded", 1, title, author, TimeUtils.format(length)));
            return;
        }

        long clip = GoatHorns.record(plugin, player, item, length);
        if (plugin.getHornPlayer() != null) plugin.getHornPlayer().prefetch(item);
        player.sendMessage("§a" + plugin.getMessageManager()
                .track(player, "horn.recorded", 1, title, author, TimeUtils.format(clip)));
        if (GoatHorns.trimmed(length, clip)) {
            player.sendMessage("§e" + plugin.getMessageManager()
                    .get(player, "horn.trimmed", TimeUtils.format(length), TimeUtils.format(clip)));
        }
    }

    // The stack taken when the command ran is split off into a new one as soon as the player
    // moves it and is left empty, so a load that took a while writes into what is held now.
    private ItemStack writable(Player player, ItemStack captured) {
        if (captured != null && !captured.getType().isAir() && captured.getAmount() > 0) return captured;
        ItemStack disc = ItemUtils.getDiscInHand(player);
        return disc != null ? disc : GoatHorns.inHand(plugin, player);
    }

    public void startPlaying(Block block, String query) {
        startPlaying(block, query, null, null, null, null);
    }

    public void startPlaying(Block block, String query, String fallbackQuery, String discTitle, String discAuthor) {
        startPlaying(block, query, fallbackQuery, discTitle, discAuthor, null);
    }

    public void startPlaying(Block block, String query, String fallbackQuery, String discTitle, String discAuthor,
                             String musicFetch) {
        startPlaying(block, query, fallbackQuery, discTitle, discAuthor, musicFetch, 0L);
    }

    public void startPlaying(Block block, String query, String fallbackQuery, String storedTitle, String storedAuthor,
                             String musicFetch, long startAtMs) {
        LocalTrackSettings.Shown shown = plugin.getLocalMusic().shown(query, storedTitle, storedAuthor);
        String discTitle = shown.title();
        String discAuthor = shown.author();
        // The anchor entity is spawned below, so a call arriving from a loader thread has
        // to be handed to whichever thread owns this jukebox first.
        if (!Tasks.owns(block.getLocation())) {
            Tasks.region(plugin, block, () -> startPlaying(block, query, fallbackQuery,
                    discTitle, discAuthor, musicFetch, startAtMs));
            return;
        }

        String resolved = trackLoader.resolveQuery(query);
        if (resolved == null || voiceBackend == null) return;

        // A start that skipped the disc-insert listener (resume after restart, API, queue) must still
        // hide the vanilla song, which any later Jukebox.update() would otherwise restart out loud.
        JukeboxListener listener = plugin.getJukeboxListener();
        if (listener != null) listener.markCustomDisc(block);

        // Anything left here would keep playing unheard and make the next disc
        // look like it is already running.
        if (hasActiveSession(block)) stopPlaying(block, getGeneration(block));

        AudioPlayer player = trackLoader.createPlayer();

        SoundAnchor anchor = anchorManager.createFor(block);

        boolean synced = plugin.getSpeakerGroupManager().isMain(block);
        VoiceSession voiceSession = synced
                ? voiceBackend.createSyncedEntitySession(anchor.entity(), effectiveDistance(block))
                : voiceBackend.createEntitySession(anchor.entity(), effectiveDistance(block));

        if (voiceSession == null) {
            anchor.remove();
            return;
        }
        anchors.put(block, anchor);

        int gen = generations.incrementAndGet();

        AudioSession session = new AudioSession(player, voiceSession, discTitle, discAuthor);
        sessions.put(block, Collections.singletonList(session));
        generation.put(block, gen);

        attachSpeakers(block, session);
        applySpeakerSettings(block);

        BlockRef ref = new BlockRef(block);
        blockRefs.put(block, ref);

        long fadeMs = crossfadeMs();
        if (fadeMs > 0) {
            session.watchEnd(fadeMs + CROSSFADE_PRELOAD_MS, () -> Tasks.region(plugin, ref.get(),
                    () -> prepareCrossfade(ref.get(), gen, session, fadeMs)));
        }

        AudioLoadResultHandler handler = new AudioLoadResultHandler() {
            @Override public void trackLoaded(AudioTrack track) {
                if (generation.getOrDefault(ref.get(), 0) != gen) return;
                if (TrackLoader.isPreviewOnly(track)) {
                    previewOnly(track);
                    fallBack(ref, gen, fallbackQuery, discTitle, discAuthor);
                    return;
                }

                if (startAtMs > 0 && track.isSeekable() && startAtMs < track.getDuration()) {
                    track.setPosition(startAtMs);
                }
                player.playTrack(track);
                player.setVolume(volumeFor(track));
                CDiscMetrics.recordTrackPlayed(track.getSourceManager() != null
                        ? track.getSourceManager().getSourceName() : null);
                player.addListener(trackEvents(ref, gen, session, resolved));

                broadcaster.broadcast(ref.get(), audibleOrigin(ref.get()), track, discTitle, discAuthor,
                        (int) effectiveDistance(ref.get()), PlaybackManager.this::hasActiveSession);
                announce(ref.get(), track, discTitle, discAuthor, TrackStartEvent.Cause.DISC);
            }

            @Override public void playlistLoaded(AudioPlaylist p) {
                if (!p.getTracks().isEmpty()) trackLoaded(p.getTracks().get(0));
            }

            @Override public void noMatches() {
                fallBack(ref, gen, fallbackQuery, discTitle, discAuthor);
            }

            @Override public void loadFailed(LoadException e) {
                plugin.getLogger().log(java.util.logging.Level.WARNING,
                        "Loading a disc's track failed, trying its fallback", e);
                fallBack(ref, gen, fallbackQuery, discTitle, discAuthor);
            }
        };

        // Before the load, so a track that loads at once still finds the version its disc asks for.
        prepareVersions(block, resolved, discTitle, discAuthor);
        trackLoader.load(resolved, musicFetch, discTitle, discAuthor, handler);
    }

    public void prepareVersions(Block block, ItemStack disc) {
        ItemUtils.DiscData data = ItemUtils.readDiscData(disc);
        if (data == null || data.query() == null) return;
        LocalTrackSettings.Shown shown = plugin.getLocalMusic().shown(data.query(), data.title(), data.author());
        TrackVersions versions = plugin.getTrackVersions();
        if (versions != null) {
            versions.prepare(block, trackLoader.resolveQuery(data.query()), shown.title(), shown.author(), data.version());
        }
    }

    private void prepareVersions(Block block, String resolved, String title, String author) {
        TrackVersions versions = plugin.getTrackVersions();
        if (versions != null) versions.prepare(block, resolved, title, author, wantedVersion(block, resolved));
    }

    // Every disc that plays is the current slot of its jukebox's queue by now.
    private String wantedVersion(Block block, String resolved) {
        DiscQueue queue = queues.get(block);
        ItemUtils.DiscData data = queue == null ? null : ItemUtils.readDiscData(queue.getCurrent());
        if (data == null || data.version() == null) return null;
        return java.util.Objects.equals(trackLoader.resolveQuery(data.query()), resolved) ? data.version() : null;
    }

    // The disc in the queue and its copy in the jukebox change together, or the next restore
    // would find them different and queue the jukebox's copy a second time.
    public void forgetWantedVersion(Block block) {
        DiscQueue queue = queues.get(block);
        ItemStack current = queue == null ? null : queue.getCurrent();
        if (current != null && ItemUtils.dropVersion(current)) queue.setSlot(queue.getCurrentIndex(), current);
        if (block.getState() instanceof org.bukkit.block.Jukebox jukebox && jukebox.hasRecord()) {
            ItemStack record = jukebox.getRecord();
            if (ItemUtils.dropVersion(record)) plugin.getJukeboxListener().rewriteRecord(block, record);
        }
    }

    public void tellListeners(Block block, java.util.function.Function<Player, String> message) {
        Location origin = audibleOrigin(block);
        double reach = effectiveDistance(block);
        for (Player listener : Bukkit.getOnlinePlayers()) {
            if (!dev.valkdz.cdisc.config.PlayerPrefs.showsTrackMessages(listener)) continue;
            if (!listener.getWorld().equals(origin.getWorld())) continue;
            if (listener.getLocation().distanceSquared(origin) > reach * reach) continue;
            Tasks.onEntity(plugin, listener, () -> listener.sendMessage(message.apply(listener)));
        }
    }

    private AudioEventAdapter trackEvents(BlockRef ref, int gen, AudioSession session, String resolved) {
        return new AudioEventAdapter() {
            @Override
            public void onTrackEnd(AudioPlayer p, AudioTrack t, AudioTrackEndReason r) {
                if (generation.getOrDefault(ref.get(), 0) != gen) return;
                if (session.getPlayer() != p) return;

                if (t.getInfo().isStream
                        && (r == AudioTrackEndReason.FINISHED || r == AudioTrackEndReason.LOAD_FAILED)
                        && session.allowStreamReconnect()) {
                    p.playTrack(t.makeClone());
                    return;
                }

                if (r == AudioTrackEndReason.LOAD_FAILED
                        && trackLoader.hasNextSource(t, resolved)) {

                    Bukkit.getLogger().warning("[CDisc] " + t.getUserData() + " could not play "
                            + "this track; trying the next source...");
                    trackLoader.nextSourceAsync(t, resolved, replacement -> {
                        if (generation.getOrDefault(ref.get(), 0) != gen) return;
                        if (replacement == null) {
                            Bukkit.getLogger().severe("[CDisc] Nothing else could serve it either.");
                            Tasks.region(plugin, ref.get(), () -> advanceOrStop(ref.get(), gen));
                            return;
                        }
                        p.playTrack(replacement);
                    });
                    return;
                }

                if (r != AudioTrackEndReason.FINISHED) return;

                if (getRepeatMode(ref.get()) == RepeatMode.TRACK) {
                    AudioTrack again = t.makeClone();
                    p.playTrack(again);
                    announce(ref.get(), again, session.getDiscTitle(), session.getDiscAuthor(),
                            TrackStartEvent.Cause.REPEAT);
                    return;
                }

                Tasks.region(plugin, ref.get(), () -> advanceOrStop(ref.get(), gen));
            }

            @Override
            public void onTrackException(AudioPlayer p, AudioTrack t, LoadException e) {

                boolean willRetry = trackLoader.hasNextSource(t, resolved);

                String reason = e.getMessage() == null ? "" : e.getMessage().split("\n", 2)[0];
                Bukkit.getLogger().warning("[CDisc] Playback failed for \""
                        + t.getInfo().title + "\" (" + t.getInfo().uri + ", via "
                        + t.getSourceManager().getSourceName() + "): " + reason);

                if (!willRetry) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    plugin.getLogger().log(java.util.logging.Level.WARNING,
                            "Playing \"" + t.getInfo().title + "\" failed", cause);
                    warnOperators(t);
                }
            }

            @Override
            public void onTrackStuck(AudioPlayer p, AudioTrack t, long thresholdMs) {
                if (t instanceof dev.valkdz.cdisc.feature.broadcast.BroadcastTrack) return;
                Bukkit.getLogger().warning("[CDisc] Track stalled (no frames for over "
                        + thresholdMs + "ms): \"" + t.getInfo().title + "\" ("
                        + t.getInfo().uri + ", via "
                        + t.getSourceManager().getSourceName() + ")");
            }
        };
    }

    public int crossfadeSeconds() {
        return (int) (crossfadeMs() / 1000L);
    }

    private long crossfadeMs() {
        return plugin.cdiscConfig().getCrossfadeSeconds() * 1000L;
    }

    private void prepareCrossfade(Block block, int gen, AudioSession session, long fadeMs) {
        if (generation.getOrDefault(block, 0) != gen || !getSessions(block).contains(session)) return;

        RepeatMode mode = getRepeatMode(block);
        DiscQueue queue = queues.get(block);
        if (mode == RepeatMode.TRACK || queue == null || !queue.isCrossfade()) return;

        int current = queue.getCurrentIndex();
        boolean shuffle = isShuffle(block);
        int nextIndex = shuffle ? randomOther(queue, current) : queue.nextFilledAfter(current);
        if (nextIndex < 0 && mode == RepeatMode.QUEUE) nextIndex = queue.firstFilled();
        if (nextIndex < 0 || nextIndex == current) return;
        int next = nextIndex;

        ItemStack disc = queue.getSlot(next);
        ItemUtils.DiscData data = ItemUtils.readDiscData(disc);
        trackLoader.remember(data);
        if (data == null) return;
        // A disc that asks for another version starts on its own: the fade-in does not pass its wish on.
        TrackVersions versions = plugin.getTrackVersions();
        if (data.version() != null && versions != null && versions.isEnabled()) return;
        String resolved = trackLoader.resolveQuery(data.query());
        if (resolved == null) return;

        LocalTrackSettings.Shown shown = plugin.getLocalMusic().shown(data.query(), data.title(), data.author());
        String title = shown.title() != null ? Normalizer.normalize(shown.title(), Normalizer.Form.NFC) : null;
        String author = shown.author() != null ? Normalizer.normalize(shown.author(), Normalizer.Form.NFC) : null;

        int revision = queue.getRevision();
        BlockRef ref = blockRefs.get(block);
        AudioPlayer incoming = trackLoader.createPlayer();
        incoming.setPaused(true);

        trackLoader.load(resolved, data.fetch(), title, author, new AudioLoadResultHandler() {
            @Override public void trackLoaded(AudioTrack track) {
                Block here = here(ref, block);
                if (generation.getOrDefault(here, 0) != gen || !getSessions(here).contains(session)
                        || TrackLoader.isPreviewOnly(track)) {
                    incoming.destroy();
                    return;
                }
                incoming.playTrack(track);
                incoming.setVolume(volumeFor(track));
                incoming.addListener(trackEvents(ref, gen, session, resolved));
                session.stage(incoming, fadeMs, title, author,
                        () -> queue.getRevision() == revision
                                && getRepeatMode(here(ref, block)) == mode
                                && isShuffle(here(ref, block)) == shuffle,
                        () -> Tasks.region(plugin, here(ref, block),
                                () -> crossfaded(here(ref, block), gen, queue, next, disc, track, title, author)));
            }

            @Override public void playlistLoaded(AudioPlaylist p) {
                if (p.getTracks().isEmpty()) {
                    incoming.destroy();
                } else {
                    trackLoaded(p.getTracks().get(0));
                }
            }

            @Override public void noMatches() {
                incoming.destroy();
            }

            @Override public void loadFailed(LoadException e) {
                incoming.destroy();
            }
        });
    }

    private void crossfaded(Block block, int gen, DiscQueue queue, int next, ItemStack disc,
                            AudioTrack track, String title, String author) {
        if (generation.getOrDefault(block, 0) != gen) return;

        int current = queue.getCurrentIndex();
        if (current >= 0 && current != next && queue.getSlot(current) != null) {
            switch (queue.getPolicy()) {
                case EJECT -> {
                    ItemStack finished = queue.getSlot(current);
                    queue.setSlot(current, null);
                    dropDisc(block, finished);
                }
                case MOVE_TO_END -> queue.moveToEnd(current);
                case NOTHING -> { }
            }
        }
        queue.setCurrentIndex(next);

        plugin.getJukeboxListener().swapDiscVisual(block, disc);
        broadcaster.broadcast(block, audibleOrigin(block), track, title, author,
                (int) effectiveDistance(block), this::hasActiveSession);
        refreshQueueGuis(block);
        fireTrackStart(block, track, title, author, TrackStartEvent.Cause.CROSSFADE);
    }

    private void announce(Block block, AudioTrack track, String title, String author, TrackStartEvent.Cause cause) {
        if (block == null) return;
        Tasks.region(plugin, block, () -> fireTrackStart(block, track, title, author, cause));
    }

    private void fireTrackStart(Block block, AudioTrack track, String title, String author,
                                TrackStartEvent.Cause cause) {
        if (!hasActiveSession(block)) return;
        String shownTitle = title != null ? title : track.getInfo().title;
        String shownAuthor = author != null ? author : track.getInfo().author;
        String source = track.getSourceManager() != null ? track.getSourceManager().getSourceName() : null;
        Bukkit.getPluginManager().callEvent(new TrackStartEvent(block, shownTitle, shownAuthor,
                track.getInfo().uri, track.getInfo().isStream ? -1L : track.getDuration(),
                track.getInfo().isStream, source, cause));
    }

    private void previewOnly(AudioTrack track) {
        plugin.getLogger().warning("SoundCloud now serves only a 30-second preview of \""
                + track.getInfo().title + "\" (" + track.getInfo().uri + "), so it is skipped");
    }

    // Load callbacks arrive on a loader thread, and both halves spawn and remove
    // entities, which the server refuses off the main thread.
    private void fallBack(BlockRef ref, int gen, String fallbackQuery, String discTitle, String discAuthor) {
        Tasks.region(plugin, ref.get(), () -> {
            if (generation.getOrDefault(ref.get(), 0) != gen) return;
            stopPlaying(ref.get(), gen);
            if (fallbackQuery != null) {
                startPlaying(ref.get(), fallbackQuery, null, discTitle, discAuthor, null);
            }
        });
    }

    public void setOnSessionEnded(Consumer<Block> callback) {
        this.onSessionEnded = callback;
    }

    public void stopPlaying(Block block, int gen) {
        if (generation.getOrDefault(block, 0) != gen) return;
        if (!Tasks.owns(block.getLocation())) {
            Tasks.region(plugin, block, () -> stopPlaying(block, gen));
            return;
        }
        List<AudioSession> list = sessions.remove(block);
        if (list != null) list.forEach(AudioSession::stop);
        detachSpeakers(block);
        removeAnchor(block);
        generation.remove(block);
        failedInRow.remove(block);
        blockRefs.remove(block);
        repeatModes.remove(block);
        shuffled.remove(block);
        beaconRangeLevel.remove(block);
        if (onSessionEnded != null) onSessionEnded.accept(block);
        if (list != null) Bukkit.getPluginManager().callEvent(new PlaybackStopEvent(block));
    }

    public boolean isPlaying(Block block) {
        List<AudioSession> list = sessions.get(block);
        return list != null && !list.isEmpty() && !list.get(0).getPlayer().isPaused();
    }

    public java.util.Set<Block> activeBlocks() {
        return new java.util.HashSet<>(sessions.keySet());
    }

    public java.util.Set<Block> activeBlockView() {
        return Collections.unmodifiableSet(sessions.keySet());
    }

    public boolean hasActiveSession(Block block) {
        List<AudioSession> list = sessions.get(block);
        return list != null && !list.isEmpty();
    }

    public void togglePause(Block block) {
        List<AudioSession> list = sessions.get(block);
        if (list == null || list.isEmpty()) return;
        AudioPlayer p = list.get(0).getPlayer();
        p.setPaused(!p.isPaused());
    }

    public void setPaused(Block block, boolean paused) {
        List<AudioSession> list = sessions.get(block);
        if (list == null || list.isEmpty()) return;
        list.get(0).getPlayer().setPaused(paused);
    }

    public boolean isPaused(Block block) {
        List<AudioSession> list = sessions.get(block);
        return list != null && !list.isEmpty() && list.get(0).getPlayer().isPaused();
    }

    public ItemStack nextDisc(Block block) {
        DiscQueue queue = queues.get(block);
        if (queue == null || queue.isEmpty()) return null;

        if (isShuffle(block)) return null;

        int current = queue.getCurrentIndex();
        if (getRepeatMode(block) == RepeatMode.TRACK) {
            return current >= 0 ? queue.getSlot(current) : null;
        }

        int next = queue.nextFilledAfter(current);
        if (next < 0 && getRepeatMode(block) == RepeatMode.QUEUE) {
            next = queue.firstFilled();
        }
        return next >= 0 ? queue.getSlot(next) : null;
    }

    public boolean isShuffle(Block block) {
        return shuffled.contains(block);
    }

    public boolean toggleShuffle(Block block) {
        if (shuffled.remove(block)) return false;
        shuffled.add(block);
        return true;
    }

    public void setShuffle(Block block, boolean on) {
        if (on) {
            shuffled.add(block);
        } else {
            shuffled.remove(block);
        }
    }

    public java.util.Set<Block> blocksWithPlaybackModes() {
        java.util.Set<Block> blocks = new java.util.LinkedHashSet<>(repeatModes.keySet());
        blocks.addAll(shuffled);
        return blocks;
    }

    private int randomOther(DiscQueue queue, int current) {
        java.util.List<Integer> choices = new java.util.ArrayList<>();
        for (int i = 0; i < DiscQueue.CAPACITY; i++) {
            if (i == current || queue.getSlot(i) == null) continue;
            choices.add(i);
        }
        if (choices.isEmpty()) return current >= 0 && queue.getSlot(current) != null ? current : -1;
        return choices.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(choices.size()));
    }

    public RepeatMode getRepeatMode(Block block) {
        return repeatModes.getOrDefault(block, RepeatMode.OFF);
    }

    public void setRepeatMode(Block block, RepeatMode mode) {
        if (mode == RepeatMode.OFF) {
            repeatModes.remove(block);
        } else {
            repeatModes.put(block, mode);
        }
    }

    public RepeatMode cycleRepeat(Block block) {
        RepeatMode next = getRepeatMode(block).next();
        if (next == RepeatMode.OFF) {
            repeatModes.remove(block);
        } else {
            repeatModes.put(block, next);
        }
        return next;
    }

    public DiscQueue getQueue(Block block) {
        DiscQueue live = queues.get(block);
        if (live != null) return live;

        DiscQueue restored = queueStore.take(block);
        if (restored == null) restored = queueStore.readBlock(block);
        if (restored == null) return null;
        queues.put(block, restored);
        return restored;
    }

    public DiscQueue liveQueue(Block block) {
        return queues.get(block);
    }

    public DiscQueue getOrCreateQueue(Block block) {
        DiscQueue queue = getQueue(block);
        return queue != null ? queue : queues.computeIfAbsent(block, b -> new DiscQueue());
    }

    public List<ItemStack> drainQueue(Block block) {
        DiscQueue queue = getQueue(block);
        queues.remove(block);

        queueStore.forget(block);
        queueStore.clearBlock(block);
        savedRevisions.remove(block);
        return queue == null ? Collections.emptyList() : queue.drainAll();
    }

    public void handlePhysicalEject(Block block) {
        DiscQueue queue = getQueue(block);
        if (queue != null) {
            int current = queue.getCurrentIndex();
            if (current >= 0) queue.setSlot(current, null);
            queue.setCurrentIndex(-1);
            dropQueueIfEmpty(block, queue);
            refreshQueueGuis(block);
        }

        // Playback started from the GUI never starts the vanilla song, so no record-stop event follows.
        if (hasActiveSession(block)) stopPlaying(block, getGeneration(block));
    }

    public void releaseCurrentDisc(Block block, ItemStack disc) {
        DiscQueue queue = getQueue(block);
        if (queue != null) queue.setCurrentIndex(-1);

        if (block.getState() instanceof Jukebox jukebox && disc.isSimilar(jukebox.getRecord())) {
            plugin.getJukeboxListener().clearPhysicalRecord(block);
        }
    }

    // The record-start packet reaches every player nearby and each one asks for a start, so a
    // seed must be idempotent or a disc that fails to start leaves extra copies in the queue.
    public void seedQueue(Block block, ItemStack currentDisc) {
        seedQueue(block, currentDisc, true);
    }

    public void seedQueue(Block block, ItemStack currentDisc, boolean restoring) {
        DiscQueue queue = getOrCreateQueue(block);

        if (restoring) {
            int saved = queue.getCurrentIndex();
            if (saved >= 0 && currentDisc != null && currentDisc.isSimilar(queue.getSlot(saved))) {
                return;
            }
        }

        int slot = queue.firstEmpty();
        if (slot < 0) {

            plugin.getJukeboxListener().clearPhysicalRecord(block);
            dropDisc(block, currentDisc);
            return;
        }

        queue.setSlot(slot, currentDisc);
        queue.setCurrentIndex(slot);
    }

    private void advanceOrStop(Block block, int gen) {
        if (generation.getOrDefault(block, 0) != gen) return;

        DiscQueue queue = queues.get(block);
        RepeatMode mode = getRepeatMode(block);
        boolean currentEjected = false;

        if (queue != null && !queue.isEmpty()) {
            int cur = queue.getCurrentIndex();
            if (cur >= 0 && queue.getSlot(cur) != null) {
                switch (queue.getPolicy()) {
                    case EJECT -> {
                        ItemStack finished = queue.getSlot(cur);
                        queue.setSlot(cur, null);
                        dropDisc(block, finished);
                        currentEjected = true;
                    }
                    case MOVE_TO_END -> queue.moveToEnd(cur);
                    case NOTHING -> { }
                }
            }

            int next = isShuffle(block) ? randomOther(queue, cur) : queue.nextFilledAfter(cur);
            if (next < 0 && mode == RepeatMode.QUEUE) {
                next = queue.firstFilled();
            }
            if (next >= 0) {
                playQueueIndex(block, queue, next, gen);
                return;
            }
        }

        if (currentEjected) {
            plugin.getJukeboxListener().clearPhysicalRecord(block);
        }
        handOverToChest(block, failedInRow.getOrDefault(block, 0) > 0);
        if (block.getState() instanceof Jukebox jukebox) {
            jukebox.stopPlaying();
        }
        stopPlaying(block, gen);
    }

    private void playQueueIndex(Block block, DiscQueue queue, int index, int gen) {
        queue.setCurrentIndex(index);
        ItemStack disc = queue.getSlot(index);
        ItemUtils.DiscData data = ItemUtils.readDiscData(disc);
        trackLoader.remember(data);
        if (data == null) {

            queue.setSlot(index, null);
            dropDisc(block, disc);
            advanceOrStop(block, gen);
            return;
        }

        List<AudioSession> list = sessions.get(block);
        if (list == null || list.isEmpty()) {

            startPlaying(block, data.query(), data.fallback(), data.title(), data.author(), data.fetch());
            return;
        }
        AudioSession session = list.get(0);
        session.dropStaged();

        LocalTrackSettings.Shown shown = plugin.getLocalMusic().shown(data.query(), data.title(), data.author());
        String title = shown.title() != null ? Normalizer.normalize(shown.title(), Normalizer.Form.NFC) : null;
        String author = shown.author() != null ? Normalizer.normalize(shown.author(), Normalizer.Form.NFC) : null;
        session.setDiscMeta(title, author);

        plugin.getJukeboxListener().swapDiscVisual(block, disc);

        loadInto(block, session.getPlayer(), data.query(), data.fallback(), title, author, data.fetch(), gen);
        refreshQueueGuis(block);
    }

    private void loadInto(Block block, AudioPlayer player, String query, String fallback,
                          String title, String author, String fetch, int gen) {

        BlockRef ref = blockRefs.get(block);
        String resolved = trackLoader.resolveQuery(query);
        if (resolved == null) {
            Tasks.region(plugin, block, () -> advanceOrStop(block, gen));
            return;
        }
        prepareVersions(block, resolved, title, author);
        trackLoader.load(resolved, fetch, title, author, new AudioLoadResultHandler() {
            @Override public void trackLoaded(AudioTrack track) {
                if (generation.getOrDefault(here(ref, block), 0) != gen) return;
                if (TrackLoader.isPreviewOnly(track)) {
                    previewOnly(track);
                    noMatches();
                    return;
                }
                failedInRow.remove(here(ref, block));
                player.playTrack(track);
                player.setVolume(volumeFor(track));
                broadcaster.broadcast(here(ref, block), audibleOrigin(here(ref, block)), track, title, author,
                        (int) effectiveDistance(here(ref, block)), PlaybackManager.this::hasActiveSession);
                Tasks.region(plugin, here(ref, block), () -> refreshQueueGuis(here(ref, block)));
                announce(here(ref, block), track, title, author, TrackStartEvent.Cause.QUEUE);
            }

            @Override public void playlistLoaded(AudioPlaylist p) {
                if (!p.getTracks().isEmpty()) trackLoaded(p.getTracks().get(0));
            }

            @Override public void noMatches() {
                if (fallback != null) {
                    loadInto(here(ref, block), player, fallback, null, title, author, null, gen);
                } else {
                    Tasks.region(plugin, here(ref, block), () -> skipFailed(here(ref, block), gen));
                }
            }

            @Override public void loadFailed(LoadException e) {
                if (fallback != null) {
                    loadInto(here(ref, block), player, fallback, null, title, author, null, gen);
                } else {
                    Tasks.region(plugin, here(ref, block), () -> skipFailed(here(ref, block), gen));
                }
            }
        });
    }

    // An ejecting queue drains itself; one that keeps its discs would cycle failures forever.
    private void skipFailed(Block block, int gen) {
        if (generation.getOrDefault(block, 0) != gen) return;

        DiscQueue queue = queues.get(block);
        int failed = failedInRow.merge(block, 1, Integer::sum);
        if (queue == null || queue.getPolicy() == PlayedPolicy.EJECT || failed < queue.filledCount()) {
            advanceOrStop(block, gen);
            return;
        }

        Bukkit.getLogger().warning("[CDisc] None of the " + queue.filledCount()
                + " discs in this jukebox's queue could load; stopping it.");
        handOverToChest(block, true);
        if (block.getState() instanceof Jukebox jukebox) {
            jukebox.stopPlaying();
        }
        stopPlaying(block, gen);
    }

    public boolean playInsertedDisc(Block block) {
        if (!(block.getState() instanceof org.bukkit.block.Jukebox jukebox)) return false;
        if (!jukebox.hasRecord()) return false;

        ItemStack record = jukebox.getRecord();
        ItemUtils.DiscData data = ItemUtils.readDiscData(record);
        trackLoader.remember(data);
        if (data == null || data.query() == null) return false;

        seedQueue(block, record.clone());
        startPlaying(block, data.query(), data.fallback(),
                data.title(), data.author(), data.fetch());
        return true;
    }

    public void playQueueEntry(Block block, int index) {
        DiscQueue queue = queues.get(block);
        if (queue == null || queue.getSlot(index) == null) return;
        if (!hasActiveSession(block)) {
            startQueueEntry(block, queue, index);
            return;
        }
        playQueueIndex(block, queue, index, getGeneration(block));
    }

    private void startQueueEntry(Block block, DiscQueue queue, int index) {
        ItemStack disc = queue.getSlot(index);
        ItemUtils.DiscData data = ItemUtils.readDiscData(disc);
        trackLoader.remember(data);
        if (data == null) return;

        queue.setCurrentIndex(index);

        plugin.getJukeboxListener().swapDiscVisual(block, disc);

        // Must stay in this tick: the record-start event the swap above emits would
        // otherwise find no session and seed a second copy of this disc into the queue.
        startPlaying(block, data.query(), data.fallback(), data.title(), data.author(), data.fetch());
    }

    public void skipToNext(Block block) {
        DiscQueue queue = queues.get(block);
        if (queue == null) return;
        int next = queue.nextFilledAfter(queue.getCurrentIndex());
        if (next < 0) next = queue.firstFilled();
        if (next >= 0) playQueueEntry(block, next);
    }

    public void skipToPrevious(Block block) {
        DiscQueue queue = queues.get(block);
        if (queue == null) return;
        int prev = queue.prevFilledBefore(queue.getCurrentIndex());
        if (prev < 0) prev = queue.lastFilled();
        if (prev >= 0) playQueueEntry(block, prev);
    }

    public void rebindAnchor(Block block, Location where) {
        if (where == null || where.getWorld() == null || voiceBackend == null) return;
        if (!Tasks.owns(where)) {
            Tasks.region(plugin, where, () -> rebindAnchor(block, where));
            return;
        }

        SoundAnchor anchor = anchors.get(block);
        List<AudioSession> playing = sessions.get(block);
        if (anchor == null || playing == null || playing.isEmpty()) return;
        if (anchor.inWorld(where.getWorld())) return;

        // The voice channel is tied to the anchor entity, and an entity cannot follow a
        // player into another world, so both are built again on the other side.
        rebuildAnchor(block, anchor, playing, where);
    }

    public void reviveAnchors(org.bukkit.Chunk chunk) {
        if (voiceBackend == null) return;

        for (Map.Entry<Block, SoundAnchor> entry : anchors.entrySet()) {
            Block block = entry.getKey();
            SoundAnchor anchor = entry.getValue();
            if (!inChunk(block, chunk) || anchor.isAlive()) continue;
            if (plugin.getPortableJukeboxManager() != null
                    && plugin.getPortableJukeboxManager().isCarried(block)) continue;

            List<AudioSession> playing = sessions.get(block);
            if (playing == null || playing.isEmpty()) continue;
            rebuildAnchor(block, anchor, playing, block.getLocation().add(0.5, 0.5, 0.5));
        }

        for (Map.Entry<Block, Map<Block, SpeakerOutput>> entry : speakerOutputs.entrySet()) {
            for (Map.Entry<Block, SpeakerOutput> output : entry.getValue().entrySet()) {
                if (!inChunk(output.getKey(), chunk) || output.getValue().anchor().isAlive()) continue;
                detachSpeakerLive(entry.getKey(), output.getKey());
                attachSpeakerLive(entry.getKey(), output.getKey());
            }
        }
    }

    public boolean hasDeadAnchorIn(org.bukkit.Chunk chunk) {
        for (Map.Entry<Block, SoundAnchor> entry : anchors.entrySet()) {
            if (inChunk(entry.getKey(), chunk) && !entry.getValue().isAlive()) return true;
        }
        for (Map<Block, SpeakerOutput> attached : speakerOutputs.values()) {
            for (Map.Entry<Block, SpeakerOutput> output : attached.entrySet()) {
                if (inChunk(output.getKey(), chunk) && !output.getValue().anchor().isAlive()) return true;
            }
        }
        return false;
    }

    private static boolean inChunk(Block block, org.bukkit.Chunk chunk) {
        return block.getWorld().equals(chunk.getWorld())
                && block.getX() >> 4 == chunk.getX() && block.getZ() >> 4 == chunk.getZ();
    }

    private void rebuildAnchor(Block block, SoundAnchor anchor, List<AudioSession> playing, Location where) {
        anchorManager.moveTo(anchor, where);

        boolean synced = plugin.getSpeakerGroupManager().isMain(block);
        for (AudioSession session : playing) {
            VoiceSession fresh = synced
                    ? voiceBackend.createSyncedEntitySession(anchor.entity(), effectiveDistance(block))
                    : voiceBackend.createEntitySession(anchor.entity(), effectiveDistance(block));

            session.replaceVoiceSession(fresh);
        }
        applySpeakerSettings(block);
    }

    public void relocateSession(Block from, Block to) {
        if (from.equals(to)) return;

        moveEntry(sessions, from, to);
        moveEntry(generation, from, to);
        moveEntry(repeatModes, from, to);
        moveEntry(queues, from, to);
        moveEntry(beaconRangeLevel, from, to);
        Integer beacon = beaconRangeLevel.get(to);
        if (beacon != null) storeBeaconRangeLevel(to, beacon);
        moveEntry(anchors, from, to);

        if (shuffled.remove(from)) shuffled.add(to);

        savedRevisions.remove(from);
        queueStore.forget(from);
        queueStore.clearBlock(from);
        queueStore.forget(to);

        moveEntry(blockRefs, from, to);
        BlockRef ref = blockRefs.get(to);
        if (ref != null) ref.block = to;
        if (plugin.getTrackVersions() != null) plugin.getTrackVersions().relocate(from, to);
    }

    private static <V> void moveEntry(Map<Block, V> map, Block from, Block to) {
        V value = map.remove(from);
        if (value != null) map.put(to, value);
    }

    public int queueSize(Block block) {
        DiscQueue queue = queues.get(block);
        return queue == null ? 0 : queue.filledCount();
    }

    private void dropDisc(Block block, ItemStack disc) {
        if (disc == null || ItemUtils.isLocked(disc)) return;
        org.bukkit.Location loc = block.getLocation().add(0.5, ChestPlaylist.dropHeight(block) + 0.1, 0.5);
        block.getWorld().dropItemNaturally(loc, disc);
    }

    private void refreshQueueGuis(Block block) {
        plugin.getQueueGuiManager().refreshOpen(block);
    }

    public float getBaseDistance() {
        return distance;
    }

    public int getBeaconRangeLevel(Block block) {
        Integer known = beaconRangeLevel.get(block);
        if (known != null) return known;
        // Asked from track threads too; a block entity may only be read by its owner thread.
        if (!Tasks.owns(block.getLocation()) || !(block.getState() instanceof Jukebox jukebox)) return 0;

        Integer stored = jukebox.getPersistentDataContainer()
                .get(beaconKey, org.bukkit.persistence.PersistentDataType.INTEGER);
        int level = stored == null ? 0 : Math.max(0, stored);
        beaconRangeLevel.put(block, level);
        return level;
    }

    private void storeBeaconRangeLevel(Block block, int level) {
        if (!Tasks.owns(block.getLocation())) {
            if (plugin.isEnabled()) Tasks.region(plugin, block, () -> storeBeaconRangeLevel(block, level));
            return;
        }
        if (!(block.getState() instanceof Jukebox jukebox)) return;

        org.bukkit.persistence.PersistentDataContainer pdc = jukebox.getPersistentDataContainer();
        if (level <= 0) {
            if (!pdc.has(beaconKey, org.bukkit.persistence.PersistentDataType.INTEGER)) return;
            pdc.remove(beaconKey);
        } else {
            pdc.set(beaconKey, org.bukkit.persistence.PersistentDataType.INTEGER, level);
        }
        JukeboxListener.updateQuietly(jukebox);
    }

    public float effectiveDistance(Block block) {
        int boost = plugin.cdiscConfig().getBeaconRangeBoost(getBeaconRangeLevel(block));
        return distance + boost;
    }

    public void setBeaconRangeLevel(Block block, int level) {
        level = Math.max(0, level);
        beaconRangeLevel.put(block, level);
        storeBeaconRangeLevel(block, level);

        List<AudioSession> list = sessions.get(block);
        if (list == null || list.isEmpty()) return;
        float newDistance = effectiveDistance(block);
        for (AudioSession session : list) {

            for (VoiceSession output : session.allOutputs()) {
                output.setDistance(newDistance);
            }
        }
    }

    public void setPrivateListener(Block block, java.util.UUID listener) {
        List<AudioSession> list = sessions.get(block);
        if (list == null || list.isEmpty()) return;
        for (AudioSession session : list) {
            session.getVoiceSession().setPrivateListener(listener);
        }

        if (listener == null) {

            for (AudioSession session : list) {
                session.getVoiceSession().setDirectVolume(
                        dev.valkdz.cdisc.config.PlayerPrefs.VOLUME_FOLLOWS_JUKEBOX);
            }
            return;
        }

        Player carrier = Bukkit.getPlayer(listener);
        if (carrier == null) return;

        int volume = dev.valkdz.cdisc.config.PlayerPrefs.effectiveLocalVolume(
                carrier, SpeakerSettings.of(block).volume());
        for (AudioSession session : list) {
            session.getVoiceSession().setDirectVolume(volume);
        }
    }

    public void seek(Block block, long deltaMs) {
        AudioSession session = firstSession(block);
        AudioTrack track = session == null ? null : session.getPlayer().getPlayingTrack();
        if (track == null || !track.isSeekable()) return;
        seekTo(block, getPosition(block) + deltaMs);
    }

    // Positions here are on the original's clock; another version of the song plays shifted.
    public void seekTo(Block block, long positionMs) {
        AudioSession session = firstSession(block);
        AudioTrack track = session == null ? null : session.getPlayer().getPlayingTrack();
        if (track == null || !track.isSeekable()) return;
        BeatMatch.Result clock = clockOf(block, track);
        long target = clock == null ? positionMs : clock.toCandidate(positionMs);
        long duration = track.getDuration();
        long clamped = Math.max(0, duration > 0 && duration != Long.MAX_VALUE ? Math.min(target, duration) : target);
        session.seeking(track, clamped);
        track.setPosition(clamped);
    }

    // Where the lyrics stand: their times belong to the record they were taken on, not to this upload.
    public long lyricsPosition(Block block, PlaybackInfo info, SyncedLyrics lyrics) {
        TrackVersions versions = plugin.getTrackVersions();
        if (versions == null || lyrics == null || lyrics == info.ownLyrics()) return info.position();
        return versions.lyricsTime(block, info.position());
    }

    public long getPosition(Block block) {
        AudioSession session = firstSession(block);
        AudioTrack track = session == null ? null : session.getPlayer().getPlayingTrack();
        if (track == null) return -1;
        BeatMatch.Result clock = clockOf(block, track);
        long position = session.positionOf(track);
        return clock == null ? position : Math.max(0, clock.toOriginal(position));
    }

    private BeatMatch.Result clockOf(Block block, AudioTrack track) {
        TrackVersions versions = plugin.getTrackVersions();
        return versions == null ? null : versions.clockOf(block, track);
    }

    private AudioTrackInfo shownInfo(Block block, AudioTrack track, BeatMatch.Result clock) {
        AudioTrackInfo original = clock == null ? null : plugin.getTrackVersions().originalInfo(block);
        return original != null ? original : track.getInfo();
    }

    public boolean swapVersion(Block block, AudioTrack track, LongUnaryOperator map, double gainDb,
                               Runnable done, Runnable failed) {
        return swapVersion(block, track, null, map, gainDb, done, failed);
    }

    // ready: a player already buffering the other cut near this moment, which can take over at once.
    public boolean swapVersion(Block block, AudioPlayer ready, LongUnaryOperator map, double gainDb,
                               Runnable done, Runnable failed) {
        return swapVersion(block, null, ready, map, gainDb, done, failed);
    }

    // The volume is the original's own, never the version's now playing; the session adds gainDb.
    private boolean swapVersion(Block block, AudioTrack track, AudioPlayer ready, LongUnaryOperator map,
                                double gainDb, Runnable done, Runnable failed) {
        AudioSession session = firstSession(block);
        BlockRef ref = blockRefs.get(block);
        if (session == null || ref == null) return false;
        AudioTrack current = session.getPlayer().getPlayingTrack();
        if (current != null && current.getInfo().isStream) return false;

        int gen = getGeneration(block);
        if (ready == null && current != null) track.setPosition(map.applyAsLong(session.positionOf(current)));
        AudioPlayer incoming = ready != null ? ready : trackLoader.createPlayer();
        AudioTrack original = plugin.getTrackVersions() == null ? null : plugin.getTrackVersions().originalTrack(block);
        incoming.setVolume(original != null ? volumeFor(original) : session.getPlayer().getVolume());
        AudioEventAdapter events = trackEvents(ref, gen, session, "");
        incoming.addListener(new AudioEventAdapter() {
            @Override
            public void onTrackEnd(AudioPlayer p, AudioTrack t, AudioTrackEndReason r) {
                if (r == AudioTrackEndReason.LOAD_FAILED) {
                    if (session.getPlayer() == p && plugin.getTrackVersions() != null) {
                        Tasks.region(plugin, ref.get(), () -> plugin.getTrackVersions().versionFailed(ref.get(), t));
                    }
                    return;
                }
                events.onTrackEnd(p, t, r);
            }

            @Override
            public void onTrackException(AudioPlayer p, AudioTrack t, LoadException e) {
                Bukkit.getLogger().warning("[CDisc] Another version of the song failed to play (" + t.getInfo().uri
                        + "): " + (e.getMessage() == null ? "" : e.getMessage().split("\n", 2)[0]));
            }

            @Override
            public void onTrackStuck(AudioPlayer p, AudioTrack t, long thresholdMs) {
                events.onTrackStuck(p, t, thresholdMs);
            }
        });
        if (ready == null) incoming.playTrack(track);
        session.swapTo(incoming, map, gainDb, done, failed);
        return true;
    }

    private AudioSession firstSession(Block block) {
        List<AudioSession> list = sessions.get(block);
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    public long getDuration(Block block) {
        AudioTrack track = getPlayingTrack(block);
        if (track == null) return -1;
        return shownInfo(block, track, clockOf(block, track)).length;
    }

    private AudioTrack getPlayingTrack(Block block) {
        List<AudioSession> list = sessions.get(block);
        if (list == null || list.isEmpty()) return null;
        return list.get(0).getPlayer().getPlayingTrack();
    }

    public record PlaybackInfo(String title, String author, long position, long duration,
                               boolean paused, RepeatMode repeatMode, boolean live,
                               SyncedLyrics ownLyrics, String uri) {
    }

    public boolean isLive(Block block) {
        AudioTrack track = getPlayingTrack(block);
        return track != null && track.getInfo().isStream;
    }

    private int volumeFor(AudioTrack track) {
        LocalTrackSettings own = plugin.getLocalMusic().settingsOf(track);
        return own != null && own.volume() != null ? own.volume() : plugin.cdiscConfig().getVolume();
    }

    public PlaybackInfo getPlaybackInfo(Block block) {
        List<AudioSession> list = sessions.get(block);
        if (list == null || list.isEmpty()) return null;

        AudioSession session = list.get(0);
        AudioPlayer player = session.getPlayer();
        AudioTrack track = player.getPlayingTrack();
        if (track == null) return null;

        BeatMatch.Result clock = clockOf(block, track);
        AudioTrackInfo shown = shownInfo(block, track, clock);
        String rawAuthor = session.getDiscAuthor() != null ? session.getDiscAuthor()
                : (shown.author != null ? shown.author : "Unknown");
        String rawTitle = session.getDiscTitle() != null ? session.getDiscTitle()
                : (shown.title != null ? shown.title : "No name");
        long position = session.positionOf(track);

        return new PlaybackInfo(
                session.nfcTitle(rawTitle),
                session.nfcAuthor(rawAuthor),
                clock == null ? position : Math.max(0, clock.toOriginal(position)),
                shown.length,
                player.isPaused(),
                getRepeatMode(block),
                shown.isStream,
                plugin.getLocalMusic().lyricsOf(track),
                shown.uri
        );
    }

    public NowPlaying nowPlaying(Block block) {
        PlaybackInfo info = getPlaybackInfo(block);
        if (info == null) return null;
        return new NowPlaying(block, info.title(), info.author(), info.uri(), info.position(),
                info.live() ? -1L : info.duration(), info.paused(), info.live());
    }

    public Block nearestAudible(Location where) {
        if (where == null || where.getWorld() == null) return null;
        Block nearest = null;
        double best = Double.MAX_VALUE;
        for (Block block : sessions.keySet()) {
            double distance = audibleDistanceSquared(block, where);
            if (distance < best) {
                best = distance;
                nearest = block;
            }
        }
        return nearest;
    }

    public record AudibleAnchor(Block block, org.bukkit.entity.Entity entity) {
    }

    public List<AudibleAnchor> audibleAnchors(Block main) {
        List<AudibleAnchor> out = new ArrayList<>();
        SoundAnchor anchor = anchors.get(main);
        if (anchor != null && anchor.isAlive()) out.add(new AudibleAnchor(main, anchor.entity()));
        Map<Block, SpeakerOutput> attached = speakerOutputs.get(main);
        if (attached != null) {
            for (Map.Entry<Block, SpeakerOutput> entry : attached.entrySet()) {
                SoundAnchor speaker = entry.getValue().anchor();
                if (speaker.isAlive()) out.add(new AudibleAnchor(entry.getKey(), speaker.entity()));
            }
        }
        return out;
    }

    public boolean canHear(Block block, Location where) {
        return hasActiveSession(block) && audibleDistanceSquared(block, where) < Double.MAX_VALUE;
    }

    private double audibleDistanceSquared(Block block, Location where) {
        if (where == null || where.getWorld() == null) return Double.MAX_VALUE;
        double range = effectiveDistance(block);
        List<Location> origins = new ArrayList<>();
        origins.add(audibleOrigin(block));
        Map<Block, SpeakerOutput> attached = speakerOutputs.get(block);
        if (attached != null) {
            for (SpeakerOutput output : attached.values()) {
                if (output.anchor().isAlive()) origins.add(output.anchor().entity().getLocation());
            }
        }

        double best = Double.MAX_VALUE;
        for (Location origin : origins) {
            if (!where.getWorld().equals(origin.getWorld())) continue;
            double distance = origin.distanceSquared(where);
            if (distance <= range * range) best = Math.min(best, distance);
        }
        return best;
    }

    public int getGeneration(Block block) {
        return generation.getOrDefault(block, 0);
    }

    public List<AudioSession> getSessions(Block block) {
        return sessions.getOrDefault(block, Collections.emptyList());
    }

    public void shutdown() {

        if (queueSaveTask != null) {
            queueSaveTask.cancel();
            queueSaveTask = null;
        }
        if (chestHoldTask != null) {
            chestHoldTask.cancel();
            chestHoldTask = null;
        }
        saveQueues(false);

        sessions.values().forEach(list -> list.forEach(AudioSession::stop));
        sessions.clear();
        anchors.values().forEach(SoundAnchor::remove);
        anchors.clear();
        speakerOutputs.values().forEach(map ->
                map.values().forEach(output -> output.anchor().remove()));
        speakerOutputs.clear();
        generation.clear();
        trackLoader.shutdown();
    }

    public void reload() {
        trackLoader.reloadSources();
    }
}
