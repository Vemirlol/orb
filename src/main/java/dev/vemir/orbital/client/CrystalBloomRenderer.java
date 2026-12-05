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
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Vector3f;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * First in-world GPU renderer for Crystal Bloom's procedural spires.
 * Uses a triangle mesh and per-vertex normals; no particle sprites or billboards.
 *
 * This is an initial geometry renderer. Refraction, scene-depth integration, animated
 * shattering and the original WGSL post pass are still separate porting work.
 */
@EventBusSubscriber(modid = "orbital_events", value = Dist.CLIENT)
public final class CrystalBloomRenderer {
    private static final Map<Integer, CrystalSpireMesh.Mesh[]> MESH_CACHE = new ConcurrentHashMap<>();
    private static final int FULL_BRIGHT = 0x00F000F0;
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

        CrystalBloomGeometry.Spire[] spires = CrystalBloomGeometry.layout(state.planSeed())
            .toArray(CrystalBloomGeometry.Spire[]::new);
        CrystalSpireMesh.Mesh[] meshes = MESH_CACHE.computeIfAbsent(state.planSeed(),
            seed -> buildMeshes(spires, seed));

        PoseStack poseStack = event.getPoseStack();
        if (poseStack == null) return;
        var camera = event.getCamera().getPosition();
        poseStack.pushPose();
        poseStack.translate(state.targetX() - camera.x, state.targetY() - camera.y, state.targetZ() - camera.z);

        MultiBufferSource.BufferSource buffers = minecraft.renderBuffers().bufferSource();
        RenderType renderType = RenderType.debugQuads();
        VertexConsumer consumer = buffers.getBuffer(renderType);

        for (int i = 0; i < spires.length; i++) {
            CrystalBloomGeometry.Spire spire = spires[i];
            double local = age - spire.startsAt();
            if (local <= 0.0) continue;
            double bloomDuration = i < 6 ? 2.4 : 1.3 + 2.2 * Mth.clamp((float)(spire.height() / 260.0), 0.0f, 1.0f);
            float growth = smooth((float)(local / bloomDuration));
            if (growth <= 0.001f) continue;

            poseStack.pushPose();
            poseStack.translate(spire.x(), 0.0, spire.z());
            poseStack.scale(1.0f, growth, 1.0f);
            writeMesh(consumer, poseStack.last(), meshes[i], CrystalBloomGeometry.family(i / 46.0));
            poseStack.popPose();
        }

        buffers.endBatch(renderType);
        poseStack.popPose();
    }

    private static CrystalSpireMesh.Mesh[] buildMeshes(CrystalBloomGeometry.Spire[] spires, int seed) {
        CrystalSpireMesh.Mesh[] meshes = new CrystalSpireMesh.Mesh[spires.length];
        for (int i = 0; i < spires.length; i++) {
            CrystalBloomGeometry.Spire spire = spires[i];
            int mixed = seed ^ (i * 0x9E3779B9);
            float leanX = ((mixed & 1023) / 1023.0f - 0.5f) * 0.20f;
            float leanZ = (((mixed >>> 10) & 1023) / 1023.0f - 0.5f) * 0.20f;
            float height = (float) spire.height();
            float radius = Mth.clamp(height * 0.025f, 1.25f, 7.5f);
            meshes[i] = CrystalSpireMesh.build(height, radius, leanX, leanZ, mixed);
        }
        return meshes;
    }

    private static void writeMesh(VertexConsumer out, PoseStack.Pose pose,
                                  CrystalSpireMesh.Mesh mesh, int family) {
        int[] indices = mesh.indices();
        var vertices = mesh.vertices();
        int[] palette = palette(family);
        for (int i = 0; i < indices.length; i += 3) {
            CrystalSpireMesh.Vertex a = vertices.get(indices[i]);
            CrystalSpireMesh.Vertex b = vertices.get(indices[i + 1]);
            CrystalSpireMesh.Vertex c = vertices.get(indices[i + 2]);
            int shade = (i / 3) % palette.length;
            int tint = palette[shade];
            put(out, pose, a, tint);
            put(out, pose, b, tint);
            put(out, pose, c, tint);
            // DEBUG_QUADS consumes four vertices; repeating the third closes this triangle
            // without adding a visible fourth edge or changing its filled area.
            put(out, pose, c, tint);
        }
    }

    private static void put(VertexConsumer out, PoseStack.Pose pose,
                            CrystalSpireMesh.Vertex v, int tint) {
        int r = ((tint >> 16) & 255) * Math.round(v.r() * 255.0f) / 255;
        int g = ((tint >> 8) & 255) * Math.round(v.g() * 255.0f) / 255;
        int b = (tint & 255) * Math.round(v.b() * 255.0f) / 255;
        out.addVertex(pose, v.x(), v.y(), v.z())
            .setColor(r, g, b, 255)
            .setUv(0.0f, 0.0f)
            .setOverlay(NO_OVERLAY)
            .setLight(FULL_BRIGHT)
            .setNormal(pose, v.nx(), v.ny(), v.nz());
    }

    private static int[] palette(int family) {
        return switch (family) {
            case 0 -> new int[] {0x6737A8, 0x9A5BCC, 0xC18CEB, 0xE2C9FF};
            case 1 -> new int[] {0xA52A8D, 0xD34FAF, 0xF08CCB, 0xFFD1ED};
            case 2 -> new int[] {0xC65D9A, 0xE88AB9, 0xFFC2D9, 0xFFF0F6};
            case 3 -> new int[] {0xA9BBD0, 0xD9E6F2, 0xF2FAFF, 0xFFFFFF};
            case 4 -> new int[] {0x258DAE, 0x46C3D9, 0x9BEAF2, 0xE0FFFF};
            default -> new int[] {0x3158B5, 0x4E82DB, 0x8AB6F5, 0xD9EBFF};
        };
    }

    private static float smooth(float value) {
        float t = Mth.clamp(value, 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }
}
