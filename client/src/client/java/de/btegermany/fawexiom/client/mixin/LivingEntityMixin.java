package de.btegermany.fawexiom.client.mixin;

import de.btegermany.fawexiom.client.ClientController;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LivingEntity.class)
abstract class LivingEntityMixin {
    @Inject(method = "getMainHandItem", at = @At("HEAD"), cancellable = true)
    private void fawexiom$showActiveModeAxe(CallbackInfoReturnable<ItemStack> callback) {
        if ((Object) this == Minecraft.getInstance().player && ClientController.isActive()) {
            callback.setReturnValue(ClientController.heldModeAxe());
        }
    }
}
