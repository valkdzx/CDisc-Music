package dev.valkdz.cdisc.jukebox.packet;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class TitleRefreshTest {

    private static final class ClientboundOpenScreenPacket {
    }

    private static final class ClientboundContainerSetContentPacket {
    }

    private final Object window = new ClientboundOpenScreenPacket();
    private final Object items = new ClientboundContainerSetContentPacket();
    private EmbeddedChannel channel;
    private TitleRefresh.Joiner joiner;

    @BeforeEach
    void connect() {
        channel = new EmbeddedChannel();
        channel.pipeline().addLast("unbundler", new ChannelDuplexHandler());
        channel.pipeline().addLast("packet_handler", new ChannelDuplexHandler());
        TitleRefresh.attach(channel);
        joiner = (TitleRefresh.Joiner) channel.pipeline().get(TitleRefresh.HANDLER_NAME);
    }

    @Test
    @DisplayName("a retitled window and its items leave as one bundle")
    void joins() {
        joiner.arm();
        var opened = channel.writeAndFlush(window);
        assertNull(channel.readOutbound());
        channel.writeAndFlush(items);
        joiner.release();

        ClientboundBundlePacket sent = assertInstanceOf(ClientboundBundlePacket.class, channel.readOutbound());
        assertEquals(List.of(window, items), sent.packets);
        assertEquals(true, opened.isSuccess());
        assertNull(channel.readOutbound());
    }

    @Test
    @DisplayName("windows opened by anyone else pass untouched")
    void leavesOthers() {
        channel.writeAndFlush(window);
        channel.writeAndFlush(items);
        assertSame(window, channel.readOutbound());
        assertSame(items, channel.readOutbound());
    }

    @Test
    @DisplayName("a held window is never lost, and other packets keep their order")
    void neverLoses() {
        joiner.arm();
        channel.writeAndFlush(window);
        joiner.release();
        assertSame(window, channel.readOutbound());

        joiner.arm();
        channel.writeAndFlush(window);
        channel.writeAndFlush("chat");
        assertSame(window, channel.readOutbound());
        assertEquals("chat", channel.readOutbound());

        channel.writeAndFlush(window);
        channel.pipeline().remove(TitleRefresh.HANDLER_NAME);
        assertSame(window, channel.readOutbound());
    }
}
