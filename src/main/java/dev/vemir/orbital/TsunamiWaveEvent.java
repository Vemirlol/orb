/*
 * Tsunami kinematics ported from Orbital Laser (MIT, Copyright (c) 2026 Stink-O).
 * The original event uses a GPU water surface and a separate staged terrain aftermath.
 * This NeoForge class currently ports the moving surface's timing/shape as server particles only.
 */
package dev.vemir.orbital;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;

public final class TsunamiWaveEvent {
    private static final int WIDTH_SAMPLES = 17;
    private static final int TICK_INTERVAL = 2;
    private final ServerLevel level;
    private final BlockPos target;
    private final TsunamiGeometry geometry;
    private int ageTicks;
    private final int roarTick, crashTick, drainTick;

    public TsunamiWaveEvent(ServerLevel level, BlockPos target, double aimX, double aimY, double aimZ, double playerX, double playerY, double playerZ, float seed) {
        this.level = level;
        this.target = target.immutable();
        this.geometry = new TsunamiGeometry(target.getX(), target.getY(), target.getZ(), aimX, aimZ, playerX, playerZ, seed);
        // Keep the source sound cues on the original strike clock: the near roar is
        // four seconds before the crest reaches the player's eyes; the crash is heard
        // after the sound's travel time from the target; drainage follows immersion.
        double eyeImpact = geometry.playerEyeImpactTime(playerY);
        double nearCue = Double.isFinite(eyeImpact) ? eyeImpact : geometry.playerArrival();
        double targetCue = TsunamiGeometry.TARGET_TIME
            + TsunamiGeometry.tau(geometry.getPlayerDistance())
            + geometry.getPlayerDistance() / 343.0;
        this.roarTick = Double.isFinite(eyeImpact)
            ? Math.max(0, (int)Math.round((nearCue - 4.0) * 20.0)) : -1;
        this.crashTick = Math.max(0, (int)Math.round((targetCue - 0.06) * 20.0));
        this.drainTick = Double.isFinite(eyeImpact)
            ? Math.max(0, (int)Math.round((eyeImpact + 9.0) * 20.0)) : -1;
    }

    /** @return true while the 42-second wave timeline is active. */
    public boolean tick() {
        if (ageTicks == 0) EventSounds.play(level, target, EventSounds.TSUNAMI_RUPTURE, 1.0F);
        if (ageTicks == 30) EventSounds.play(level, target, EventSounds.TSUNAMI_RUMBLE, 1.0F);
        if (roarTick >= 0 && ageTicks == roarTick) EventSounds.play(level, target, EventSounds.TSUNAMI_ROAR, 0.9F);
        if (ageTicks == crashTick) EventSounds.play(level, target, EventSounds.TSUNAMI_CRASH, 1.0F);
        if (drainTick >= 0 && ageTicks == drainTick) EventSounds.play(level, target, EventSounds.TSUNAMI_DRAIN, 0.9F);
        if (ageTicks % TICK_INTERVAL == 0) renderFront(ageTicks / 20.0);
        ageTicks++;
        return ageTicks <= Math.ceil(TsunamiGeometry.LENGTH * 20.0);
    }

    private void renderFront(double time) {
        double s = TsunamiGeometry.front(time);
        for (int i = 0; i < WIDTH_SAMPLES; i++) {
            double u = -TsunamiGeometry.HALF_WIDTH
                + (2.0 * TsunamiGeometry.HALF_WIDTH * i / (WIDTH_SAMPLES - 1));
            double height = geometry.surfaceLevel(s, u, time);
            if (Double.isNaN(height) || height <= 0.5) continue;

            double x = geometry.worldX(s, u);
            double z = geometry.worldZ(s, u);
            int bx = (int) Math.floor(x);
            int bz = (int) Math.floor(z);
            int by = Math.min(level.getMaxBuildHeight() - 1,
                Math.max(level.getMinBuildHeight(), (int) Math.floor(geometry.targetY() + height)));
            BlockPos sample = new BlockPos(bx, by, bz);
            // Never load terrain just to draw the wave.
            if (!level.hasChunkAt(sample)) continue;

            EventParticles.send(level, ParticleTypes.SPLASH, x, by, z, 5, 4.0, 2.0, 4.0, 0.18);
            EventParticles.send(level, ParticleTypes.CLOUD, x, by - 2.0, z, 2, 3.0, 1.0, 3.0, 0.04);
        }
    }
}
