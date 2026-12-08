package dev.valkdz.cdisc.audio.player;

import dev.valkdz.cdisc.audio.media.MediaInput;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

class PreloadingInputTest {

    private static final byte[] DATA = new byte[300_000];

    static {
        new Random(7).nextBytes(DATA);
    }

    @AfterEach
    void reset() {
        PreloadingInput.setLimitBytes(0);
    }

    @Test
    void offLeavesTheInputAlone() {
        MediaInput source = MediaInput.of(DATA);
        assertSame(source, PreloadingInput.wrap(source));
    }

    @Test
    void readsMatchTheSourceAcrossTheLimit() throws IOException {
        PreloadingInput.setLimitBytes(100_000);
        try (MediaInput input = PreloadingInput.wrap(MediaInput.of(DATA))) {
            assertInstanceOf(PreloadingInput.class, input);
            assertArrayEquals(DATA, readAll(input));
        }
    }

    @Test
    void seeksBackIntoTheCacheAndPastIt() throws IOException {
        PreloadingInput.setLimitBytes(100_000);
        try (MediaInput input = PreloadingInput.wrap(MediaInput.of(DATA))) {
            input.seek(250_000);
            assertArrayEquals(Arrays.copyOfRange(DATA, 250_000, 260_000), readExactly(input, 10_000));
            input.seek(40_000);
            assertArrayEquals(Arrays.copyOfRange(DATA, 40_000, 50_000), readExactly(input, 10_000));
            input.seek(99_990);
            assertArrayEquals(Arrays.copyOfRange(DATA, 99_990, 100_020), readExactly(input, 30));
            assertEquals(100_020, input.position());
        }
    }

    private static byte[] readAll(MediaInput input) throws IOException {
        return readExactly(input, DATA.length);
    }

    private static byte[] readExactly(MediaInput input, int count) throws IOException {
        byte[] out = new byte[count];
        int at = 0;
        while (at < count) {
            int taken = input.read(out, at, count - at);
            if (taken < 0) break;
            at += taken;
        }
        return Arrays.copyOf(out, at);
    }
}
