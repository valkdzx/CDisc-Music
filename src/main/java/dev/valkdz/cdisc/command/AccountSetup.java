package dev.valkdz.cdisc.command;

import dev.valkdz.cdisc.Main;
import dev.valkdz.cdisc.audio.source.DeviceCode;
import dev.valkdz.cdisc.audio.source.music.YandexAccount;
import dev.valkdz.cdisc.audio.source.youtube.YoutubeAccount;
import dev.valkdz.cdisc.util.Chat;
import dev.valkdz.cdisc.util.Tasks;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public final class AccountSetup {

    public static final String CONFIRM = "--confirm-rewrite";
    public static final String YANDEX = "yandex";
    private static final String COMMAND = "/cdisc admin oauth-setup";

    // Stand-ins handed to String.format, so a translation may put the link and the code anywhere.
    private static final char LINK = '\u0001';
    private static final char CODE = '\u0002';

    private static final DeviceCode ASKING = new DeviceCode("", "", 0);

    enum Service {
        YOUTUBE("cdisc.oauth_", COMMAND),
        YANDEX("cdisc.oauth_yandex_", COMMAND + " " + AccountSetup.YANDEX);

        final String messages;
        final String command;

        Service(String messages, String command) {
            this.messages = messages;
            this.command = command;
        }
    }

    private final Main plugin;
    private final Map<Service, AtomicReference<DeviceCode>> pending = new EnumMap<>(Service.class);

    public AccountSetup(Main plugin) {
        this.plugin = plugin;
        for (Service service : Service.values()) pending.put(service, new AtomicReference<>());
    }

    public void start(CommandSender sender, String[] parts) {
        boolean confirmed = Arrays.asList(parts).contains(CONFIRM);
        Service service = Arrays.stream(parts).anyMatch(YANDEX::equalsIgnoreCase) ? Service.YANDEX : Service.YOUTUBE;
        if (!confirmed && linked(service)) {
            alreadyLinked(sender, service);
            return;
        }

        AtomicReference<DeviceCode> slot = pending.get(service);
        if (slot.get() != null || !slot.compareAndSet(null, ASKING)) {
            DeviceCode shown = slot.get();
            sender.sendMessage("§e" + (shown == null || shown == ASKING
                    ? message(sender, service.messages + "starting")
                    : message(sender, "cdisc.oauth_busy", shown.userCode(), shown.verificationUrl())));
            return;
        }

        sender.sendMessage("§7" + message(sender, service.messages + "starting"));
        Tasks.async(plugin, () -> {
            try {
                Consumer<DeviceCode> show = code -> {
                    slot.set(code);
                    reply(sender, () -> showCode(sender, service, code));
                };
                if (service == Service.YANDEX) linkYandex(sender, show);
                else linkYoutube(sender, show);
            } catch (Exception e) {
                reply(sender, () -> sender.sendMessage("§c" + message(sender, service.messages + "failed",
                        String.valueOf(e.getMessage()))));
            } finally {
                slot.set(null);
            }
        });
    }

    private boolean linked(Service service) {
        if (service == Service.YANDEX) return !plugin.cdiscConfig().getYandexMusicAccessToken().isBlank();
        return !plugin.cdiscConfig().getYoutubeRefreshToken().isBlank() && !youtube().signedOut();
    }

    private void linkYoutube(CommandSender sender, Consumer<DeviceCode> show) throws IOException {
        YoutubeAccount account = youtube();
        plugin.cdiscConfig().setYoutubeRefreshToken(account.link(show));
        account.warmUp();
        reply(sender, () -> {
            sender.sendMessage("§a" + message(sender, "cdisc.oauth_success"));
            if (!plugin.cdiscConfig().isYoutubeAccountEnabled()) {
                sender.sendMessage("§e" + message(sender, "cdisc.oauth_switched_off"));
            }
        });
    }

    private void linkYandex(CommandSender sender, Consumer<DeviceCode> show) throws IOException {
        String token = YandexAccount.link(show);
        Tasks.global(plugin, () -> {
            plugin.cdiscConfig().setYandexMusicAccessToken(token);
            plugin.getAudioPlayerManager().getTrackLoader().reloadSources();
        });
        reply(sender, () -> {
            sender.sendMessage("§a" + message(sender, "cdisc.oauth_yandex_success"));
            if (!plugin.cdiscConfig().isYandexMusicEnabled()) {
                sender.sendMessage("§e" + message(sender, "cdisc.oauth_yandex_switched_off"));
            }
        });
    }

    private YoutubeAccount youtube() {
        return plugin.getAudioPlayerManager().getTrackLoader().youtubeAccount();
    }

    private void alreadyLinked(CommandSender sender, Service service) {
        String said = "§a" + message(sender, service.messages + "already");
        if (!(sender instanceof Player player)) {
            sender.sendMessage(said);
            sender.sendMessage("§7" + message(sender, service.messages + "rewrite_console"));
            return;
        }
        TextComponent line = new TextComponent();
        append(line, said + " ");
        line.addExtra(Chat.command("§e§l" + message(player, "cdisc.oauth_rewrite_button"),
                service.command + " " + CONFIRM, "§7" + message(player, "cdisc.oauth_rewrite_hover")));
        player.spigot().sendMessage(line);
    }

    private void showCode(CommandSender sender, Service service, DeviceCode code) {
        int minutes = Math.max(1, code.expiresInSeconds() / 60);
        String format = service.messages + "code";
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§a" + message(sender, format, code.verificationUrl(), code.userCode(), minutes));
            if (service == Service.YOUTUBE) sender.sendMessage("§e" + message(sender, "cdisc.oauth_spare"));
            return;
        }

        String text = message(player, format, String.valueOf(LINK), String.valueOf(CODE), minutes);
        player.spigot().sendMessage(compose(text,
                Chat.link("§b§n" + code.verificationUrl(), code.verificationUrl(),
                        "§7" + message(player, "cdisc.oauth_link_hover")),
                Chat.copyable("§e§l" + code.userCode(), code.userCode(),
                        "§7" + message(player, "cdisc.oauth_code_hover"))));
        player.sendMessage("§7" + message(player, "cdisc.oauth_click_hint"));
        if (service == Service.YOUTUBE) player.sendMessage("§e" + message(player, "cdisc.oauth_spare"));
    }

    static String template(String format) {
        return String.format(format, String.valueOf(LINK), String.valueOf(CODE), 30);
    }

    static TextComponent compose(String text, BaseComponent link, BaseComponent code) {
        TextComponent line = new TextComponent();
        StringBuilder run = new StringBuilder();
        for (char c : text.toCharArray()) {
            if (c != LINK && c != CODE) {
                run.append(c);
                continue;
            }
            append(line, "§a" + run);
            run.setLength(0);
            line.addExtra(c == LINK ? link : code);
        }
        append(line, "§a" + run);
        return line;
    }

    private static void append(TextComponent line, String legacy) {
        if (legacy.length() <= 2) return;
        for (BaseComponent part : Chat.of(legacy)) line.addExtra(part);
    }

    private void reply(CommandSender sender, Runnable work) {
        if (sender instanceof Player player) {
            Tasks.entity(plugin, player, work);
        } else {
            Tasks.global(plugin, work);
        }
    }

    private String message(CommandSender sender, String path, Object... args) {
        return plugin.getMessageManager().get(sender instanceof Player p ? p : null, path, args);
    }
}
