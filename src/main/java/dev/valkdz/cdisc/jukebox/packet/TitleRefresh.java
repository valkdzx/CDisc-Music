package dev.valkdz.cdisc.jukebox.packet;

import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import org.bukkit.entity.Player;
import org.bukkit.inventory.InventoryView;

import java.lang.reflect.Constructor;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;

// A new title reopens the window empty and sends its items in a second packet. When the two reach
// the client apart, every item blinks, so they travel in one bundle, which it applies at once.
public final class TitleRefresh {

    static final String HANDLER_NAME = "cdisc_title_refresh";

    private static volatile Constructor<?> bundle;
    private static volatile boolean unsupported;

    private TitleRefresh() {
    }

    // Added ahead of the first title: netty picks a packet's next handler before the packet is queued.
    public static void attach(Player player) {
        Channel channel = unsupported ? null : PlayerChannelUtils.getChannel(player);
        if (channel != null) run(channel, () -> attach(channel));
    }

    static void attach(Channel channel) {
        ChannelHandler present = channel.pipeline().get(HANDLER_NAME);
        if (present instanceof Joiner) return;
        if (present != null) channel.pipeline().remove(HANDLER_NAME);
        if (channel.pipeline().get("unbundler") == null || channel.pipeline().get("packet_handler") == null) return;
        channel.pipeline().addBefore("packet_handler", HANDLER_NAME, new Joiner());
    }

    public static void detach(Player player) {
        Channel channel = unsupported ? null : PlayerChannelUtils.getChannel(player);
        if (channel == null) return;
        run(channel, () -> {
            if (channel.pipeline().get(HANDLER_NAME) != null) channel.pipeline().remove(HANDLER_NAME);
        });
    }

    public static void setTitle(Player player, InventoryView view, String title) {
        Channel channel = unsupported ? null : PlayerChannelUtils.getChannel(player);
        if (channel == null || !(channel.pipeline().get(HANDLER_NAME) instanceof Joiner joiner)) {
            view.setTitle(title);
            return;
        }
        run(channel, joiner::arm);
        try {
            view.setTitle(title);
        } finally {
            run(channel, joiner::release);
        }
    }

    private static void run(Channel channel, Runnable work) {
        try {
            channel.eventLoop().execute(work);
        } catch (RejectedExecutionException ignored) {
        }
    }

    private static Object join(Object window, Object items) {
        if (unsupported) return null;
        try {
            Constructor<?> found = bundle;
            if (found == null) {
                found = Class.forName("net.minecraft.network.protocol.game.ClientboundBundlePacket", true,
                        window.getClass().getClassLoader()).getConstructor(Iterable.class);
                bundle = found;
            }
            return found.newInstance(List.of(window, items));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            unsupported = true;
            return null;
        }
    }

    private static boolean named(Object packet, String mojang, String spigot) {
        String name = packet.getClass().getSimpleName();
        return name.equals(mojang) || name.equals(spigot);
    }

    static final class Joiner extends ChannelDuplexHandler {

        private boolean armed;
        private ChannelHandlerContext context;
        private Object window;
        private ChannelPromise windowPromise;

        void arm() {
            armed = true;
        }

        // Nothing may stay held: a window whose items never followed is sent as it was.
        void release() {
            armed = false;
            if (window == null) return;
            sendWindow();
            context.flush();
        }

        private void sendWindow() {
            Object held = window;
            window = null;
            context.write(held, windowPromise);
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object packet, ChannelPromise promise) {
            if (window != null) {
                Object joined = named(packet, "ClientboundContainerSetContentPacket", "PacketPlayOutWindowItems")
                        ? join(window, packet) : null;
                if (joined != null) {
                    window = null;
                    windowPromise.trySuccess();
                    ctx.write(joined, promise);
                    return;
                }
                sendWindow();
            } else if (armed && named(packet, "ClientboundOpenScreenPacket", "PacketPlayOutOpenWindow")) {
                context = ctx;
                window = packet;
                windowPromise = promise;
                return;
            }
            ctx.write(packet, promise);
        }

        @Override
        public void handlerRemoved(ChannelHandlerContext ctx) {
            if (window != null) release();
        }
    }
}
