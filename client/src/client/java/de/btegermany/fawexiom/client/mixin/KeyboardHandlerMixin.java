package de.btegermany.fawexiom.client.mixin;

import de.btegermany.fawexiom.client.ClientController;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
abstract class KeyboardHandlerMixin {
    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void fawexiom$handleControlChords(long window, int action, KeyEvent event, CallbackInfo callback) {
        if (ClientController.onControlChord(event.key(), action, event.modifiers())) callback.cancel();
        else if (ClientController.onModeKey(event.key(), action)) callback.cancel();
        else if (ClientController.onCycleKey(event.key(), action)) callback.cancel();
    }
}
