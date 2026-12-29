package dev.valkdz.cdisc.config;

import dev.valkdz.cdisc.util.Colors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OneLineTrackTest {

    @Test
    @DisplayName("a missing author takes its dash with it, before or after the title")
    void dropsAuthorAndDash() {
        assertEquals("Now playing: Rain", MessageManager.dropAuthor("Now playing: \u0000 - Rain"));
        assertEquals("§7§fRain", MessageManager.dropAuthor("§7\u0000 §8- §fRain"));
        assertEquals("Up next: Rain", MessageManager.dropAuthor("Up next: \u0000 — Rain"));
        assertEquals("Track loaded: Rain [3:00]", MessageManager.dropAuthor("Track loaded: Rain - \u0000 [3:00]"));
    }

    private static String without(String template) {
        String filled = String.format(Colors.parse(template), "\u0000", "Rain");
        return Colors.finish(MessageManager.dropAuthor(filled));
    }

    @Test
    @DisplayName("dropping the author leaves the gradient around the title in one piece")
    void keepsGradient() {
        String painted = Colors.translate("<gradient:red:blue>Rain</gradient> [3:00]");
        assertEquals(painted, without("<gradient:red:blue>%s - %s</gradient> [3:00]"));
        assertEquals(painted, without("<gradient:red:blue>%2$s — %1$s</gradient> [3:00]"));
    }

    @Test
    @DisplayName("a gradient on the author alone goes with it, and the title keeps its colour")
    void dropsAuthorsGradient() {
        String text = without("<gradient:red:blue>%s</gradient> &7- %s");
        assertEquals("Rain", org.bukkit.ChatColor.stripColor(text));
        assertEquals("§7Rain", text.substring(text.length() - 6));
    }
}
