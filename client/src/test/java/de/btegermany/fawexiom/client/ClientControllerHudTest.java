package de.btegermany.fawexiom.client;

import de.btegermany.fawexiom.protocol.Wire;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClientControllerHudTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @AfterEach
    void reset() {
        ClientController.disconnected();
    }

    @Test
    void helpMatchesEachMode() {
        assertNull(ClientController.hudText());
        for (int mode : new int[] { Wire.MOVE, Wire.COPY, Wire.STACK }) {
            setMode(mode);
            String text = ClientController.hudText();
            String action = mode == Wire.MOVE ? "Move" : mode == Wire.COPY ? "Copy" : "Stack";
            assertTrue(text.contains("Right-click: " + action + "/Toggle"));
            assertEquals(mode != Wire.STACK, text.contains("Ctrl+R: Rotate"));
            assertEquals(mode != Wire.STACK, text.contains("Ctrl+F: Flip"));
            assertFalse(text.contains("X:"));
        }
    }

    @Test
    void selectedSlotShowsColoredValuesForCurrentMode() throws Exception {
        for (int mode : new int[] { Wire.MOVE, Wire.COPY, Wire.STACK }) {
            setMode(mode);
            String field = mode == Wire.MOVE ? "move" : mode == Wire.COPY ? "copy" : "stack";
            int[] values = (int[]) getField(field);
            values[0] = -12;
            values[1] = 0;
            values[2] = 34;
            for (int slot = 0; slot < 3; slot++) {
                var activeSlot = ClientController.class.getDeclaredField("activeSlot");
                activeSlot.setAccessible(true);
                activeSlot.setInt(null, slot);
                Component text = ClientController.selectedHudText();
                String selected = slot == 1 ? "Copy Air: OFF" : slot == 2 ? "Keep Existing: OFF"
                        : mode == Wire.MOVE ? "MOVE" : mode == Wire.COPY ? "COPY" : "STACK";
                assertEquals(selected + "  |  X: -12  Y: 0  Z: 34", text.getString());
                assertEquals(TextColor.fromLegacyFormat(ChatFormatting.RED), text.getSiblings().get(0).getStyle().getColor());
                assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GREEN), text.getSiblings().get(2).getStyle().getColor());
                assertEquals(TextColor.fromLegacyFormat(ChatFormatting.BLUE), text.getSiblings().get(4).getStyle().getColor());
            }
        }
    }

    @Test
    void selectionMaskUpdatesPreviewsInEveryEditMode() throws Exception {
        for (int mode : new int[] { Wire.MOVE, Wire.COPY, Wire.STACK }) {
            setMode(mode);
            int[] values = (int[]) getField(mode == Wire.MOVE ? "move" : mode == Wire.COPY ? "copy" : "stack");
            values[0] = mode == Wire.STACK ? 1 : 3;
            sendSelection(1, true, false);
            var preview = ClientController.previewBlocks();
            assertEquals(1, preview.size());
            assertEquals(Blocks.STONE.defaultBlockState(), preview.getFirst().state());

            sendSelection(2, false, true);
            preview = ClientController.previewBlocks();
            assertEquals(1, preview.size());
            assertEquals(Blocks.DIRT.defaultBlockState(), preview.getFirst().state());

            sendSelection(3, true, true);
            assertEquals(2, ClientController.previewBlocks().size());
        }
    }

    private static void sendSelection(long id, boolean stone, boolean dirt) {
        ClientController.receive(Wire.packet(Wire.SELECTION_HEADER, output -> {
            output.writeLong(id);
            output.writeUTF("minecraft:overworld");
            output.writeByte(0);
            for (int coordinate : new int[] { 0, 0, 0, 1, 0, 0 }) output.writeInt(coordinate);
            output.writeInt(0);
            output.writeInt(2);
            output.writeByte(Wire.MOVE);
        }));
        ClientController.receive(Wire.packet(Wire.BLOCKS, output -> {
            output.writeLong(id);
            output.writeShort(2);
            for (int x = 0; x < 2; x++) {
                output.writeInt(x);
                output.writeInt(0);
                output.writeInt(0);
                output.writeUTF(x == 0 ? "minecraft:stone" : "minecraft:dirt");
                output.writeBoolean(x == 0 ? stone : dirt);
            }
        }));
    }

    private static void setMode(int mode) {
        ClientController.receive(Wire.packet(Wire.MODE_CHANGED, output -> output.writeByte(mode)));
    }

    private static Object getField(String name) throws ReflectiveOperationException {
        var field = ClientController.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }
}
