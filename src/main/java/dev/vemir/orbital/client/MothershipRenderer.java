package dev.vemir.orbital.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.vemir.orbital.MothershipTimeline;
import dev.vemir.orbital.client.geometry.CrystalSpireMesh;
import dev.vemir.orbital.client.geometry.MothershipMesh;
import dev.vemir.orbital.network.EventStateCache;
import dev.vemir.orbital.network.EventSyncPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/** Solid client-side Mothership hull and beam meshes; no particle silhouette. */
@EventBusSubscriber(modid = "orbital_events", value = Dist.CLIENT)
public final class MothershipRenderer {
    private static final double HALF_LENGTH = 560.0;
    private static final double SHIP_HEIGHT = 420.0;
    private static volatile CrystalSpireMesh.Mesh hull;
    private static final CrystalSpireMesh.Mesh beam = buildBeam();

    private MothershipRenderer() {}

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) return;
        EventSyncPayload state = EventStateCache.current();
        if (state == null || !state.active() || !"mothership".equals(state.eventId())) return;
        if (!minecraft.level.dimension().location().toString().equals(state.dimension())) return;

        double time = (minecraft.level.getGameTime() - state.startGameTime()) / 20.0;
        if (time < 0.0 || time >= MothershipTimeline.END) return;
        var camera = event.getCamera().getPosition();
        PoseStack poseStack = event.getPoseStack();
        if (poseStack == null) return;
        MultiBufferSource.BufferSource buffers = minecraft.renderBuffers().bufferSource();
        RenderType type = RenderType.debugQuads();
        VertexConsumer consumer = buffers.getBuffer(type);

        if (time >= MothershipTimeline.ARRIVAL && time < MothershipTimeline.DEPARTURE + 0.3) {
            renderHull(poseStack, consumer, state, time, camera.x, camera.y, camera.z);
        }
        if (time >= 8.0 && time <= MothershipTimeline.BEAM_CUTOFF) {
            renderBeam(poseStack, consumer, state, time, camera.x, camera.y, camera.z);
        }

        buffers.endBatch(type);
    }

    private static void renderHull(PoseStack poseStack, VertexConsumer consumer, EventSyncPayload state,
                                   double time, double cameraX, double cameraY, double cameraZ) {
        CrystalSpireMesh.Mesh mesh = hull;
        if (mesh == null) {
            synchronized (MothershipRenderer.class) {
                mesh = hull;
                if (mesh == null) hull = mesh = MothershipMesh.build();
            }
        }

        double[] trenchAxis = MothershipTimeline.beamAxis(
            state.targetX(), state.targetZ(), state.playerX(), state.playerZ());
        double shipX = -trenchAxis[0];
        double shipZ = -trenchAxis[1];
        double baseX = state.targetX() - shipX * 70.0;
        double baseZ = state.targetZ() - shipZ * 70.0;

        double shift;
        double pivot = 0.0;
        double scaleX = 1.0;
        if (time <= MothershipTimeline.DEPARTURE) {
            double arrival = Math.max(time - MothershipTimeline.ARRIVAL, 0.0);
            double u = clamp(arrival / 0.167, 0.0, 1.0);
            double far = 14.0 * Math.exp(-arrival / 1.3)
                + 24000.0 * Math.pow(1.0 - u, 5.0);
            shift = -far;
        } else {
            double u = (time - MothershipTimeline.DEPARTURE) / 0.3;
            double lead = 24000.0 * u * u * u;
            double lag = 24000.0 * Math.pow(u, 4.5);
            shift = lag;
            pivot = -HALF_LENGTH;
            scaleX = 1.0 + (lead - lag) / (2.0 * HALF_LENGTH);
        }
        double localOffset = shift + pivot - pivot * scaleX;
        double centerX = baseX + shipX * localOffset;
        double centerZ = baseZ + shipZ * localOffset;
        double yaw = Math.atan2(-shipZ, shipX);

        poseStack.pushPose();
        poseStack.translate(centerX - cameraX, state.targetY() + SHIP_HEIGHT - cameraY, centerZ - cameraZ);
        poseStack.mulPose(new Quaternionf().rotationY((float)yaw));
        poseStack.scale((float)scaleX, 1.0f, 1.0f);
        writeMesh(consumer, poseStack.last(), mesh, 1.0f, 1.0f, 1.0f);
        poseStack.popPose();
    }

    private static void renderBeam(PoseStack poseStack, VertexConsumer consumer, EventSyncPayload state,
                                   double time, double cameraX, double cameraY, double cameraZ) {
        double distance = time < MothershipTimeline.SWEEP_START ? 0.0
            : MothershipTimeline.sweepFraction(time) * MothershipTimeline.TRENCH_LENGTH;
        double[] axis = MothershipTimeline.beamAxis(
            state.targetX(), state.targetZ(), state.playerX(), state.playerZ());
        Vec3 start = new Vec3(state.targetX(), state.targetY() + SHIP_HEIGHT - 70.0, state.targetZ());
        Vec3 end = new Vec3(state.targetX() + axis[0] * distance,
            state.targetY(), state.targetZ() + axis[1] * distance);
        Vec3 direction = end.subtract(start);
        double length = direction.length();
        if (length < 1.0) return;

        poseStack.pushPose();
        poseStack.translate(start.x - cameraX, start.y - cameraY, start.z - cameraZ);
        poseStack.mulPose(new Quaternionf().rotationTo(new Vector3f(0, 1, 0),
            new Vector3f((float)(direction.x / length), (float)(direction.y / length), (float)(direction.z / length))));
        poseStack.scale(1.0f, (float)length, 1.0f);
        writeMesh(consumer, poseStack.last(), beam, 0.14f, 1.0f, 0.24f);
        poseStack.popPose();
    }

    private static CrystalSpireMesh.Mesh buildBeam() {
        List<CrystalSpireMesh.Vertex> vertices = new ArrayList<>();
        List<Integer> indices = new ArrayList<>();
        int sides = 16;
        for (int i = 0; i < sides; i++) {
            double a0 = i * Math.PI * 2.0 / sides;
            double a1 = (i + 1) * Math.PI * 2.0 / sides;
            double x0 = Math.cos(a0), z0 = Math.sin(a0);
            double x1 = Math.cos(a1), z1 = Math.sin(a1);
            int base = vertices.size();
            addBeamVertex(vertices, x0 * 0.55, 0.0, z0 * 0.55);
            addBeamVertex(vertices, x1 * 0.55, 0.0, z1 * 0.55);
            addBeamVertex(vertices, x1 * 1.8, 1.0, z1 * 1.8);
            addBeamVertex(vertices, x0 * 1.8, 1.0, z0 * 1.8);
            indices.add(base); indices.add(base + 1); indices.add(base + 2);
            indices.add(base); indices.add(base + 2); indices.add(base + 3);
        }
        int[] out = new int[indices.size()];
        for (int i = 0; i < out.length; i++) out[i] = indices.get(i);
        return new CrystalSpireMesh.Mesh(vertices, out);
    }

    private static void addBeamVertex(List<CrystalSpireMesh.Vertex> vertices, double x, double y, double z) {
        double length = Math.sqrt(x * x + z * z);
        vertices.add(new CrystalSpireMesh.Vertex((float)x, (float)y, (float)z,
            (float)(x / Math.max(length, 1.0e-6)), 0.0f,
            (float)(z / Math.max(length, 1.0e-6)), 0.9f, 1.0f, 0.9f, 1.0f));
    }

    private static void writeMesh(VertexConsumer out, PoseStack.Pose pose, CrystalSpireMesh.Mesh mesh,
                                  float tintR, float tintG, float tintB) {
        int[] indices = mesh.indices();
        List<CrystalSpireMesh.Vertex> vertices = mesh.vertices();
        for (int i = 0; i < indices.length; i += 3) {
            CrystalSpireMesh.Vertex a = vertices.get(indices[i]);
            CrystalSpireMesh.Vertex b = vertices.get(indices[i + 1]);
            CrystalSpireMesh.Vertex c = vertices.get(indices[i + 2]);
            put(out, pose, a, tintR, tintG, tintB);
            put(out, pose, b, tintR, tintG, tintB);
            put(out, pose, c, tintR, tintG, tintB);
            put(out, pose, c, tintR, tintG, tintB);
        }
    }

    private static void put(VertexConsumer out, PoseStack.Pose pose, CrystalSpireMesh.Vertex vertex,
                            float tintR, float tintG, float tintB) {
        out.addVertex(pose, vertex.x(), vertex.y(), vertex.z())
            .setColor(Mth.clamp(Math.round(vertex.r() * tintR * 255.0f), 0, 255),
                Mth.clamp(Math.round(vertex.g() * tintG * 255.0f), 0, 255),
                Mth.clamp(Math.round(vertex.b() * tintB * 255.0f), 0, 255), 255);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
