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

@Pseudo
@Mixin(targets = "earth.terrarium.adastra.client.dimension.ModSkyRenderer", remap = false)
public abstract class AdAstraPlanetDepthMixin {
    @Unique
    private static final Set<String> THOMVOXY$PLANET_TEXTURES = Set.of(
        "earth", "moon", "mars", "venus", "mercury",
        "glacio", "phobos", "deimos", "vicinus"
    );

    @Unique private boolean thomvoxy$previousDepthMask;
    @Unique private boolean thomvoxy$changedDepthMask;

    @Inject(method = "renderSkyRenderable", at = @At("HEAD"), remap = false)
    private void thomvoxy$enablePlanetDepthWrites(
        Tesselator tesselator, PoseStack poseStack, Vec3 localRotation,
        Vec3 globalRotation, float scale, ResourceLocation texture,
        boolean blend, CallbackInfo ci
    ) {
        boolean shaderPackActive = thomvoxy$isShaderPackActive();
        System.out.println("[THOM-VOXY-DIAG] Ad Astra sky quad reached: texture="
            + texture + ", planet=" + thomvoxy$isPlanetTexture(texture)
            + ", irisShaderPack=" + shaderPackActive
            + ", depthMask=" + GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK));
        if (!thomvoxy$isPlanetTexture(texture) || !shaderPackActive) return;
        this.thomvoxy$previousDepthMask = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        this.thomvoxy$changedDepthMask = true;
        RenderSystem.depthMask(true);
    }

    @Inject(method = "renderSkyRenderable", at = @At("RETURN"), remap = false)
    private void thomvoxy$restoreDepthMask(
        Tesselator tesselator, PoseStack poseStack, Vec3 localRotation,
        Vec3 globalRotation, float scale, ResourceLocation texture,
        boolean blend, CallbackInfo ci
    ) {
        if (this.thomvoxy$changedDepthMask && thomvoxy$isPlanetTexture(texture)) {
            RenderSystem.depthMask(this.thomvoxy$previousDepthMask);
            this.thomvoxy$changedDepthMask = false;
        }
    }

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
        if (!"ad_astra".equals(texture.getNamespace())) return false;
        String path = texture.getPath();
        if (!path.startsWith("textures/environment/")) return false;
        String file = path.substring(path.lastIndexOf('/') + 1);
        return THOMVOXY$PLANET_TEXTURES.contains(file);
    }
}
