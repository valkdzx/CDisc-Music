package dev.valkdz.cdisc.feature.karaoke;

import dev.valkdz.cdisc.feature.karaoke.VariantFinder.Hit;
import dev.valkdz.cdisc.feature.karaoke.VariantFinder.Kind;
import dev.valkdz.cdisc.feature.karaoke.VariantFinder.Song;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VariantFinderTest {

    private static final Song EXAMPLE = Song.of("ALPHA, bravo1 - ПРИМЕР (official music video)",
            "ALPHA and bravo1", 165_000, "https://www.youtube.com/watch?v=EXAMPLE0001");

    @Test
    void splitsArtistFromTheSongAndDropsTheVideoNoise() {
        assertEquals("ALPHA, bravo1", EXAMPLE.artist());
        assertEquals("ПРИМЕР", EXAMPLE.name());

        Song plain = Song.of("Группа крови", "Кино", 0, null);
        assertEquals("Кино", plain.artist());
        assertEquals("Группа крови", plain.name());
    }

    @Test
    void aSongBySeveralArtistsIsAlsoSearchedUnderEachOfThem() {
        Song spotify = Song.of("ПРИМЕР", "ALPHA, bravo1", 151_000, "https://open.spotify.com/track/x");

        assertEquals(List.of("ALPHA bravo1 ПРИМЕР", "ALPHA ПРИМЕР", "bravo1 ПРИМЕР"), VariantFinder.bases(spotify));
        assertTrue(VariantFinder.queries(spotify, Kind.MINUS, VariantFinder.YOUTUBE).contains("bravo1 ПРИМЕР минус"));
        assertEquals(List.of("Кино Группа крови"), VariantFinder.bases(Song.of("Группа крови", "Кино", 0, null)));
        assertEquals(List.of("Band feat. Guest Song", "Band Song", "Guest Song"),
                VariantFinder.bases(Song.of("Song", "Band feat. Guest", 0, null)));
    }

    @Test
    void aMarkedMinusIsReadFirstAndARemakeNever() {
        double marked = score(Kind.MINUS, yt("[Instrumental] ALPHA ft. bravo1 - ПРИМЕР [Official Instrumental]", 165));
        double unmarked = score(Kind.MINUS, yt("ALPHA, bravo1 - ПРИМЕР (official music video)", 165));
        assertTrue(score(Kind.MINUS, yt("[Минус / Instrumental] ALPHA, bravo1 – ПРИМЕР", 151)) > 0);
        assertTrue(unmarked > 0 && unmarked < marked);
        assertTrue(score(Kind.MINUS, yt("ALPHA, bravo1 - ПРИМЕР (Perfect Loop) instrumental", 176)) < 0);
        assertTrue(score(Kind.MINUS, yt("ПРИМЕР instrumental slowed + reverb", 170)) < 0);
        assertTrue(score(Kind.MINUS, yt("ALPHA, bravo1 - ПРИМЕР INSTRUMENTAL (remake by @someone)", 160)) < 0);
        assertTrue(score(Kind.MINUS, yt("Кино - Группа крови минус", 280)) < 0);
    }

    @Test
    void aCutNamedForAnotherPartIsReadLast() {
        Song song = Song.of("Супермаркет", "Пошлая Молли", 214_000, "https://www.youtube.com/watch?v=TNLfQTlHLKc");
        double karaoke = VariantFinder.score(song, Kind.MINUS, yt("Пошлая Молли - Супермаркет (Караоке)", 214));

        assertTrue(VariantFinder.score(song, Kind.MINUS, yt("Пошлая Молли - Супермаркет (guitar backing track)", 214)) < karaoke);
        assertTrue(VariantFinder.score(song, Kind.MINUS, yt("Пошлая Молли - Супермаркет (Акапелла / Acapella)", 214)) < karaoke);
        assertTrue(VariantFinder.score(song, Kind.MINUS, yt("Пошлая Молли - Супермаркет (backing track)", 214)) > 0);
        assertTrue(VariantFinder.queries(song, Kind.MINUS, VariantFinder.YOUTUBE).containsAll(List.of(
                "Пошлая Молли Супермаркет минус", "Пошлая Молли Супермаркет instrumental", "Пошлая Молли Супермаркет караоке",
                "Супермаркет минус")));
    }

    @Test
    void anUploadersTitleStillGivesTheArtistAndTheSong() {
        Song upload = Song.of("ПОШЛАЯ МОЛЛИ –СУПЕРМАРКЕТ  [320 kbps]", "ХАРТ_hack", 215_000, null);

        assertEquals("ПОШЛАЯ МОЛЛИ", upload.artist());
        assertEquals("СУПЕРМАРКЕТ", upload.name());
        assertEquals("Ки-ки", Song.of("Ки-ки", "Band", 0, null).name());
    }

    @Test
    void uncensoredTakesAnyUploadButRanksAMarkerHigher() {
        assertTrue(score(Kind.UNCENSORED, sc("ПРИМЕР", "ALPHA", 151)) > 0);
        assertTrue(score(Kind.UNCENSORED, sc("ПРИМЕР (Instrumental)", "ALPHA", 151)) < 0);
        assertTrue(score(Kind.UNCENSORED, yt("ALPHA, bravo1 - ПРИМЕР (без цензуры)", 151)) > 0);
        assertTrue(score(Kind.UNCENSORED, yt("ALPHA, bravo1 - ПРИМЕР", 151)) > 0);
        assertTrue(score(Kind.UNCENSORED, yt("ALPHA, bravo1 - ПРИМЕР (без цензуры)", 151))
                > score(Kind.UNCENSORED, yt("ALPHA, bravo1 - ПРИМЕР", 151)));
        assertTrue(score(Kind.UNCENSORED, yt("[БЕЗ МАТА] ПРИМЕР - ALPHA, bravo1 | Лучшая версия без цензуры", 153)) < 0);
        assertTrue(score(Kind.UNCENSORED, sc("ПРИМЕР (clean)", "ALPHA", 151)) < 0);
        assertTrue(score(Kind.UNCENSORED, sc("ПРИМЕР цензурная версия", "ALPHA", 151)) < 0);
        assertTrue(score(Kind.UNCENSORED, sc("ПРИМЕР нецензурная версия", "ALPHA", 151)) > 0);
    }

    @Test
    void lengthMustBeClose() {
        assertTrue(score(Kind.UNCENSORED, sc("ПРИМЕР", "ALPHA", 190)) < 0);
        assertTrue(score(Kind.UNCENSORED, sc("ПРИМЕР", "ALPHA", 80)) < 0);
        assertTrue(score(Kind.UNCENSORED, sc("ПРИМЕР", "ALPHA", 160)) > score(Kind.UNCENSORED, sc("ПРИМЕР", "ALPHA", 120)));
    }

    @Test
    void theOriginalItselfIsNeverAVariant() {
        Hit self = new Hit(VariantFinder.YOUTUBE, EXAMPLE.uri(), "ALPHA, bravo1 - ПРИМЕР instrumental", "ALPHA", 165_000);
        assertTrue(score(Kind.MINUS, self) < 0);
    }

    @Test
    void soundCloudGoesFirstForUncensoredAndYoutubeFirstForMinus() throws Exception {
        Map<String, List<Hit>> results = Map.of(
                VariantFinder.YOUTUBE, List.of(yt("ALPHA, bravo1 - ПРИМЕР (без цензуры) official", 151),
                        yt("ALPHA, bravo1 - ПРИМЕР instrumental", 151)),
                VariantFinder.SOUNDCLOUD, List.of(sc("ПРИМЕР", "someone", 151),
                        sc("ПРИМЕР instrumental", "ALPHA", 151)));
        VariantFinder finder = new VariantFinder(List.of(fake(VariantFinder.YOUTUBE, results), fake(VariantFinder.SOUNDCLOUD, results)));

        List<VariantFinder.Candidate> clean = finder.find(EXAMPLE, Kind.UNCENSORED, 5);
        assertEquals(VariantFinder.SOUNDCLOUD, clean.get(0).hit().source());
        assertEquals(VariantFinder.YOUTUBE, clean.get(clean.size() - 1).hit().source());

        List<VariantFinder.Candidate> minus = finder.find(EXAMPLE, Kind.MINUS, 5);
        assertEquals(VariantFinder.YOUTUBE, minus.get(0).hit().source());
        assertEquals(VariantFinder.SOUNDCLOUD, minus.get(1).hit().source());
        assertEquals("ALPHA, bravo1 - ПРИМЕР (без цензуры) official", minus.get(minus.size() - 1).hit().title());
    }

    private static double score(Kind kind, Hit hit) {
        return VariantFinder.score(EXAMPLE, kind, hit);
    }

    private static Hit yt(String title, int seconds) {
        return new Hit(VariantFinder.YOUTUBE, "yt:" + title, title, "somebody", seconds * 1000L);
    }

    private static Hit sc(String title, String author, int seconds) {
        return new Hit(VariantFinder.SOUNDCLOUD, "sc:" + title + author + seconds, title, author, seconds * 1000L);
    }

    private static VariantFinder.Source fake(String name, Map<String, List<Hit>> results) {
        return new VariantFinder.Source() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public List<Hit> search(String query) {
                return results.get(name);
            }
        };
    }
}
