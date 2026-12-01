package de.btegermany.fawexiom.client;

import de.btegermany.fawexiom.client.network.WirePayload;
import de.btegermany.fawexiom.protocol.Wire;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

import java.io.DataInputStream;
import java.io.IOException;

public final class FawexiomClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientPlayNetworking.registerGlobalReceiver(WirePayload.TYPE,
                (payload, context) -> ClientController.receive(payload.data()));
        ClientTickEvents.START_CLIENT_TICK.register(ClientController::tick);
        LevelRenderEvents.COLLECT_SUBMITS.register(PreviewRenderer::collect);
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("fawexiom", "edit_mode"), (graphics, delta) -> {
            String text = ClientController.hudText();
            if (text == null) return;
            Minecraft client = Minecraft.getInstance();
            int width = client.font.width(text);
            int left = (graphics.guiWidth() - width) / 2;
            graphics.fill(left - 8, 4, left + width + 8, 22, 0xA0000000);
            graphics.centeredText(client.font, text, graphics.guiWidth() / 2, 7, 0xFFFFFFFF);
        });
    }
}
