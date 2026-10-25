package dev.valkdz.cdisc.feature.karaoke;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PcmDigestTest {

    private static final int RATE = BeatMatch.RATE;

    @Test
    void halfTheAmplitudeIsSixDecibelsQuieter() {
        double loud = PcmDigest.loudness(tone(60, 0.5, 0));
        double quiet = PcmDigest.loudness(tone(60, 0.25, 0));
        assertEquals(6.02, loud - quiet, 0.05);
    }

    @Test
    void aSilentIntroDoesNotMakeTheSongQuieter() {
        assertEquals(PcmDigest.loudness(tone(60, 0.5, 0)), PcmDigest.loudness(tone(60, 0.5, 20)), 0.1);
    }

    @Test
    void aCutIsTurnedUpOrDownToTheOriginalButNotWithoutEnd() {
        PcmDigest.Digest original = digest(tone(60, 0.5, 0));
        assertEquals(6.02, PcmDigest.gainDb(original, digest(tone(60, 0.25, 0))), 0.05);
        assertEquals(-6.02, PcmDigest.gainDb(digest(tone(60, 0.25, 0)), original), 0.05);
        assertEquals(9, PcmDigest.gainDb(original, digest(tone(60, 0.01, 0))), 1e-9);
    }

    private static PcmDigest.Digest digest(float[] pcm) {
        return new PcmDigest.Digest(pcm, 1, 1, 1);
    }

    private static float[] tone(int seconds, double amplitude, int silentFirst) {
        float[] out = new float[seconds * RATE];
        for (int i = silentFirst * RATE; i < out.length; i++) {
            out[i] = (float) (amplitude * Math.sin(2 * Math.PI * 440 * i / RATE));
        }
        return out;
    }
}
