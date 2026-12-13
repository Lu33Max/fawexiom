package de.btegermany.fawexiom.client;

import de.btegermany.fawexiom.protocol.Wire;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClientControllerHudTest {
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

    private static void setMode(int mode) {
        ClientController.receive(Wire.packet(Wire.MODE_CHANGED, output -> output.writeByte(mode)));
    }

    private static Object getField(String name) throws ReflectiveOperationException {
        var field = ClientController.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }
}
