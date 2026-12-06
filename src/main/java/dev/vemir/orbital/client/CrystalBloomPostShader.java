package dev.vemir.orbital.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.vemir.orbital.client.geometry.CrystalBloomShaderData;
import dev.vemir.orbital.network.EventSyncPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL43;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Runtime adapter for the original Crystal Bloom WGSL post pass.
 *
 * The WGSL source remains untouched. Naga emits GLSL 430 from the source plus
 * horizon_minecraft_post.wgsl, which adapts Minecraft's conventional depth
 * buffer to the reversed-depth convention expected by Orbital Laser.
 */
final class CrystalBloomPostShader {
    private static final ResourceLocation VERTEX = ResourceLocation.fromNamespaceAndPath(
        "orbital_events", "shaders/runtime/crystalbloom.vert");
    private static final ResourceLocation FRAGMENT = ResourceLocation.fromNamespaceAndPath(
        "orbital_events", "shaders/runtime/crystalbloom.frag");
    private static final ResourceLocation COMPAT_VERTEX = ResourceLocation.fromNamespaceAndPath(
        "orbital_events", "shaders/runtime/crystalbloom_compat.vert");
    private static final ResourceLocation COMPAT_FRAGMENT = ResourceLocation.fromNamespaceAndPath(
        "orbital_events", "shaders/runtime/crystalbloom_compat.frag");
    private static final int FRAME_BYTES = 592;

    private static int program;
    private static int vertexArray;
    private static int frameBuffer;
    private static int dataBuffer;
    private static int dataTexture;
    private static int sceneCopyTexture;
    private static int sceneCopyFramebuffer;
    private static int linearSampler;
    private static int nearestSampler;
    private static int textureWidth = -1;
    private static int textureHeight = -1;
    private static int dataSeed = Integer.MIN_VALUE;
    private static int[] shaderData;
    private static int frameNumber;
    private static boolean failed;
    private static boolean unsupportedLogged;
    private static boolean activeLogged;

    private CrystalBloomPostShader() {}

    static boolean render(RenderLevelStageEvent event, Minecraft minecraft,
                          EventSyncPayload state, double age) {
        if (failed) return false;
        RenderSystem.assertOnRenderThread();
        boolean compatibility = !GL.getCapabilities().OpenGL43;
        try {
            ensureProgram(minecraft, compatibility);
            ensureBuffers(compatibility);
            ensureShaderData(state.shaderSeed(), compatibility);

            RenderTarget main = minecraft.getMainRenderTarget();
            int width = main.width;
            int height = main.height;
            if (width <= 0 || height <= 0 || main.getDepthTextureId() <= 0) {
                if (!unsupportedLogged) {
                    unsupportedLogged = true;
                    System.err.println("[Orbital Events] Crystal Bloom post pass skipped: main render target has no usable depth texture (" + width + "x" + height + ").");
                }
                return false;
            }
            ensureSceneCopy(width, height);

            // Snapshot the already-rendered world colour. The source shader uses
            // top-left UVs; flip the copied GL framebuffer so its samples retain
            // that convention while the live depth is flipped in depth_at().
            main.bindRead();
            try {
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, sceneCopyFramebuffer);
                GL30.glBlitFramebuffer(0, 0, width, height, 0, height, width, 0,
                    GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
            } finally {
                main.bindWrite(true);
            }

            uploadFrame(minecraft, event, state, age, width, height);
            GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 4, frameBuffer);
            if (!compatibility) {
                GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 5, dataBuffer);
            }

