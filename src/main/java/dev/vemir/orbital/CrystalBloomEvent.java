/*
 * Crystal Bloom placement/timing port from Orbital Laser (MIT, Copyright (c) 2026 Stink-O).
 * Original source: mod/src/strike/crystal.rs. This is a particle/block stand-in, not the original 3D mesh/shatter.
 */
package dev.vemir.orbital;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;

import java.util.List;

public final class CrystalBloomEvent {
    private static final double RESONANCE_START = 14.0;
    private static final double DETONATION = 22.0;
    private final ServerLevel level;
    private final BlockPos target;
    private final List<CrystalBloomGeometry.Spire> spires;
    private final double targetX, targetY, targetZ;
    private int ageTicks;
    private boolean shattered;

    public CrystalBloomEvent(ServerLevel level, BlockPos target, double targetX, double targetY, double targetZ, int seed) {
        this.level = level;
        this.target = target.immutable();
        this.targetX = targetX; this.targetY = targetY; this.targetZ = targetZ;
        this.spires = CrystalBloomGeometry.layout(seed);
    }

    /** @return true while the event is active. */
    public boolean tick() {
        double time = ageTicks / 20.0;
        if (ageTicks == 70) EventSounds.play(level, target, EventSounds.CRYSTAL_WAKE, 0.9F);
        if (ageTicks == 152) EventSounds.play(level, target, EventSounds.CRYSTAL_BLOOM, 1.0F);
        if (ageTicks == 280) EventSounds.play(level, target, EventSounds.CRYSTAL_RESONANCE, 0.9F);
        if (ageTicks == 440) EventSounds.play(level, target, EventSounds.CRYSTAL_SHATTER, 1.0F);
        if (ageTicks % 4 == 0 && time < DETONATION) renderSpires(time);
        if (!shattered && time >= DETONATION) shatter();
        ageTicks++;
        return ageTicks <= 24 * 20;
    }

    private void renderSpires(double time) {
        for (CrystalBloomGeometry.Spire spire : spires) {
            double local = time - spire.startsAt();
            if (local < 0.0 || local > DETONATION - spire.startsAt()) continue;
            double grow = smooth(local / 1.4);
            double x = targetX + spire.x();
            double z = targetZ + spire.z();
            if (!level.hasChunkAt(new BlockPos((int)Math.floor(x), target.getY(), (int)Math.floor(z)))) continue;
            double maxHeight = Math.min(spire.height(), level.getMaxBuildHeight() - target.getY() - 4.0);
            if (maxHeight <= 0.0) continue;
            double h = maxHeight * grow;
            for (double fraction : new double[] {0.35, 0.7, 1.0}) {
                double y = targetY + h * fraction;
                EventParticles.send(level, ParticleTypes.END_ROD, x, y, z, 1, 0.35, 0.8, 0.35, 0.015);
            }
            if (time >= RESONANCE_START && time < DETONATION) {
                EventParticles.send(level, ParticleTypes.ELECTRIC_SPARK, x, targetY + h,
                    z, 2, 1.0, 1.0, 1.0, 0.04);
            }
        }
    }

    private void shatter() {
        shattered = true;
        EventParticles.send(level, ParticleTypes.EXPLOSION, targetX, targetY + 3.0,
            targetZ, 12, 5.0, 3.0, 5.0, 0.08);
        EventParticles.send(level, ParticleTypes.END_ROD, targetX, targetY + 6.0,
            targetZ, 180, 12.0, 8.0, 12.0, 0.16);

        // Small inert remnants only. No crater excavation and no replacement of existing terrain or block entities.
        for (CrystalBloomGeometry.Spire spire : spires) {
            int x = (int) Math.floor(targetX + spire.x());
            int z = (int) Math.floor(targetZ + spire.z());
            BlockPos base = new BlockPos(x, (int) Math.floor(targetY), z);
            if (!level.hasChunkAt(base)) continue;
            int stumpHeight = 1 + (int) Math.round(Math.min(2.0, spire.height() / 110.0));
            for (int y = 1; y <= stumpHeight; y++) {
                BlockPos at = base.above(y);
                if (!level.hasChunkAt(at)) break;
                if (!level.getBlockState(at).isAir() && !level.getBlockState(at).canBeReplaced()) break;
                level.setBlock(at, y == stumpHeight ? Blocks.AMETHYST_BLOCK.defaultBlockState()
                    : Blocks.CALCITE.defaultBlockState(), 3);
            }
        }
    }

    private static double smooth(double x) {
        double t = Math.max(0.0, Math.min(1.0, x));
        return t * t * (3.0 - 2.0 * t);
    }
}
