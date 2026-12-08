package dev.valkdz.cdisc.jukebox;

import dev.valkdz.cdisc.Main;
import dev.valkdz.cdisc.config.SneakMode;
import dev.valkdz.cdisc.disc.ItemUtils;
import dev.valkdz.cdisc.integration.worldguard.RegionGuard;
import dev.valkdz.cdisc.jukebox.packet.WorldEventPacketInterceptor;
import dev.valkdz.cdisc.util.BlockNbt;
import dev.valkdz.cdisc.util.Tasks;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Jukebox;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import dev.valkdz.cdisc.jukebox.queue.DiscQueue;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.Chunk;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class JukeboxListener implements Listener {

    private static final int EFFECT_RECORD_START = 1010;
    private static final int EFFECT_RECORD_STOP = 1011;

    private record BlockKey(UUID world, int x, int y, int z) {
        static BlockKey of(Block block) {
            return new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        }
    }

    private final Set<BlockKey> customDiscBlocks = ConcurrentHashMap.newKeySet();

    // Jukeboxes whose sound CDisc owns; without this the vanilla disc sound leaks
    // through. Cleared only when playback genuinely ends.
    private final Set<BlockKey> queueControlled = ConcurrentHashMap.newKeySet();

    private record Hearing(UUID player, BlockKey block) {}

    private static final long QUIET_MS = 1000L;
    private static final double EVENT_REACH_SQ = 64.0 * 64.0;
    private static final Map<Hearing, Long> quietStarts = new ConcurrentHashMap<>();

    private final Set<Hearing> released = ConcurrentHashMap.newKeySet();

    private final Main plugin;
    private final ParrotDance parrotDance;
    private WorldEventPacketInterceptor interceptor;

    public JukeboxListener(Main plugin) {
        this.plugin = plugin;
        this.parrotDance = new ParrotDance(plugin);
        plugin.getServer().getPluginManager().registerEvents(parrotDance, plugin);
        initPacketListener();
    }

    public void shutdown() {
        if (interceptor != null) interceptor.unregister();
    }

    private void initPacketListener() {
        interceptor = new WorldEventPacketInterceptor(
                plugin,
                this::onWorldEventDecoded,
                () -> {
                    plugin.getLogger().severe("[CDisc] This server's Minecraft/software version is not supported "
                            + "by CDisc's packet hook (could not locate the player network channel via reflection). "
                            + "Disabling the plugin.");
                    plugin.disablePlugin();
                }
        );

        interceptor.register();
    }

    private boolean onWorldEventDecoded(org.bukkit.entity.Player player, WorldEventPacketInterceptor.WorldEventPacket event) {
        if (event.effectId() != EFFECT_RECORD_START && event.effectId() != EFFECT_RECORD_STOP) return false;
        if (parrotDance.passes(player, event.effectId(), event.x(), event.y(), event.z(), event.data())) return false;

        BlockKey key = new BlockKey(player.getWorld().getUID(), event.x(), event.y(), event.z());
        boolean start = event.effectId() == EFFECT_RECORD_START;
        if (start) {
            Hearing hearing = new Hearing(player.getUniqueId(), key);
            if (released.remove(hearing)) return false;
            Long quiet = quietStarts.remove(hearing);
            if (quiet != null && quiet > System.currentTimeMillis()) return true;
        }
        boolean isCustom = customDiscBlocks.contains(key) || queueControlled.contains(key);
        // On 26.4 a chest playlist swaps discs in with no event, even inside our own stopPlaying(), so every
        // start is held for a tick and only let through once the record is known not to be a CDisc disc.
        boolean held = start && ChestPlaylist.supported();

        Tasks.region(plugin, new Location(player.getWorld(), event.x(), event.y(), event.z()),
                () -> handleWorldEvent(player, event, held));

        return isCustom || held;
    }

    private void release(Player player, WorldEventPacketInterceptor.WorldEventPacket event, Jukebox jukebox) {
        if (!jukebox.hasRecord() || !jukebox.isPlaying() || !player.isOnline()) return;
        Hearing hearing = new Hearing(player.getUniqueId(), BlockKey.of(jukebox.getBlock()));
        released.add(hearing);
        if (!WorldEventPacketInterceptor.send(player, EFFECT_RECORD_START, event.x(), event.y(), event.z(), event.data())) {
            released.remove(hearing);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onForeignRegionInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Block block = e.getClickedBlock();
        if (block == null || block.getType() != Material.JUKEBOX) return;

        RegionGuard guard = plugin.getRegionGuard();
        boolean allowed = e.getHand() == EquipmentSlot.HAND
                ? guard.require(e.getPlayer(), block)
                : guard.allows(e.getPlayer(), block);
        if (!allowed) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onWatchingPlayerInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player player = e.getPlayer();
        if (!plugin.getTrackProgressDisplay().isWatching(player)) return;

        Block block = e.getClickedBlock();
        if (block == null || block.getType() != Material.JUKEBOX) return;
        if (!(block.getState() instanceof Jukebox jukebox) || !jukebox.hasRecord()) return;
        if (!ItemUtils.isCdiscDisc(jukebox.getRecord())) return;
        if (ChestPlaylist.isContainer(e.getItem())) return;

        e.setCancelled(true);

        plugin.getPlayerGuiManager().openRemembered(player, block);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onIdleQueueOpen(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (e.getHand() != EquipmentSlot.HAND) return;
        Player player = e.getPlayer();
        if (!player.isSneaking()) return;
        if (plugin.getTrackProgressDisplay().sneakMode(player) == SneakMode.OFF) return;

        ItemStack held = player.getInventory().getItemInMainHand();
        if (held != null && !held.getType().isAir()) return;

        Block block = e.getClickedBlock();
        if (block == null || block.getType() != Material.JUKEBOX) return;
        if (block.getState() instanceof Jukebox jukebox && holdsForeignRecord(jukebox)) return;

        PlaybackManager apm = plugin.getAudioPlayerManager();
        if (apm.hasActiveSession(block)) return;

        e.setCancelled(true);
        plugin.getQueueGuiManager().open(player, block);
    }

    // Breaking a queued jukebox drops only the queue, so a vanilla record put in beside it would be lost.
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onVanillaDiscInsert(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack hand = e.getItem();
        if (!ItemUtils.isDisc(hand) || ItemUtils.isCdiscDisc(hand)) return;

        Block block = e.getClickedBlock();
        if (block == null || block.getType() != Material.JUKEBOX) return;
        if (!(block.getState() instanceof Jukebox jukebox) || jukebox.hasRecord()) return;
        if (!holdsQueue(block)) return;

        e.setCancelled(true);
        Player player = e.getPlayer();
        player.sendMessage(plugin.getMessageManager().get(player, "jukebox.vanilla_disc_refused"));
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onVanillaDiscMovedIn(InventoryMoveItemEvent e) {
        if (!ItemUtils.isDisc(e.getItem()) || ItemUtils.isCdiscDisc(e.getItem())) return;
        if (!(e.getDestination().getHolder() instanceof Jukebox jukebox)) return;
        if (holdsQueue(jukebox.getBlock())) e.setCancelled(true);
    }

    private boolean holdsQueue(Block block) {
        DiscQueue queue = plugin.getAudioPlayerManager().getQueue(block);
        return queue != null && !queue.isEmpty();
    }

    private static boolean holdsForeignRecord(Jukebox jukebox) {
        return jukebox.hasRecord() && !ItemUtils.isCdiscDisc(jukebox.getRecord());
    }

    private static void dropForeignRecord(Block block, ItemStack record) {
        block.getWorld().dropItemNaturally(block.getLocation().add(0.5, ChestPlaylist.dropHeight(block), 0.5), record);
    }

    private static boolean stillHolds(Block block, ItemStack record) {
        return block.getState() instanceof Jukebox after && record.isSimilar(after.getRecord());
    }

    // The chest above may already have put its next disc in, whose start went unheard behind ours.
    private void pickUpChestDisc(Block block) {
        if (!ChestPlaylist.feeds(block) || !(block.getState() instanceof Jukebox jukebox) || !jukebox.hasRecord()) {
            return;
        }
        if (ItemUtils.isCdiscDisc(jukebox.getRecord())) {
            startFromRecord(block);
            return;
        }
        jukebox.stopPlaying();
        jukebox.startPlaying();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJukeboxInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Block block = e.getClickedBlock();
        if (block == null || block.getType() != Material.JUKEBOX) return;
        if (!(block.getState() instanceof Jukebox jukebox)) return;
        if (jukebox.hasRecord()) return;

        ItemStack hand = e.getItem();
        if (!ItemUtils.isCdiscDisc(hand)) return;

        customDiscBlocks.add(BlockKey.of(block));
        plugin.getAudioPlayerManager().prepareVersions(block, hand);

        // The record lands after this event, and the record-start packet the start used to
        // wait for never arrives if another plugin's handler swallows it first.
        Tasks.region(plugin, block, () -> startFromRecord(block));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDiscMovedIn(InventoryMoveItemEvent e) {
        if (!ItemUtils.isCdiscDisc(e.getItem())) return;
        if (!(e.getDestination().getHolder() instanceof Jukebox jukebox)) return;

        Block block = jukebox.getBlock();
        customDiscBlocks.add(BlockKey.of(block));
        plugin.getAudioPlayerManager().prepareVersions(block, e.getItem());

        // Started here like a disc put in by hand: the record-start packet only goes out
        // with a player in range, and another plugin may swallow it.
        Tasks.region(plugin, block, () -> {
            if (block.getType() == Material.JUKEBOX
                    && block.getState() instanceof Jukebox after
                    && ItemUtils.isCdiscDisc(after.getRecord())) {
                startFromRecord(block);
                return;
            }
            customDiscBlocks.remove(BlockKey.of(block));
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDiscMovedOut(InventoryMoveItemEvent e) {
        if (!ItemUtils.isCdiscDisc(e.getItem())) return;
        if (!(e.getSource().getHolder() instanceof Jukebox jukebox)) return;

        Block block = jukebox.getBlock();
        ItemStack moved = e.getItem().clone();

        Tasks.region(plugin, block, () -> {
            if (block.getType() != Material.JUKEBOX) return;
            if (stillHolds(block, moved)) return;

            customDiscBlocks.remove(BlockKey.of(block));
            plugin.getAudioPlayerManager().handlePhysicalEject(block);
            pickUpChestDisc(block);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJukeboxEject(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (plugin.getTrackProgressDisplay().isWatching(e.getPlayer())) return;

        Block block = e.getClickedBlock();
        if (block == null || block.getType() != Material.JUKEBOX) return;
        if (!(block.getState() instanceof Jukebox jukebox) || !jukebox.hasRecord()) return;
        if (!ItemUtils.isCdiscDisc(jukebox.getRecord())) return;
        ItemStack ejected = jukebox.getRecord();

        Tasks.region(plugin, block, () -> {
            if (block.getType() != Material.JUKEBOX) return;
            if (stillHolds(block, ejected)) return;
            plugin.getAudioPlayerManager().handlePhysicalEject(block);
            pickUpChestDisc(block);
        });
    }

    private void startFromRecord(Block block) {
        if (!(block.getState() instanceof Jukebox jukebox)) return;
        if (!ItemUtils.isCdiscDisc(jukebox.getRecord())) return;

        PlaybackManager apm = plugin.getAudioPlayerManager();
        if (!apm.getSessions(block).isEmpty()) return;

        if (!jukebox.hasRecord()) {
            apm.stopPlaying(block, apm.getGeneration(block));
            return;
        }

        ItemStack record = jukebox.getRecord();
        ItemMeta meta = record.getItemMeta();
        if (meta == null) {
            apm.stopPlaying(block, apm.getGeneration(block));
            return;
        }

        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        NamespacedKey urlKey = new NamespacedKey("cdisc", "cdisc_url");
        NamespacedKey fallbackUrlKey = new NamespacedKey("cdisc", "cdisc_fallback_url");
        NamespacedKey titleKey = new NamespacedKey("cdisc", "cdisc_title");
        NamespacedKey authorKey = new NamespacedKey("cdisc", "cdisc_author");
        NamespacedKey musicFetchKey = new NamespacedKey("cdisc", "music_fetch");
        String query = pdc.get(urlKey, PersistentDataType.STRING);
        String fallbackQuery = pdc.get(fallbackUrlKey, PersistentDataType.STRING);
        String discTitle = pdc.get(titleKey, PersistentDataType.STRING);
        String discAuthor = pdc.get(authorKey, PersistentDataType.STRING);
        String musicFetch = pdc.get(musicFetchKey, PersistentDataType.STRING);

        if (query == null) {
            apm.stopPlaying(block, apm.getGeneration(block));
            return;
        }

        apm.seedQueue(block, record.clone());
        apm.startPlaying(block, query, fallbackQuery, discTitle, discAuthor, musicFetch);
    }

    private void handleWorldEvent(org.bukkit.entity.Player player, WorldEventPacketInterceptor.WorldEventPacket event,
                                  boolean held) {
        try {
            Location loc = new Location(player.getWorld(), event.x(), event.y(), event.z());
            Block block = loc.getBlock();
            BlockState state = block.getState();
            if (!(state instanceof Jukebox jukebox)) return;

            if (event.effectId() == EFFECT_RECORD_START) {
                if (held && !ItemUtils.isCdiscDisc(jukebox.getRecord())
                        && plugin.getAudioPlayerManager().getSessions(block).isEmpty()) {
                    release(player, event, jukebox);
                }
                startFromRecord(jukebox.getBlock());
            }

            if (event.effectId() == EFFECT_RECORD_STOP) {
                BlockKey key = BlockKey.of(jukebox.getBlock());
                boolean hasRecord = jukebox.hasRecord();

                if (!hasRecord) {
                    customDiscBlocks.remove(key);
                    PlaybackManager apm = plugin.getAudioPlayerManager();
                    apm.stopPlaying(jukebox.getBlock(), apm.getGeneration(jukebox.getBlock()));
                    return;
                }

                ItemStack r2 = jukebox.getRecord();
                ItemMeta m2 = r2.getItemMeta();
                boolean isCustom2 = ItemUtils.isCdiscDisc(r2, m2);

                if (!isCustom2) {

                    customDiscBlocks.remove(key);
                    return;
                }

                List<AudioSession> sessions = plugin.getAudioPlayerManager().getSessions(jukebox.getBlock());
                boolean finished = sessions.isEmpty() || sessions.stream().allMatch(s -> s.getPlayer().getPlayingTrack() == null);

                if (finished) {

                    customDiscBlocks.remove(key);
                } else {

                    holdVanillaSong(state.getBlock());
                }
            }
        } catch (Exception e) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "Handling a jukebox event failed", e);
        }
    }

    public void holdVanillaSong(Block block) {
        if (!BlockNbt.isReady()) return;
        try {
            BlockNbt.merge(block, "{ticks_since_song_started:0L}");
        } catch (Exception e) {
            plugin.getLogger().warning("[CDisc] Could not resume the jukebox spinning animation: " + e
                    + " — playback itself is unaffected.");
        }
    }

    // MONITOR: the queue leaves the block here, so a plugin cancelling the break after
    // this point would leave the jukebox standing and its queue dropped beside it.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (e.getBlock().getType() == Material.JUKEBOX) {
            PlaybackManager apm = plugin.getAudioPlayerManager();
            apm.stopPlaying(e.getBlock(), apm.getGeneration(e.getBlock()));
            if (packQueueIntoDroppedJukebox(e.getBlock(), e.getPlayer())) {

                e.setDropItems(false);
            }
            customDiscBlocks.remove(BlockKey.of(e.getBlock()));
        }
    }

    // Sound anchors are not persistent, so a chunk unload deletes them while the track plays on.
    // Spawning inside the load event itself is refused on some servers, hence the tick of delay.
    @EventHandler
    public void onChunkLoad(ChunkLoadEvent e) {
        Chunk chunk = e.getChunk();
        if (!plugin.getAudioPlayerManager().hasDeadAnchorIn(chunk)) return;
        Location middle = new Location(chunk.getWorld(), (chunk.getX() << 4) + 8, 0, (chunk.getZ() << 4) + 8);
        Tasks.regionLater(plugin, middle, () -> {
            if (chunk.isLoaded()) plugin.getAudioPlayerManager().reviveAnchors(chunk);
        }, 1L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) {
        if (e.getBlock().getType() != Material.JUKEBOX) return;
        PlaybackManager apm = plugin.getAudioPlayerManager();
        apm.stopPlaying(e.getBlock(), apm.getGeneration(e.getBlock()));
        packQueueIntoDroppedJukebox(e.getBlock(), null);
        customDiscBlocks.remove(BlockKey.of(e.getBlock()));
    }

    private boolean packQueueIntoDroppedJukebox(Block block, Player breaker) {
        PlaybackManager apm = plugin.getAudioPlayerManager();
        DiscQueue queue = apm.getQueue(block);
        // Before the drain, whose PDC write restarts a CDisc record's vanilla song. A packed break
        // drops nothing else, so a record with no copy in the queue is dropped here by hand.
        if (queue != null && !queue.isEmpty()
                && block.getState() instanceof Jukebox jukebox && jukebox.hasRecord()) {
            boolean foreign = holdsForeignRecord(jukebox);
            ItemStack record = jukebox.getRecord();
            clearPhysicalRecord(block);
            if (foreign) dropForeignRecord(block, record);
        }

        List<ItemStack> discs = apm.drainQueue(block);
        if (discs.isEmpty()) return false;

        ItemStack jukebox = new ItemStack(Material.JUKEBOX);
        DiscStorage.store(jukebox, discs);
        describeContents(jukebox, discs.size(), breaker);

        block.getWorld().dropItemNaturally(block.getLocation().add(0.5, 0.5, 0.5), jukebox);
        return true;
    }

    private void describeContents(ItemStack jukebox, int count, Player breaker) {
        ItemMeta meta = jukebox.getItemMeta();
        if (meta == null) return;

        meta.setLore(List.of(plugin.getMessageManager().get(breaker, "jukebox.stored_discs", count)));
        jukebox.setItemMeta(meta);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (e.getBlock().getType() != Material.JUKEBOX) return;

        List<ItemStack> discs = DiscStorage.read(e.getItemInHand());
        if (discs.isEmpty()) return;

        DiscQueue queue = plugin.getAudioPlayerManager().getOrCreateQueue(e.getBlock());
        for (ItemStack disc : discs) {
            int free = queue.firstEmpty();
            if (free < 0) {

                e.getBlock().getWorld().dropItemNaturally(
                        e.getBlock().getLocation().add(0.5, 1.0, 0.5), disc);
                continue;
            }
            queue.setSlot(free, disc);
        }

        clearStoredDiscs(e.getBlock());
    }

    private void clearStoredDiscs(Block block) {
        if (!(block.getState() instanceof org.bukkit.block.TileState state)) return;
        if (!state.getPersistentDataContainer().has(
                DiscStorage.STORED_DISCS_KEY, org.bukkit.persistence.PersistentDataType.BYTE_ARRAY)) {
            return;
        }
        state.getPersistentDataContainer().remove(DiscStorage.STORED_DISCS_KEY);
        updateQuietly(state);
    }

    // Jukebox.update() puts the same disc back in, which replays its vanilla song to everyone in range once;
    // only that one start is hidden, so a disc a chest puts in right after is still heard.
    public static void updateQuietly(BlockState state) {
        if (state instanceof Jukebox jukebox && jukebox.hasRecord()) {
            Block block = state.getBlock();
            BlockKey key = BlockKey.of(block);
            long now = System.currentTimeMillis();
            quietStarts.values().removeIf(until -> until <= now);
            Location at = block.getLocation();
            for (Player player : block.getWorld().getPlayers()) {
                if (player.getLocation().distanceSquared(at) < EVENT_REACH_SQ) {
                    quietStarts.put(new Hearing(player.getUniqueId(), key), now + QUIET_MS);
                }
            }
        }
        state.update(true, false);
    }

    public void markCustomDisc(Block block) {
        customDiscBlocks.add(BlockKey.of(block));
    }

    public void swapDiscVisual(Block block, ItemStack disc) {
        try {
            if (!(block.getState() instanceof Jukebox jukebox)) return;

            queueControlled.add(BlockKey.of(block));
            if (holdsForeignRecord(jukebox)) dropForeignRecord(block, jukebox.getRecord());
            jukebox.setRecord(disc == null ? null : disc.clone());
            jukebox.update(true, false);
            if (disc != null) {
                holdVanillaSong(block);
            }
        } catch (Exception e) {
            plugin.getLogger().warning("[CDisc] Failed to swap jukebox disc visual: " + e.getMessage());
        }
    }

    public void rewriteRecord(Block block, ItemStack disc) {
        try {
            if (!(block.getState() instanceof Jukebox jukebox)) return;
            jukebox.setRecord(disc.clone());
            jukebox.update(true, false);
            holdVanillaSong(block);
        } catch (Exception e) {
            plugin.getLogger().warning("[CDisc] Failed to rewrite the disc in a jukebox: " + e.getMessage());
        }
    }

    public void clearControlled(Block block) {
        BlockKey key = BlockKey.of(block);
        queueControlled.remove(key);
        customDiscBlocks.remove(key);
    }

    public void clearPhysicalRecord(Block block) {
        try {
            if (block.getState() instanceof Jukebox jukebox && jukebox.hasRecord()) {
                jukebox.setRecord(null);
                jukebox.update(true, false);
            }
        } catch (Exception ignored) {
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(this::holdsCdisc);
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(this::holdsCdisc);
    }

    // Spared rather than destroyed, since an explosion would scatter its queue; it stays
    // whole, so its music keeps playing.
    private boolean holdsCdisc(Block block) {
        if (block.getType() != Material.JUKEBOX) return false;
        PlaybackManager apm = plugin.getAudioPlayerManager();
        if (apm.hasActiveSession(block) || apm.getQueue(block) != null) return true;
        return block.getState() instanceof Jukebox jukebox && ItemUtils.isCdiscDisc(jukebox.getRecord());
    }
}
