package dev.vemir.orbital.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.vemir.orbital.CrystalBloomGeometry;
import dev.vemir.orbital.client.geometry.CrystalSpireMesh;
import dev.vemir.orbital.client.geometry.CrystalBloomDebris;
import dev.vemir.orbital.client.geometry.CrystalBloomOrbiters;
import dev.vemir.orbital.client.geometry.CrystalBloomMotes;
import dev.vemir.orbital.client.geometry.CrystalBloomGlitter;
import dev.vemir.orbital.client.geometry.CrystalBloomStumps;
import dev.vemir.orbital.client.geometry.CrystalBloomShockwave;
import net.minecraft.world.level.levelgen.Heightmap;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import dev.vemir.orbital.network.EventStateCache;
import dev.vemir.orbital.network.EventSyncPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.NeoForgeRenderTypes;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;

/**
 * Client-side Crystal Bloom renderer. It prefers the original ray-marched WGSL pass;
 * the vanilla 3D mesh path is a fallback for render pipelines where the post pass
 * cannot safely access the world's colour/depth targets.
 */
@EventBusSubscriber(modid = "orbital_events", value = Dist.CLIENT)
public final class CrystalBloomRenderer {
    private static final ResourceLocation CRYSTAL_TEXTURE = ResourceLocation.fromNamespaceAndPath(
        "orbital_events", "textures/entity/crystal_bloom.png");
    private static final ResourceLocation CRYSTAL_FOG_TEXTURE = ResourceLocation.fromNamespaceAndPath(
        "orbital_events", "textures/entity/crystal_bloom_fog.png");
    // Original crystalbloom.wgsl: shard debris finishes its visible burst by CB_END.
    private static final double DEBRIS_VISUAL_END = 49.0;
    private static EventSyncPayload lastCrystalState;
    private static int debrisSeed = Integer.MIN_VALUE;
    private static long debrisStartTime = Long.MIN_VALUE;
    private static int spireSeed = Integer.MIN_VALUE;
    private static long spireStartTime = Long.MIN_VALUE;
    private static final ConcurrentHashMap<SpireMeshKey, CrystalSpireMesh.Mesh> SPIRE_MESHES = new ConcurrentHashMap<>();
    private static List<CrystalBloomDebris.Piece> cachedDebris = List.of();
    private static List<CrystalBloomStumps.Stump> cachedStumps = List.of();
    private static List<CrystalBloomStumps.Cluster> cachedClusters = List.of();
    private static List<CrystalBloomMotes.Mote> cachedMotes = List.of();
    private static int moteSeed = Integer.MIN_VALUE;
    private static List<CrystalBloomGlitter.Shard> cachedGlitter = List.of();
    private static int glitterSeed = Integer.MIN_VALUE;
    private static final ConcurrentHashMap<Long, Integer> LAND_HEIGHTS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Double> REST_OFFSETS = new ConcurrentHashMap<>();

    private record SpireMeshKey(int index, int growthBin, int leanBin) {}

