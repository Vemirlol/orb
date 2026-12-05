/*
 * Crystal Bloom placement/timing port from Orbital Laser (MIT, Copyright (c) 2026 Stink-O).
 * Original source: mod/src/strike/crystal.rs. Owns the server timeline, sounds and current block aftermath;
 * the client renderer owns the live 3D spires.
 */
package dev.vemir.orbital;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;

import java.util.List;

public final class CrystalBloomEvent {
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
        if (!shattered && time >= DETONATION) shatter();
        ageTicks++;
        return ageTicks < 60 * 20;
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
