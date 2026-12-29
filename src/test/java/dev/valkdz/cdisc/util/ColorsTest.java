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
        assertEquals(PINK + "CDisc", Colors.translate("<#FF55aa>CDisc"));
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
}
