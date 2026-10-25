package dev.valkdz.cdisc.feature.karaoke;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntToDoubleFunction;

public final class VocalDiff {

    private static final int RATE = BeatMatch.RATE;
    private static final int SIZE = 512;
    private static final int HOP = RATE / 50;
    private static final int LOW_BIN = (int) Math.ceil(300.0 * SIZE / RATE);
    private static final int HIGH_BIN = (int) Math.floor(3400.0 * SIZE / RATE);
    private static final int BINS = HIGH_BIN - LOW_BIN + 1;
    private static final double LOUD = 0.35;
    private static final double SPREAD = 6;
    private static final int MIN_FRAMES = 5;
    private static final double STEADY = 0.8;
    private static final double BLEEP_SHARE = 0.75;
    private static final double BLEEP_GAP = 0.3;
    private static final double REVERSED_SHARE = 0.7;
    private static final int MIRROR_SLACK = 3;
    private static final int MERGE_GAP = 8;
    // Lossy codecs zero the weakest bins; a floor at the noise of a real recording keeps two encodes
    // of one master from differing in what neither of them can be heard to hold.
    private static final double FLOOR = 1e-2;
    private static final double MIN_APART = 0.25;

    private VocalDiff() {
    }

    // How a censor left its mark on one side of a spot; a reversed word reads the same from either side.
    public enum Edit {
        NONE,
        BLEEP_FIRST,
        BLEEP_SECOND,
        REVERSED
    }

    // On the first version's clock. levelDb: how much louder the first sings there, the overall
    // gain taken out; far below zero means the first lost the word, near zero that it was replaced.
    public record Spot(long atMs, long lengthMs, double strength, double levelDb, Edit edit) {

        public Spot(long atMs, long lengthMs, double strength, double levelDb) {
            this(atMs, lengthMs, strength, levelDb, Edit.NONE);
        }
    }

    public static final class Reference {
        private final Spectrum spectrum;

        private Reference(Spectrum spectrum) {
            this.spectrum = spectrum;
        }
    }

    public static Reference reference(float[] first) {
        return new Reference(spectrum(first));
    }

    public static List<Spot> spots(float[] first, float[] second, long offsetMs, double speed) {
        return spots(reference(first), second, offsetMs, speed);
    }

    // offsetMs and speed as BeatMatch reports them for the second against the first.
    public static List<Spot> spots(Reference first, float[] second, long offsetMs, double speed) {
        Spectrum a = first.spectrum;
        double offset = offsetMs * RATE / 1000.0;
        float[] stretched = speed == 1 ? second : BeatMatch.stretch(second, speed);
        Pairing resampled = Pairing.at(a, stretched, i -> i * HOP - offset);
        if (speed == 1) return resampled == null ? List.of() : resampled.spots();
        // A reupload sped up with its pitch kept lines up only on its own spectrum, read at the
        // matching moments; resampling it would move every partial off its bin.
        Pairing kept = Pairing.at(a, second, i -> (i * HOP - offset) / speed);
        Pairing better = kept == null || (resampled != null && resampled.base <= kept.base) ? resampled : kept;
        return better == null ? List.of() : better.spots();
    }

    private static final class Pairing {
        final Spectrum a;
        final Spectrum b;
        final int[] first;
        final int[] second;
        final double[] medianA = new double[BINS];
        final double[] medianB = new double[BINS];
        final double[] smooth;
        final double[] levelA;
        final double[] levelB;
        final boolean[] loud;
        final double base;
        final double threshold;
        final double gain;

