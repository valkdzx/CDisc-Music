package dev.valkdz.cdisc.jukebox;

import dev.valkdz.cdisc.Main;
import dev.valkdz.cdisc.audio.player.AudioTrack;
import dev.valkdz.cdisc.util.Chat;
import dev.valkdz.cdisc.util.Colors;
import dev.valkdz.cdisc.util.Tasks;
import dev.valkdz.cdisc.util.Titles;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

import java.text.Normalizer;
import java.util.function.Predicate;

public class NowPlayingBroadcaster {

    private static final int[] GRADIENT = {
            0x4CEB72, 0x7B1C76, 0x2200C2, 0x2645D7, 0x4CEB72
    };
    private static final int TOTAL_TICKS = 60;

    private final Main plugin;

    private static int channel(int from, int shift, int to, float ratio) {
        int a = (from >> shift) & 0xFF;
        int b = (to >> shift) & 0xFF;
        return (int) (a + ratio * (b - a));
    }

    public NowPlayingBroadcaster(Main plugin) {
        this.plugin = plugin;
    }

    public void broadcast(Block block, Location origin, AudioTrack track, String discTitle, String discAuthor,
                          int hearDistance, Predicate<Block> stillActive) {
        String rawAuthor = discAuthor != null ? discAuthor
                : (track.getInfo().author != null ? track.getInfo().author : "Unknown");
        String rawTitle = discTitle != null ? discTitle
                : (track.getInfo().title != null ? track.getInfo().title : "No name");
        String author = Normalizer.normalize(rawAuthor, Normalizer.Form.NFC);
        String title = Titles.shorten(Normalizer.normalize(rawTitle, Normalizer.Form.NFC),
                plugin.cdiscConfig().getTitleShowLimit());

        int transitions = GRADIENT.length - 1;
        int ticksPerTransition = TOTAL_TICKS / transitions;

        for (Player p : Bukkit.getOnlinePlayers()) {

            if (!dev.valkdz.cdisc.config.PlayerPrefs.showsTrackMessages(p)) continue;

            String marked = plugin.getMessageManager().markedTrack(p, "actionbar.playing", 0, author, title);

            if (!p.getWorld().equals(origin.getWorld())) continue;
            if (p.getLocation().distanceSquared(origin) > (double) hearDistance * hearDistance) continue;

            boolean moves = Colors.moves(marked);
            String[] shown = {Colors.finish(marked)};
            Tasks.Handle[] fade = new Tasks.Handle[1];
            int[] tick = {0};

            fade[0] = Tasks.entityTimer(plugin, p, () -> {
                if (tick[0] >= TOTAL_TICKS || !stillActive.test(block)) {
                    Chat.clearActionBar(p);
                    if (fade[0] != null) fade[0].cancel();
                    return;
                }

                int segment = Math.min(tick[0] / ticksPerTransition, transitions - 1);
                int start = GRADIENT[segment];
                int end = GRADIENT[segment + 1];
                float ratio = (tick[0] % ticksPerTransition) / (float) ticksPerTransition;

                int r = channel(start, 16, end, ratio);
                int g = channel(start, 8, end, ratio);
                int b = channel(start, 0, end, ratio);

                if (moves && tick[0] % Colors.waveTicks() == 0) shown[0] = Colors.finish(marked, Colors.phase());
                Chat.actionBar(p, shown[0], r, g, b);
                tick[0]++;
            }, 1L, 1L);
        }
    }
}
