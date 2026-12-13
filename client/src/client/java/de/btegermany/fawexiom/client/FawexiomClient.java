package de.btegermany.fawexiom.client;

import de.btegermany.fawexiom.client.network.WirePayload;
import de.btegermany.fawexiom.protocol.Wire;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.io.DataInputStream;
import java.io.IOException;

public final class FawexiomClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientController.clipboardKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.fawexiom.clipboard_preview", InputConstants.Type.KEYBOARD, InputConstants.KEY_U,
                KeyMapping.Category.MISC));
        ClientPlayNetworking.registerGlobalReceiver(WirePayload.TYPE,
                (payload, context) -> ClientController.receive(payload.data()));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            ClientController.disconnected();
            PreviewRenderer.clear();
        });
        ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            var pos = chunk.getPos();
            PreviewRenderer.invalidateBiomeChunk(level, pos.x(), pos.z());
        });
        ClientTickEvents.START_CLIENT_TICK.register(ClientController::tick);
        LevelRenderEvents.COLLECT_SUBMITS.register(PreviewRenderer::collect);
        HudElementRegistry.replaceElement(VanillaHudElements.HOTBAR, vanilla -> (graphics, delta) -> {
            if (!ClientController.isActive()) vanilla.extractRenderState(graphics, delta);
        });
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("fawexiom", "edit_mode"), (graphics, delta) -> {
            String text = ClientController.hudText();
            if (text == null) return;
            Minecraft client = Minecraft.getInstance();
            int width = client.font.width(text);
            int left = (graphics.guiWidth() - width) / 2;
            graphics.fill(left - 8, 4, left + width + 8, 22, 0xA0000000);
            graphics.centeredText(client.font, text, graphics.guiWidth() / 2, 7, 0xFFFFFFFF);
            int rowWidth = 3 * 22 + 2 * 2;
            int rowLeft = (graphics.guiWidth() - rowWidth) / 2;
            int rowTop = graphics.guiHeight() - 26;
            Component selectedText = ClientController.selectedHudText();
            int selectedWidth = client.font.width(selectedText);
            graphics.fill(graphics.guiWidth() / 2 - selectedWidth / 2 - 6, rowTop - 19,
                    graphics.guiWidth() / 2 + selectedWidth / 2 + 6, rowTop - 3, 0xA0000000);
            graphics.centeredText(client.font, selectedText, graphics.guiWidth() / 2, rowTop - 16, 0xFFFFFFFF);
            for (int i = 0; i < 3; i++) {
                int x = rowLeft + i * 24;
                graphics.fill(x, rowTop, x + 22, rowTop + 22, 0xC0181818);
                graphics.fakeItem(ClientController.hudItem(i), x + 3, rowTop + 3);
                if ((i == 1 && !ClientController.copyAirEnabled())
                        || (i == 2 && !ClientController.keepExistingEnabled())) {
                    graphics.fill(x + 3, rowTop + 3, x + 19, rowTop + 19, 0x90000000);
                }
                graphics.outline(x, rowTop, 22, 22,
                        i == ClientController.activeHudSlot() ? 0xFFFFFFFF : 0xFF606060);
            }
        });
    }
}
