/*
 * Server-particle visualization driven by the source Mothership timeline.
 * Original event source is MIT-licensed; this is a NeoForge rendering port, not the original GPU mesh.
 */
package dev.vemir.orbital;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;

public final class MothershipEvent {
    private final ServerLevel level;
    private final BlockPos target;
    private final double targetPointX, targetPointZ;
    private final double playerX, playerZ;
    private final double[] axis;
    private int ageTicks;

    public MothershipEvent(ServerLevel level, BlockPos target, double targetPointX, double targetPointY, double targetPointZ, double playerX, double playerZ) {
        this.level = level;
        this.target = target.immutable();
        this.targetPointX = targetPointX; this.targetPointZ = targetPointZ;
        this.playerX = playerX;
        this.playerZ = playerZ;
        this.axis = MothershipTimeline.beamAxis(targetPointX, targetPointZ, playerX, playerZ);
    }

    public boolean tick() {
        double t = ageTicks / 20.0;
        if (ageTicks == 60) EventSounds.play(level, target, EventSounds.MOTHERSHIP_ARRIVAL, 1.0F);
        if (ageTicks == 120) EventSounds.play(level, target, EventSounds.MOTHERSHIP_CHARGE, 0.9F);
        if (ageTicks == 164) EventSounds.play(level, target, EventSounds.MOTHERSHIP_FIRE, 1.0F);
        if (ageTicks == 460) EventSounds.play(level, target, EventSounds.MOTHERSHIP_DEPART, 0.9F);
        if (ageTicks % 3 == 0 && t >= MothershipTimeline.ARRIVAL && t <= MothershipTimeline.END) {
            renderShip(t);
        }
        if (ageTicks % 2 == 0 && t >= MothershipTimeline.BEAM_HIT && t <= MothershipTimeline.BEAM_CUTOFF) {
            renderBeam(t);
        }
        if (ageTicks % 4 == 0 && t >= MothershipTimeline.SWEEP_START && t <= MothershipTimeline.SWEEP_END) {
            renderSweep(t);
        }
        ageTicks++;
        return t < MothershipTimeline.END;
    }

    private void renderShip(double t) {
        double progress = smooth((t - MothershipTimeline.ARRIVAL) / 2.0);
        double departure = smooth((t - MothershipTimeline.DEPARTURE)
            / (MothershipTimeline.END - MothershipTimeline.DEPARTURE));
        double lift = (1.0 - progress) * 90.0 + departure * 180.0;
        double cx = targetPointX - axis[0] * 24.0 + axis[0] * departure * 180.0;
        double cz = targetPointZ - axis[1] * 24.0 + axis[1] * departure * 180.0;
        double px = -axis[1], pz = axis[0];
        double y = target.getY() + MothershipTimeline.SHIP_HEIGHT + lift;
        // Layered, source-inspired hull silhouette: central spine, two wings and engine line.
        for (int i = -8; i <= 8; i++) {
            double w = i * 2.2;
            for (int j = -2; j <= 2; j += 2) {
                double x = cx + px * w + axis[0] * j * 2.0;
                double z = cz + pz * w + axis[1] * j * 2.0;
                if (!level.hasChunkAt(new BlockPos((int)Math.floor(x), target.getY(), (int)Math.floor(z)))) continue;
                EventParticles.send(level, ParticleTypes.END_ROD, x, y + Math.abs(i) * 0.22, z, 1, .15, .08, .15, 0);
            }
        }
        for (int side : new int[]{-1, 1}) {
            for (int i = 0; i < 7; i++) {
                double w = side * (18 + i * 2.5);
                double x = cx + px * w;
                double z = cz + pz * w;
                if (!level.hasChunkAt(new BlockPos((int)Math.floor(x), target.getY(), (int)Math.floor(z)))) continue;
                EventParticles.send(level, ParticleTypes.SOUL_FIRE_FLAME, x, y - 1.5, z, 2, .3, .1, .3, .005);
            }
        }
    }

    private void renderBeam(double t) {
        double fraction = MothershipTimeline.sweepFraction(t);
        double distance = t < MothershipTimeline.SWEEP_START ? 0.0 : fraction * MothershipTimeline.TRENCH_LENGTH;
        double endX = targetPointX + axis[0] * distance;
        double endZ = targetPointZ + axis[1] * distance;
        int samples = Math.max(1, (int)Math.ceil(distance / 3.0));
        for (int i = 0; i <= samples; i++) {
            double f = (double)i / samples;
            double x = targetPointX + (endX - targetPointX) * f;
            double z = targetPointZ + (endZ - targetPointZ) * f;
            if (!level.hasChunkAt(new BlockPos((int)Math.floor(x), target.getY(), (int)Math.floor(z)))) continue;
            EventParticles.send(level, ParticleTypes.FLAME, x, target.getY() + .3, z, 2, .8, .15, .8, .01);
            EventParticles.send(level, ParticleTypes.ELECTRIC_SPARK, x, target.getY() + 1.0, z, 1, .4, .2, .4, .02);
        }
    }

    private void renderSweep(double t) {
        double[] point = MothershipTimeline.beamPoint(targetPointX, targetPointZ, playerX, playerZ, t);
        for (int y = 0; y < 9; y += 2) {
            EventParticles.send(level, ParticleTypes.SOUL_FIRE_FLAME, point[0], target.getY() + y, point[1],
                5, 1.4, .7, 1.4, .025);
        }
    }

    private static double smooth(double x) {
        double v = Math.max(0, Math.min(1, x));
        return v * v * (3 - 2 * v);
    }
}
