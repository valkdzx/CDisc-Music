package dev.valkdz.cdisc.command;

import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountSetupTest {

    @Test
    void everyLanguageShowsTheLinkAndTheCodeOnceEach() throws IOException {
        List<Path> languages;
        try (Stream<Path> files = Files.list(Path.of("src", "main", "resources", "languages"))) {
            languages = files.filter(file -> file.toString().endsWith(".yml")).toList();
        }
        assertFalse(languages.isEmpty());

        for (Path file : languages) {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
            for (AccountSetup.Service service : AccountSetup.Service.values()) {
                String key = service.messages + "code";
                String plain = AccountSetup.compose(AccountSetup.template(yaml.getString(key)),
                        new TextComponent("<LINK>"), new TextComponent("<CODE>")).toPlainText();
                String where = file + " " + key;

                assertEquals(1, plain.split("<LINK>", -1).length - 1, where);
                assertEquals(1, plain.split("<CODE>", -1).length - 1, where);
                assertTrue(plain.contains("30"), where);
                assertFalse(plain.contains("\u0001") || plain.contains("\u0002"), where);
            }
        }
    }
}