    private CrystalBloomRenderer() {}

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        // This event contains translucent crystal meshes and fog sheets. NeoForge
        // warns that AFTER_TRANSLUCENT_BLOCKS can mishandle translucency because
        // terrain transparency sorting is still in progress; AFTER_PARTICLES is
        // the intended stage for custom translucent world effects.
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) return;
        EventSyncPayload latest = EventStateCache.latest();
        if (latest != null && !latest.active()) {
            if (lastCrystalState != null
                && lastCrystalState.dimension().equals(latest.dimension())) {
                lastCrystalState = null;
                cachedDebris = List.of();
                cachedStumps = List.of();
                cachedClusters = List.of();
                cachedMotes = List.of();
                moteSeed = Integer.MIN_VALUE;
                cachedGlitter = List.of();
                glitterSeed = Integer.MIN_VALUE;
                SPIRE_MESHES.clear();
                spireSeed = Integer.MIN_VALUE;
                spireStartTime = Long.MIN_VALUE;
                debrisSeed = Integer.MIN_VALUE;
                debrisStartTime = Long.MIN_VALUE;
                LAND_HEIGHTS.clear();
                REST_OFFSETS.clear();
            }
            return;
        }
        EventSyncPayload current = EventStateCache.current();
        if (current != null && current.active()) {
            if (!"crystal_bloom".equals(current.eventId())) {
                lastCrystalState = null;
                return;
            }
            lastCrystalState = current;
            if (spireSeed != current.shaderSeed() || spireStartTime != current.startGameTime()) {
                SPIRE_MESHES.clear();
                spireSeed = current.shaderSeed();
                spireStartTime = current.startGameTime();
            }
        }
        EventSyncPayload state = current != null && current.active() ? current : lastCrystalState;
        if (state == null || !minecraft.level.dimension().location().toString().equals(state.dimension())) return;

        // Include the current frame's partial tick so moving meshes and the shock front
        // advance smoothly between 20 TPS world updates instead of visibly stepping.
        double partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        double age = (minecraft.level.getGameTime() - state.startGameTime() + partialTick) / 20.0;
        if (age < 0.0) return;

        // Prefer the original ray-marched Crystal Bloom pass. Its camera transform
        // is now built from a rotation-only view matrix and world-space camera
        // position. If shader compilation or framebuffer setup fails, the pass
        // returns false and the 3D mesh renderer below remains available as fallback.
        // Keep world-space meshes active even when the post pass succeeds: it only
        // composites scene refraction and does not draw the solid spires or debris.
        // Keep the original 0..31s shader timeline aligned with the event's
        // 48s delay. Freezing this at zero until detonation suppresses every
        // pre-break post effect: crystal aura and air refraction need seconds 14..22.
        // At event age 70s the shader reaches its original detonation time (22s).
        double shaderAge = age - 48.0;
        CrystalBloomPostShader.render(event, minecraft, state, shaderAge);

        // Spread terrain-footprint calculations across the growth phase. Doing
        // every fragment's ground survey on the first burst frame stalls rendering.
        prepareDebrisOffsets(minecraft, state);

        // Fallback geometry is rendered through vanilla RenderTypes with explicit
        // camera-relative world vertices. The active level shader applies rotation.
        PoseStack poseStack = new PoseStack();
        var camera = event.getCamera().getPosition();

        poseStack.pushPose();
        try {
            // Use a private immediate buffer so shader-pack render targets are not
            // coupled to the level's shared buffers. The native builder must be
            // closed every frame; otherwise off-heap memory grows during the event.
            try (ByteBufferBuilder bufferBuilder = new ByteBufferBuilder(256)) {
                MultiBufferSource.BufferSource buffers = MultiBufferSource.immediate(bufferBuilder);
        RenderType crystalRenderType = NeoForgeRenderTypes.getTranslucentParticlesTarget(CRYSTAL_TEXTURE);
        VertexConsumer crystalConsumer = buffers.getBuffer(crystalRenderType);
        double effectAge = age - 48.0;
        if (age < 70.0) {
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
            CrystalSpireMesh.Mesh mesh = spireMesh(spire, growth.heightFraction(), form, lean);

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

            writeCrystalMesh(minecraft, crystalConsumer, poseStack.last(), mesh, form.hue(), elapsed,
                spire.x(), spire.z(), grownHeight, state.targetX() + spire.x(),
                state.targetY(), state.targetZ() + spire.z(),
                camera.x, camera.y, camera.z, effectAge);
            poseStack.popPose();
        }
            // Orbiters use the original 0..22s shader clock, not the delayed event clock.
            renderOrbiters(poseStack, crystalConsumer, state, effectAge, camera.x, camera.y, camera.z);
        } else {
            renderDebris(minecraft, poseStack, crystalConsumer, state, effectAge, camera.x, camera.y, camera.z);
        }

        renderMotes(poseStack, crystalConsumer, state, effectAge, camera.x, camera.y, camera.z);
        // The source glitter pass is five expanding spherical shells. The desired
        // Crystal Bloom presentation keeps the actual spire debris but omits this
        // decorative point-shell layer, which looked like particle spheres.
        buffers.endBatch(crystalRenderType);

        // Fog and ground effects share NeoForge's translucent particles target.
        // The latter use the fog texture's centre texel as a neutral tint sample;
        // this keeps every alpha-bearing world effect in the same Fabulous pass.
        RenderType fogRenderType = NeoForgeRenderTypes.getTranslucentParticlesTarget(CRYSTAL_FOG_TEXTURE);
        VertexConsumer fogConsumer = buffers.getBuffer(fogRenderType);
        renderCrystalFog(minecraft, poseStack, fogConsumer, state, age,
            camera.x, camera.y, camera.z);
        renderPreDetonationCrystalGlow(minecraft, poseStack, fogConsumer, state, age,
            camera.x, camera.y, camera.z);
        renderCrystalGroundBursts(minecraft, fogConsumer, poseStack.last(), state, age,
            camera.x, camera.y, camera.z);
        renderCrystalSpawnLight(minecraft, fogConsumer, poseStack.last(), state, age,
            camera.x, camera.y, camera.z);
        renderCrystalAura(poseStack, fogConsumer, state, age, camera.x, camera.y, camera.z);
        renderPreBurstGroundLight(minecraft, fogConsumer, poseStack.last(), state, effectAge,
            camera.x, camera.y, camera.z);
        renderPrismBeams(fogConsumer, poseStack.last(), state, effectAge,
            camera.x, camera.y, camera.z);
        renderShockDome(fogConsumer, poseStack.last(), state, effectAge, camera.x, camera.y, camera.z);
        renderShockwave(minecraft, fogConsumer, poseStack.last(), state, effectAge, camera.x, camera.y, camera.z);
        renderFissures(minecraft, fogConsumer, poseStack.last(), state, effectAge, camera.x, camera.y, camera.z);
        renderCraterLining(minecraft, fogConsumer, poseStack.last(), state, effectAge, camera.x, camera.y, camera.z);
        renderLateWellGlow(minecraft, fogConsumer, poseStack.last(), state, effectAge, camera.x, camera.y, camera.z);
        buffers.endBatch(fogRenderType);
            }
        } finally {
            poseStack.popPose();
        }
    }



    /**
     * Soft, low-density mist around the emerging crystal bases.
     * The radial alpha texture makes each sheet fade smoothly to transparent;
     * overlapping horizontal and upright sheets give the bloom a little depth
     * without relying on particles or the unsupported GL 4.3 post pass.
     */
    private static void renderCrystalFog(Minecraft minecraft, PoseStack poseStack,
                                         VertexConsumer out, EventSyncPayload state, double age,
                                         double cameraX, double cameraY, double cameraZ) {
        if (age < 2.8 || age >= 70.0) return;
        double eventFade = 1.0 - smoothstep(68.0, 70.0, age);
        for (CrystalBloomGeometry.Spire spire : CrystalBloomGeometry.layout(state.shaderSeed())) {
            double elapsed = age - spire.startsAt();
            if (elapsed < -0.05) continue;
            double emerge = smoothstep(-0.05, 0.85, elapsed);
            double strength = emerge * eventFade;
            if (strength < 0.015) continue;

            double worldX = state.targetX() + spire.x();
            double worldZ = state.targetZ() + spire.z();
            double dx = worldX - cameraX;
            double dz = worldZ - cameraZ;
            if (dx * dx + dz * dz > 190.0 * 190.0) continue;

            int groundY = shockGroundY(minecraft, worldX, worldZ, state.targetY());
            CrystalBloomGeometry.SpireForm form =
                CrystalBloomGeometry.form(spire.index(), state.shaderSeed());
            float[] hue = hueColor(form.hue() + 0.035);
            int red = channel(hue[0] * 0.82f);
            int green = channel(hue[1] * 0.88f);
            int blue = channel(Math.min(1.0f, hue[2] * 1.08f));

            // Only a low pool remains around the foot. The travelling light is
            // rendered inside the crystal mesh itself, not as a full-height shaft.
            double charge = smoothstep(14.0, 21.8, age - 48.0);
            double groundPulse = 0.72 + 0.28 * Math.sin(age * 3.4 + spire.index() * 1.9);
            double radius = Math.max(12.0, Math.min(34.0, form.radius() * 1.75));
            // Broad, layered pools are deliberately stronger than the old barely visible foot glow.
            int groundAlpha = channel((float)((0.58 + 0.24 * charge) * strength * groundPulse));
            int coreAlpha = channel((float)((0.48 + 0.20 * charge) * strength * groundPulse));
            poseStack.pushPose();
            poseStack.translate(dx, groundY + 0.18 - cameraY, dz);
            fogQuad(out, poseStack.last(), radius, radius, 0.0, true,
                red, green, blue, groundAlpha);
            poseStack.translate(0.0, 0.025, 0.0);
            fogQuad(out, poseStack.last(), radius * 0.52, radius * 0.52, 0.0, true,
                Math.min(255, red + 28), Math.min(255, green + 28), Math.min(255, blue + 28), coreAlpha);
            poseStack.popPose();
        }
    }

    /**
     * High-intensity warning glow around every active crystal. The ground pool
     * expands from the crystal foot, with a white-hot centre and coloured outer
     * halo. It ramps sharply during the final seconds so the whole field clearly
     * communicates that the detonation is imminent, even without post shaders.
     */
    private static void renderPreDetonationCrystalGlow(Minecraft minecraft, PoseStack poseStack,
                                                       VertexConsumer out, EventSyncPayload state,
                                                       double age, double cameraX, double cameraY,
                                                       double cameraZ) {
        if (age < 1.0 || age >= 70.0) return;
        double warning = smoothstep(42.0, 67.0, age);
        double finalSurge = smoothstep(61.0, 69.4, age);
        double eventFade = 1.0 - smoothstep(69.65, 70.0, age);
        double globalPulse = 0.82 + 0.18 * Math.sin(age * 2.8)
            + 0.20 * finalSurge * Math.pow(0.5 + 0.5 * Math.sin(age * 5.2), 3.0);

        for (CrystalBloomGeometry.Spire spire : CrystalBloomGeometry.layout(state.shaderSeed())) {
            double elapsed = age - spire.startsAt();
            if (elapsed < 0.0) continue;
            CrystalBloomGeometry.Growth growth =
                CrystalBloomGeometry.growth(spire.index(), elapsed, spire.height());
            if (growth.heightFraction() < 0.035) continue;

            double wx = state.targetX() + spire.x();
            double wz = state.targetZ() + spire.z();
            double dx = wx - cameraX, dz = wz - cameraZ;
            if (dx * dx + dz * dz > 190.0 * 190.0) continue;

            int groundY = shockGroundY(minecraft, wx, wz, state.targetY());
            CrystalBloomGeometry.SpireForm form =
                CrystalBloomGeometry.form(spire.index(), state.shaderSeed());
            float[] hue = hueColor(form.hue() + age * 0.009);
            double localGrow = smoothstep(0.0, 1.8, elapsed);
            double pulse = globalPulse * (0.86 + 0.14 * Math.sin(age * 4.0 + spire.index() * 1.73));
            double strength = eventFade * localGrow * (0.42 + 0.48 * warning + 0.42 * finalSurge) * pulse;
            double radius = Math.max(9.0, Math.min(23.0, form.radius() * 0.82 + 7.0));
            int red = channel(Math.min(1.0f, hue[0] * 0.92f + 0.08f));
            int green = channel(Math.min(1.0f, hue[1] * 0.92f + 0.08f));
            int blue = channel(Math.min(1.0f, hue[2] * 0.92f + 0.08f));

            poseStack.pushPose();
            poseStack.translate(dx, groundY + 0.24 - cameraY, dz);
            PoseStack.Pose pose = poseStack.last();
            fogQuad(out, pose, radius, radius, 0.0, true,
                red, green, blue, channel((float)Math.min(0.58, strength * 0.52)));
            fogQuad(out, pose, radius * 0.63, radius * 0.63, 0.0, true,
                Math.min(255, red + 22), Math.min(255, green + 22), Math.min(255, blue + 22),
                channel((float)Math.min(0.72, strength * (0.62 + 0.10 * finalSurge))));
            fogQuad(out, pose, radius * 0.28, radius * 0.28, 0.0, true,
                255, 248, 255, channel((float)Math.min(0.82, strength * (0.48 + 0.26 * finalSurge))));
            poseStack.popPose();

            double coronaHeight = Math.min(18.0, 5.0 + growth.heightFraction() * 8.0);
            double halfWidth = 1.7 + 1.3 * warning + 1.0 * finalSurge;
            int coronaAlpha = channel((float)Math.min(0.44, strength * (0.25 + 0.18 * finalSurge)));
            for (int sheet = 0; sheet < 4; sheet++) {
                double a = sheet * Math.PI * 0.5 + form.heading();
                double nx = -Math.sin(a) * halfWidth;
                double nz = Math.cos(a) * halfWidth;
                double baseY = groundY + 0.25 - cameraY;
                double topY = baseY + coronaHeight;
                fogVertex(out, poseStack.last(), dx - nx, baseY, dz - nz, 0.0f, 1.0f,
                    red, green, blue, coronaAlpha, 0.0f, 0.0f, 1.0f);
                fogVertex(out, poseStack.last(), dx + nx, baseY, dz + nz, 1.0f, 1.0f,
                    red, green, blue, coronaAlpha, 0.0f, 0.0f, 1.0f);
                fogVertex(out, poseStack.last(), dx + nx * 0.25, topY, dz + nz * 0.25, 1.0f, 0.0f,
                    255, 248, 255, channel(coronaAlpha * 0.12f), 0.0f, 0.0f, 1.0f);
                fogVertex(out, poseStack.last(), dx - nx * 0.25, topY, dz - nz * 0.25, 0.0f, 0.0f,
                    255, 248, 255, channel(coronaAlpha * 0.12f), 0.0f, 0.0f, 1.0f);
            }
        }
    }

    /**
     * Immediate emissive flash when each spire breaks through the ground.
     * The base flare and four rising translucent light sheets use full-bright
     * vertices, so the spawn reads as a luminous event rather than a dark mesh
     * with only a faint ground ring.
     */
    private static void renderCrystalSpawnLight(Minecraft minecraft, VertexConsumer out,
                                                PoseStack.Pose pose, EventSyncPayload state,
                                                double age, double cameraX, double cameraY,
                                                double cameraZ) {
        for (CrystalBloomGeometry.Spire spire : CrystalBloomGeometry.layout(state.shaderSeed())) {
            double dt = age - spire.startsAt();
            if (dt < 0.0 || dt > 1.8) continue;
            double flash = Math.exp(-dt * 1.55)
                * (0.82 + 0.18 * Math.sin(dt * 25.0 + spire.index() * 1.9));
            double wx = state.targetX() + spire.x();
            double wz = state.targetZ() + spire.z();
            double dx = wx - cameraX, dz = wz - cameraZ;
            if (dx * dx + dz * dz > 190.0 * 190.0) continue;

            int groundY = shockGroundY(minecraft, wx, wz, state.targetY());
            CrystalBloomGeometry.Growth growth =
                CrystalBloomGeometry.growth(spire.index(), dt, spire.height());
            double grownHeight = Math.max(0.0, spire.height() * growth.heightFraction());
            double columnHeight = Math.max(5.0, Math.min(16.0, 4.0 + grownHeight * 0.22));
            double width = 0.38 + 0.48 * flash;
            float[] hue = hueColor(CrystalBloomGeometry.form(spire.index(), state.shaderSeed()).hue());
            int red = channel((float)Math.min(1.0, 0.76 + hue[0] * 0.24));
            int green = channel((float)Math.min(1.0, 0.76 + hue[1] * 0.24));
            int blue = channel((float)Math.min(1.0, 0.80 + hue[2] * 0.20));
            int baseAlpha = channel((float)(0.92 * flash));
            double baseY = groundY + 0.26 - cameraY;

            // A concentrated white-hot flare at the exact point where the crystal appears.
            double flareRadius = 1.15 + 1.25 * flash;
            for (int seg = 0; seg < 16; seg++) {
                double a0 = seg * Math.PI * 2.0 / 16.0;
                double a1 = (seg + 1) * Math.PI * 2.0 / 16.0;
                shockVertex(out, pose, dx, baseY, dz, 255, 250, 255, baseAlpha);
                shockVertex(out, pose, dx + Math.cos(a0) * flareRadius, baseY,
                    dz + Math.sin(a0) * flareRadius, red, green, blue, baseAlpha);
                shockVertex(out, pose, dx + Math.cos(a1) * flareRadius, baseY,
                    dz + Math.sin(a1) * flareRadius, red, green, blue, baseAlpha);
                shockVertex(out, pose, dx, baseY, dz, 255, 250, 255, baseAlpha);
            }

            // Four crossed light sheets rise with the newly emerging crystal.
            for (int beam = 0; beam < 4; beam++) {
                double angle = beam * Math.PI * 0.5 + spire.index() * 0.19;
                double nx = -Math.sin(angle) * width;
                double nz = Math.cos(angle) * width;
                double topY = baseY + columnHeight;
                int midAlpha = channel((float)(0.46 * flash));
                fogVertex(out, pose, dx - nx, baseY, dz - nz, 0.5f, 0.5f,
                    255, 252, 255, baseAlpha, 0.0f, 1.0f, 0.0f);
                fogVertex(out, pose, dx + nx, baseY, dz + nz, 0.5f, 0.5f,
                    red, green, blue, baseAlpha, 0.0f, 1.0f, 0.0f);
                fogVertex(out, pose, dx + nx * 0.22, topY, dz + nz * 0.22, 0.5f, 0.5f,
                    red, green, blue, 0, 0.0f, 1.0f, 0.0f);
                fogVertex(out, pose, dx - nx * 0.22, topY, dz - nz * 0.22, 0.5f, 0.5f,
                    255, 252, 255, 0, 0.0f, 1.0f, 0.0f);
                // A narrow inner streak keeps the initial flash bright at a distance.
                fogVertex(out, pose, dx - nx * 0.22, baseY, dz - nz * 0.22, 0.5f, 0.5f,
                    255, 255, 255, midAlpha, 0.0f, 1.0f, 0.0f);
                fogVertex(out, pose, dx + nx * 0.22, baseY, dz + nz * 0.22, 0.5f, 0.5f,
                    255, 255, 255, midAlpha, 0.0f, 1.0f, 0.0f);
                fogVertex(out, pose, dx + nx * 0.04, baseY + columnHeight * 0.72,
                    dz + nz * 0.04, 0.5f, 0.5f, red, green, blue, 0,
                    0.0f, 1.0f, 0.0f);
                fogVertex(out, pose, dx - nx * 0.04, baseY + columnHeight * 0.72,
                    dz - nz * 0.04, 0.5f, 0.5f, red, green, blue, 0,
                    0.0f, 1.0f, 0.0f);
            }
        }
    }

    /**
     * Bright, short-lived ground blooms at every crystal spawn point. Each bloom
     * has a hot centre, an expanding translucent ring and several radial mini-bursts.
     */
    private static void renderCrystalGroundBursts(Minecraft minecraft, VertexConsumer out,
                                                   PoseStack.Pose pose, EventSyncPayload state,
                                                   double age, double cameraX, double cameraY,
                                                   double cameraZ) {
        if (age < 0.0 || age >= 70.0) return;
        for (CrystalBloomGeometry.Spire spire : CrystalBloomGeometry.layout(state.shaderSeed())) {
            double dt = age - spire.startsAt();
            if (dt < 0.0 || dt > 3.1) continue;
            double fade = 1.0 - smoothstep(1.9, 3.1, dt);
            double pulse = 0.72 + 0.28 * Math.sin(dt * 17.0 + spire.index() * 1.7);
            double flash = Math.exp(-dt * 2.8);
            double radius = 2.8 + 8.5 * smoothstep(0.0, 1.25, dt);
            double wx = state.targetX() + spire.x();
            double wz = state.targetZ() + spire.z();
            double cx = wx - cameraX, cz = wz - cameraZ;
            if (cx * cx + cz * cz > 190.0 * 190.0) continue;
            int gy = shockGroundY(minecraft, wx, wz, state.targetY());
            float[] hue = hueColor(CrystalBloomGeometry.form(spire.index(), state.shaderSeed()).hue());
            int red = channel(Math.min(1.0f, hue[0] * 0.72f + 0.28f));
            int green = channel(Math.min(1.0f, hue[1] * 0.72f + 0.28f));
            int blue = channel(Math.min(1.0f, hue[2] * 0.72f + 0.28f));
            int coreAlpha = channel((float)(Math.min(0.82, 0.48 * flash + 0.22) * fade * pulse));
            // Bright central ground flash, kept flat against the terrain.
            double inner = 1.7 + 1.5 * flash;
            for (int seg = 0; seg < 16; seg++) {
                double a0 = seg * Math.PI * 2.0 / 16.0;
                double a1 = (seg + 1) * Math.PI * 2.0 / 16.0;
                shockVertex(out, pose, cx, gy + 0.24 - cameraY, cz, red, green, blue, coreAlpha);
                shockVertex(out, pose, cx + Math.cos(a0) * inner, gy + 0.24 - cameraY,
                    cz + Math.sin(a0) * inner, red, green, blue, coreAlpha);
                shockVertex(out, pose, cx + Math.cos(a1) * inner, gy + 0.24 - cameraY,
                    cz + Math.sin(a1) * inner, red, green, blue, coreAlpha);
                // RenderType is quad-based; duplicate the last corner to submit a triangle.
                shockVertex(out, pose, cx, gy + 0.24 - cameraY, cz, red, green, blue, coreAlpha);
            }
            // Expanding ring and short radial tongues form the mini-explosion.
            double ringRadius = 2.0 + 12.0 * smoothstep(0.0, 1.1, dt);
            int ringAlpha = channel((float)(0.42 * fade * (0.35 + 0.65 * flash) * pulse));
            for (int seg = 0; seg < 20; seg++) {
                double a0 = seg * Math.PI * 2.0 / 20.0;
                double a1 = (seg + 1) * Math.PI * 2.0 / 20.0;
                double r0 = ringRadius, r1 = ringRadius + 1.0 + 1.4 * flash;
                shockVertex(out, pose, cx + Math.cos(a0) * r0, gy + 0.19 - cameraY,
                    cz + Math.sin(a0) * r0, red, green, blue, ringAlpha);
                shockVertex(out, pose, cx + Math.cos(a1) * r0, gy + 0.19 - cameraY,
                    cz + Math.sin(a1) * r0, red, green, blue, ringAlpha);
                shockVertex(out, pose, cx + Math.cos(a1) * r1, gy + 0.19 - cameraY,
                    cz + Math.sin(a1) * r1, red, green, blue, 0);
                shockVertex(out, pose, cx + Math.cos(a0) * r1, gy + 0.19 - cameraY,
                    cz + Math.sin(a0) * r1, red, green, blue, 0);
            }
            for (int ray = 0; ray < 8; ray++) {
                double a = ray * Math.PI / 4.0 + spire.index() * 0.37;
                double len = (4.0 + 7.0 * flash) * fade;
                double side = 0.35 + 0.35 * flash;
                double nx = -Math.sin(a) * side, nz = Math.cos(a) * side;
                double ex = cx + Math.cos(a) * len, ez = cz + Math.sin(a) * len;
                int alpha = channel((float)(0.55 * flash * fade));
                shockVertex(out, pose, cx + nx, gy + 0.21 - cameraY, cz + nz, 255, 245, 255, alpha);
                shockVertex(out, pose, cx - nx, gy + 0.21 - cameraY, cz - nz, red, green, blue, alpha);
                shockVertex(out, pose, ex, gy + 0.21 - cameraY, ez, red, green, blue, 0);
                shockVertex(out, pose, ex, gy + 0.21 - cameraY, ez, red, green, blue, 0);
            }
        }
    }

    /**
     * A soft halo follows each actual 3D shard during flight. It grows slightly
     * after the break, then dims continuously as the shard approaches its landing.
     */
    /**
     * Pre-detonation ground illumination from the original shader: a widening
     * coloured wake, nine wandering fissure lines and a low luminous haze.
     * This is intentionally before age 22 on the shader clock, not part of the blast.
     */
    private static void renderPreBurstGroundLight(Minecraft minecraft, VertexConsumer out,
                                                   PoseStack.Pose pose, EventSyncPayload state,
                                                   double shaderAge, double cameraX, double cameraY,
                                                   double cameraZ) {
        if (shaderAge < 7.6 || shaderAge >= 22.0) return;
        double resonance = smoothstep(14.0, 21.8, shaderAge);
        double breath = smoothstep(21.68, 21.96, shaderAge);
        double reach = 190.0 * smoothstep(0.0, 3.6, shaderAge);
        double cameraRadius = Math.hypot(cameraX - state.targetX(), cameraZ - state.targetZ());
        if (cameraRadius > reach + 90.0) return;
        double throb = 0.70 + 0.30 * Math.sin(shaderAge * 2.2)
            + 0.75 * resonance * Math.pow(0.5 + 0.5 * Math.sin(shaderAge * 3.1), 5.0);
        double fade = (1.0 - breath) * (0.35 + 0.65 * smoothstep(7.6, 14.0, shaderAge));
        if (fade <= 0.005) return;

        // Broad low haze: overlapping rings fade out instead of forming a hard disc.
        final int rings = 6;
        final int segments = 40;
        for (int ring = 0; ring < rings; ring++) {
            double r0 = reach * ring / rings;
            double r1 = reach * (ring + 1) / rings;
            double mid = (r0 + r1) * 0.5;
            double radial = Math.exp(-mid / 88.0) * (0.55 + 0.45 * Math.sin(mid * 0.075 - shaderAge * 1.7));
            double alphaValue = Math.min(0.16, (0.055 + 0.095 * resonance) * radial * fade * throb);
            if (alphaValue < 0.003) continue;
            for (int segment = 0; segment < segments; segment++) {
                double a0 = segment * Math.PI * 2.0 / segments;
                double a1 = (segment + 1) * Math.PI * 2.0 / segments;
                double[][] v = {
                    {Math.cos(a0) * r0, Math.sin(a0) * r0},
                    {Math.cos(a1) * r0, Math.sin(a1) * r0},
                    {Math.cos(a1) * r1, Math.sin(a1) * r1},
                    {Math.cos(a0) * r1, Math.sin(a0) * r1}
                };
                float[] rgb = hueColor((a0 + a1) / (Math.PI * 4.0) + mid * 0.0015 + shaderAge * 0.012);
                int cr = channel((float)(rgb[0] * (0.55 + 0.45 * resonance)));
                int cg = channel((float)(rgb[1] * (0.55 + 0.45 * resonance)));
                int cb = channel((float)(rgb[2] * (0.55 + 0.45 * resonance)));
                for (double[] p : v) {
                    double wx = state.targetX() + p[0];
                    double wz = state.targetZ() + p[1];
                    int gy = shockGroundY(minecraft, wx, wz, state.targetY());
                    fogVertex(out, pose, wx - cameraX, gy + 0.16 - cameraY, wz - cameraZ,
                        0.5f, 0.5f, cr, cg, cb, channel((float)alphaValue),
                        0.0f, 1.0f, 0.0f);
                }
            }
        }

        // Nine source-shaped veins creep out from the centre and pulse brighter as resonance builds.
        for (int fissure = 0; fissure < CrystalBloomGeometry.CRACK_COUNT; fissure++) {
            CrystalBloomGeometry.Fissure crack = CrystalBloomGeometry.fissure(fissure, state.shaderSeed());
            double end = Math.min(crack.length(), reach);
            for (double radius = 5.0; radius < end; radius += 3.0) {
                double heading = CrystalBloomGeometry.fissureAngle(fissure, radius, state.shaderSeed());
                double nextRadius = Math.min(end, radius + 3.0);
                double nextHeading = CrystalBloomGeometry.fissureAngle(fissure, nextRadius, state.shaderSeed());
                double halfWidth = (0.48 + 0.58 * resonance)
                    * (0.72 + 0.28 * Math.sin(radius * 0.17 + shaderAge * 3.0 + fissure));
                double nx0 = -Math.sin(heading), nz0 = Math.cos(heading);
                double nx1 = -Math.sin(nextHeading), nz1 = Math.cos(nextHeading);
                double x0 = state.targetX() + Math.cos(heading) * radius;
                double z0 = state.targetZ() + Math.sin(heading) * radius;
                double x1 = state.targetX() + Math.cos(nextHeading) * nextRadius;
                double z1 = state.targetZ() + Math.sin(nextHeading) * nextRadius;
                float[] rgb = spectrum((float)(heading / (Math.PI * 2.0) + 0.3));
                double flicker = 0.55 + 0.45 * Math.pow(0.5 + 0.5 *
                    Math.sin(shaderAge * (4.0 + fissure * 0.13) - radius * 0.035), 3.0);
                double vein = (0.20 + 0.55 * resonance) * fade * flicker;
                int cr = channel((float)(rgb[0] * vein));
                int cg = channel((float)(rgb[1] * vein));
                int cb = channel((float)(rgb[2] * vein));
                double[][] v = {
                    {x0 - nx0 * halfWidth, z0 - nz0 * halfWidth},
                    {x0 + nx0 * halfWidth, z0 + nz0 * halfWidth},
                    {x1 + nx1 * halfWidth, z1 + nz1 * halfWidth},
                    {x1 - nx1 * halfWidth, z1 - nz1 * halfWidth}
                };
                for (double[] p : v) {
                    int gy = shockGroundY(minecraft, p[0], p[1], state.targetY());
                    fogVertex(out, pose, p[0] - cameraX, gy + 0.22 - cameraY, p[1] - cameraZ,
                        0.5f, 0.5f, cr, cg, cb, channel((float)Math.min(0.42, vein)),
                        0.0f, 1.0f, 0.0f);
                }
            }
        }
    }

    /**
     * Two crossed, prismatic shafts leave every crystal tip and sweep slowly in
     * the crystal's own frame. They fade with distance and strobe with resonance.
     */
    private static void renderPrismBeams(VertexConsumer out, PoseStack.Pose pose,
                                          EventSyncPayload state, double shaderAge,
                                          double cameraX, double cameraY, double cameraZ) {
        if (shaderAge < 9.6 || shaderAge >= 22.0) return;
        double resonance = smoothstep(14.0, 21.8, shaderAge);
        double beamStrength = smoothstep(9.6, 17.0, shaderAge)
            * (0.30 + 0.70 * resonance) * (1.0 - smoothstep(21.68, 21.98, shaderAge));
        if (beamStrength < 0.008) return;

        for (CrystalBloomGeometry.Spire spire : CrystalBloomGeometry.layout(state.shaderSeed())) {
            double elapsed = shaderAge + 48.0 - spire.startsAt();
            if (elapsed <= 0.0) continue;
            CrystalBloomGeometry.Growth growth =
                CrystalBloomGeometry.growth(spire.index(), elapsed, spire.height());
            double height = spire.height() * growth.heightFraction();
            if (height < 2.0) continue;
            CrystalBloomGeometry.SpireForm form =
                CrystalBloomGeometry.form(spire.index(), state.shaderSeed());

            // Anchor each ray to the actual rendered mesh, not an estimated
            // idealized crystal axis. This includes the same lean, growth
            // quantization and per-frame shudder used by the visible spire.
            double lean = form.lean();
            if (spire.index() < 6) {
                lean = lean * (1.0 + 0.6 * (1.0 - smoothstep(0.9, 1.7, elapsed)))
                    + 0.003 * growth.shudder();
            }
            CrystalSpireMesh.Mesh crystalMesh =
                spireMesh(spire, growth.heightFraction(), form, lean);
            List<CrystalSpireMesh.Vertex> crystalVertices = crystalMesh.vertices();
            double meshTop = Double.NEGATIVE_INFINITY;
            for (CrystalSpireMesh.Vertex vertex : crystalVertices) {
                meshTop = Math.max(meshTop, vertex.y());
            }
            double topX = 0.0, topY = 0.0, topZ = 0.0;
            int topCount = 0;
            for (CrystalSpireMesh.Vertex vertex : crystalVertices) {
                if (vertex.y() < meshTop - 0.06) continue;
                topX += vertex.x();
                topY += vertex.y();
                topZ += vertex.z();
                topCount++;
            }
            if (topCount == 0) continue;
            topX /= topCount;
            topY /= topCount;
            topZ /= topCount;

            double eventAge = shaderAge + 48.0;
            double shudder = growth.shudder();
            double crystalJitterX = (Math.sin(eventAge * 41.0 + spire.index() * 1.3)
                + 0.5 * Math.sin(eventAge * 73.0 + spire.index())) * shudder * 0.35;
            double crystalJitterZ = (Math.sin(eventAge * 37.0 + spire.index() * 2.1)
                + 0.5 * Math.sin(eventAge * 67.0 + spire.index() * 0.7)) * shudder * 0.35;

            double ax = Math.sin(lean) * Math.cos(form.heading());
            double ay = Math.cos(lean);
            double az = Math.sin(lean) * Math.sin(form.heading());
            double tipX = state.targetX() + spire.x() + crystalJitterX + topX;
            double tipY = state.targetY() + topY;
            double tipZ = state.targetZ() + spire.z() + crystalJitterZ + topZ;

            // Stable orthonormal frame around the beam axis. Unlike two crossed
            // paper-thin quads, this creates a real translucent 3D light volume.
            double sx = -az, sy = 0.0, sz = ax;
            double sl = Math.sqrt(sx * sx + sz * sz);
            if (sl < 1.0e-5) { sx = 1.0; sz = 0.0; sl = 1.0; }
            sx /= sl; sz /= sl;
            double tx = ay * sz;
            double ty = az * sx - ax * sz;
            double tz = -ay * sx;
            double tl = Math.sqrt(tx * tx + ty * ty + tz * tz);
            if (tl < 1.0e-5) continue;
            tx /= tl; ty /= tl; tz /= tl;

            float[] rgb = hueColor(form.hue() + shaderAge * 0.018);
            for (int beam = 0; beam < 2; beam++) {
                double seed = CrystalBloomGeometry.terrainRandom(spire.index(), state.shaderSeed(), 701 + beam * 3);
                double seed2 = CrystalBloomGeometry.terrainRandom(spire.index(), state.shaderSeed(), 702 + beam * 3);
                double seed3 = CrystalBloomGeometry.terrainRandom(spire.index(), state.shaderSeed(), 703 + beam * 3);
                double phi = seed * Math.PI * 2.0
                    + shaderAge * (0.04 + 0.06 * seed2) * (beam == 0 ? -1.0 : 1.0);
                double tilt = 0.08 + 0.18 * seed3;
                double radialX = sx * Math.cos(phi) + tx * Math.sin(phi);
                double radialY = sy * Math.cos(phi) + ty * Math.sin(phi);
                double radialZ = sz * Math.cos(phi) + tz * Math.sin(phi);
                double dx = ax * Math.cos(tilt) + radialX * Math.sin(tilt);
                double dy = ay * Math.cos(tilt) + radialY * Math.sin(tilt);
                double dz = az * Math.cos(tilt) + radialZ * Math.sin(tilt);
                double dl = Math.sqrt(dx * dx + dy * dy + dz * dz);
                dx /= dl; dy /= dl; dz /= dl;

                double length = 46.0;
                double pulse = 0.62 + 0.38 * Math.pow(0.5 + 0.5 *
                    Math.sin(shaderAge * 2.6 - length * 0.008 + seed2 * 6.0), 2.0);
                double strength = beamStrength * pulse * (0.72 + 0.28 * seed2);
                double wobble = 0.10 * Math.sin(shaderAge * 1.35 + seed3 * 6.28);

                for (int segment = 0; segment < 10; segment++) {
                    double t0 = segment / 10.0;
                    double t1 = (segment + 1) / 10.0;
                    double d0 = length * t0, d1 = length * t1;
                    // Sink the first few centimetres into the crystal tip so
                    // there can be no visible air gap at the beam attachment.
                    double originX = tipX - dx * 0.16;
                    double originY = tipY - dy * 0.16;
                    double originZ = tipZ - dz * 0.16;
                    double x0 = originX + dx * d0 + sx * wobble * t0;
                    double y0 = originY + dy * d0 + sy * wobble * t0;
                    double z0 = originZ + dz * d0 + sz * wobble * t0;
                    double x1 = originX + dx * d1 + sx * wobble * t1;
                    double y1 = originY + dy * d1 + sy * wobble * t1;
                    double z1 = originZ + dz * d1 + sz * wobble * t1;
                    double taper0 = 1.0 - 0.38 * t0;
                    double taper1 = 1.0 - 0.38 * t1;
                    double halo0 = (1.15 + 0.25 * resonance) * taper0;
                    double halo1 = (1.15 + 0.25 * resonance) * taper1;
                    double core0 = 0.30 * taper0;
                    double core1 = 0.30 * taper1;

                    // Broad soft outer shell: 12 faces make the shaft visibly volumetric.
                    for (int side = 0; side < 12; side++) {
                        double a0 = side * Math.PI * 2.0 / 12.0;
                        double a1 = (side + 1) * Math.PI * 2.0 / 12.0;
                        double c0 = Math.cos(a0), q0 = Math.sin(a0);
                        double c1 = Math.cos(a1), q1 = Math.sin(a1);
                        double alpha = Math.min(0.18, strength * 0.17 * Math.exp(-d0 / 110.0));
                        double[][] p = {
                            {x0 + (sx*c0 + tx*q0)*halo0, y0 + (sy*c0 + ty*q0)*halo0, z0 + (sz*c0 + tz*q0)*halo0},
                            {x0 + (sx*c1 + tx*q1)*halo0, y0 + (sy*c1 + ty*q1)*halo0, z0 + (sz*c1 + tz*q1)*halo0},
                            {x1 + (sx*c1 + tx*q1)*halo1, y1 + (sy*c1 + ty*q1)*halo1, z1 + (sz*c1 + tz*q1)*halo1},
                            {x1 + (sx*c0 + tx*q0)*halo1, y1 + (sy*c0 + ty*q0)*halo1, z1 + (sz*c0 + tz*q0)*halo1}
                        };
                        for (double[] v : p) {
                            fogVertex(out, pose, v[0]-cameraX, v[1]-cameraY, v[2]-cameraZ,
                                0.5f, 0.5f, channel(rgb[0]), channel(rgb[1]), channel(rgb[2]),
                                channel((float)alpha), (float)(sx*c0 + tx*q0),
                                (float)(sy*c0 + ty*q0), (float)(sz*c0 + tz*q0));
                        }
                    }

                    // Narrow white-hot heart inside the haze gives the beam depth and focus.
                    for (int side = 0; side < 8; side++) {
                        double a0 = side * Math.PI * 2.0 / 8.0;
                        double a1 = (side + 1) * Math.PI * 2.0 / 8.0;
                        double c0 = Math.cos(a0), q0 = Math.sin(a0);
                        double c1 = Math.cos(a1), q1 = Math.sin(a1);
                        double[][] p = {
                            {x0 + (sx*c0 + tx*q0)*core0, y0 + (sy*c0 + ty*q0)*core0, z0 + (sz*c0 + tz*q0)*core0},
                            {x0 + (sx*c1 + tx*q1)*core0, y0 + (sy*c1 + ty*q1)*core0, z0 + (sz*c1 + tz*q1)*core0},
                            {x1 + (sx*c1 + tx*q1)*core1, y1 + (sy*c1 + ty*q1)*core1, z1 + (sz*c1 + tz*q1)*core1},
                            {x1 + (sx*c0 + tx*q0)*core1, y1 + (sy*c0 + ty*q0)*core1, z1 + (sz*c0 + tz*q0)*core1}
                        };
                        for (double[] v : p) {
                            fogVertex(out, pose, v[0]-cameraX, v[1]-cameraY, v[2]-cameraZ,
                                0.5f, 0.5f, 245, 248, 255,
                                channel((float)Math.min(0.42, strength * 0.38 * Math.exp(-d0 / 180.0))),
                                (float)(sx*c0 + tx*q0), (float)(sy*c0 + ty*q0),
                                (float)(sz*c0 + tz*q0));
                        }
                    }
                }
            }
        }
    }

    /** Crystal-hugging aura generated from the exact same spire mesh and growth frame. */
    private static void renderCrystalAura(PoseStack poseStack, VertexConsumer out,
                                          EventSyncPayload state, double age,
                                          double cameraX, double cameraY, double cameraZ) {
        if (age < 2.0 || age >= 70.0) return;
        double eventFade = 1.0 - smoothstep(68.0, 70.0, age);
        double resonance = smoothstep(14.0, 21.5, age - 48.0);
        for (CrystalBloomGeometry.Spire spire : CrystalBloomGeometry.layout(state.shaderSeed())) {
            double elapsed = age - spire.startsAt();
            if (elapsed <= 0.0) continue;
            CrystalBloomGeometry.Growth growth =
                CrystalBloomGeometry.growth(spire.index(), elapsed, spire.height());
            double fraction = growth.heightFraction();
            double height = spire.height() * fraction;
            if (height < 1.0) continue;
            CrystalBloomGeometry.SpireForm form =
                CrystalBloomGeometry.form(spire.index(), state.shaderSeed());
            double lean = form.lean();
            if (spire.index() < 6) {
                lean = lean * (1.0 + 0.6 * (1.0 - smoothstep(0.9, 1.7, elapsed)))
                    + 0.003 * growth.shudder();
            }
            double dx = state.targetX() + spire.x() - cameraX;
            double dz = state.targetZ() + spire.z() - cameraZ;
            if (dx * dx + dz * dz > 220.0 * 220.0) continue;

            CrystalSpireMesh.Mesh mesh = spireMesh(spire, fraction, form, lean);
            List<CrystalSpireMesh.Vertex> vertices = mesh.vertices();
            int[] indices = mesh.indices();
            if (vertices.isEmpty() || indices.length == 0) continue;

            float[] hue = hueColor(form.hue() + age * 0.012);
            double strength = smoothstep(0.25, 1.6, elapsed) * eventFade;
            // Match the original Crystal Bloom shader's aura pulse:
            // a clearly visible 22% oscillation, individually phase-shifted per spire.
            // Use the shader's event-relative clock (the post pass starts at age 48s).
            double shaderTime = age - 48.0;
            double charge = smoothstep(14.0, 21.85, shaderTime);
            double nearBurst = smoothstep(19.0, 21.92, shaderTime);
            double slowFlicker = 0.58 + 0.42 * Math.sin(
                shaderTime * (2.0 + spire.index() * 0.07) + spire.index() * 1.7);
            double fastFlicker = 0.72 + 0.28 * Math.sin(
                shaderTime * (9.0 + spire.index() * 0.31) + spire.index() * 2.9);
            double pulse = Mth.clamp((float)(slowFlicker * fastFlicker), 0.28f, 1.0f);
            // The crystals visibly strain and strobe as detonation approaches.
            double alphaStrength = 0.30 + 0.34 * resonance + 0.34 * nearBurst;
            int alpha = channel((float)(alphaStrength * strength * pulse));
            if (alpha < 2) continue;

            // Aura vertices are offset along the crystal's own smooth normals.
            // This hugs every lean, taper and pointed tip instead of forming a cylinder.
            double shell = Math.max(0.10, Math.min(0.42, form.radius() * 0.055));
            poseStack.pushPose();
            poseStack.translate(dx, state.targetY() - cameraY, dz);
            PoseStack.Pose pose = poseStack.last();
            int red = channel(Math.min(1.0f, hue[0] * 1.18f));
            int green = channel(Math.min(1.0f, hue[1] * 1.18f));
            int blue = channel(Math.min(1.0f, hue[2] * 1.24f));
            for (int tri = 0; tri < indices.length; tri += 3) {
                CrystalSpireMesh.Vertex a = vertices.get(indices[tri]);
                CrystalSpireMesh.Vertex b = vertices.get(indices[tri + 1]);
                CrystalSpireMesh.Vertex d = vertices.get(indices[tri + 2]);
                fogAuraVertex(out, pose, a, shell, red, green, blue, alpha);
                fogAuraVertex(out, pose, b, shell, red, green, blue, alpha);
                fogAuraVertex(out, pose, d, shell, red, green, blue, alpha);
                fogAuraVertex(out, pose, d, shell, red, green, blue, alpha);
                // Reverse winding as well so the thin glow remains visible from inside.
                fogAuraVertex(out, pose, d, shell, red, green, blue, alpha);
                fogAuraVertex(out, pose, b, shell, red, green, blue, alpha);
                fogAuraVertex(out, pose, a, shell, red, green, blue, alpha);
                fogAuraVertex(out, pose, a, shell, red, green, blue, alpha);
            }
            // A softer, slightly wider outer halo follows the same mesh silhouette.
            int outerAlpha = Math.max(1, alpha / 3);
            for (int tri = 0; tri < indices.length; tri += 3) {
                CrystalSpireMesh.Vertex a = vertices.get(indices[tri]);
                CrystalSpireMesh.Vertex b = vertices.get(indices[tri + 1]);
                CrystalSpireMesh.Vertex d = vertices.get(indices[tri + 2]);
                fogAuraVertex(out, pose, a, shell * 2.2, red, green, blue, outerAlpha);
                fogAuraVertex(out, pose, b, shell * 2.2, red, green, blue, outerAlpha);
                fogAuraVertex(out, pose, d, shell * 2.2, red, green, blue, outerAlpha);
                fogAuraVertex(out, pose, d, shell * 2.2, red, green, blue, outerAlpha);
            }
            poseStack.popPose();
        }
    }

    private static void fogAuraVertex(VertexConsumer out, PoseStack.Pose pose,
                                      CrystalSpireMesh.Vertex vertex, double offset,
                                      int red, int green, int blue, int alpha) {
        double x = vertex.x() + vertex.nx() * offset;
        double y = vertex.y() + vertex.ny() * offset;
        double z = vertex.z() + vertex.nz() * offset;
        fogVertex(out, pose, x, y, z, 0.5f, 0.5f, red, green, blue, alpha,
            vertex.nx(), vertex.ny(), vertex.nz());
    }

    /** Draws one radial fog sheet in the current local pose. */
    private static void fogQuad(VertexConsumer out, PoseStack.Pose pose,
                                double halfWidth, double halfHeight, double ignored,
                                boolean horizontal, int red, int green, int blue, int alpha) {
        if (alpha <= 0) return;
        if (horizontal) {
            fogVertex(out, pose, -halfWidth, 0.0, -halfWidth, 0.0f, 0.0f,
                red, green, blue, alpha, 0.0f, 1.0f, 0.0f);
            fogVertex(out, pose, halfWidth, 0.0, -halfWidth, 1.0f, 0.0f,
                red, green, blue, alpha, 0.0f, 1.0f, 0.0f);
            fogVertex(out, pose, halfWidth, 0.0, halfWidth, 1.0f, 1.0f,
                red, green, blue, alpha, 0.0f, 1.0f, 0.0f);
            fogVertex(out, pose, -halfWidth, 0.0, halfWidth, 0.0f, 1.0f,
                red, green, blue, alpha, 0.0f, 1.0f, 0.0f);
        } else {
            fogVertex(out, pose, -halfWidth, 0.0, 0.0, 0.0f, 1.0f,
                red, green, blue, alpha, 0.0f, 0.0f, 1.0f);
            fogVertex(out, pose, halfWidth, 0.0, 0.0, 1.0f, 1.0f,
                red, green, blue, alpha, 0.0f, 0.0f, 1.0f);
            fogVertex(out, pose, halfWidth, halfHeight, 0.0, 1.0f, 0.0f,
                red, green, blue, alpha, 0.0f, 0.0f, 1.0f);
            fogVertex(out, pose, -halfWidth, halfHeight, 0.0, 0.0f, 0.0f,
                red, green, blue, alpha, 0.0f, 0.0f, 1.0f);
        }
    }

    private static void fogVertex(VertexConsumer out, PoseStack.Pose pose,
                                  double x, double y, double z, float u, float v,
                                  int red, int green, int blue, int alpha,
                                  float nx, float ny, float nz) {
        out.addVertex(pose, (float)x, (float)y, (float)z)
            .setColor(red, green, blue, alpha)
            .setUv(u, v)
            .setOverlay(OverlayTexture.NO_OVERLAY)
            .setLight(LightTexture.FULL_BRIGHT)
            .setNormal(pose, nx, ny, nz);
    }

    /**
     * Ground-hugging geometric pass for the source's prismatic shock front.
     * The original WGSL additionally distorts scene colour/depth; this mesh is
     * the visible world-space front while the custom post pass is still pending.
     */
    private static void renderShockwave(Minecraft minecraft, VertexConsumer out,
                                        PoseStack.Pose pose, EventSyncPayload state, double age,
                                        double cameraX, double cameraY, double cameraZ) {
        if (age <= CrystalBloomShockwave.START_TIME || age >= CrystalBloomShockwave.GROUND_END_TIME) return;

        /*
         * Orbital Railgun-style ground shock: two expanding circular fronts.
         * The reference shader produces two radial bands (50 and 25 world units
         * per second) with a cyan-white refractive crest. Here the fronts are
         * represented by continuous terrain-conforming 3D mesh ribbons, not sprites.
         */
        // Keep the leading ground crest synchronized with the shader/fissure front (170 blocks/s);
        // the two slower bands are trailing luminous echoes, not the physical shock front.
        // A heavy, readable pressure front: broad leading crest, followed by
        // three progressively slower shock echoes. The raised ground displacement
        // is deliberately several blocks at the centre of the crest.
        final double[] speeds = {CrystalBloomShockwave.GROUND_SPEED, 112.0, 68.0, 38.0};
        final double[] widths = {10.5, 7.8, 5.4, 3.8};
        final double[] amplitudes = {4.6, 3.1, 1.9, 1.0};
        final double[] strengths = {3.4, 2.5, 1.75, 1.2};
        final int angularSegments = 72;
        final int radialSegments = 8;
        double cameraRadius = Math.hypot(cameraX - state.targetX(), cameraZ - state.targetZ());
        double dt = age - CrystalBloomShockwave.START_TIME;

        for (int wave = 0; wave < speeds.length; wave++) {
            double travelTime = Math.max(0.0, dt - 0.5);
            if (travelTime <= 0.0) continue;
            double frontRadius = speeds[wave] * travelTime;
            double width = widths[wave];
            if (frontRadius < 0.5 || Math.abs(cameraRadius - frontRadius) > 180.0 + width) continue;

            // Keep the ground ribbons visibly luminous for longer instead of
            // letting the source inverse-distance envelope collapse almost instantly.
            double sourceFade = Mth.clamp((float)(4.2 / travelTime - 0.24), 0.0f, 1.0f);
            double envelope = sourceFade * strengths[wave];
            for (int segment = 0; segment < angularSegments; segment++) {
                double a0 = segment * Math.PI * 2.0 / angularSegments;
                double a1 = (segment + 1) * Math.PI * 2.0 / angularSegments;

                for (int radial = 0; radial < radialSegments; radial++) {
                    double q0 = -1.0 + 2.0 * radial / radialSegments;
                    double q1 = -1.0 + 2.0 * (radial + 1) / radialSegments;
                    double r0 = frontRadius + q0 * width;
                    double r1 = frontRadius + q1 * width;
                    if (r1 <= 0.0) continue;

                    double x0 = state.targetX() + Math.cos(a0) * r0;
                    double z0 = state.targetZ() + Math.sin(a0) * r0;
                    double x1 = state.targetX() + Math.cos(a1) * r0;
                    double z1 = state.targetZ() + Math.sin(a1) * r0;
                    double x2 = state.targetX() + Math.cos(a1) * r1;
                    double z2 = state.targetZ() + Math.sin(a1) * r1;
                    double x3 = state.targetX() + Math.cos(a0) * r1;
                    double z3 = state.targetZ() + Math.sin(a0) * r1;

                    orbitalWaveVertex(minecraft, out, pose, x0, z0, r0, frontRadius, width,
                        amplitudes[wave], envelope, travelTime, state, cameraX, cameraY, cameraZ);
                    orbitalWaveVertex(minecraft, out, pose, x1, z1, r0, frontRadius, width,
                        amplitudes[wave], envelope, travelTime, state, cameraX, cameraY, cameraZ);
                    orbitalWaveVertex(minecraft, out, pose, x2, z2, r1, frontRadius, width,
                        amplitudes[wave], envelope, travelTime, state, cameraX, cameraY, cameraZ);
                    orbitalWaveVertex(minecraft, out, pose, x3, z3, r1, frontRadius, width,
                        amplitudes[wave], envelope, travelTime, state, cameraX, cameraY, cameraZ);
                }
            }
        }
    }

    /**
     * Emits one vertex of the continuous orbital-style pressure surface.
     * The raised crest, shallow trough and fading ripples make the front read
     * as a travelling wave instead of a flat luminous circle.
     */
    private static void orbitalWaveVertex(Minecraft minecraft, VertexConsumer out, PoseStack.Pose pose,
                                          double worldX, double worldZ, double radius,
                                          double frontRadius, double width, double amplitude,
                                          double envelope, double travelTime, EventSyncPayload state,
                                          double cameraX, double cameraY, double cameraZ) {
        double q = (radius - frontRadius) / width;
        double crest = Math.exp(-Math.pow(q / 0.30, 2.0));
        double trough = Math.exp(-Math.pow((Math.abs(q) - 0.62) / 0.22, 2.0));
        double wakeDistance = Math.max(0.0, -q * width);
        double wake = Math.sin(wakeDistance * 1.55 - frontRadius * 0.035)
            * Math.exp(-wakeDistance * 0.16) * 0.22;
        double displacement = amplitude * (crest - 0.34 * trough + wake) * envelope;
        int groundY = shockGroundY(minecraft, worldX, worldZ, state.targetY());

        // Pale cyan source palette; the leading crest approaches white.
        // Port the Orbital Railgun shockwave's inverse-distance light bands:
        // 20 / |r - 50(t-.5)| and 5 / |r - 25(t-.5)|, with its source fade.
        double primaryError = Math.abs(radius - 50.0 * travelTime);
        double secondaryError = Math.abs(radius - 25.0 * travelTime);
        double railgunBand = 28.0 / (primaryError + 0.28)
            + 9.0 / (secondaryError + 0.28);
        double railgunGlow = Mth.clamp((float)(railgunBand * 0.42 * envelope), 0.0f, 1.0f);
        double glow = Math.min(1.0, envelope * (0.38 + 0.88 * crest + 0.30 * Math.abs(wake))
            + railgunGlow);
        int red = channel((float)(0.62 * glow + 0.28 * glow * crest));
        int green = channel((float)(0.93 * glow + 0.07 * glow * crest));
        int blue = channel((float)(0.93 * glow + 0.07 * glow * crest));

        // Keep the same crest geometry and travel profile, but let the terrain
        // and scenery show through the shock front instead of making it opaque.
        int alpha = channel((float)(0.19 * glow));
        shockVertex(out, pose, worldX - cameraX, groundY + 0.10 + displacement - cameraY,
            worldZ - cameraZ, red, green, blue, alpha);
    }

    /**
     * Faceted ground mesh for the geode lining. The original shader lights the
     * opened bowl with noisy prismatic veins; here those veins are projected onto
     * the actual crater floor as a low-profile mesh, using the source dig schedule.
     */
    private static void renderCraterLining(Minecraft minecraft, VertexConsumer out,
                                           PoseStack.Pose pose, EventSyncPayload state, double age,
                                           double cameraX, double cameraY, double cameraZ) {
        if (age < 22.1 || age >= 31.0) return;
        double cameraRadius = Math.hypot(cameraX - state.targetX(), cameraZ - state.targetZ());
        if (cameraRadius > 150.0) return;
        double after = 1.0 - smoothstep(28.0, 31.0, age);
        int rings = 18;
        int segments = 48;
        double step = 6.0;
        for (int ring = 0; ring < rings; ring++) {
            double r0 = Math.max(2.0, ring * step);
            double r1 = (ring + 1) * step;
            for (int segment = 0; segment < segments; segment++) {
                double a0 = segment * Math.PI * 2.0 / segments;
                double a1 = (segment + 1) * Math.PI * 2.0 / segments;
                double am = (a0 + a1) * 0.5;
                double rm = (r0 + r1) * 0.5;
                double dx = Math.cos(am) * rm;
                double dz = Math.sin(am) * rm;
                double noise = CrystalBloomGeometry.terrainNoise(dx, dz, 14.0, state.shaderSeed());
                double digAt = 22.1 + (rm + 20.0 + 6.0 * (noise - 0.5)) / 70.0;
                double opened = smoothstep(0.0, 0.25, age - digAt);
                if (opened <= 0.001) continue;
                double rim = 1.0 - smoothstep(74.8, 107.36, rm + 30.0 * (noise - 0.5));
                if (rim <= 0.001) continue;
                double veins = Math.exp(-Math.pow((noise - 0.5) / 0.05, 2.0));
                double deep = Mth.clamp((float)((state.targetY() - shockGroundY(minecraft,
                    state.targetX() + dx, state.targetZ() + dz, state.targetY())) / 28.0), 0.0f, 1.0f);
                double fresh = Math.exp(-Math.max(age - digAt, 0.0) / 6.0);
                double well = 2.0 * (1.0 - smoothstep(0.0, 16.0, rm));
                double strength = Math.min(0.48,
                    (veins * (0.5 + 1.2 * fresh) + 0.5 * fresh * deep + well)
                        * opened * rim * after * 0.38);
                if (strength < 0.008) continue;

                float[] hue = hueColor(Math.atan2(dz, dx) / (Math.PI * 2.0) + 0.02 * rm);
                int red = channel((float)(hue[0] * strength));
                int green = channel((float)(hue[1] * strength));
                int blue = channel((float)(hue[2] * strength));

                double x0 = state.targetX() + Math.cos(a0) * r0;
                double z0 = state.targetZ() + Math.sin(a0) * r0;
                double x1 = state.targetX() + Math.cos(a1) * r0;
                double z1 = state.targetZ() + Math.sin(a1) * r0;
                double x2 = state.targetX() + Math.cos(a1) * r1;
                double z2 = state.targetZ() + Math.sin(a1) * r1;
                double x3 = state.targetX() + Math.cos(a0) * r1;
                double z3 = state.targetZ() + Math.sin(a0) * r1;
                int y0 = shockGroundY(minecraft, x0, z0, state.targetY());
                int y1 = shockGroundY(minecraft, x1, z1, state.targetY());
                int y2 = shockGroundY(minecraft, x2, z2, state.targetY());
                int y3 = shockGroundY(minecraft, x3, z3, state.targetY());
                shockVertex(out, pose, x0-cameraX, y0+0.12-cameraY, z0-cameraZ, red, green, blue);
                shockVertex(out, pose, x1-cameraX, y1+0.12-cameraY, z1-cameraZ, red, green, blue);
                shockVertex(out, pose, x2-cameraX, y2+0.12-cameraY, z2-cameraZ, red, green, blue);
                shockVertex(out, pose, x3-cameraX, y3+0.12-cameraY, z3-cameraZ, red, green, blue);
            }
        }
    }

    /** Slow residual glow of the geode well, retained until the source CB_LATE = 59 s. */
    private static void renderLateWellGlow(Minecraft minecraft, VertexConsumer out,
                                           PoseStack.Pose pose, EventSyncPayload state, double age,
                                           double cameraX, double cameraY, double cameraZ) {
        if (age < 31.0 || age >= 59.0) return;
        double fade = 1.0 - smoothstep(47.0, 59.0, age);
        double pulse = 0.82 + 0.18 * Math.sin(age * 1.7);
        double radius = 26.0 * (1.0 + 0.04 * Math.sin(state.shaderSeed() * 0.013));
        int segments = 64;
        int red = channel((float)(0.55 * fade * pulse));
        int green = channel((float)(0.78 * fade * pulse));
        int blue = channel((float)(1.0 * fade * pulse));
        // The well is at the bottom of the 28-block geode bowl, not halfway up it.
        double y = state.targetY() - 27.65 - cameraY;
        // A filled inner pool plus a soft-looking stepped rim; colour varies around the geode.
        for (int i = 0; i < segments; i++) {
            double a0 = i * Math.PI * 2.0 / segments;
            double a1 = (i + 1) * Math.PI * 2.0 / segments;
            float[] rgb = spectrum((float)(i / (double)segments * 0.45 + 0.58));
            int cr = channel((float)((0.85 * rgb[0] + 0.15 * 0.85) * fade * pulse));
            int cg = channel((float)((0.85 * rgb[1] + 0.15 * 0.8) * fade * pulse));
            int cb = channel((float)((0.85 * rgb[2] + 0.15 * 1.0) * fade * pulse));
            double inner = 0.0, outer = radius * (0.92 + 0.08 * Math.sin(age * 0.7 + i * 0.19));
            shockVertex(out, pose, state.targetX()-cameraX, y, state.targetZ()-cameraZ, cr, cg, cb);
            shockVertex(out, pose, state.targetX()+Math.cos(a1)*inner-cameraX, y, state.targetZ()+Math.sin(a1)*inner-cameraZ, cr, cg, cb);
            shockVertex(out, pose, state.targetX()+Math.cos(a1)*outer-cameraX, y, state.targetZ()+Math.sin(a1)*outer-cameraZ, cr, cg, cb);
            shockVertex(out, pose, state.targetX()+Math.cos(a0)*outer-cameraX, y, state.targetZ()+Math.sin(a0)*outer-cameraZ, cr, cg, cb);
        }
    }

    /** Nine source-shaped fissures, rendered as tapered, wandering solid ribbons rather than particles. */
    /** Expanding double-sided pressure dome and initial flash; works without WGSL. */
    private static void renderShockDome(VertexConsumer out, PoseStack.Pose pose,
                                        EventSyncPayload state, double age,
                                        double cameraX, double cameraY, double cameraZ) {
        double dt = age - 22.0;
        if (dt < 0.0 || dt > 6.0) return;
        double flashRadius = 28.0 + 520.0 * Math.min(dt, 0.65);
        double flashAlpha = 0.16 * Math.exp(-dt * 4.2);
        double domeRadius = 42.0 + 275.0 * (1.0 - Math.exp(-dt * 1.05));
        double domeAlpha = 0.10 * Math.exp(-dt * 0.34);
        double cx = state.targetX() - cameraX;
        double cy = state.targetY() + 38.0 - cameraY;
        double cz = state.targetZ() - cameraZ;
        final int longitude = 32, latitude = 12;
        for (int layer = 0; layer < 2; layer++) {
            double radius = layer == 0 ? flashRadius : domeRadius;
            double opacity = layer == 0 ? flashAlpha : domeAlpha;
            if (opacity < 0.008) continue;
            int r = layer == 0 ? 255 : 130;
            int g = layer == 0 ? 250 : 225;
            int b = 255;
            int alpha = channel((float)opacity);
            for (int lat = 0; lat < latitude; lat++) {
                double p0 = -Math.PI / 2.0 + Math.PI * lat / latitude;
                double p1 = -Math.PI / 2.0 + Math.PI * (lat + 1) / latitude;
                for (int lon = 0; lon < longitude; lon++) {
                    double t0 = Math.PI * 2.0 * lon / longitude;
                    double t1 = Math.PI * 2.0 * (lon + 1) / longitude;
                    double x00 = Math.cos(p0) * Math.cos(t0), y00 = Math.sin(p0), z00 = Math.cos(p0) * Math.sin(t0);
                    double x10 = Math.cos(p0) * Math.cos(t1), y10 = Math.sin(p0), z10 = Math.cos(p0) * Math.sin(t1);
                    double x11 = Math.cos(p1) * Math.cos(t1), y11 = Math.sin(p1), z11 = Math.cos(p1) * Math.sin(t1);
                    double x01 = Math.cos(p1) * Math.cos(t0), y01 = Math.sin(p1), z01 = Math.cos(p1) * Math.sin(t0);
                    for (int side = 0; side < 2; side++) {
                        double[][] v = side == 0
                            ? new double[][]{{x00,y00,z00},{x10,y10,z10},{x11,y11,z11},{x01,y01,z01}}
                            : new double[][]{{x01,y01,z01},{x11,y11,z11},{x10,y10,z10},{x00,y00,z00}};
                        for (double[] q : v) {
                            fogVertex(out, pose, cx + q[0] * radius, cy + q[1] * radius, cz + q[2] * radius,
                                0.5f, 0.5f,
                                r, g, b, alpha, (float)q[0], (float)q[1], (float)q[2]);
                        }
                    }
                }
            }
        }
    }

    private static void renderFissures(Minecraft minecraft, VertexConsumer out,
                                       PoseStack.Pose pose, EventSyncPayload state, double age,
                                       double cameraX, double cameraY, double cameraZ) {
        double elapsed = age - 22.0;
        if (elapsed < 0.0 || age >= 31.0) return;
        double fade = 0.35 + 0.65 * Math.exp(-Math.max(elapsed - 1.5, 0.0) / 5.0);
        for (int fissure = 0; fissure < CrystalBloomGeometry.CRACK_COUNT; fissure++) {
            CrystalBloomGeometry.Fissure crack = CrystalBloomGeometry.fissure(fissure, state.shaderSeed());
            double length = crack.length();
            for (double r = CrystalBloomGeometry.CRACK_START_RADIUS; r < length; r += 4.0) {
                double openedAt = CrystalBloomGeometry.fissureOpenTime(r);
                if (age < openedAt || age >= 31.0) continue;
                double heading = CrystalBloomGeometry.fissureAngle(fissure, r, state.shaderSeed());
                double halfWidth = 1.0 + 2.2 * (1.0 - (r - 88.0) / (length - 88.0));
                double taper = smoothstep(length, length - 35.0, r + 10.0 * Math.sin(r * 0.21 + fissure * 2.3))
                    * smoothstep(88.0 * 0.8, 88.0 * 0.98, r);
                halfWidth *= taper;
                if (halfWidth < 0.08) continue;
                double cx = state.targetX() + Math.cos(heading) * r;
                double cz = state.targetZ() + Math.sin(heading) * r;
                double cameraDx = cx - cameraX, cameraDz = cz - cameraZ;
                if (cameraDx * cameraDx + cameraDz * cameraDz > 190.0 * 190.0) continue;
                double nx = -Math.sin(heading), nz = Math.cos(heading);
                double rNext = Math.min(length, r + 2.0);
                double headingNext = CrystalBloomGeometry.fissureAngle(fissure, rNext, state.shaderSeed());
                double nxNext = -Math.sin(headingNext), nzNext = Math.cos(headingNext);
                double x0 = cx - nx * halfWidth, z0 = cz - nz * halfWidth;
                double x1 = cx + nx * halfWidth, z1 = cz + nz * halfWidth;
                double cx1 = state.targetX() + Math.cos(headingNext) * rNext;
                double cz1 = state.targetZ() + Math.sin(headingNext) * rNext;
                double x2 = cx1 + nxNext * halfWidth, z2 = cz1 + nzNext * halfWidth;
                double x3 = cx1 - nxNext * halfWidth, z3 = cz1 - nzNext * halfWidth;
                int y0 = shockGroundY(minecraft, x0, z0, state.targetY());
                int y1 = shockGroundY(minecraft, x1, z1, state.targetY());
                int y2 = shockGroundY(minecraft, x2, z2, state.targetY());
                int y3 = shockGroundY(minecraft, x3, z3, state.targetY());
                double sinceOpen = age - openedAt;
                double pulse = fade * (0.82 + 0.18 * Math.sin(age * 2.4 + r * 0.08 + fissure));
                float[] rgb = spectrum((float)(heading / (Math.PI * 2.0) + 0.3));
                int red = channel((float)(rgb[0] * pulse)), green = channel((float)(rgb[1] * pulse)), blue = channel((float)(rgb[2] * pulse));
                float lift = (float)(0.22 + Math.min(0.12, sinceOpen * 0.004));
                shockVertex(out, pose,x0-cameraX,y0+lift-cameraY,z0-cameraZ,red,green,blue);
                shockVertex(out, pose,x1-cameraX,y1+lift-cameraY,z1-cameraZ,red,green,blue);
                shockVertex(out, pose,x2-cameraX,y2+lift-cameraY,z2-cameraZ,red,green,blue);
                shockVertex(out, pose,x3-cameraX,y3+lift-cameraY,z3-cameraZ,red,green,blue);
            }
        }
    }

    private static int shockGroundY(Minecraft minecraft, double x, double z, double fallbackY) {
        int bx = (int)Math.floor(x), bz = (int)Math.floor(z);
        net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(bx, (int)fallbackY, bz);
        if (!minecraft.level.hasChunkAt(pos)) return (int)Math.floor(fallbackY);
        long key = ((long)bx << 32) ^ (bz & 0xffffffffL);
        return LAND_HEIGHTS.computeIfAbsent(key, ignored -> minecraft.level.getHeight(
            Heightmap.Types.MOTION_BLOCKING, bx, bz));
    }

    private static void shockVertex(VertexConsumer out, PoseStack.Pose pose, double x, double y, double z,
                                    int red, int green, int blue) {
        shockVertex(out, pose, x, y, z, red, green, blue, 255);
    }

    private static void shockVertex(VertexConsumer out, PoseStack.Pose pose, double x, double y, double z,
                                    int red, int green, int blue, int alpha) {
        out.addVertex(pose, (float)x, (float)y, (float)z)
            .setColor(red, green, blue, Mth.clamp(alpha, 0, 255))
            .setUv(0.5f, 0.5f)
            .setOverlay(OverlayTexture.NO_OVERLAY)
            .setLight(LightTexture.FULL_BRIGHT)
            .setNormal(pose, 0.0f, 1.0f, 0.0f);
    }

    private static float[] spectrum(float hue) {
        float h = hue - (float)Math.floor(hue);
        float x = h * 6.0f;
        int sector = (int)x;
        float f = x - sector;
        return switch (sector) {
            case 0 -> new float[]{1.0f, f, 0.25f};
            case 1 -> new float[]{1.0f-f, 1.0f, 0.35f};
            case 2 -> new float[]{0.25f, 1.0f, f};
            case 3 -> new float[]{0.25f, 1.0f-f, 1.0f};
            case 4 -> new float[]{f, 0.25f, 1.0f};
            default -> new float[]{1.0f, 0.25f, 1.0f-f};
        };
    }


    /**
     * Five rising sheets of sparse, deterministic 3D crystal motes.
     * Source shader draws these as luminous points; this port uses tiny octahedral
     * solids so every visible mote is actual model geometry rather than a particle.
     */
    private static void renderMotes(PoseStack poseStack, VertexConsumer out,
                                    EventSyncPayload state, double age,
                                    double cameraX, double cameraY, double cameraZ) {
        if (age <= CrystalBloomMotes.START_TIME || age >= CrystalBloomMotes.END_TIME) return;
        if (moteSeed != state.shaderSeed()) {
            cachedMotes = CrystalBloomMotes.layout(state.shaderSeed());
            moteSeed = state.shaderSeed();
        }
        CrystalSpireMesh.Mesh mesh = CrystalBloomOrbiters.mesh();
        double fade = 1.0 - smoothstep(31.0, 59.0, age);
        for (CrystalBloomMotes.Mote mote : cachedMotes) {
            double brightness = CrystalBloomMotes.brightness(mote, age);
            if (brightness < 0.022) continue;
            double x = state.targetX() + CrystalBloomMotes.x(mote, age);
            double y = state.targetY() + CrystalBloomMotes.height(mote, age);
            double z = state.targetZ() + CrystalBloomMotes.z(mote, age);
            double dx = x - cameraX, dy = y - cameraY, dz = z - cameraZ;
            if (dx*dx + dy*dy + dz*dz > 155.0*155.0) continue;
            float intensity = (float)Math.min(1.0, brightness * 3.4);
            float[] color = hueColor(mote.hue());
            // Brighter, glass-like shard cores with a pale highlight.
            for (int i = 0; i < 3; i++)
                color[i] = Math.min(1.0f, color[i] * intensity * 1.22f + 0.16f * intensity);
            poseStack.pushPose();
            poseStack.translate(dx, dy, dz);
            float ax = (float)(0.15 + mote.randomX());
            float ay = (float)(0.45 + mote.randomZ());
            float az = (float)(0.15 + mote.randomY());
            double spinRate = 0.45 + 2.35 * mote.randomZ();
            double spinPhase = mote.randomY() * Math.PI * 2.0;
            poseStack.mulPose(new Quaternionf().rotationAxis((float)(age * spinRate + spinPhase),
                new Vector3f(ax, ay, az).normalize()));
            float scale = (float)(mote.size() * (0.72 + 0.62 * Math.sin(age * (1.1 + mote.randomX() * 2.0)
                + mote.randomY() * 20.0)));
            // Three silhouettes: needle splinters, compact chips and broad flakes.
            double shape = mote.randomZ();
            float sx = shape < 0.28 ? 0.58f : shape > 0.78 ? 1.18f : 0.78f;
            float sy = shape < 0.28 ? 2.65f : shape > 0.78 ? 0.92f : 1.75f;
            float sz = shape > 0.78 ? 1.22f : 0.72f;
            poseStack.scale(scale * sx, scale * sy, scale * sz);
            writeMesh(out, poseStack.last(), mesh, color);
            poseStack.popPose();
        }
    }


    /**
     * The five source shells of falling glitter (22–32 s). The original shader
     * rasterizes luminous points on expanding spherical surfaces; this port places
     * the same deterministic cells as tiny faceted 3D crystal models.
     */
    private static void renderGlitter(PoseStack poseStack, VertexConsumer out,
                                      EventSyncPayload state, double age,
                                      double cameraX, double cameraY, double cameraZ) {
        double elapsed = age - CrystalBloomGlitter.START_TIME;
        if (elapsed <= 0.0 || elapsed >= 10.0) return;
        if (glitterSeed != state.shaderSeed()) {
            cachedGlitter = CrystalBloomGlitter.layout(state.shaderSeed());
            glitterSeed = state.shaderSeed();
        }

        // The source shader evaluates five independent shells. Cache each shell's
        // time-dependent transform once per frame instead of recalculating trig for
        // every one of the ~11k deterministic cell models.
        double[] radii = new double[CrystalBloomGlitter.SHELLS];
        double[] cosRotations = new double[CrystalBloomGlitter.SHELLS];
        double[] sinRotations = new double[CrystalBloomGlitter.SHELLS];
        double[] centerYs = new double[CrystalBloomGlitter.SHELLS];
        for (int shell = 0; shell < CrystalBloomGlitter.SHELLS; shell++) {
            double rotation = CrystalBloomGlitter.rotation(shell, elapsed);
            radii[shell] = CrystalBloomGlitter.radius(shell, elapsed);
            cosRotations[shell] = Math.cos(rotation);
            sinRotations[shell] = Math.sin(rotation);
            centerYs[shell] = CrystalBloomGlitter.centerY(shell, elapsed);
        }

        // A conservative shell-level distance test avoids walking every cell when
        // the entire expanding shell is outside the 180-block render radius.
        double cameraOffsetX = state.targetX() - cameraX;
        double cameraOffsetY = state.targetY() - cameraY;
        double cameraOffsetZ = state.targetZ() - cameraZ;
        boolean[] shellMayBeVisible = new boolean[CrystalBloomGlitter.SHELLS];
        for (int shell = 0; shell < CrystalBloomGlitter.SHELLS; shell++) {
            double cy = cameraOffsetY + centerYs[shell];
            double distance = Math.sqrt(cameraOffsetX * cameraOffsetX
                + cy * cy + cameraOffsetZ * cameraOffsetZ);
            shellMayBeVisible[shell] = distance - radii[shell] <= 180.0;
        }

        CrystalSpireMesh.Mesh mesh = CrystalBloomOrbiters.mesh();
        for (CrystalBloomGlitter.Shard shard : cachedGlitter) {
            int shell = shard.shell();
            if (!shellMayBeVisible[shell]) continue;
            double radius = radii[shell];
            double dirX = shard.cosLongitude() * cosRotations[shell]
                + shard.sinLongitude() * sinRotations[shell];
            double dirZ = shard.sinLongitude() * cosRotations[shell]
                - shard.cosLongitude() * sinRotations[shell];
            double x = cameraOffsetX + radius * shard.cosLatitude() * dirX;
            double y = cameraOffsetY + centerYs[shell] + radius * shard.sinLatitude();
            double z = cameraOffsetZ + radius * shard.cosLatitude() * dirZ;
            if (x*x + y*y + z*z > 180.0*180.0) continue;

            double density = CrystalBloomGlitter.density(shard, elapsed);
            if (density < 0.012) continue;
            double twinkle = CrystalBloomGlitter.twinkle(shard, age);
            double intensity = Math.min(1.0, density * (0.2 + 3.0 * twinkle * twinkle) * 2.4);
            if (intensity < 0.025) continue;
            float[] color = prismaticColor(shard.randomX() * 3.7 + elapsed * 0.3);
            float hueScale = (float)(1.0 - 0.6 * shard.randomY());
            for (int channel = 0; channel < 3; channel++) {
                color[channel] *= hueScale * (float)intensity;
            }

            poseStack.pushPose();
            poseStack.translate(x, y, z);
            // The original effect is a twinkling point field, not a tumbling shard
            // field. Keep these faceted 3D models stationary in orientation so the
            // animation comes from the source's luminance pulse rather than added spin.
            float scale = (float)(shard.size() * (0.75 + 0.55 * twinkle));
            poseStack.scale(scale, scale * 1.25f, scale);
            writeMesh(out, poseStack.last(), mesh, color);
            poseStack.popPose();
        }
    }

    /** Original three-band cb_spectrum used by the explosion glitter. */
    private static float[] prismaticColor(double value) {
        double h = value - Math.floor(value);
        double r = clamp01(1.5 - Math.abs(h - 0.15) * 4.5)
            + 0.5 * smoothstep(0.85, 1.0, h);
        double g = clamp01(1.5 - Math.abs(h - 0.45) * 4.5);
        double b = clamp01(1.5 - Math.abs(h - 0.78) * 4.5)
            + 0.5 * smoothstep(0.85, 1.0, h);
        return new float[]{(float)Math.min(1.0, r), (float)Math.min(1.0, g), (float)Math.min(1.0, b)};
    }

    private static double clamp01(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }

    private static void renderOrbiters(PoseStack poseStack, VertexConsumer consumer,
                                       EventSyncPayload state, double time,
                                       double cameraX, double cameraY, double cameraZ) {
        CrystalSpireMesh.Mesh mesh = CrystalBloomOrbiters.mesh();
        for (CrystalBloomOrbiters.Orbiter orbiter : CrystalBloomOrbiters.at(state.shaderSeed(), time)) {
            poseStack.pushPose();
            poseStack.translate(state.targetX() + orbiter.x() - cameraX,
                state.targetY() + orbiter.y() - cameraY,
                state.targetZ() + orbiter.z() - cameraZ);
            poseStack.mulPose(new Quaternionf().rotationAxis((float)orbiter.angle(),
                new Vector3f((float)orbiter.axisX(), (float)orbiter.axisY(), (float)orbiter.axisZ())));
            poseStack.scale((float)orbiter.size(), (float)orbiter.size(), (float)orbiter.size());
            writeMesh(consumer, poseStack.last(), mesh, familyColor(orbiter.family()));
            poseStack.popPose();
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        lastCrystalState = null;
        SPIRE_MESHES.clear();
        spireSeed = Integer.MIN_VALUE;
        spireStartTime = Long.MIN_VALUE;
        cachedDebris = List.of();
        cachedStumps = List.of();
        cachedClusters = List.of();
        cachedMotes = List.of();
        moteSeed = Integer.MIN_VALUE;
        cachedGlitter = List.of();
        glitterSeed = Integer.MIN_VALUE;
        debrisSeed = Integer.MIN_VALUE;
        debrisStartTime = Long.MIN_VALUE;
        LAND_HEIGHTS.clear();
        REST_OFFSETS.clear();
        CrystalBloomPostShader.destroy();
    }

    private static CrystalSpireMesh.Mesh spireMesh(CrystalBloomGeometry.Spire spire, double fraction,
                                                     CrystalBloomGeometry.SpireForm form, double lean) {
        int growthBin = Mth.clamp((int)Math.round(fraction * 64.0), 1, 66);
        int leanBin = (int)Math.round(lean * 100.0);
        SpireMeshKey key = new SpireMeshKey(spire.index(), growthBin, leanBin);
        return SPIRE_MESHES.computeIfAbsent(key, ignored -> {
            double quantizedGrowth = growthBin / 64.0;
            double quantizedHeight = spire.height() * quantizedGrowth;
            return CrystalSpireMesh.buildSource(quantizedHeight, quantizedGrowth, form, leanBin / 100.0);
        });
    }

    /** Draws the original clipped crystal fragments through their ballistic flight and impact. */
    private static void renderDebris(Minecraft minecraft, PoseStack poseStack, VertexConsumer consumer,
                                     EventSyncPayload state, double age,
                                     double cameraX, double cameraY, double cameraZ) {
        List<CrystalBloomDebris.Piece> pieces = debrisForState(state);
        double elapsed = age - 22.0;
        for (CrystalBloomStumps.Stump stump : cachedStumps) {
            if (age >= stump.visibleUntil()) continue;
            poseStack.pushPose();
            poseStack.translate(state.targetX() + stump.x() - cameraX,
                state.targetY() - cameraY,
                state.targetZ() + stump.z() - cameraZ);
            writeMesh(consumer, poseStack.last(), stump.mesh(), familyColor(stump.family()));
            poseStack.popPose();
        }
        for (CrystalBloomStumps.Cluster cluster : cachedClusters) {
            if (age < cluster.visibleFrom()) continue;
            int footX = (int)Math.floor(state.targetX() + cluster.x());
            int footZ = (int)Math.floor(state.targetZ() + cluster.z());
            double clusterY = stumpGroundY(minecraft, state, footX, footZ) - state.targetY();
            poseStack.pushPose();
            poseStack.translate(state.targetX() + cluster.x() - cameraX,
                state.targetY() + clusterY - cameraY,
                state.targetZ() + cluster.z() - cameraZ);
            writeMesh(consumer, poseStack.last(), cluster.mesh(), familyColor(cluster.family()));
            poseStack.popPose();
        }
        // Shards are temporary event geometry. They must not remain as permanent
        // client-side models after the original burst has settled (CB_END = 31 s).
        if (age >= DEBRIS_VISUAL_END) return;
        for (CrystalBloomDebris.Piece piece : pieces) {
            if (elapsed < 0.0) continue;
            if (elapsed > piece.restTime() + 0.25) continue;
            // Ground prediction is prepared incrementally during the long growth phase.
            // Never calculate missing offsets inside the debris draw loop: doing so causes
            // a large one-frame stall and makes late pieces pop into their settled positions.
            Double preparedOffset = REST_OFFSETS.get(piece.id());
            if (preparedOffset == null) continue;
            double dy = preparedOffset;

            double t = Math.min(elapsed, piece.flightTime());
            double px = piece.x() + piece.vx() * t;
            double py = piece.y() + piece.vy() * t - 11.0 * t * t
                + dy * t / piece.flightTime();
            double pz = piece.z() + piece.vz() * t;
            double rotation = piece.spinRate() * t;

            double scaleU = Math.max(0.0, Math.min(1.0, elapsed / piece.flightTime()));
            double scale = 1.0 - 0.5 * scaleU * scaleU * (3.0 - 2.0 * scaleU);
            if (elapsed > piece.flightTime()) {
                double velocityX = piece.vx();
                double velocityY = piece.vy() + dy / piece.flightTime() - 22.0 * piece.flightTime();
                double velocityZ = piece.vz();
                double velocityLength = Math.sqrt(velocityX * velocityX + velocityY * velocityY + velocityZ * velocityZ);
                velocityX /= velocityLength;
                velocityY /= velocityLength;
                velocityZ /= velocityLength;

                double axisY = rotateAxisY(piece.axisX(), piece.axisY(), piece.axisZ(),
                    piece.spinX(), piece.spinY(), piece.spinZ(), piece.spinRate() * piece.flightTime());
                double halfExtent = 0.25 * (piece.length() * Math.abs(axisY)
                    + 2.0 * piece.width() * Math.sqrt(Math.max(0.0, 1.0 - axisY * axisY)));
                double wedge = Math.min(0.5 + 0.003 * Math.pow(piece.length() + piece.width(), 2.0),
                    0.4 * halfExtent / Math.max(Math.abs(velocityY), 0.3));
                // Match the original shader's fixed CB_IMPACT = 0.15 seconds.
                // Spreading this over restTime-flightTime made pieces crawl and snap.
                double impactU = Math.max(0.0, Math.min(1.0,
                    (elapsed - piece.flightTime()) / 0.15));
                double driven = wedge * (1.0 - Math.pow(1.0 - impactU, 3.0));
                px += velocityX * driven;
                py += velocityY * driven;
                pz += velocityZ * driven;
                // Let the shard finish its last fraction of a turn during impact,
                // instead of freezing rotation on the exact flight/impact boundary.
                rotation = piece.spinRate() * (piece.flightTime() + 0.15 * impactU);
            }

            poseStack.pushPose();
            poseStack.translate(state.targetX() + px - cameraX,
                state.targetY() + py - cameraY,
                state.targetZ() + pz - cameraZ);
            poseStack.mulPose(new Quaternionf().rotationAxis((float)rotation,
                new Vector3f((float)piece.spinX(), (float)piece.spinY(), (float)piece.spinZ())));
            poseStack.scale((float)scale, (float)scale, (float)scale);
            // The aura is an offset shell of the shard's own clipped convex mesh,
            // so every broken face, taper and jagged edge follows the fragment exactly.
            double auraFadeIn = smoothstep(0.0, 0.12, scaleU);
            double auraFadeOut = 1.0 - smoothstep(0.62, 1.0, scaleU);
            if (elapsed > piece.flightTime()) {
                auraFadeOut *= 1.0 - smoothstep(0.0, 0.15, elapsed - piece.flightTime());
            }
            int auraAlpha = channel((float)(0.48 * auraFadeIn * auraFadeOut));
            if (auraAlpha > 1) {
                int[] auraColor = auraRgb(piece.family());
                CrystalSpireMesh.Mesh shardMesh = piece.mesh();
                List<CrystalSpireMesh.Vertex> auraVertices = shardMesh.vertices();
                int[] auraIndices = shardMesh.indices();
                PoseStack.Pose auraPose = poseStack.last();
                double auraWidth = Math.max(0.035, Math.min(0.18, piece.width() * 0.012));
                for (int tri = 0; tri + 2 < auraIndices.length; tri += 3) {
                    CrystalSpireMesh.Vertex va = auraVertices.get(auraIndices[tri]);
                    CrystalSpireMesh.Vertex vb = auraVertices.get(auraIndices[tri + 1]);
                    CrystalSpireMesh.Vertex vc = auraVertices.get(auraIndices[tri + 2]);
                    fogAuraVertex(consumer, auraPose, va, auraWidth, auraColor[0], auraColor[1], auraColor[2], auraAlpha);
                    fogAuraVertex(consumer, auraPose, vb, auraWidth, auraColor[0], auraColor[1], auraColor[2], auraAlpha);
                    fogAuraVertex(consumer, auraPose, vc, auraWidth, auraColor[0], auraColor[1], auraColor[2], auraAlpha);
                    fogAuraVertex(consumer, auraPose, vc, auraWidth, auraColor[0], auraColor[1], auraColor[2], auraAlpha);
                }
            }
            writeMesh(consumer, poseStack.last(), piece.mesh(), familyColor(piece.family()), 1.65f);
            poseStack.popPose();
        }
    }

    private static void prepareDebrisOffsets(Minecraft minecraft, EventSyncPayload state) {
        List<CrystalBloomDebris.Piece> pieces = debrisForState(state);
        // Ground sampling performs many heightmap reads per shard. Spread it over
        // the full 70-second charge instead of doing 96 expensive samples in one frame.
        int budget = 4;
        for (CrystalBloomDebris.Piece piece : pieces) {
            if (REST_OFFSETS.containsKey(piece.id())) continue;
            double offset = CrystalBloomDebris.restOffset(piece, state.targetX(), state.targetY(),
                state.targetZ(), (x, z) -> landedGroundY(minecraft, state, piece, x, z));
            REST_OFFSETS.putIfAbsent(piece.id(), offset);
            if (--budget == 0) break;
        }
    }

    private static List<CrystalBloomDebris.Piece> debrisForState(EventSyncPayload state) {
        int seed = state.shaderSeed();
        long startTime = state.startGameTime();
        if (debrisSeed != seed || debrisStartTime != startTime) {
            cachedDebris = CrystalBloomDebris.layout(seed);
            cachedStumps = CrystalBloomStumps.layout(seed);
            cachedClusters = CrystalBloomStumps.clusters(seed);
            LAND_HEIGHTS.clear();
            REST_OFFSETS.clear();
            debrisSeed = seed;
            debrisStartTime = startTime;
        }
        return cachedDebris;
    }

    /** Source CbLand::at for cb_cluster's already-dug foot position. */
    private static int stumpGroundY(Minecraft minecraft, EventSyncPayload state, int x, int z) {
        double dx = x + 0.5 - state.targetX();
        double dz = z + 0.5 - state.targetZ();
        int floorY = switch (state.dimension()) {
            case "minecraft:overworld" -> -59;
            case "minecraft:the_nether" -> 5;
            default -> 1;
        };
        int bottom = state.y() - floorY;
        int depth = CrystalBloomGeometry.depth(dx, dz, state.shaderSeed(), bottom);
        net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(x, state.y(), z);
        if (!minecraft.level.hasChunkAt(pos)) return state.y() - depth;
        long key = ((long)x << 32) ^ (z & 0xffffffffL);
        int ground = LAND_HEIGHTS.computeIfAbsent(key, ignored -> minecraft.level.getHeight(
            Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z));
        double radius = Math.hypot(dx, dz);
        double blast = 130.0 * (0.93 + 0.14
            * CrystalBloomGeometry.terrainNoise(dx, dz, 50.0, state.shaderSeed() ^ 0x505));
        if (radius < blast || depth > 0) {
            int top = depth >= bottom ? floorY + 1 : state.y() - depth + 1;
            ground = Math.min(ground, top);
        }
        return ground;
    }

    /**
     * Source CbLand::at: predicts the ground after the crater's scheduled dig
     * for this fragment's landing time, even while the client still sees the
     * pre-detonation terrain. Already-dug columns remain unchanged by min().
     */
    private static int landedGroundY(Minecraft minecraft, EventSyncPayload state,
                                     CrystalBloomDebris.Piece piece, int x, int z) {
        net.minecraft.core.BlockPos pos =
            new net.minecraft.core.BlockPos(x, state.y(), z);
        if (!minecraft.level.hasChunkAt(pos)) return Integer.MIN_VALUE;
        long key = ((long)x << 32) ^ (z & 0xffffffffL);
        int ground = LAND_HEIGHTS.computeIfAbsent(key, ignored -> minecraft.level.getHeight(
            Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z));

        double dx = x + 0.5 - state.targetX();
        double dz = z + 0.5 - state.targetZ();
        double radius = Math.hypot(dx, dz);
        double landingTime = 70.0 + piece.restTime();
        if (radius > 130.0 * 1.07 + 1.0 || 70.1 + radius / 70.0 + 0.06 > landingTime) {
            return ground;
        }

        int floorY = switch (state.dimension()) {
            case "minecraft:overworld" -> -59;
            case "minecraft:the_nether" -> 5;
            default -> 1;
        };
        int bottom = state.y() - floorY;
        int depth = CrystalBloomGeometry.depth(dx, dz, state.shaderSeed(), bottom);
        double blast = 130.0 * (0.93 + 0.14
            * CrystalBloomGeometry.terrainNoise(dx, dz, 50.0, state.shaderSeed() ^ 0x505));
        if (radius < blast || depth > 0) {
            int top = depth >= bottom ? floorY + 1 : state.y() - depth + 1;
            return Math.min(ground, top);
        }
        return ground;
    }

    private static double rotateAxisY(double ax, double ay, double az,
                                      double sx, double sy, double sz, double angle) {
        double cosine = Math.cos(angle), sine = Math.sin(angle);
        double dot = sx * ax + sy * ay + sz * az;
        return ay * cosine + (sz * ax - sx * az) * sine + sy * dot * (1.0 - cosine);
    }

    private static int[] auraRgb(int family) {
        float[] c = familyColor(family);
        return new int[] {
            channel(Math.min(1.0f, c[0] * 1.22f)),
            channel(Math.min(1.0f, c[1] * 1.22f)),
            channel(Math.min(1.0f, c[2] * 1.28f))
        };
    }

    private static float[] familyColor(int family) {
        return switch (family) {
            case 0 -> new float[] {0.58f, 0.32f, 1.0f};
            case 1 -> new float[] {0.92f, 0.32f, 0.92f};
            case 2 -> new float[] {1.0f, 0.5f, 0.75f};
            case 3 -> new float[] {0.8f, 0.86f, 1.0f};
            case 4 -> new float[] {0.3f, 0.8f, 1.0f};
            default -> new float[] {0.32f, 0.38f, 1.0f};
        };
    }


    /**
     * Source-inspired facet lighting for the solid spire meshes.
     * Recreates the original's hue rotation, rising internal pulse, deep absorption,
     * sky/ground reflection and edge catch in vertex colours. This is a geometric
     * approximation; it does not claim to replace the original scene-colour refraction pass.
     */
    private static void writeCrystalMesh(Minecraft minecraft, VertexConsumer out, PoseStack.Pose pose,
                                          CrystalSpireMesh.Mesh mesh, double baseHue, double elapsed,
                                          double localX, double localZ, double height,
                                          double worldX, double worldY, double worldZ,
                                          double cameraX, double cameraY, double cameraZ, double age) {
        double resonance = smoothstep(14.0, 21.6, age);
        double breath = smoothstep(21.68, 21.88, age);
        double pulsePhase = age * 0.5 + 6.5 * Math.max(age - 14.0, 0.0) * resonance * resonance * 0.6;
        double hueTurn = age * 0.02 + resonance * resonance * (age - 14.0) * 0.08;
        double burst = smoothstep(21.4, 22.0, age);
        double wake = 1.0 - breath * 0.9;
        float[] base = hueColor(baseHue + hueTurn);
        float[] white = {1.0f, 0.97f, 1.0f};
        for (int i = 0; i < 3; i++) base[i] = Mth.lerp((float)(burst * 0.7), base[i], white[i]);

        int[] indices = mesh.indices();
        List<CrystalSpireMesh.Vertex> vertices = mesh.vertices();
        double crystalRadius = localRadius(mesh);
        double uvRadius = textureRadius(mesh);
        double uvMinY = meshMinY(mesh);
        double uvMaxY = meshMaxY(mesh);
        for (int tri = 0; tri < indices.length; tri += 3) {
            CrystalSpireMesh.Vertex a = vertices.get(indices[tri]);
            CrystalSpireMesh.Vertex b = vertices.get(indices[tri + 1]);
            CrystalSpireMesh.Vertex c = vertices.get(indices[tri + 2]);

            // Shade each vertex from its own interpolated mesh normal. This removes
            // the old single colour per triangle, so light rolls continuously over
            // the crystal while its intentionally sharp silhouette and facets remain.
            putTextured(out, pose, a, crystalVertexColor(a, base, cameraX, cameraY, cameraZ,
                worldX, worldY, worldZ, height, crystalRadius, age, resonance, wake, burst, baseHue,
                elapsed), uvRadius, uvMinY, uvMaxY);
            putTextured(out, pose, b, crystalVertexColor(b, base, cameraX, cameraY, cameraZ,
                worldX, worldY, worldZ, height, crystalRadius, age, resonance, wake, burst, baseHue,
                elapsed), uvRadius, uvMinY, uvMaxY);
            putTextured(out, pose, c, crystalVertexColor(c, base, cameraX, cameraY, cameraZ,
                worldX, worldY, worldZ, height, crystalRadius, age, resonance, wake, burst, baseHue,
                elapsed), uvRadius, uvMinY, uvMaxY);
            putTextured(out, pose, c, crystalVertexColor(c, base, cameraX, cameraY, cameraZ,
                worldX, worldY, worldZ, height, crystalRadius, age, resonance, wake, burst, baseHue,
                elapsed), uvRadius, uvMinY, uvMaxY);
        }
    }


    /** Per-vertex smooth lighting for the intact crystal surface. */
    private static float[] crystalVertexColor(CrystalSpireMesh.Vertex vertex, float[] base,
                                               double cameraX, double cameraY, double cameraZ,
                                               double worldX, double worldY, double worldZ,
                                               double height, double crystalRadius, double age, double resonance,
                                               double wake, double burst, double baseHue,
                                               double elapsed) {
        double nx = vertex.nx(), ny = vertex.ny(), nz = vertex.nz();
        double vx = cameraX - worldX - vertex.x();
        double vy = cameraY - worldY - vertex.y();
        double vz = cameraZ - worldZ - vertex.z();
        double vl = Math.max(1.0e-6, Math.sqrt(vx*vx + vy*vy + vz*vz));
        vx /= vl; vy /= vl; vz /= vl;
        double ndv = Math.max(0.0, nx*vx + ny*vy + nz*vz);
        double fresnel = 0.045 + 0.955 * Math.pow(1.0 - ndv, 5.0);

        double core = Math.exp(-Math.hypot(vertex.x(), vertex.z())
            / Math.max(1.0, crystalRadius));
        double normalizedY = Mth.clamp((float)(vertex.y() / Math.max(0.01, height)), 0.0f, 1.0f);
        double waveFront = smoothstep(0.0, 2.4, elapsed);
        double waveDistance = Math.abs(normalizedY - waveFront);
        double verticalPulse = (1.0 - smoothstep(0.018, 0.105, waveDistance))
            * smoothstep(0.0, 0.22, elapsed) * (1.0 - smoothstep(2.4, 2.75, elapsed));
        double travelPhase = age * 0.42 + baseHue * 0.31;
        double travelFront = travelPhase - Math.floor(travelPhase);
        double travelDistance = Math.abs(normalizedY - travelFront);
        double risingBand = Math.exp(-Math.pow(travelDistance / 0.052, 2.0));
        double secondFront = travelFront + 0.5;
        if (secondFront >= 1.0) secondFront -= 1.0;
        double secondDistance = Math.abs(normalizedY - secondFront);
        double secondaryBand = Math.exp(-Math.pow(secondDistance / 0.034, 2.0));
        double chargeWave = (risingBand * 0.85 + secondaryBand * 0.42)
            * smoothstep(13.8, 15.2, age) * (0.62 + 0.38 * Math.sin(age * 4.2 + baseHue * 9.0));
        verticalPulse = Math.max(verticalPulse, chargeWave);
        double trailingGlow = (1.0 - smoothstep(waveFront - 0.02, waveFront + 0.34, normalizedY))
            * smoothstep(0.0, 0.18, elapsed);
        double risingTrail = (1.0 - smoothstep(travelFront - 0.26, travelFront + 0.015, normalizedY))
            * smoothstep(13.8, 15.2, age);
        double wakeGlow = (0.12 + 0.34 * trailingGlow + 0.62 * verticalPulse + 0.22 * risingTrail) * wake;
        double lit = (0.12 + 0.9 * core * core + verticalPulse * (0.55 + core))
            * wakeGlow * (1.0 + 1.8 * resonance) + burst * 2.0;
        double pathAbsorb = Math.exp(-Math.max(0.0, height - vertex.y())
            / Math.max(1.0, height * 2.2) * 0.45);
        double skyReflection = 0.08 + 0.18 * smoothstep(-0.12, 0.6, ny);
        double groundReflection = 0.06 * (1.0 - smoothstep(-0.12, 0.02, ny));
        double sunCatch = Math.pow(Math.max(0.0, nx * -0.42 + ny * 0.78 + nz * -0.46), 18.0) * 0.10;
        double edge = fresnel * (0.92 + 2.15 * resonance);
        double innerPulse = 0.5 + 0.5 * Math.sin(age * 2.1 - normalizedY * 8.0 + baseHue * 12.0);
        double emissiveCore = core * core * (0.22 + 0.34 * innerPulse)
            + verticalPulse * (0.55 + 0.45 * innerPulse);
        float[] color = new float[3];
        for (int channel = 0; channel < 3; channel++) {
            double env = skyReflection + groundReflection + sunCatch;
            double crystal = base[channel] * (lit * 1.82 + emissiveCore * 0.48) * pathAbsorb;
            double edgeLight = base[channel] * edge * 1.72;
            double whiteCore = (0.16 + 0.28 * core + 0.28 * verticalPulse + 0.12 * emissiveCore) * wakeGlow;
            color[channel] = (float)Math.min(1.0, env * 0.72 + crystal + edgeLight + whiteCore);
        }
        return color;
    }
    private static void putTextured(VertexConsumer out, PoseStack.Pose pose,
                                     CrystalSpireMesh.Vertex vertex, float[] color,
                                     double radius, double minY, double maxY) {
        double u, v;
        double nx = Math.abs(vertex.nx()), ny = Math.abs(vertex.ny()), nz = Math.abs(vertex.nz());
        double horizontalScale = 0.5 / Math.max(0.5, radius);
        if (ny >= nx && ny >= nz) {
            u = 0.5 + vertex.x() * horizontalScale;
            v = 0.5 + vertex.z() * horizontalScale;
        } else if (nx >= nz) {
            u = 0.5 + vertex.z() * horizontalScale;
            v = (vertex.y() - minY) / Math.max(1.0, maxY - minY);
        } else {
            u = 0.5 + vertex.x() * horizontalScale;
            v = (vertex.y() - minY) / Math.max(1.0, maxY - minY);
        }
        int r = channel(color[0] * vertex.r());
        int g = channel(color[1] * vertex.g());
        int b = channel(color[2] * vertex.b());
        out.addVertex(pose, vertex.x(), vertex.y(), vertex.z())
            .setColor(r, g, b, 242)
            .setUv((float)u, (float)v)
            .setOverlay(OverlayTexture.NO_OVERLAY)
            .setLight(LightTexture.FULL_BRIGHT)
            .setNormal(pose, vertex.nx(), vertex.ny(), vertex.nz());
    }

    private static double textureRadius(CrystalSpireMesh.Mesh mesh) {
        double radius = 0.5;
        for (CrystalSpireMesh.Vertex vertex : mesh.vertices()) {
            radius = Math.max(radius, Math.hypot(vertex.x(), vertex.z()));
        }
        return radius;
    }

    private static double meshMinY(CrystalSpireMesh.Mesh mesh) {
        double min = Double.POSITIVE_INFINITY;
        for (CrystalSpireMesh.Vertex vertex : mesh.vertices()) min = Math.min(min, vertex.y());
        return Double.isFinite(min) ? min : 0.0;
    }

    private static double meshMaxY(CrystalSpireMesh.Mesh mesh) {
        double max = Double.NEGATIVE_INFINITY;
        for (CrystalSpireMesh.Vertex vertex : mesh.vertices()) max = Math.max(max, vertex.y());
        return Double.isFinite(max) ? max : 1.0;
    }

    private static double localRadius(CrystalSpireMesh.Mesh mesh) {
        double max = 1.0;
        for (CrystalSpireMesh.Vertex v : mesh.vertices()) {
            max = Math.max(max, Math.hypot(v.x(), v.z()));
        }
        return max * 0.5;
    }

    private static void writeMesh(VertexConsumer out, PoseStack.Pose pose,
                                  CrystalSpireMesh.Mesh mesh, float[] hue) {
        writeMesh(out, pose, mesh, hue, 1.0f);
    }

    /** Emissive variant used for airborne shards so they retain their crystal colour while falling. */
    private static void writeMesh(VertexConsumer out, PoseStack.Pose pose,
                                  CrystalSpireMesh.Mesh mesh, float[] hue, float emission) {
        int[] indices = mesh.indices();
        var vertices = mesh.vertices();
        double uvRadius = textureRadius(mesh);
        double uvMinY = meshMinY(mesh);
        double uvMaxY = meshMaxY(mesh);
        for (int triangle = 0; triangle < indices.length; triangle += 3) {
            CrystalSpireMesh.Vertex a = vertices.get(indices[triangle]);
            CrystalSpireMesh.Vertex b = vertices.get(indices[triangle + 1]);
            CrystalSpireMesh.Vertex c = vertices.get(indices[triangle + 2]);
            // Directional facet shading from the actual mesh normal; a small emissive floor keeps the crystals vivid.
            float nx = (a.nx() + b.nx() + c.nx()) / 3.0f;
            float ny = (a.ny() + b.ny() + c.ny()) / 3.0f;
            float nz = (a.nz() + b.nz() + c.nz()) / 3.0f;
            float light = Math.max(0.0f, nx * -0.38f + ny * 0.82f + nz * -0.42f);
            float facet = 0.48f + 0.47f * light + 0.025f * ((triangle / 3 * 7) % 4);
            float[] faceColor = {Math.min(1.0f, hue[0] * facet * emission + 0.12f * (emission - 1.0f)), Math.min(1.0f, hue[1] * facet * emission + 0.12f * (emission - 1.0f)), Math.min(1.0f, hue[2] * facet * emission + 0.12f * (emission - 1.0f))};
            putTextured(out, pose, a, faceColor, uvRadius, uvMinY, uvMaxY);
            putTextured(out, pose, b, faceColor, uvRadius, uvMinY, uvMaxY);
            putTextured(out, pose, c, faceColor, uvRadius, uvMinY, uvMaxY);
            // Entity-texture format uses quads; duplicate the final vertex to submit one triangle.
            putTextured(out, pose, c, faceColor, uvRadius, uvMinY, uvMaxY);
        }
    }

    private static void put(VertexConsumer out, PoseStack.Pose pose,
                            CrystalSpireMesh.Vertex vertex, float[] hue, float facet) {
        int r = channel(hue[0] * vertex.r() * facet);
        int g = channel(hue[1] * vertex.g() * facet);
        int b = channel(hue[2] * vertex.b() * facet);
        // Legacy untextured mesh writer; retained for the separate opaque/debug geometry path.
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