        private Pairing(Spectrum a, Spectrum b, int[] first, int[] second) {
            this.a = a;
            this.b = b;
            this.first = first;
            this.second = second;
            int n = first.length;
            double[] column = new double[n];
            for (int k = 0; k < BINS; k++) {
                for (int i = 0; i < n; i++) column[i] = a.log[first[i]][k];
                medianA[k] = percentile(column, 0.5);
                for (int i = 0; i < n; i++) column[i] = b.log[second[i]][k];
                medianB[k] = percentile(column, 0.5);
            }
            double[] apart = new double[n];
            levelA = new double[n];
            levelB = new double[n];
            for (int i = 0; i < n; i++) {
                apart[i] = apart(first[i], second[i]);
                levelA[i] = a.level[first[i]];
                levelB[i] = b.level[second[i]];
            }
            smooth = average5(apart);
            double quietA = percentile(levelA, LOUD);
            double quietB = percentile(levelB, LOUD);
            loud = new boolean[n];
            List<Double> heard = new ArrayList<>();
            List<Double> gains = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                loud[i] = levelA[i] > quietA || levelB[i] > quietB;
                if (!loud[i]) continue;
                heard.add(smooth[i]);
                gains.add(levelA[i] - levelB[i]);
            }
            if (heard.isEmpty()) {
                base = Double.MAX_VALUE;
                threshold = Double.MAX_VALUE;
                gain = 0;
                return;
            }
            base = median(heard);
            List<Double> deviations = new ArrayList<>(heard.size());
            for (double v : heard) deviations.add(Math.abs(v - base));
            threshold = base + SPREAD * median(deviations);
            gain = median(gains);
        }

        // centerOf: the sample of pcm that plays what the first plays at its frame i.
        static Pairing at(Spectrum a, float[] pcm, IntToDoubleFunction centerOf) {
            List<Integer> firsts = new ArrayList<>();
            List<Double> centers = new ArrayList<>();
            for (int i = 0; i < a.frames(); i++) {
                double center = centerOf.applyAsDouble(i);
                if (center < 0 || center >= pcm.length) continue;
                firsts.add(i);
                centers.add(center);
            }
            if (firsts.size() < MIN_FRAMES * 4) return null;
            Spectrum b = spectrum(pcm, centers.stream().mapToDouble(Double::doubleValue).toArray());
            int[] seconds = new int[firsts.size()];
            for (int k = 0; k < seconds.length; k++) seconds[k] = k;
            return new Pairing(a, b, firsts.stream().mapToInt(Integer::intValue).toArray(), seconds);
        }

        double apart(int fa, int fb) {
            float[] x = a.log[fa];
            float[] y = b.log[fb];
            double sum = 0;
            for (int k = 0; k < BINS; k++) sum += Math.abs((x[k] - medianA[k]) - (y[k] - medianB[k]));
            return sum / BINS;
        }

        List<Spot> spots() {
            double limit = Math.max(threshold, MIN_APART);
            List<Spot> spots = new ArrayList<>();
            int n = first.length;
            int i = 0;
            while (i < n) {
                if (smooth[i] <= limit || !loud[i]) {
                    i++;
                    continue;
                }
                int last = i;
                int counted = 0;
                double strength = 0;
                double level = 0;
                for (int k = i; k < n && k - last <= MERGE_GAP; k++) {
                    if (smooth[k] <= limit) continue;
                    strength = Math.max(strength, smooth[k]);
                    level += levelA[k] - levelB[k];
                    counted++;
                    last = k;
                }
                int end = last + 1;
                if (counted >= MIN_FRAMES) {
                    spots.add(new Spot(first[i] * 20L, (end - i) * 20L, strength, level / counted - gain, edit(i, end)));
                }
                i = end;
            }
            return spots;
        }