            int oldProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            int oldVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            int oldActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            GL13.glActiveTexture(GL13.GL_TEXTURE2);
            int oldTexture2DUnit2 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            int oldTexture1DUnit2 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_1D);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            int oldTexture0 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            int oldSampler0 = GL.getCapabilities().OpenGL33 ? GL11.glGetInteger(GL33.GL_SAMPLER_BINDING) : 0;
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            int oldTexture1 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            int oldSampler1 = GL.getCapabilities().OpenGL33 ? GL11.glGetInteger(GL33.GL_SAMPLER_BINDING) : 0;
            GL13.glActiveTexture(oldActiveTexture);
            boolean depthEnabled = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
            boolean blendEnabled = GL11.glIsEnabled(GL11.GL_BLEND);
            boolean cullEnabled = GL11.glIsEnabled(GL11.GL_CULL_FACE);
            boolean scissorEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
            boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);

            GL11.glViewport(0, 0, width, height);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL20.glUseProgram(program);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, sceneCopyTexture);
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, main.getDepthTextureId());
            if (linearSampler != 0) GL33.glBindSampler(0, linearSampler);
            else {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, sceneCopyTexture);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            }
            if (nearestSampler != 0) GL33.glBindSampler(1, nearestSampler);
            else {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, main.getDepthTextureId());
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            }
            if (compatibility) {
                GL13.glActiveTexture(GL13.GL_TEXTURE2);
                GL11.glBindTexture(GL11.GL_TEXTURE_1D, dataTexture);
            }
            GL13.glActiveTexture(oldActiveTexture);

            GL30.glBindVertexArray(vertexArray);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, oldTexture0);
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, oldTexture1);
            if (linearSampler != 0) GL33.glBindSampler(0, oldSampler0);
            if (nearestSampler != 0) GL33.glBindSampler(1, oldSampler1);
            GL13.glActiveTexture(GL13.GL_TEXTURE2);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, oldTexture2DUnit2);
            GL11.glBindTexture(GL11.GL_TEXTURE_1D, oldTexture1DUnit2);
            GL20.glUseProgram(oldProgram);
            GL30.glBindVertexArray(oldVao);
            GL11.glViewport(0, 0, width, height);
            GL11.glDepthMask(depthMask);
            if (depthEnabled) GL11.glEnable(GL11.GL_DEPTH_TEST); else GL11.glDisable(GL11.GL_DEPTH_TEST);
            if (blendEnabled) GL11.glEnable(GL11.GL_BLEND); else GL11.glDisable(GL11.GL_BLEND);
            if (cullEnabled) GL11.glEnable(GL11.GL_CULL_FACE); else GL11.glDisable(GL11.GL_CULL_FACE);
            if (scissorEnabled) GL11.glEnable(GL11.GL_SCISSOR_TEST); else GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL13.glActiveTexture(oldActiveTexture);
            frameNumber++;
            if (!activeLogged) {
                activeLogged = true;
                System.out.println("[Orbital Events] Original Crystal Bloom post pass is active (" + width + "x" + height + ", OpenGL 4.3=" + !compatibility + ").");
            }
            return true;
        } catch (Throwable error) {
            failed = true;
            System.err.println("[Orbital Events] Original Crystal Bloom post shader disabled after initialization/render error:");
            error.printStackTrace();
            return false;
        }
    }

    private static void ensureProgram(Minecraft minecraft, boolean compatibility) throws IOException {
        if (program != 0) return;
        String vertexSource = read(minecraft, compatibility ? COMPAT_VERTEX : VERTEX);
        String fragmentSource = read(minecraft, compatibility ? COMPAT_FRAGMENT : FRAGMENT);
        int vs = compile(GL20.GL_VERTEX_SHADER, vertexSource);
        int fs = compile(GL20.GL_FRAGMENT_SHADER, fragmentSource);
        int linked = GL20.glCreateProgram();
        GL20.glAttachShader(linked, vs);
        GL20.glAttachShader(linked, fs);
        GL20.glLinkProgram(linked);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(linked, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(linked);
            GL20.glDeleteProgram(linked);
            throw new IllegalStateException("Crystal Bloom GLSL link failed: " + log);
        }

        int colorSampler = GL20.glGetUniformLocation(linked, "_group_0_binding_0_fs");
        int depthSampler = GL20.glGetUniformLocation(linked, "_group_0_binding_1_fs");
        if (colorSampler < 0 || depthSampler < 0) {
            GL20.glDeleteProgram(linked);
            throw new IllegalStateException("Naga GLSL texture bindings were not found");
        }
        GL20.glUseProgram(linked);
        GL20.glUniform1i(colorSampler, 0);
        GL20.glUniform1i(depthSampler, 1);
        GL20.glUseProgram(0);

        int frameBlockIndex = GL31.glGetUniformBlockIndex(linked, "Frame_block_0Fragment");
        if (frameBlockIndex == GL31.GL_INVALID_INDEX) {
            GL20.glDeleteProgram(linked);
            throw new IllegalStateException("Crystal Bloom Frame uniform block was not found");
        }
        GL31.glUniformBlockBinding(linked, frameBlockIndex, 4);

        if (compatibility) {
            int dataSampler = GL20.glGetUniformLocation(linked, "_group_0_binding_5_fs");
            if (dataSampler < 0) {
                GL20.glDeleteProgram(linked);
                throw new IllegalStateException("Crystal Bloom compatibility data texture was not found");
            }
            GL20.glUseProgram(linked);
            GL20.glUniform1i(dataSampler, 2);
            GL20.glUseProgram(0);
        } else {
            int dataBlockIndex = GL43.glGetProgramResourceIndex(linked, GL43.GL_SHADER_STORAGE_BLOCK,
                "type_7_block_1Fragment");
            if (dataBlockIndex == GL31.GL_INVALID_INDEX) {
                GL20.glDeleteProgram(linked);
                throw new IllegalStateException("Crystal Bloom shader data storage block was not found");
            }
            GL43.glShaderStorageBlockBinding(linked, dataBlockIndex, 5);
        }

        program = linked;
    }

    private static String read(Minecraft minecraft, ResourceLocation location) throws IOException {
        var resource = minecraft.getResourceManager().getResource(location)
            .orElseThrow(() -> new IOException("Missing shader resource " + location));
        try (var stream = resource.open()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static int compile(int type, String source) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("Crystal Bloom GLSL compile failed: " + log);
        }
        return shader;
    }

    private static void ensureBuffers(boolean compatibility) {
        if (frameBuffer != 0) return;
        frameBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, frameBuffer);
        GL15.glBufferData(GL31.GL_UNIFORM_BUFFER, FRAME_BYTES, GL15.GL_DYNAMIC_DRAW);
        if (!compatibility) dataBuffer = GL15.glGenBuffers();
        vertexArray = GL30.glGenVertexArrays();
        if (GL.getCapabilities().OpenGL33) {
            linearSampler = GL33.glGenSamplers();
            nearestSampler = GL33.glGenSamplers();
            GL33.glSamplerParameteri(linearSampler, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL33.glSamplerParameteri(linearSampler, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL33.glSamplerParameteri(linearSampler, GL11.GL_TEXTURE_WRAP_S, GL12Compat.CLAMP_TO_EDGE);
            GL33.glSamplerParameteri(linearSampler, GL11.GL_TEXTURE_WRAP_T, GL12Compat.CLAMP_TO_EDGE);
            GL33.glSamplerParameteri(nearestSampler, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL33.glSamplerParameteri(nearestSampler, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL33.glSamplerParameteri(nearestSampler, GL11.GL_TEXTURE_WRAP_S, GL12Compat.CLAMP_TO_EDGE);
            GL33.glSamplerParameteri(nearestSampler, GL11.GL_TEXTURE_WRAP_T, GL12Compat.CLAMP_TO_EDGE);
        }
        GL30.glBindVertexArray(vertexArray);
        GL30.glBindVertexArray(0);
    }

    private static void ensureShaderData(int seed, boolean compatibility) {
        if (dataSeed == seed && (compatibility ? dataTexture != 0 : dataBuffer != 0)) return;
        shaderData = CrystalBloomShaderData.build(seed);
        IntBuffer data = BufferUtils.createIntBuffer(shaderData.length);
        data.put(shaderData).flip();
        if (compatibility) {
            if (dataTexture == 0) dataTexture = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_1D, dataTexture);
            GL11.glTexParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_WRAP_S, GL12Compat.CLAMP_TO_EDGE);
            GL11.glTexImage1D(GL11.GL_TEXTURE_1D, 0, GL30.GL_R32UI, shaderData.length, 0,
                GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT, data);
        } else {
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, dataBuffer);
            GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, data, GL15.GL_STATIC_DRAW);
        }
        dataSeed = seed;
    }

    private static void ensureSceneCopy(int width, int height) {
        if (sceneCopyTexture == 0) sceneCopyTexture = GL11.glGenTextures();
        if (sceneCopyFramebuffer == 0) sceneCopyFramebuffer = GL30.glGenFramebuffers();
        int oldActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int oldBinding = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int oldDrawFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, sceneCopyTexture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12Compat.CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12Compat.CLAMP_TO_EDGE);
        if (textureWidth != width || textureHeight != height) {
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8,
                width, height, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer)null);
            textureWidth = width;
            textureHeight = height;
        }
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, sceneCopyFramebuffer);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
            GL11.GL_TEXTURE_2D, sceneCopyTexture, 0);
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, oldDrawFramebuffer);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, oldBinding);
        GL13.glActiveTexture(oldActive);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("Crystal Bloom scene-copy framebuffer incomplete: 0x"
                + Integer.toHexString(status));
        }
    }

    private static void uploadFrame(Minecraft minecraft, RenderLevelStageEvent event,
                                    EventSyncPayload state, double age, int width, int height) {
        var camera = event.getCamera().getPosition();
        // RenderLevelStageEvent's model-view matrix includes the camera translation.
        // Orbital Laser's post shader expects a rotation-only view matrix: all world
        // positions are already made camera-relative with target - camera_position.
        // Keeping the translation here subtracts the camera twice and makes the
        // ray-marched 3D event follow/overlap the player instead of staying in the world.
        Matrix4f view = new Matrix4f(event.getModelViewMatrix());
        view.m30(0.0F).m31(0.0F).m32(0.0F);
        Matrix4f projection = new Matrix4f(event.getProjectionMatrix());
        Matrix4f inverseView = new Matrix4f(view).invert();
        Matrix4f inverseProjection = new Matrix4f(projection).invert();

        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        float day = (float)(((minecraft.level.getDayTime() % 24000L) + partial) / 24000.0);
        double sunAngle = minecraft.level.getSunAngle(partial);
        Vec3 sky = minecraft.level.getSkyColor(camera, partial);
        float[] fog = RenderSystem.getShaderFogColor();

        ByteBuffer frame = BufferUtils.createByteBuffer(FRAME_BYTES).order(ByteOrder.nativeOrder());
        putMatrix(frame, view);
        putMatrix(frame, projection);
        putMatrix(frame, inverseView);
        putMatrix(frame, inverseProjection);
        put4(frame, camera.x, camera.y, camera.z, 1.0);
        put4(frame, width, height, 1.0 / width, 1.0 / height);
        put4(frame, minecraft.level.getGameTime() / 20.0, frameNumber, day, partial);
        put4(frame, 0.0, Math.cos(sunAngle), -Math.sin(sunAngle), sunAngle);
        put4(frame, sky.x, sky.y, sky.z, 1.0);
        put4(frame, fog[0], fog[1], fog[2], fog[3]);
        double renderDistance = minecraft.gameRenderer.getRenderDistance();
        double far = Math.max(128.0, minecraft.gameRenderer.getDepthFar());
        double projectionY = Math.abs(projection.m11());
        double fovRadians = projectionY > 1.0e-6
            ? 2.0 * Math.atan(1.0 / projectionY)
            : Math.toRadians(minecraft.options.fov().get());
        put4(frame, 0.05, far, renderDistance, fovRadians);
        // The original pass receives whole elapsed ticks here and adds frame.time.w * 0.05 itself.
        // `age` already includes the partial tick for the mesh fallback, so passing it here double-counts it.
        double wholeTickAge = (minecraft.level.getGameTime() - state.startGameTime()) / 20.0;
        put4(frame, state.targetX(), state.targetY(), state.targetZ(), wholeTickAge);
        // Original lib.rs sends the hit block centre here, not the precise ray-hit point.
        // Original strike::wing_angle(target, player-at-fire), retained in the synced event state.
        double wingAngle = Math.atan2(state.playerZ() - state.targetZ(), state.playerX() - state.targetX());
        put4(frame, state.x() + 0.5, state.z() + 0.5, wingAngle, 7.0);
        put4(frame, state.shaderSeed(), 1.0, 0.0, state.y());
        // Original render.set-params[14]: 0 while terrain is enabled; this is
        // the time of the latest landed piece, not the strike clock. The native
        // event keeps terrain enabled, so leave it at zero.
        put4(frame, 0.0, 0.0, 0.0, 0.0);
        put4(frame, camera.x - (double)(float)camera.x,
            camera.y - (double)(float)camera.y, camera.z - (double)(float)camera.z, 0.0);
        putMatrix(frame, view);
        putMatrix(frame, projection);
        put4(frame, camera.x, camera.y, camera.z, 0.0);
        frame.flip();

        GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, frameBuffer);
        GL15.glBufferSubData(GL31.GL_UNIFORM_BUFFER, 0, frame);
    }

    private static void putMatrix(ByteBuffer out, Matrix4f matrix) {
        float[] values = new float[16];
        matrix.get(values);
        for (float value : values) out.putFloat(value);
    }

    private static void put4(ByteBuffer out, double x, double y, double z, double w) {
        out.putFloat((float)x).putFloat((float)y).putFloat((float)z).putFloat((float)w);
    }

    static void destroy() {
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall(CrystalBloomPostShader::destroy);
            return;
        }
        if (program != 0) GL20.glDeleteProgram(program);
        if (vertexArray != 0) GL30.glDeleteVertexArrays(vertexArray);
        if (frameBuffer != 0) GL15.glDeleteBuffers(frameBuffer);
        if (dataBuffer != 0) GL15.glDeleteBuffers(dataBuffer);
        if (sceneCopyTexture != 0) GL11.glDeleteTextures(sceneCopyTexture);
        if (sceneCopyFramebuffer != 0) GL30.glDeleteFramebuffers(sceneCopyFramebuffer);
        if (linearSampler != 0) GL33.glDeleteSamplers(linearSampler);
        if (nearestSampler != 0) GL33.glDeleteSamplers(nearestSampler);
        if (dataTexture != 0) GL11.glDeleteTextures(dataTexture);
        program = vertexArray = frameBuffer = dataBuffer = sceneCopyTexture = sceneCopyFramebuffer = 0;
        dataTexture = 0;
        linearSampler = nearestSampler = 0;
        textureWidth = textureHeight = -1;
        dataSeed = Integer.MIN_VALUE;
        shaderData = null;
        frameNumber = 0;
        failed = false;
        unsupportedLogged = false;
    }

    private static final class GL12Compat {
        static final int CLAMP_TO_EDGE = 0x812F;
    }
}
