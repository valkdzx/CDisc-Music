package dev.valkdz.cdisc.voice.simplevoicechat;

import dev.valkdz.cdisc.Main;
import dev.valkdz.cdisc.voice.VoiceBackend;
import org.bukkit.Bukkit;

public final class SimpleVoiceChatActivator {

    private SimpleVoiceChatActivator() {
    }

    private static volatile boolean forge;

    public static void register(Main plugin) {
        if (Bukkit.getPluginManager().getPlugin("voicechat") == null) {
            registerWithMod(plugin);
            return;
        }
        forge = false;
        de.maxhenkel.voicechat.api.BukkitVoicechatService service =
                Bukkit.getServicesManager().load(de.maxhenkel.voicechat.api.BukkitVoicechatService.class);
        if (service == null) {
            plugin.getLogger().warning("Simple Voice Chat is installed, but no service was found!");
            return;
        }
        service.registerPlugin(new dev.valkdz.cdisc.voice.simplevoicechat.VoicechatPluginCDisc(plugin));
    }

    private static void registerWithMod(Main plugin) {
        forge = true;
        try {
            ForgeVoicechat.join(new VoicechatPluginCDisc(plugin));
            plugin.getLogger().info("Simple Voice Chat runs here as a mod; CDisc joined it directly.");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE, "Simple Voice Chat is installed as a mod, but CDisc "
                    + "could not join it. Put its Bukkit/Paper build in plugins/ instead.", e);
        }
    }

    public static VoiceBackend createBackend(Object api, String categoryId) {
        return new SimpleVoiceChatBackend((de.maxhenkel.voicechat.api.VoicechatServerApi) api, categoryId, forge);
    }
}
