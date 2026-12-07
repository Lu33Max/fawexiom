package de.btegermany.fawexiom.client.mixin;

import de.btegermany.fawexiom.client.PreviewRenderer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
    @Inject(method = "onChunkLoaded", at = @At("TAIL"))
    private void fawexiom$invalidatePreviewBiome(ChunkPos pos, CallbackInfo ci) {
        PreviewRenderer.invalidateBiomeChunk((ClientLevel) (Object) this, pos.x(), pos.z());
    }

    @Inject(method = "clearTintCaches", at = @At("TAIL"))
    private void fawexiom$invalidatePreviewTints(CallbackInfo ci) {
        PreviewRenderer.invalidateTintCaches((ClientLevel) (Object) this);
    }
}