        private Edit edit(int from, int to) {
            Tone toneA = tone(a, first, from, to);
            Tone toneB = tone(b, second, from, to);
            if (toneA.bleep(toneB)) return Edit.BLEEP_FIRST;
            if (toneB.bleep(toneA)) return Edit.BLEEP_SECOND;
            if (to - from < 2 * MIN_FRAMES) return Edit.NONE;
            double forward = 0;
            for (int i = from; i < to; i++) forward += apart(first[i], second[i]);
            double backward = Double.MAX_VALUE;
            for (int centre = -MIRROR_SLACK; centre <= MIRROR_SLACK; centre++) {
                double sum = 0;
                for (int i = from; i < to; i++) {
                    int mirrored = Math.max(0, Math.min(second.length - 1, to - 1 - (i - from) + centre));
                    sum += apart(first[i], second[mirrored]);
                }
                backward = Math.min(backward, sum);
            }
            return backward < forward * REVERSED_SHARE ? Edit.REVERSED : Edit.NONE;
        }
    }

    // share: the part of the band's energy within two bins of its strongest one. A voice spreads over
    // its harmonics; a bleep is one pure tone, held, standing far out of the same beat the other side has.
    private record Tone(double share, boolean steady) {

        boolean bleep(Tone other) {
            return steady && share >= BLEEP_SHARE && share - other.share >= BLEEP_GAP;
        }
    }

    private static Tone tone(Spectrum s, int[] frames, int from, int to) {
        int[] strongest = new int[to - from];
        double[] shares = new double[to - from];
        for (int i = from; i < to; i++) {
            float[] row = s.log[frames[i]];
            double[] energy = new double[BINS];
            double total = 0;
            int top = 0;
            for (int k = 0; k < BINS; k++) {
                energy[k] = Math.pow(10, 2 * row[k]);
                total += energy[k];
                if (energy[k] > energy[top]) top = k;
            }
            double near = 0;
            for (int k = Math.max(0, top - 2); k <= Math.min(BINS - 1, top + 2); k++) near += energy[k];
            shares[i - from] = total > 0 ? near / total : 0;
            strongest[i - from] = top;
        }
        int[] sorted = strongest.clone();
        Arrays.sort(sorted);
        int mode = sorted[sorted.length / 2];
        int held = 0;
        for (int top : strongest) if (Math.abs(top - mode) <= 1) held++;
        return new Tone(percentile(shares, 0.5), held >= STEADY * strongest.length);
    }

    private record Spectrum(float[][] log, float[] level) {

        int frames() {
            return level.length;
        }
    }

    private static Spectrum spectrum(float[] pcm) {
        double[] centers = new double[pcm.length / HOP + 1];
        for (int f = 0; f < centers.length; f++) centers[f] = f * HOP;
        return spectrum(pcm, centers);
    }

    private static Spectrum spectrum(float[] pcm, double[] centers) {
        int frames = centers.length;
        float[][] log = new float[frames][BINS];
        float[] level = new float[frames];
        double[] window = new double[SIZE];
        for (int i = 0; i < SIZE; i++) window[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (SIZE - 1));
        double[] re = new double[SIZE];
        double[] im = new double[SIZE];
        for (int f = 0; f < frames; f++) {
            int start = (int) Math.round(centers[f]) - SIZE / 2;
            for (int i = 0; i < SIZE; i++) {
                int at = start + i;
                re[i] = at >= 0 && at < pcm.length ? pcm[at] * window[i] : 0;
                im[i] = 0;
            }
            Fft.transform(re, im, false);
            double band = 0;
            for (int k = 0; k < BINS; k++) {
                double magnitude = Math.hypot(re[LOW_BIN + k], im[LOW_BIN + k]);
                log[f][k] = (float) Math.log10(magnitude + FLOOR);
                band += magnitude;
            }
            level[f] = (float) (20 * Math.log10(band + 1e-9));
        }
        return new Spectrum(log, level);
    }

    private static double[] average5(double[] x) {
        double[] out = new double[x.length];
        for (int i = 0; i < x.length; i++) {
            double sum = 0;
            for (int k = -2; k <= 2; k++) {
                int j = i + k;
                if (j >= 0 && j < x.length) sum += x[j];
            }
            out[i] = sum / 5;
        }
        return out;
    }

    private static double median(List<Double> values) {
        double[] x = new double[values.size()];
        for (int i = 0; i < x.length; i++) x[i] = values.get(i);
        return percentile(x, 0.5);
    }

    private static double percentile(double[] x, double p) {
        double[] sorted = x.clone();
        Arrays.sort(sorted);
        return sorted[(int) Math.min(sorted.length - 1, Math.round(p * (sorted.length - 1)))];
    }
}
