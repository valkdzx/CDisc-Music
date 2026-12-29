package dev.valkdz.cdisc.config;

import org.bukkit.boss.BarColor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BossBarColorTest {

    @Test
    @DisplayName("a colour is read in any case, and anything else falls back")
    void readsColour() {
        assertEquals(BarColor.PURPLE, Config.barColor("purple", BarColor.WHITE));
        assertEquals(BarColor.PINK, Config.barColor(" Pink ", BarColor.WHITE));
        assertEquals(BarColor.WHITE, Config.barColor("#FF55AA", BarColor.WHITE));
        assertEquals(BarColor.RED, Config.barColor(null, BarColor.RED));
    }
}
