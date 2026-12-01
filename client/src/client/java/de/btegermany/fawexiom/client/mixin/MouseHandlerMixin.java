package de.btegermany.fawexiom.client.mixin;

import de.btegermany.fawexiom.client.ClientController;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
abstract class MouseHandlerMixin {
    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true, require = 0)
    private void fawexiom$readWheel(long window, double horizontal, double vertical, CallbackInfo callback) {
        if (ClientController.isActive() && ClientController.onMouseWheel(vertical)) callback.cancel();
    }
}
