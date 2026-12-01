package de.btegermany.fawexiom.client;

import de.btegermany.fawexiom.client.network.WirePayload;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;

public final class FawexiomMod implements ModInitializer {
    @Override
    public void onInitialize() {
        PayloadTypeRegistry.serverboundPlay().register(WirePayload.TYPE, WirePayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(WirePayload.TYPE, WirePayload.CODEC);
    }
}
