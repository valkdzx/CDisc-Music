package dev.valkdz.cdisc.feature.karaoke;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VariantJudgeTest {

    private static final long SONG = 180_000;
    private static final String ORIGINAL = "madk1d - Topic";
    private static final long[] WORDS = {8_000, 21_300, 35_200, 36_000, 46_000, 47_900, 49_400, 62_700};

    @Test
    void mutedWordsProveTheOriginalCensoredFromAnyUpload() {
        VariantJudge.Heard upload = heard("KSB Music", "Белочка", spots(-10, VocalDiff.Edit.NONE, 0, 1, 2));
        VariantJudge.Verdict verdict = VariantJudge.judge(List.of(upload), SONG, ORIGINAL);

        assertTrue(verdict.censored());
        assertSame(upload, verdict.uncensored());
        assertEquals(3, verdict.words());
        assertEquals(List.of(WORDS[0], WORDS[1], WORDS[2]), verdict.differsAtMs());
    }

    @Test
    void aBleepInTheOriginalProvesItCensored() {
        VariantJudge.Heard upload = heard("fan", "барыга", spots(0, VocalDiff.Edit.BLEEP_FIRST, 0, 1));
        assertSame(upload, VariantJudge.judge(List.of(upload), SONG, ORIGINAL).uncensored());
    }

    @Test
    void neitherATitleNorSoundCloudDecidesWhoLostTheWords() {
        VariantJudge.Heard marked = new VariantJudge.Heard(new VariantFinder.Hit(VariantFinder.SOUNDCLOUD,
                "sc:marked", "барыга (без цензуры) explicit", "fan", SONG), aligned(1), spots(0, VocalDiff.Edit.NONE, 0, 1, 2));

        VariantJudge.Verdict verdict = VariantJudge.judge(List.of(marked), SONG, ORIGINAL);
        assertFalse(verdict.censored());
        assertNull(verdict.other());
    }

    @Test
    void uploadersOutvotingTheOriginalProveItCensored() {
        List<VariantJudge.Heard> heard = List.of(
                heard("SmokeSipper", "цена", spots(0, VocalDiff.Edit.NONE, 4)),
                heard("MQVPN", "цена", spots(0, VocalDiff.Edit.NONE, 4)),
                heard("фанат кот10", "цена", spots(0, VocalDiff.Edit.NONE, 4)),
                heard("madk1d", "цена", List.of()));

        VariantJudge.Verdict verdict = VariantJudge.judge(heard, SONG, ORIGINAL);

        assertTrue(verdict.censored(), "the artist's own copy of the original counts once with it");
        assertEquals(1, verdict.words());
        assertEquals(List.of(WORDS[4]), verdict.differsAtMs());
    }

    @Test
    void anOutvotingNeedsTwiceTheOriginalsSide() {
        List<VariantJudge.Heard> heard = List.of(
                heard("SmokeSipper", "цена", spots(0, VocalDiff.Edit.NONE, 4)),
                heard("MQVPN", "цена", spots(0, VocalDiff.Edit.NONE, 4)),
                heard("фанат кот10", "цена", spots(0, VocalDiff.Edit.NONE, 4)),
                heard("Рифмы и Панчи", "цена", List.of()));

        VariantJudge.Verdict verdict = VariantJudge.judge(heard, SONG, ORIGINAL);

        assertFalse(verdict.censored());
        assertEquals(List.of(WORDS[4]), verdict.differsAtMs());
        assertTrue(verdict.other() != null);
    }

    @Test
    void twoUploadersSingingTheSameWordsDifferentlyAreAnotherVersion() {
        VariantJudge.Heard first = heard("SmokeSipper", "цена", spots(0, VocalDiff.Edit.NONE, 4, 6));
        VariantJudge.Heard second = new VariantJudge.Heard(hit("MQVPN", "цена"), aligned(1.02),
                spots(0, VocalDiff.Edit.NONE, 4));

        VariantJudge.Verdict verdict = VariantJudge.judge(List.of(first, second), SONG, ORIGINAL);

        assertFalse(verdict.censored());
        assertSame(first, verdict.other(), "the one at the original's own speed");
        assertEquals(0, verdict.words());
    }

    @Test
    void aLoneUploadSingingAWordDifferentlyIsNotOffered() {
        VariantJudge.Heard lone = heard("SmokeSipper", "цена", spots(0, VocalDiff.Edit.NONE, 4));
        VariantJudge.Verdict verdict = VariantJudge.judge(List.of(lone), SONG, ORIGINAL);
        assertFalse(verdict.censored());
        assertNull(verdict.other());
    }

    @Test
    void aReversedWordIsAnEditEvenInOneUpload() {
        VariantJudge.Heard lone = heard("fan", "цена", spots(0, VocalDiff.Edit.REVERSED, 4));
        assertSame(lone, VariantJudge.judge(List.of(lone), SONG, ORIGINAL).other());
    }

    @Test
    void anUploadThatLostTheWordsItselfIsNotOffered() {
        VariantJudge.Heard muted = heard("такиска (песни без мата)", "барыга", spots(12, VocalDiff.Edit.NONE, 0, 1, 2));
        VariantJudge.Heard bleeped = heard("Горох Проха", "барыга", spots(0, VocalDiff.Edit.BLEEP_SECOND, 0, 1, 2));

        VariantJudge.Verdict verdict = VariantJudge.judge(List.of(muted, bleeped), SONG, ORIGINAL);
        assertFalse(verdict.censored());
        assertNull(verdict.other());
    }

    @Test
    void aCopyThatIsNotInSyncIsNotCompared() {
        BeatMatch.Result recut = new BeatMatch.Result(false, true, -170, 1, 0.3, 1.5, 0.4, 0.4, 0.6);
        VariantJudge.Heard upload = new VariantJudge.Heard(hit("fan", "Белочка"), recut, spots(-10, VocalDiff.Edit.NONE, 0, 1));
        assertFalse(VariantJudge.judge(List.of(upload), SONG, ORIGINAL).censored());
    }

    @Test
    void aVerseSungAnotherWayIsATakeNotCensorship() {
        List<VocalDiff.Spot> verse = new ArrayList<>();
        for (long at = 89_000; at < 101_000; at += 800) verse.add(new VocalDiff.Spot(at, 300, 0.5, 0));
        verse.add(new VocalDiff.Spot(152_400, 480, 2, 60));
        VariantJudge.Heard altEdit = heard("villianwhy", "ДИНАСТИЯ", verse);
        VariantJudge.Heard reupload = heard("fan", "ДИНАСТИЯ",
                List.of(new VocalDiff.Spot(91_680, 220, 0.4, 0), new VocalDiff.Spot(93_720, 360, 0.4, 0)));

        VariantJudge.Verdict verdict = VariantJudge.judge(List.of(reupload, altEdit), SONG, ORIGINAL);
        assertFalse(verdict.censored());
        assertNull(verdict.other());
    }

    @Test
    void aDifferentTakeIsNotCompared() {
        List<VocalDiff.Spot> everywhere = new ArrayList<>();
        for (int i = 0; i < 40; i++) everywhere.add(new VocalDiff.Spot(i * 4_000L, 600, 1, -10));
        VariantJudge.Heard take = heard("fan", "барыга", everywhere);
        assertFalse(VariantJudge.judge(List.of(take), SONG, ORIGINAL).censored());
    }

    @Test
    void twoUploadersStartingLaterInAVideoShowWhereTheReleaseBegins() {
        List<VariantJudge.Heard> heard = List.of(
                started("VILLIAN", 2320, 1), started("0:0:61525619", 2320, 1), started("k3gez", 2250, 1),
                started("YYPTER", -40, 1));
        assertEquals(2320, VariantJudge.release(heard).offsetMs(), 80);
    }

    @Test
    void aTopicUploadIsTheReleaseOnItsOwn() {
        assertEquals(2440, VariantJudge.release(List.of(started("VILLIAN - Topic", 2440, 1))).offsetMs());
    }

    @Test
    void aLoneTrimmedUploadMovesNoLyrics() {
        assertNull(VariantJudge.release(List.of(started("fan", 3000, 1))));
        assertNull(VariantJudge.release(List.of(started("fan", 60, 1), started("other", -50, 1))));
        assertNull(VariantJudge.release(List.of(started("fast", 2400, 1.02), started("faster", 2400, 1.02))),
                "a sped-up copy keeps its own clock");
    }

    @Test
    void anArtistsTopicChannelIsTheArtist() {
        assertEquals(VariantJudge.uploader("madk1d"), VariantJudge.uploader("madk1d - Topic"));
        assertFalse(VariantJudge.uploader("MQVPN").equals(VariantJudge.uploader("madk1d")));
    }

    private static List<VocalDiff.Spot> spots(double levelDb, VocalDiff.Edit edit, int... words) {
        List<VocalDiff.Spot> spots = new ArrayList<>();
        for (int word : words) spots.add(new VocalDiff.Spot(WORDS[word], 400, 0.5, levelDb, edit));
        return spots;
    }

    private static VariantJudge.Heard heard(String author, String title, List<VocalDiff.Spot> spots) {
        return new VariantJudge.Heard(hit(author, title), aligned(1), spots);
    }

    private static VariantFinder.Hit hit(String author, String title) {
        return new VariantFinder.Hit(VariantFinder.YOUTUBE, "yt:" + author + ":" + title, title, author, SONG);
    }

    private static VariantJudge.Heard started(String author, long offsetMs, double speed) {
        return new VariantJudge.Heard(hit(author, "ДИНАСТИЯ"),
                new BeatMatch.Result(true, true, offsetMs, speed, 0.5, 4, 1, 0.5, 0.9), List.of());
    }

    private static BeatMatch.Result aligned(double speed) {
        return new BeatMatch.Result(true, true, -170, speed, 0.5, 4, 1, 0.5, 0.9);
    }
}
