package net.minecraft.network.protocol.game;

public class ClientboundBundlePacket {

    public final Iterable<?> packets;

    public ClientboundBundlePacket(Iterable<?> packets) {
        this.packets = packets;
    }
}
