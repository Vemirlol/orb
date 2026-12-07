package dev.vemir.thomvoxy.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.opengl.GL11C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Set;

/**
 * Ad Astra draws distant planets as textured sky quads while depth writes are
 * disabled for the entire sky pass. Voxy can subsequently draw distant LOD
 * geometry into the shader pipeline and cover those quads. Temporarily enable
 * depth writes only for Ad Astra's planet textures so geometry behind a
 * planet cannot overwrite its pixels. The previous depth-mask state is
 * restored immediately after the quad is drawn.
 */
@Pseudo
@Mixin(targets = "earth.terrarium.adastra.client.dimension.ModSkyRenderer", remap = false)
public abstract class AdAstraPlanetDepthMixin {
    @Unique
    private static final Set<String> THOMVOXY$PLANET_TEXTURES = Set.of(
        "earth.png", "moon.png", "mars.png", "venus.png", "mercury.png",
        "glacio.png", "phobos.png", "deimos.png", "vicinus.png"
    );

    @Unique
    private boolean thomvoxy$previousDepthMask;

    @Unique
    private boolean thomvoxy$changedDepthMask;

    @Inject(method = "renderSkyRenderable", at = @At("HEAD"), remap = false)
    private void thomvoxy$enablePlanetDepthWrites(
        Tesselator tesselator,
        PoseStack poseStack,
        Vec3 localRotation,
        Vec3 globalRotation,
        float scale,
        ResourceLocation texture,
        boolean blend,
        CallbackInfo ci
    ) {
        if (!thomvoxy$isPlanetTexture(texture) || !thomvoxy$isShaderPackActive()) {
            return;
        }

        this.thomvoxy$previousDepthMask = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        this.thomvoxy$changedDepthMask = true;
        RenderSystem.depthMask(true);
    }

    @Inject(method = "renderSkyRenderable", at = @At("RETURN"), remap = false)
    private void thomvoxy$restoreDepthMask(
        Tesselator tesselator,
        PoseStack poseStack,
        Vec3 localRotation,
        Vec3 globalRotation,
        float scale,
        ResourceLocation texture,
        boolean blend,
        CallbackInfo ci
    ) {
        if (this.thomvoxy$changedDepthMask && thomvoxy$isPlanetTexture(texture)) {
            RenderSystem.depthMask(this.thomvoxy$previousDepthMask);
            this.thomvoxy$changedDepthMask = false;
        }
    }

    @Unique
    @Unique
    private static boolean thomvoxy$isShaderPackActive() {
        try {
            Class<?> irisApi = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object instance = irisApi.getMethod("getInstance").invoke(null);
            return Boolean.TRUE.equals(irisApi.getMethod("isShaderPackInUse").invoke(instance));
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return false;
        }
    }

    @Unique
    private static boolean thomvoxy$isPlanetTexture(ResourceLocation texture) {
        if (!"ad_astra".equals(texture.getNamespace())) {
            return false;
        }

        String path = texture.getPath();
        if (!path.startsWith("textures/environment/")) {
            return false;
        }

        String file = path.substring(path.lastIndexOf('/') + 1);
        return THOMVOXY$PLANET_TEXTURES.contains(file);
    }
}
