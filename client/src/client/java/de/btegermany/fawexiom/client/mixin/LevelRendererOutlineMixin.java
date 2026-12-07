package de.btegermany.fawexiom.client.mixin;

import de.btegermany.fawexiom.client.ClientController;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererOutlineMixin {
    @Shadow private boolean currentFrameRendersEntityOutline;

    @Inject(method = "render", at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;currentFrameRendersEntityOutline:Z",
            opcode = org.objectweb.asm.Opcodes.PUTFIELD, shift = At.Shift.AFTER))
    private void fawexiom$enablePreviewOutline(CallbackInfo ci) {
        if (ClientController.hasPreview()) currentFrameRendersEntityOutline = true;
    }
}
