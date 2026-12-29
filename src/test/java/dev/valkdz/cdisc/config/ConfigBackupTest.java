package dev.valkdz.cdisc.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigBackupTest {

    private static final Logger LOG = Logger.getLogger("test");

    @TempDir
    Path folder;

    @BeforeEach
    void languagesFolder() throws IOException {
        Files.createDirectories(folder.resolve("languages"));
    }

    @Test
    @DisplayName("a backup lands in old/ under the same subfolder, replacing the last one")
    void backsUpIntoOld() throws IOException {
        Files.writeString(folder.resolve("languages/ru_RU.yml"), "a: 1\n");
        ConfigUpgrade.backUp(folder, "languages/ru_RU.yml", LOG);
        Files.writeString(folder.resolve("languages/ru_RU.yml"), "a: 2\n");
        ConfigUpgrade.backUp(folder, "languages/ru_RU.yml", LOG);

        assertEquals("a: 2\n", Files.readString(folder.resolve("old/languages/ru_RU.yml.old")));
        assertFalse(Files.exists(folder.resolve("languages/ru_RU.yml.old")));
        assertTrue(Files.exists(folder.resolve("languages/ru_RU.yml")));
    }

    @Test
    @DisplayName("backups left beside the files move into old/, and nobody else's .old does")
    void movesStrays() throws IOException {
        Files.writeString(folder.resolve("config.yml.old"), "config");
        Files.writeString(folder.resolve("languages/en_US.yml.old"), "english");
        Files.writeString(folder.resolve("mine.yml.old"), "mine");

        ConfigUpgrade.gatherBackups(folder, LOG);

        assertEquals("config", Files.readString(folder.resolve("old/config.yml.old")));
        assertEquals("english", Files.readString(folder.resolve("old/languages/en_US.yml.old")));
        assertFalse(Files.exists(folder.resolve("config.yml.old")));
        assertFalse(Files.exists(folder.resolve("languages/en_US.yml.old")));
        assertTrue(Files.exists(folder.resolve("mine.yml.old")));
    }

    @Test
    @DisplayName("an older stray never replaces a newer backup")
    void keepsNewerBackup() throws IOException {
        Files.createDirectories(folder.resolve("old"));
        Files.writeString(folder.resolve("old/config.yml.old"), "newer");
        Path stray = Files.writeString(folder.resolve("config.yml.old"), "older");
        Files.setLastModifiedTime(stray, FileTime.fromMillis(1000));

        ConfigUpgrade.gatherBackups(folder, LOG);

        assertEquals("newer", Files.readString(folder.resolve("old/config.yml.old")));
        assertTrue(Files.exists(stray));
    }
}
