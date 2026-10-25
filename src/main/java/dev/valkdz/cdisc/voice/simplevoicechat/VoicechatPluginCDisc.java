package dev.valkdz.cdisc.voice.simplevoicechat;

import de.maxhenkel.voicechat.api.*;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import dev.valkdz.cdisc.Main;
import org.jetbrains.annotations.Nullable;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.net.URL;
import java.util.Enumeration;

public class VoicechatPluginCDisc implements VoicechatPlugin {

    private final Main plugin;
    private final java.util.concurrent.atomic.AtomicBoolean ready = new java.util.concurrent.atomic.AtomicBoolean();

    public VoicechatPluginCDisc(Main plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getPluginId() {
        return "cdisc";
    }

    @Override
    public void initialize(VoicechatApi api) {}

    @Override
    public void registerEvents(EventRegistration registration) {
        dev.valkdz.cdisc.voice.simplevoicechat.SvcMicrophoneTap tap =
                new dev.valkdz.cdisc.voice.simplevoicechat.SvcMicrophoneTap(plugin);
        // Registered late so a mute plugin that cancels the packet is seen here.
        registration.registerEvent(de.maxhenkel.voicechat.api.events.MicrophonePacketEvent.class, tap::onMicrophone, -1000);

        registration.registerEvent(VoicechatServerStartedEvent.class, event -> started(event.getVoicechat()));
    }

    void started(VoicechatServerApi api) {
        if (!ready.compareAndSet(false, true)) return;
        VolumeCategory category = api.volumeCategoryBuilder()
                .setId(plugin.cdiscConfig().getSvcCategoryId())
                .setName(plugin.cdiscConfig().getSvcCategoryName())
                .setDescription(plugin.cdiscConfig().getSvcCategoryDescription())
                .setIcon(getIcon())
                .build();

        api.registerVolumeCategory(category);
        plugin.onSimpleVoiceChatReady(api);
    }

    private int[] @Nullable [] getIcon() {
        try {
            Enumeration<URL> resources = VoicechatPluginCDisc.class.getClassLoader().getResources("cdisc_icon.png");
            while (resources.hasMoreElements()) {
                BufferedImage bufferedImage = ImageIO.read(resources.nextElement().openStream());
                if (bufferedImage.getWidth() != 16) {
                    continue;
                }
                if (bufferedImage.getHeight() != 16) {
                    continue;
                }
                int[][] image = new int[16][16];
                for (int x = 0; x < bufferedImage.getWidth(); x++) {
                    for (int y = 0; y < bufferedImage.getHeight(); y++) {
                        image[x][y] = bufferedImage.getRGB(x, y);
                    }
                }
                return image;
            }

        } catch (Exception e) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "Couldn't read the voice chat category icon", e);
        }
        return null;
    }
}
