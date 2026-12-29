package dev.valkdz.cdisc.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TitlesTest {

    @Test
    @DisplayName("0 shows the whole title, and so does a title that fits exactly")
    void keepsWhatFits() {
        assertEquals("Never Gonna Give You Up", Titles.shorten("Never Gonna Give You Up", 0));
        assertEquals("12345678901234567890", Titles.shorten("12345678901234567890", 20));
    }

    @Test
    @DisplayName("a longer title is cut at the limit, with no space before the dots")
    void cutsLongTitles() {
        assertEquals("12345678901234567890...", Titles.shorten("123456789012345678901", 20));
        assertEquals("Never Gonna...", Titles.shorten("Never Gonna Give You Up", 12));
    }

    @Test
    @DisplayName("an emoji counts as one character and is never cut in half")
    void keepsEmojiWhole() {
        assertEquals("a🎵...", Titles.shorten("a🎵bc", 2));
    }
}
