package de.btegermany.fawexiom.client.mixin;

import de.btegermany.fawexiom.client.PreviewRenderer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.BitSet;
import java.util.Iterator;

@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
    @Shadow private ClientLevel level;

    @Inject(method = "readSectionList", at = @At("TAIL"))
    private void fawexiom$invalidateQueuedPreviewLight(int x, int z, LevelLightEngine lightEngine, LightLayer layer,
                                                       BitSet mask, BitSet emptyMask, Iterator<byte[]> updates,
                                                       boolean scheduleRebuild, CallbackInfo ci) {
        PreviewRenderer.invalidateLightUpdates(level, x, z, lightEngine.getMinLightSection(),
                lightEngine.getLightSectionCount(), mask, emptyMask);
    }
}
