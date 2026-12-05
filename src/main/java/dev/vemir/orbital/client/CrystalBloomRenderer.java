package dev.vemir.orbital.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.vemir.orbital.CrystalBloomGeometry;
import dev.vemir.orbital.client.geometry.CrystalSpireMesh;
import dev.vemir.orbital.network.EventStateCache;
import dev.vemir.orbital.network.EventSyncPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.Mth;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/**
 * Client-side solid-mesh renderer for Crystal Bloom.
 *
 * Layout, per-spire form, hue and growth curves are ported from the original
 * mod's cb_place/cb_form/cb_hue/cb_grow functions. The mesh is real triangle
 * geometry, not particles or screen-space billboards.
 *
 * Remaining rendering work: scene refraction/reflection, internal light transport,
 * orbiting shards and the original post-processing pass.
 */
@EventBusSubscriber(modid = "orbital_events", value = Dist.CLIENT)
public final class CrystalBloomRenderer {
    private static final float SINK = 40.0f;
    private static final int NO_OVERLAY = 0;

    private CrystalBloomRenderer() {}

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) return;
        EventSyncPayload state = EventStateCache.current();
        if (state == null || !state.active() || !"crystal_bloom".equals(state.eventId())) return;
        if (!minecraft.level.dimension().location().toString().equals(state.dimension())) return;

        double age = minecraft.level.getGameTime() - state.startGameTime();
        if (age < 0.0 || age >= state.durationTicks() / 20.0 || age >= 22.0) return;

        PoseStack poseStack = event.getPoseStack();
        if (poseStack == null) return;
        var camera = event.getCamera().getPosition();

        poseStack.pushPose();
        MultiBufferSource.BufferSource buffers = minecraft.renderBuffers().bufferSource();
        RenderType renderType = RenderType.debugQuads();
        VertexConsumer consumer = buffers.getBuffer(renderType);

        for (CrystalBloomGeometry.Spire spire : CrystalBloomGeometry.layout(state.shaderSeed())) {
            double elapsed = age - spire.startsAt();
            if (elapsed <= 0.0) continue;

            CrystalBloomGeometry.Growth growth =
                CrystalBloomGeometry.growth(spire.index(), elapsed, spire.height());
            float grownHeight = (float)(spire.height() * growth.heightFraction());
            if (grownHeight <= 0.02f) continue;

            CrystalBloomGeometry.SpireForm form =
                CrystalBloomGeometry.form(spire.index(), state.shaderSeed());

            double lean = form.lean();
            if (spire.index() < 6) {
                lean = lean * (1.0 + 0.6 * (1.0 - smoothstep(0.9, 1.7, elapsed)))
                    + 0.003 * growth.shudder();
            }
            float slopeX = (float)(Math.sin(lean) * Math.cos(form.heading()));
            float slopeZ = (float)(Math.sin(lean) * Math.sin(form.heading()));

            // The original crystal runs 40 blocks below the target's ground level.
            // Its base stays there while the top follows the source growth curve.
            float totalMeshHeight = SINK + grownHeight;
            float radius = (float)(form.radius() / Math.cos(Math.PI / 6.0));
            int meshSeed = state.shaderSeed() ^ (spire.index() * 0x9E3779B9);
            CrystalSpireMesh.Mesh mesh = CrystalSpireMesh.build(
                totalMeshHeight, radius, slopeX, slopeZ, form.rotation(), meshSeed);

            float shudder = (float)growth.shudder();
            float dx = (float)((Math.sin(age * 41.0 + spire.index() * 1.3)
                + 0.5 * Math.sin(age * 73.0 + spire.index())) * shudder * 0.35);
            float dz = (float)((Math.sin(age * 37.0 + spire.index() * 2.1)
                + 0.5 * Math.sin(age * 67.0 + spire.index() * 0.7)) * shudder * 0.35);

            poseStack.pushPose();
            poseStack.translate(
                state.targetX() + spire.x() - SINK * slopeX + dx - camera.x,
                state.targetY() - SINK - camera.y,
                state.targetZ() + spire.z() - SINK * slopeZ + dz - camera.z);

            writeMesh(consumer, poseStack.last(), mesh, hueColor(form.hue()));
            poseStack.popPose();
        }

        buffers.endBatch(renderType);
        poseStack.popPose();
    }

    private static void writeMesh(VertexConsumer out, PoseStack.Pose pose,
                                  CrystalSpireMesh.Mesh mesh, float[] hue) {
        int[] indices = mesh.indices();
        var vertices = mesh.vertices();
        for (int triangle = 0; triangle < indices.length; triangle += 3) {
            CrystalSpireMesh.Vertex a = vertices.get(indices[triangle]);
            CrystalSpireMesh.Vertex b = vertices.get(indices[triangle + 1]);
            CrystalSpireMesh.Vertex c = vertices.get(indices[triangle + 2]);
            // Small facet-to-facet variation keeps the hexagonal planes readable.
            float facet = 0.76f + 0.075f * ((triangle / 3 * 7) % 4);
            put(out, pose, a, hue, facet);
            put(out, pose, b, hue, facet);
            put(out, pose, c, hue, facet);
            // debugQuads uses a quad vertex format; duplicate the final vertex to submit one triangle.
            put(out, pose, c, hue, facet);
        }
    }

    private static void put(VertexConsumer out, PoseStack.Pose pose,
                            CrystalSpireMesh.Vertex vertex, float[] hue, float facet) {
        int r = channel(hue[0] * vertex.r() * facet);
        int g = channel(hue[1] * vertex.g() * facet);
        int b = channel(hue[2] * vertex.b() * facet);
        out.addVertex(pose, vertex.x(), vertex.y(), vertex.z())
            .setColor(r, g, b, 255)
            .setNormal(pose, vertex.nx(), vertex.ny(), vertex.nz());
    }

    /** Same six-stop hue wheel and smooth interpolation as crystalbloom.wgsl. */
    private static float[] hueColor(double hue) {
        float[][] palette = {
            {0.58f, 0.32f, 1.0f},
            {0.92f, 0.32f, 0.92f},
            {1.0f, 0.5f, 0.75f},
            {0.8f, 0.86f, 1.0f},
            {0.3f, 0.8f, 1.0f},
            {0.32f, 0.38f, 1.0f}
        };
        double h = (hue - Math.floor(hue)) * 6.0;
        int index = (int)Math.floor(h);
        float t = (float)(h - index);
        t = t * t * (3.0f - 2.0f * t);
        float[] a = palette[index % 6];
        float[] b = palette[(index + 1) % 6];
        return new float[] {
            Mth.lerp(t, a[0], b[0]),
            Mth.lerp(t, a[1], b[1]),
            Mth.lerp(t, a[2], b[2])
        };
    }

    private static int channel(float value) {
        return Mth.clamp(Math.round(value * 255.0f), 0, 255);
    }

    private static double smoothstep(double a, double b, double value) {
        double t = Mth.clamp((float)((value - a) / (b - a)), 0.0f, 1.0f);
        return t * t * (3.0 - 2.0 * t);
    }
}
