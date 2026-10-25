package dev.valkdz.cdisc.voice.simplevoicechat;

import org.bukkit.Bukkit;

// Kept apart from SimpleVoiceChatActivator: verifying that class loads the SVC API, which a server
// with only Plasmo Voice does not have, so asking it whether SVC is installed already crashes.
public final class SimpleVoiceChatPresence {

    private SimpleVoiceChatPresence() {
    }

    public static boolean installed() {
        return Bukkit.getPluginManager().getPlugin("voicechat") != null || modPresent();
    }

    private static boolean modPresent() {
        try {
            Class.forName("de.maxhenkel.voicechat.plugins.PluginManager", false,
                    SimpleVoiceChatPresence.class.getClassLoader());
            Class.forName("de.maxhenkel.voicechat.plugins.impl.VoicechatServerApiImpl", false,
                    SimpleVoiceChatPresence.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
