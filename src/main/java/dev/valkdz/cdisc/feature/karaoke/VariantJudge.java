package dev.valkdz.cdisc.feature.karaoke;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class VariantJudge {

    private static final long WORD_MS = 3_000;
    private static final int MAX_SPOTS = 30;
    private static final double MAX_SHARE = 0.1;
    private static final double MUTED_DB = -4;
    private static final double SILENT_DB = 30;
    private static final long NEAR_MS = 500;
    private static final int TAKE_SPOTS = 5;
    private static final long TAKE_MS = 8_000;
    private static final int OUTVOTE = 3;
    private static final int OTHER_UPLOADERS = 2;
    private static final long INTRO_MS = 400;
    private static final long SAME_START_MS = 250;

    private VariantJudge() {
    }

    // spots: where the candidate sings differently from the original, on the original's clock.
    public record Heard(VariantFinder.Hit hit, BeatMatch.Result match, List<VocalDiff.Spot> spots) {
    }

    // uncensored: the original is proven censored and this cut has the words; other: a cut that
    // differs in a few words, with no sign of which side was edited. differsAtMs: where, for the one offered.
    public record Verdict(Heard uncensored, Heard other, int words, List<Long> differsAtMs) {

        static final Verdict CLEAN = new Verdict(null, null, 0, List.of());

        public boolean censored() {
            return uncensored != null;
        }
    }

    private record Span(long from, long to) {
    }

    // Neither the source nor the title says which side lost a word: only a mark in the sound does
    // (muted, bleeped), or uploaders outvoting the original by OUTVOTE to one and at least two to one.
    public static Verdict judge(List<Heard> heard, long durationMs, String originalAuthor) {
        List<Span> takes = takes(heard);
        List<Heard> comparable = heard.stream()
                .filter(h -> comparable(h, takes, durationMs) && !censoredItself(h, takes)).toList();

        Set<String> originalSide = new HashSet<>();
        originalSide.add(uploader(originalAuthor));
        for (Heard h : comparable) {
            if (words(h, takes).isEmpty()) originalSide.add(uploader(h.hit().author()));
        }

        Heard uncensored = comparable.stream()
                .filter(h -> !words(h, takes).isEmpty())
                .filter(h -> originalEdited(h, takes) || outvoted(h, comparable, takes, originalSide.size()))
                .max(Comparator.comparingDouble(VariantJudge::preference))
                .orElse(null);
        if (uncensored != null) {
            List<VocalDiff.Spot> words = words(uncensored, takes);
            return new Verdict(uncensored, null, words.size(), starts(words));
        }

        Heard other = comparable.stream()
                .filter(h -> !words(h, takes).isEmpty())
                .filter(h -> uploaders(h, comparable, takes).size() >= OTHER_UPLOADERS
                        || words(h, takes).stream().anyMatch(s -> s.edit() == VocalDiff.Edit.REVERSED))
                .max(Comparator.comparingDouble((Heard h) -> uploaders(h, comparable, takes).size())
                        .thenComparingDouble(VariantJudge::preference))
                .orElse(null);
        return other == null ? Verdict.CLEAN : new Verdict(null, other, 0, starts(words(other, takes)));
    }

    static boolean comparable(Heard h, List<Span> takes, long durationMs) {
        if (!h.match().aligned()) return false;
        List<VocalDiff.Spot> words = words(h, takes);
        long changed = 0;
        for (VocalDiff.Spot spot : words) changed += spot.lengthMs();
        long longer = h.spots().stream().filter(s -> s.lengthMs() > WORD_MS).count();
        return words.size() <= MAX_SPOTS && longer <= 2 && (durationMs <= 0 || changed <= durationMs * MAX_SHARE);
    }

    // A passage some version sings differently all through is another take of it, not censorship,
    // and whatever any version differs in there says nothing about words.
    static List<Span> takes(List<Heard> heard) {
        List<Span> spans = new ArrayList<>();
        for (Heard h : heard) {
            List<VocalDiff.Spot> sung = h.spots().stream()
                    .filter(s -> s.levelDb() > MUTED_DB && s.levelDb() < -MUTED_DB).toList();
            for (int i = 0; i + TAKE_SPOTS - 1 < sung.size(); i++) {
                VocalDiff.Spot first = sung.get(i);
                VocalDiff.Spot last = sung.get(i + TAKE_SPOTS - 1);
                if (last.atMs() - first.atMs() > TAKE_MS) continue;
                int end = i + TAKE_SPOTS - 1;
                while (end + 1 < sung.size() && sung.get(end + 1).atMs() - sung.get(end).atMs() <= TAKE_MS / 2) end++;
                VocalDiff.Spot tail = sung.get(end);
                spans.add(new Span(first.atMs() - 1_000, tail.atMs() + tail.lengthMs() + 1_000));
                i = end;
            }
        }
        return spans;
    }

    private static List<VocalDiff.Spot> words(Heard h, List<Span> takes) {
        return h.spots().stream()
                .filter(s -> s.lengthMs() <= WORD_MS && Math.abs(s.levelDb()) <= SILENT_DB)
                .filter(s -> takes.stream().noneMatch(t -> s.atMs() >= t.from() && s.atMs() <= t.to()))
                .toList();
    }

    private static boolean originalEdited(Heard h, List<Span> takes) {
        List<VocalDiff.Spot> words = words(h, takes);
        long marked = words.stream()
                .filter(s -> s.levelDb() <= MUTED_DB || s.edit() == VocalDiff.Edit.BLEEP_FIRST).count();
        return marked * 2 >= words.size();
    }

    private static boolean censoredItself(Heard h, List<Span> takes) {
        List<VocalDiff.Spot> words = words(h, takes);
        long marked = words.stream()
                .filter(s -> s.levelDb() >= -MUTED_DB || s.edit() == VocalDiff.Edit.BLEEP_SECOND).count();
        return !words.isEmpty() && marked * 2 > words.size();
    }

    private static boolean outvoted(Heard h, List<Heard> comparable, List<Span> takes, int originalSide) {
        int against = uploaders(h, comparable, takes).size();
        return against >= OUTVOTE && against >= 2 * originalSide;
    }

    private static Set<String> uploaders(Heard h, List<Heard> comparable, List<Span> takes) {
        List<VocalDiff.Spot> mine = words(h, takes);
        Set<String> names = new HashSet<>();
        for (Heard other : comparable) {
            List<VocalDiff.Spot> theirs = words(other, takes);
            if (theirs.isEmpty()) continue;
            if (shared(mine, theirs) * 2 >= mine.size() && shared(theirs, mine) * 2 >= theirs.size()) {
                names.add(uploader(other.hit().author()));
            }
        }
        return names;
    }

    // Copies that start later in the original than it does: the original holds more before the song.
    // Such a start is the release's when two uploaders agree on it or a Topic upload has it; a lone
    // trimmed fan upload is neither. Only copies at the original's own speed keep the release's clock.
    public static BeatMatch.Result release(List<Heard> heard) {
        List<Heard> later = heard.stream()
                .filter(h -> h.match().aligned() && h.match().speed() == 1 && h.match().offsetMs() >= INTRO_MS)
                .toList();
        Heard best = null;
        int bestVotes = 0;
        for (Heard h : later) {
            List<Heard> together = later.stream()
                    .filter(o -> Math.abs(o.match().offsetMs() - h.match().offsetMs()) <= SAME_START_MS).toList();
            Set<String> names = new HashSet<>();
            boolean topic = false;
            for (Heard o : together) {
                names.add(uploader(o.hit().author()));
                topic |= isTopic(o.hit().author());
            }
            if (names.size() < 2 && !topic) continue;
            int votes = names.size() + (topic ? 1 : 0);
            if (votes > bestVotes || (votes == bestVotes && isTopic(h.hit().author()))) {
                best = h;
                bestVotes = votes;
            }
        }
        return best == null ? null : best.match();
    }

    public static boolean isTopic(String author) {
        return author != null && author.endsWith(" - Topic");
    }

    static String uploader(String author) {
        String name = author == null ? "" : author.toLowerCase(Locale.ROOT).replaceFirst("\\s*-\\s*topic$", "");
        return VariantFinder.normalize(name);
    }

    private static int shared(List<VocalDiff.Spot> a, List<VocalDiff.Spot> b) {
        int count = 0;
        for (VocalDiff.Spot x : a) {
            for (VocalDiff.Spot y : b) {
                if (Math.abs(x.atMs() - y.atMs()) <= NEAR_MS) {
                    count++;
                    break;
                }
            }
        }
        return count;
    }

    private static List<Long> starts(List<VocalDiff.Spot> words) {
        return words.stream().map(VocalDiff.Spot::atMs).toList();
    }

    private static double preference(Heard h) {
        return h.match().loudness() + (h.match().speed() == 1 ? 0.05 : 0);
    }
}
