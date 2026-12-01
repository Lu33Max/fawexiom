package de.btegermany.fawexiom.client;

import de.btegermany.fawexiom.client.network.WirePayload;
import de.btegermany.fawexiom.protocol.Wire;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;

import java.io.DataInputStream;
import java.io.IOException;

public final class FawexiomClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientPlayNetworking.registerGlobalReceiver(WirePayload.TYPE,
                (payload, context) -> ClientController.receive(payload.data()));
        ClientTickEvents.START_CLIENT_TICK.register(ClientController::tick);
        LevelRenderEvents.COLLECT_SUBMITS.register(PreviewRenderer::collect);
    }
}
