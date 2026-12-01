package de.btegermany.fawexiom.client.network;

import de.btegermany.fawexiom.protocol.Wire;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public record WirePayload(byte[] data) implements CustomPacketPayload {
    public static final Type<WirePayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("fawexiom", "main"));
    public static final StreamCodec<RegistryFriendlyByteBuf, WirePayload> CODEC =
            StreamCodec.of((buffer, payload) -> buffer.writeBytes(payload.data()), buffer -> {
                byte[] data = new byte[buffer.readableBytes()];
                buffer.readBytes(data);
                return new WirePayload(data);
            });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
