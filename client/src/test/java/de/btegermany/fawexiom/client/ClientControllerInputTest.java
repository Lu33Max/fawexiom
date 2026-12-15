package de.btegermany.fawexiom.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.SharedConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientControllerInputTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void onlyConsumesSwapForTheWandWhenReadyToStart() {
        var input = InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_F);
        var key = new KeyMapping("test.fawexiom.swap", InputConstants.Type.KEYBOARD,
                InputConstants.KEY_F, KeyMapping.Category.MISC);

        for (Item held : new Item[] { Items.AIR, Items.STONE, Items.IRON_AXE }) {
            KeyMapping.click(input);
            assertFalse(ClientController.consumeStartEditClick(key, held, false, false, false));
            assertTrue(key.consumeClick());
        }

        Item wand = Items.WOODEN_AXE;
        KeyMapping.click(input);
        assertFalse(ClientController.consumeStartEditClick(key, wand, true, false, false));
        assertTrue(key.consumeClick());
        KeyMapping.click(input);
        assertFalse(ClientController.consumeStartEditClick(key, wand, false, true, false));
        assertTrue(key.consumeClick());
        KeyMapping.click(input);
        assertFalse(ClientController.consumeStartEditClick(key, wand, false, false, true));
        assertTrue(key.consumeClick());
        assertFalse(ClientController.consumeStartEditClick(key, wand, false, false, false));
        KeyMapping.click(input);
        assertTrue(ClientController.consumeStartEditClick(key, wand, false, false, false));
        assertFalse(key.consumeClick());
    }

    @Test
    void middleClickYieldsToAxiomToolSlot() {
        assertTrue(ClientController.shouldExpandSelection(false, Items.WOODEN_AXE, false));
        assertFalse(ClientController.shouldExpandSelection(false, Items.IRON_AXE, false));
        assertTrue(ClientController.shouldExpandSelection(true, Items.AIR, false));
        assertFalse(ClientController.shouldExpandSelection(false, Items.WOODEN_AXE, true));
        assertFalse(ClientController.shouldExpandSelection(true, Items.AIR, true));
    }

    @Test
    void detectsOptionalAxiomToolSlotAndYieldsIfItsApiIsUnavailable() {
        assertFalse(new AxiomCompat(false, "not.installed").toolSlotActive());
        AxiomCompat compat = new AxiomCompat(true, FakeToolManager.class.getName());
        FakeToolManager.active = false;
        assertFalse(compat.toolSlotActive());
        FakeToolManager.active = true;
        assertTrue(compat.toolSlotActive());
        FakeToolManager.active = false;
        assertFalse(compat.toolSlotActive());
        assertTrue(new AxiomCompat(true, "missing.ToolManager").toolSlotActive());
        assertTrue(new AxiomCompat(true, String.class.getName()).toolSlotActive());
        AxiomCompat failing = new AxiomCompat(true, FailingToolManager.class.getName());
        assertTrue(failing.toolSlotActive());
        assertTrue(failing.toolSlotActive());
    }

    public static class FakeToolManager {
        static boolean active;

        public static boolean isToolSlotActive() {
            return active;
        }
    }

    public static class FailingToolManager {
        public static boolean isToolSlotActive() {
            throw new IllegalStateException("Tool slot unavailable");
        }
    }
}
