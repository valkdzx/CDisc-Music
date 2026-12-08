package dev.valkdz.cdisc.jukebox;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.data.type.Chest;
import org.bukkit.inventory.ItemStack;

public final class ChestPlaylist {

    public static final long HOLD_PERIOD_TICKS = 100L;

    private static final Tag<Material> CONTAINERS = lookup(Tag.REGISTRY_BLOCKS);
    private static final Tag<Material> CONTAINER_ITEMS = lookup(Tag.REGISTRY_ITEMS);

    private ChestPlaylist() {}

    private static Tag<Material> lookup(String registry) {
        try {
            return Bukkit.getTag(registry, NamespacedKey.minecraft("jukebox_containers"), Material.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static boolean supported() {
        return CONTAINERS != null;
    }

    // Mirrors JukeboxBlockEntity.isInPlaylistMode: a double chest above does not count.
    public static boolean feeds(Block jukebox) {
        if (!coveredByChest(jukebox)) return false;
        Block above = jukebox.getRelative(BlockFace.UP);
        if (above.getBlockData() instanceof Chest chest && chest.getType() != Chest.Type.SINGLE) return false;
        return above.getState() instanceof Container;
    }

    public static boolean coveredByChest(Block jukebox) {
        return CONTAINERS != null && jukebox.getType() == Material.JUKEBOX
                && CONTAINERS.isTagged(jukebox.getRelative(BlockFace.UP).getType());
    }

    public static boolean isContainer(ItemStack item) {
        return CONTAINER_ITEMS != null && item != null && CONTAINER_ITEMS.isTagged(item.getType());
    }

    public static double dropHeight(Block jukebox) {
        return feeds(jukebox) ? 2.2 : 1.0;
    }
}
