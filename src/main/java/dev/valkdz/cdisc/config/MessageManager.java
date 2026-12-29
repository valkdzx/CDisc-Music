package dev.valkdz.cdisc.config;

import dev.valkdz.cdisc.Main;
import dev.valkdz.cdisc.util.Colors;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public class MessageManager {

    private static final String[] BUNDLED =
            {"ar_SA", "de_DE", "en_US", "es_ES", "he_IL", "ru_RU", "uk_UA"};

    private static final String FALLBACK = "en_US";

    private static final String NO_AUTHOR = "\u0000";

    private static final String STYLING = "((?:\\s|\u00a7.|" + Colors.MARK + ")*)";

    private static final Pattern AFTER_NO_AUTHOR =
            Pattern.compile("\u0000" + STYLING + "[-\u2013\u2014]\\s*(?=(\u00a7)?)");

    private static final Pattern BEFORE_NO_AUTHOR =
            Pattern.compile(STYLING + "[-\u2013\u2014]" + STYLING + "\u0000");

    private static final String AUTO = "auto";

    private static final String NAME_PATTERN = "[A-Za-z0-9_-]{2,32}";

    private final Main plugin;
    private final Map<String, FileConfiguration> locales = new ConcurrentHashMap<>();

    private final Map<String, Map<String, String>> templates = new ConcurrentHashMap<>();

    private final Map<String, String> clientLocales = new ConcurrentHashMap<>();

    private String forced;

    public MessageManager(Main plugin) {
        this.plugin = plugin;
        load();
    }

    private void load() {
        for (String locale : BUNDLED) {
            String resourcePath = "languages/" + locale + ".yml";
            File file = new File(plugin.getDataFolder(), resourcePath);

            if (!file.exists()) {
                plugin.saveResource(resourcePath, false);
            }

            FileConfiguration config = YamlConfiguration.loadConfiguration(file);

            InputStream defaultStream = plugin.getResource(resourcePath);
            if (defaultStream != null) {
                Reader reader = new InputStreamReader(defaultStream, StandardCharsets.UTF_8);
                config.setDefaults(YamlConfiguration.loadConfiguration(reader));
            }

            locales.put(locale, config);
        }

        forced = resolveForced();
    }

    public void reload() {
        locales.clear();
        templates.clear();
        load();
    }

    private String resolveForced() {
        String configured = plugin.cdiscConfig().getLanguage();
        if (configured.isEmpty() || configured.equalsIgnoreCase(AUTO)) return null;

        String bundled = matchBundled(configured);
        if (bundled != null) return bundled;

        FileConfiguration own = loadOwn(configured);
        if (own != null) {
            locales.put(configured, own);
            return configured;
        }

        plugin.getLogger().warning("language: '" + configured + "' is none of "
                + String.join(", ", BUNDLED) + ", and languages/" + configured
                + ".yml isn't there either."
                + " Falling back to each player's own client language.");
        return null;
    }

    private static String matchBundled(String name) {
        String clean = name.toLowerCase(Locale.ROOT).replace('-', '_');
        for (String locale : BUNDLED) {
            if (clean.equals(locale.toLowerCase(Locale.ROOT))) return locale;
        }

        // es_MX and es_ES are the same file here, so a country nobody shipped a
        // translation for still reads its own language rather than English.
        int underscore = clean.indexOf('_');
        String language = underscore < 0 ? clean : clean.substring(0, underscore);
        for (String locale : BUNDLED) {
            if (locale.regionMatches(true, 0, language, 0, 2) && language.length() == 2) {
                return locale;
            }
        }
        return null;
    }

    private FileConfiguration loadOwn(String name) {
        if (!name.matches(NAME_PATTERN)) return null;

        File file = new File(plugin.getDataFolder(), "languages/" + name + ".yml");
        if (!file.isFile()) return null;

        FileConfiguration config = YamlConfiguration.loadConfiguration(file);

        InputStream defaultStream = plugin.getResource("languages/" + FALLBACK + ".yml");
        if (defaultStream != null) {
            Reader reader = new InputStreamReader(defaultStream, StandardCharsets.UTF_8);
            config.setDefaults(YamlConfiguration.loadConfiguration(reader));
        }
        return config;
    }

    public String localeFor(Player player) {
        if (forced != null) return forced;
        if (player == null) return FALLBACK;
        return clientLocales.computeIfAbsent(player.getLocale(), client -> {
            String matched = matchBundled(client);
            return matched == null ? FALLBACK : matched;
        });
    }

    public boolean isForced() {
        return forced != null;
    }

    public String track(Player player, String path, int authorAt, Object... args) {
        return Colors.finish(markedTrack(player, path, authorAt, args));
    }

    // Still to go through Colors.finish, with the phase of the moment, by whoever redraws it.
    public String marked(Player player, String path, Object... args) {
        return fill(player, path, args);
    }

    public String markedTrack(Player player, String path, int authorAt, Object... args) {
        Object author = args[authorAt];
        if (author != null && !String.valueOf(author).isBlank()) return fill(player, path, args);

        // Every template sets author and title apart with a dash; a one-line track drops the author and its dash.
        Object[] marked = args.clone();
        marked[authorAt] = NO_AUTHOR;
        return dropAuthor(fill(player, path, marked));
    }

    static String dropAuthor(String text) {
        String cut = AFTER_NO_AUTHOR.matcher(text).replaceFirst(found ->
                Colors.stylingOf(found.group(1), found.group(2) == null));
        if (cut.equals(text)) {
            cut = BEFORE_NO_AUTHOR.matcher(text).replaceFirst(found ->
                    Colors.stylingOf(found.group(1) + found.group(2), true));
        }
        return cut.replace(NO_AUTHOR, "");
    }

    public String get(Player player, String path, Object... args) {
        return Colors.finish(fill(player, path, args));
    }

    private String fill(Player player, String path, Object... args) {
        String locale = localeFor(player);

        FileConfiguration config = locales.get(locale);
        if (config == null) {
            return "§c[Missing locale: " + locale + "]";
        }

        String message = template(locale, config, path);
        if (message == null) {
            return "§c[Missing: " + locale + "." + path + "]";
        }
        if (args.length == 0) return message;

        Object[] clean = args.clone();
        for (int i = 0; i < clean.length; i++) {
            if (clean[i] instanceof String text) clean[i] = Colors.withoutMarkers(text);
        }
        return String.format(message, clean);
    }

    private String template(String locale, FileConfiguration config, String path) {
        Map<String, String> known = templates.computeIfAbsent(locale, l -> new ConcurrentHashMap<>());
        String cached = known.get(path);
        if (cached != null) return cached;

        String raw = config.getString(path);
        if (raw == null) return null;

        String message = Normalizer.normalize(Colors.parse(raw), Normalizer.Form.NFC);
        known.put(path, message);
        return message;
    }
}
