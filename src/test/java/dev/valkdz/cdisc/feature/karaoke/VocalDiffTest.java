package dev.valkdz.cdisc.feature.karaoke;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VocalDiffTest {

    private static final int RATE = BeatMatch.RATE;

    @Test
    void findsTheWordTheCleanCutMutes() {
        List<VocalDiff.Spot> spots = VocalDiff.spots(song(40, -1, 0, false), song(40, 20.0, 0.4, false), 0, 1);

        assertEquals(1, spots.size(), spots.toString());
        VocalDiff.Spot spot = spots.get(0);
        assertEquals(20_000, spot.atMs(), 100);
        assertTrue(spot.lengthMs() >= 400 && spot.lengthMs() <= 700, spot.toString());
        assertTrue(spot.levelDb() > 10, spot.toString());
        assertEquals(VocalDiff.Edit.NONE, spot.edit(), "a muted word is not a bleep");
    }

    @Test
    void findsASyllableShorterThanAWord() {
        List<VocalDiff.Spot> spots = VocalDiff.spots(song(40, 20.0, 0.14, true), song(40, -1, 0, false), 0, 1);

        assertEquals(1, spots.size(), spots.toString());
        assertEquals(20_000, spots.get(0).atMs(), 100);
    }

    @Test
    void linesUpACopySpedUpWithItsPitchKept() {
        double speed = 1.02;
        float[] original = song(45, 20.0, 0.4, true, 1);
        float[] faster = song((int) (45 / speed), -1, 0, false, speed);

        List<VocalDiff.Spot> spots = VocalDiff.spots(original, faster, 0, speed);

        assertEquals(1, spots.size(), spots.toString());
        assertEquals(20_000, spots.get(0).atMs(), 100);
    }

    @Test
    void marksABleepOnTheSideThatHasIt() {
        float[] sung = song(40, -1, 0, false);
        float[] bleeped = song(40, 20.0, 0.5, false);
        for (int i = 20 * RATE; i < 20.5 * RATE; i++) bleeped[i] += (float) (0.5 * Math.sin(2 * Math.PI * 1000 * i / RATE));

        List<VocalDiff.Spot> original = VocalDiff.spots(bleeped, sung, 0, 1);
        List<VocalDiff.Spot> candidate = VocalDiff.spots(sung, bleeped, 0, 1);

        assertEquals(1, original.size(), original.toString());
        assertEquals(VocalDiff.Edit.BLEEP_FIRST, original.get(0).edit());
        assertEquals(1, candidate.size(), candidate.toString());
        assertEquals(VocalDiff.Edit.BLEEP_SECOND, candidate.get(0).edit());
    }

    @Test
    void marksAWordPlayedBackwards() {
        float[] forward = song(40, -1, 0, false);
        float[] backward = forward.clone();
        int from = 20 * RATE;
        int length = (int) (0.6 * RATE);
        for (int i = 0; i < length; i++) {
            double t = i / (double) RATE;
            double rising = 0.4 * Math.sin(2 * Math.PI * (500 * t + 500 * t * t / 0.6));
            double kick = kick((from + i) / (double) RATE);
            forward[from + i] = (float) (kick + rising);
            double tb = (length - 1 - i) / (double) RATE;
            backward[from + i] = (float) (kick + 0.4 * Math.sin(2 * Math.PI * (500 * tb + 500 * tb * tb / 0.6)));
        }

        List<VocalDiff.Spot> spots = VocalDiff.spots(backward, forward, 0, 1);

        assertEquals(1, spots.size(), spots.toString());
        assertEquals(VocalDiff.Edit.REVERSED, spots.get(0).edit());
    }

    @Test
    void findsAWordSungDifferentlyAtTheSameLevel() {
        List<VocalDiff.Spot> spots = VocalDiff.spots(song(40, 20.0, 0.5, true), song(40, -1, 0, false), 0, 1);

        assertEquals(1, spots.size(), spots.toString());
        assertEquals(20_000, spots.get(0).atMs(), 100);
        assertTrue(Math.abs(spots.get(0).levelDb()) < 4, spots.toString());
    }

    @Test
    void theSameCutHasNothingToReport() {
        assertTrue(VocalDiff.spots(song(40, -1, 0, false), song(40, -1, 0, false), 0, 1).isEmpty());
    }

    @Test
    void reportsOnTheFirstClockForAShiftedFasterCopy() {
        float[] censored = song(45, 11.5, 0.3, false);
        double speed = 1.01;
        float[] fast = new float[(int) ((censored.length - 1.5 * RATE) / speed)];
        for (int k = 0; k < fast.length; k++) {
            double at = k * speed + 1.5 * RATE;
            int i = (int) at;
            fast[k] = (float) (censored[i] + (censored[Math.min(censored.length - 1, i + 1)] - censored[i]) * (at - i));
        }

        List<VocalDiff.Spot> spots = VocalDiff.spots(song(45, -1, 0, false), fast, 1500, speed);

        assertEquals(1, spots.size(), spots.toString());
        assertEquals(11_500, spots.get(0).atMs(), 100);
        assertTrue(spots.get(0).levelDb() > 10, spots.toString());
    }

    private static float[] song(int seconds, double changeAt, double changeFor, boolean replaced) {
        return song(seconds, changeAt, changeFor, replaced, 1);
    }

    // A kick every half second under a voice that speaks in syllables; from changeAt, for changeFor
    // seconds, the voice is gone, or sings other notes when replaced. tempo speeds it up, pitch kept.
    private static float[] song(int seconds, double changeAt, double changeFor, boolean replaced, double tempo) {
        float[] out = new float[seconds * RATE];
        for (int i = 0; i < out.length; i++) {
            double t = i / (double) RATE;
            double at = t * tempo;
            double kick = kick(at);
            double syllable = 0.3 + 0.7 * Math.abs(Math.sin(Math.PI * 4 * at));
            boolean changed = at >= changeAt && at < changeAt + changeFor;
            double f = changed && replaced ? 870 : 600;
            double voice = 0.15 * syllable * (Math.sin(2 * Math.PI * f * t) + Math.sin(2 * Math.PI * 2 * f * t)
                    + 0.5 * Math.sin(2 * Math.PI * 3 * f * t));
            if (changed && !replaced) voice = 0;
            out[i] = (float) (kick + voice);
        }
        return out;
    }

    private static double kick(double t) {
        double since = t % 0.5;
        return 0.5 * Math.exp(-since * 20) * Math.sin(2 * Math.PI * 55 * since);
    }
}
