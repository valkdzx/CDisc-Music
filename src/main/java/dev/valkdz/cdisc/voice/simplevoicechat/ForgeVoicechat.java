package dev.valkdz.cdisc.voice.simplevoicechat;

import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.Event;
import de.maxhenkel.voicechat.api.events.EventRegistration;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

// On a Forge server that runs Bukkit plugins too (Mohist, Arclight) Simple Voice Chat is a mod: it gathers
// its plugins from mods once, while loading, and offers no Bukkit service, so CDisc joins it by hand.
final class ForgeVoicechat {

    private static final String MANAGER = "de.maxhenkel.voicechat.plugins.PluginManager";
    private static final String SERVER_API = "de.maxhenkel.voicechat.plugins.impl.VoicechatServerApiImpl";
    private static final String MOD = "de.maxhenkel.voicechat.Voicechat";

    private ForgeVoicechat() {
    }

    static void join(VoicechatPluginCDisc own) throws ReflectiveOperationException {
        ClassLoader loader = ForgeVoicechat.class.getClassLoader();
        Class<?> managerClass = Class.forName(MANAGER, true, loader);
        Object manager = managerClass.getMethod("instance").invoke(null);
        VoicechatServerApi api = (VoicechatServerApi) Class.forName(SERVER_API, true, loader)
                .getMethod("instance").invoke(null);
        own.initialize(api);

        Map<Class<?>, List<Consumer<?>>> added = new LinkedHashMap<>();
        own.registerEvents(new EventRegistration() {
            @Override
            public <T extends Event> void registerEvent(Class<T> type, Consumer<T> onEvent, int priority) {
                added.computeIfAbsent(type, key -> new ArrayList<>()).add(onEvent);
            }
        });

        // Events are dispatched from voice threads while this runs, so the map is replaced, never changed.
        synchronized (managerClass) {
            Field events = managerClass.getDeclaredField("events");
            events.setAccessible(true);
            Map<Object, List<Object>> merged = new HashMap<>();
            Map<?, ?> current = (Map<?, ?>) events.get(manager);
            if (current != null) current.forEach((type, list) -> merged.put(type, new ArrayList<>((List<?>) list)));
            added.forEach((type, list) -> merged.computeIfAbsent(type, key -> new ArrayList<>()).addAll(list));
            events.set(manager, merged);

            Field plugins = managerClass.getDeclaredField("plugins");
            plugins.setAccessible(true);
            List<Object> joined = plugins.get(manager) == null ? new ArrayList<>() : new ArrayList<>((List<?>) plugins.get(manager));
            joined.add(own);
            plugins.set(manager, joined);
        }

        // The voice server starts once the server has, after plugins; one already up (a reload) is joined now.
        Object voiceEvents = Class.forName(MOD, true, loader).getField("SERVER").get(null);
        Object voiceServer = voiceEvents == null ? null : voiceEvents.getClass().getMethod("getServer").invoke(voiceEvents);
        if (voiceServer != null) own.started(api);
    }

    // The mod's API takes the game's own objects where the Bukkit build takes Bukkit's.
    static Object handleOf(Object bukkit) {
        try {
            return bukkit.getClass().getMethod("getHandle").invoke(bukkit);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("No game object behind " + bukkit.getClass().getName(), e);
        }
    }
}
