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
            CrystalSpireMesh.Mesh mesh = CrystalSpireMesh.buildSource(
                grownHeight, growth.heightFraction(), form, lean);

            float shudder = (float)growth.shudder();
            float dx = (float)((Math.sin(age * 41.0 + spire.index() * 1.3)
                + 0.5 * Math.sin(age * 73.0 + spire.index())) * shudder * 0.35);
            float dz = (float)((Math.sin(age * 37.0 + spire.index() * 2.1)
                + 0.5 * Math.sin(age * 67.0 + spire.index() * 0.7)) * shudder * 0.35);

            poseStack.pushPose();
            poseStack.translate(
                state.targetX() + spire.x() + dx - camera.x,
                state.targetY() - camera.y,
                state.targetZ() + spire.z() + dz - camera.z);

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
        // DEBUG_QUADS is the vanilla POSITION_COLOR pipeline; mesh normals are retained
        // in the geometry for the later lit-material pipeline, not submitted to this format.
        out.addVertex(pose, vertex.x(), vertex.y(), vertex.z())
            .setColor(r, g, b, 255);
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
