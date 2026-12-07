package dev.vemir.thomvoxy.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Voxy 0.6.0 reads GL_DRAW_FRAMEBUFFER_BINDING at the start of
 * VoxyRenderSystem.renderOpaque() and throws when it is zero.
 *
 * If a preceding render callback left the default framebuffer bound,
 * restore Minecraft's main render target before Voxy snapshots the source.
 * If Minecraft itself has no non-default target available, skip this one
 * Voxy pass rather than crashing the client.
 */
@Mixin(targets = "me.cortex.voxy.client.core.VoxyRenderSystem", remap = false)
public abstract class VoxyRenderSystemMixin {
    @Inject(
        method = "renderOpaque",
        at = @At("HEAD"),
        cancellable = true,
        remap = false
    )
    private void thomvoxy$restoreMainFramebuffer(
        @Coerce Object viewport,
        int sourceDepthTexture,
        int sourceColourTexture,
        CallbackInfo ci
    ) {
        if (GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING) != 0) {
            return;
        }

        RenderTarget mainTarget = Minecraft.getInstance().getMainRenderTarget();
        if (mainTarget != null) {
            mainTarget.bindWrite(false);
        }

        if (GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING) == 0) {
            ci.cancel();
        }
    }
}
