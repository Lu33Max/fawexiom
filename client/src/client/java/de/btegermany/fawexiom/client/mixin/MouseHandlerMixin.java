package de.btegermany.fawexiom.client.mixin;

import de.btegermany.fawexiom.client.ClientController;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import com.mojang.blaze3d.platform.InputConstants;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
abstract class MouseHandlerMixin {
    @Inject(method = "onButton", at = @At("HEAD"), cancellable = true)
    private void fawexiom$handleEditClick(long window, MouseButtonInfo buttonInfo, int action, CallbackInfo callback) {
        if (action == InputConstants.PRESS && ClientController.onMouseButton(buttonInfo.button())) callback.cancel();
    }

    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void fawexiom$readWheel(long window, double horizontal, double vertical, CallbackInfo callback) {
        if (ClientController.isActive() && ClientController.onMouseWheel(vertical)) callback.cancel();
    }
}
