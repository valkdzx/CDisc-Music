package dev.valkdz.cdisc.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.md_5.bungee.api.chat.BaseComponent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.awt.Color;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ColorsTest {

    private static final String PINK = "§x§F§F§5§5§a§a";

    @Test
    @DisplayName("both HEX spellings become the section form, next to ordinary codes")
    void translatesHex() {
        assertEquals(PINK + "§lCDisc §7%s", Colors.translate("&#FF55aa&lCDisc &7%s"));
        assertEquals(PINK.toLowerCase() + "CDisc", Colors.translate("<#FF55aa>CDisc"));
        assertEquals(PINK + "CDisc", Colors.translate("&x&F&F&5&5&a&aCDisc"));
        assertEquals(PINK + "12", Colors.translate("&#FF55aa12"));
    }

    @Test
    @DisplayName("text that only looks like a HEX colour is left alone")
    void leavesOtherText() {
        assertEquals("/cdisc disc <clear|convert> #FF55aa <#FF55>",
                Colors.translate("/cdisc disc <clear|convert> #FF55aa <#FF55>"));
        assertEquals("", Colors.translate(null));
    }

    @Test
    @DisplayName("chat and dialogs both read the translated colour")
    void serializersReadIt() {
        String text = Colors.translate("&#FF55aaCDisc");

        BaseComponent[] chat = Chat.of(text);
        assertEquals(new Color(0xFF55AA), chat[chat.length - 1].getColor().getColor());

        Component dialog = LegacyComponentSerializer.legacySection().deserialize(text);
        assertEquals(Component.text("CDisc", TextColor.color(0xFF55AA)), dialog.compact());
    }

    private static final String RED = "§x§f§f§0§0§0§0";
    private static final String MID = "§x§8§0§0§0§8§0";
    private static final String BLUE = "§x§0§0§0§0§f§f";

    @Test
    @DisplayName("a gradient starts and ends on its own colours, and what follows gets the old one back")
    void paintsGradient() {
        assertEquals("§7" + RED + "a" + MID + "b" + BLUE + "c§7 d",
                Colors.translate("&7<gradient:#ff0000:#0000ff>abc</gradient> d"));
        assertEquals(RED + "§la" + BLUE + "§lb", Colors.translate("<gradient:#ff0000:#0000ff>&lab"));
        assertEquals("§l" + RED + "§la" + BLUE + "§lb§r§l", Colors.translate("<b><gradient:#ff0000:#0000ff>ab</gradient>"));
        assertEquals(Colors.hex(0xFF5555) + "a" + Colors.hex(0x5555FF) + "b",
                Colors.translate("<gradient:red:blue>ab"));
    }

    @Test
    @DisplayName("the gradient runs over the words that fill %s, and a tag inside those words stays text")
    void paintsAfterFormatting() {
        String text = Colors.finish(String.format(Colors.parse("<gradient:#ff0000:#0000ff>%s</gradient>"), "<b>"));
        assertEquals(RED + "<" + MID + "b" + BLUE + ">§r", text);
    }

    @Test
    @DisplayName("a colour inside a gradient holds until it is closed")
    void colourInsideGradient() {
        assertEquals(RED + "a" + Colors.hex(0xFFFF55) + "b" + BLUE + "c§r",
                Colors.translate("<gradient:#ff0000:#0000ff>a<yellow>b</yellow>c</gradient>"));
    }

    @Test
    @DisplayName("an emoji or an accented letter gets one colour")
    void keepsCharactersWhole() {
        assertEquals(RED + "🎵" + BLUE + "e\u0301", Colors.translate("<gradient:#ff0000:#0000ff>🎵e\u0301"));
        assertEquals(RED + "👨\u200D👩" + BLUE + "x", Colors.translate("<gradient:#ff0000:#0000ff>👨\u200D👩x"));
    }

    @Test
    @DisplayName("style tags close back to what was there before")
    void closesStyleTags() {
        assertEquals("§7a §lb§7 c", Colors.translate("&7a <bold>b</bold> c"));
        assertEquals("§7" + Colors.hex(0xFFAA00) + "a§7b", Colors.translate("&7<gold>a</gold>b"));
    }

    @Test
    @DisplayName("argument names and broken tags are left as they are")
    void leavesUnknownTags() {
        for (String text : new String[]{"<name>", "<player> <0-100>", "<gradient:#ff0000>x", "</gold>",
                "<gradient:#ff0000:nope>x", "<rainbow>x", "<SS|MM:SS|HH:MM:SS>", "<трек>"}) {
            assertEquals(text, Colors.translate(text));
        }
    }

    @Test
    @DisplayName("the tinted action bar keeps HEX colours and tints the rest")
    void tintsActionBar() {
        java.util.List<BaseComponent> parts = Chat.tinted("a" + PINK + "b", 1, 2, 3).getExtra().stream()
                .filter(part -> !part.toPlainText().isEmpty()).toList();
        assertEquals("ab", parts.get(0).toPlainText() + parts.get(1).toPlainText());
        assertEquals(new Color(1, 2, 3), parts.get(0).getColor().getColor());
        assertEquals(new Color(0xFF55AA), parts.get(1).getColor().getColor());
    }

    @Test
    @DisplayName("a wave shifts with the phase, comes round to its start and closes like a gradient")
    void movesWave() {
        String wave = Colors.parse("<wave:#ff0000:#0000ff>ab</wave>");
        assertEquals(true, Colors.moves(wave));
        assertEquals(false, Colors.moves(Colors.parse("<gradient:#ff0000:#0000ff>ab</gradient>")));
        assertEquals(RED + "a" + BLUE + "b§r", Colors.finish(wave, 0));
        assertEquals(BLUE + "a" + RED + "b§r", Colors.finish(wave, 0.5));
        assertEquals(Colors.finish(wave, 0), Colors.finish(wave, 1));
    }

    @Test
    @DisplayName("the wave setting changes how long a round takes, turns it round and stops it")
    void setsWave() {
        String wave = Colors.parse("<wave:#ff0000:#0000ff>ab</wave>");
        try {
            Colors.setWave(6, false, 2);
            assertEquals(0.25, Colors.phase(1500));
            Colors.setWave(6, true, 2);
            assertEquals(0.75, Colors.phase(1500));
            Colors.setWave(0.1, false, 0);
            assertEquals(0.5, Colors.phase(500));
            assertEquals(1, Colors.waveTicks());
            Colors.setWave(0, false, 99);
            assertEquals(false, Colors.moves(wave));
            assertEquals(10, Colors.waveTicks());
            assertEquals(0, Colors.beat());
            assertEquals(0, Colors.phase());
        } finally {
            Colors.setWave(3, false, 2);
        }
    }
}
