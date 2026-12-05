/*
 * Server-particle visualization driven by the source Downfall timeline.
 * Original event source is MIT-licensed; this is not the original GPU ship/meteor mesh.
 */
package dev.vemir.orbital;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;

public final class DownfallEvent {
    private final ServerLevel level;
    private final BlockPos target;
    private final double targetPointX, targetPointY, targetPointZ;
    private final double playerX, playerZ;
    private final double dx, dz, playerDistance;
    private int ageTicks;
    private boolean impactRendered;

    public DownfallEvent(ServerLevel level, BlockPos target, double targetPointX, double targetPointY, double targetPointZ, double playerX, double playerZ) {
        this.level = level;
        this.target = target.immutable();
        this.targetPointX = targetPointX; this.targetPointY = targetPointY; this.targetPointZ = targetPointZ;
        this.playerX = playerX;
        this.playerZ = playerZ;
        double vx = targetPointX - playerX, vz = targetPointZ - playerZ;
        double len = Math.max(1.0, Math.hypot(vx, vz));
        this.dx = vx / len;
        this.dz = vz / len;
        this.playerDistance = len;
    }

    public boolean tick() {
        double t = ageTicks / 20.0;
        if (ageTicks == 1) EventSounds.play(level, target, EventSounds.DOWNFALL_APPROACH, 0.9F);
        if (ageTicks == Math.round(DownfallTimeline.BATTERY_FIRE_START * 20.0)) EventSounds.play(level, target, EventSounds.DOWNFALL_BATTERY, 0.85F);
        if (ageTicks == Math.round(DownfallTimeline.FALL_START * 20.0)) EventSounds.play(level, target, EventSounds.DOWNFALL_FALL, 1.0F);
        if (ageTicks == Math.round(DownfallTimeline.BLACK_HOLE_OPEN * 20.0)) EventSounds.play(level, target, EventSounds.DOWNFALL_VORTEX, 1.0F);
        if (ageTicks % 4 == 0 && t < DownfallTimeline.SHIP_ROCKED) renderShip(t);
        if (ageTicks % 2 == 0 && t >= DownfallTimeline.BATTERY_FIRE_START && t <= DownfallTimeline.METEOR_SPLIT) renderBattery(t);
        if (ageTicks % 2 == 0 && DownfallTimeline.isFalling(t)) renderMeteor(t);
        if (!impactRendered && t >= DownfallTimeline.STERN_IMPACT) renderImpact();
        if (ageTicks % 2 == 0 && DownfallTimeline.blackHoleIsOpen(t)) renderBlackHole(t);
        ageTicks++;
        return t < DownfallTimeline.BLACK_HOLE_OPEN + DownfallTimeline.BLACK_HOLE_LIFE + 1.0;
    }

    private void renderShip(double t) {
        double turn = DownfallTimeline.turnFraction(t);
        double yaw = turn * Math.PI * .42;
        double sideX = -dz * Math.cos(yaw) - dx * Math.sin(yaw);
        double sideZ = dx * Math.cos(yaw) - dz * Math.sin(yaw);
        double rest = DownfallTimeline.sternRestDistance(playerDistance);
        double fall = DownfallTimeline.isFalling(t) ? (t - DownfallTimeline.FALL_START) / (DownfallTimeline.STERN_IMPACT - DownfallTimeline.FALL_START) : 0;
        double cx = targetPointX + dx * (rest + 160 - fall * 160);
        double cz = targetPointZ + dz * (rest + 160 - fall * 160);
        double y = target.getY() + 420 - fall * 350;
        // Hull spine and paired wings form a readable elongated silhouette.
        for (int i = -8; i <= 8; i++) {
            double w = i * 3.0;
            double x = cx + sideX * w, z = cz + sideZ * w;
            if (!level.hasChunkAt(new BlockPos((int)Math.floor(x), target.getY(), (int)Math.floor(z)))) continue;
            EventParticles.send(level, ParticleTypes.END_ROD, x, y + Math.abs(i) * .3, z, 2, .2, .1, .2, 0);
            if (i % 2 == 0) {
                EventParticles.send(level, ParticleTypes.SMOKE, x, y - 2, z, 1, .4, .2, .4, .01);
            }
        }
        for (int wing = -1; wing <= 1; wing += 2) {
            for (int i = 1; i <= 5; i++) {
                EventParticles.send(level, ParticleTypes.SOUL_FIRE_FLAME,
                    cx + sideX * wing * i * 7, y - 1.5, cz + sideZ * wing * i * 7, 2, .3, .2, .3, .005);
            }
        }
    }

    private void renderBattery(double t) {
        double f = (t - DownfallTimeline.BATTERY_FIRE_START) /
            (DownfallTimeline.BATTERY_FIRE_END - DownfallTimeline.BATTERY_FIRE_START);
        for (int i = -3; i <= 3; i++) {
            double x = targetPointX + dx * (120 + f * 180) + dz * i * 5;
            double z = targetPointZ + dz * (120 + f * 180) - dx * i * 5;
            if (!level.hasChunkAt(new BlockPos((int)Math.floor(x), target.getY(), (int)Math.floor(z)))) continue;
            EventParticles.send(level, ParticleTypes.FLAME, x, target.getY() + 65, z, 3, .6, .5, .6, .02);
            EventParticles.send(level, ParticleTypes.ELECTRIC_SPARK, x, target.getY() + 68, z, 2, .4, .4, .4, .03);
        }
    }

    private void renderMeteor(double t) {
        double f = Math.max(0, Math.min(1, (t - DownfallTimeline.FALL_START) /
            (DownfallTimeline.STERN_IMPACT - DownfallTimeline.FALL_START)));
        double distance = DownfallTimeline.METEOR_APPROACH * (1 - f);
        double x = targetPointX + dx * distance;
        double z = targetPointZ + dz * distance;
        double y = target.getY() + 260 + 520 * (1 - f);
        if (!level.hasChunkAt(new BlockPos((int)Math.floor(x), target.getY(), (int)Math.floor(z)))) return;
        EventParticles.send(level, ParticleTypes.FLAME, x, y, z, 18, 2.0, 2.0, 2.0, .12);
        EventParticles.send(level, ParticleTypes.LAVA, x, y - 2, z, 4, .8, .8, .8, .02);
        EventParticles.send(level, ParticleTypes.SMOKE, x, y - 8, z, 14, 2.0, 2.0, 2.0, .04);
    }

    private void renderImpact() {
        impactRendered = true;
        EventParticles.send(level, ParticleTypes.EXPLOSION, targetPointX, targetPointY + 2, targetPointZ,
            8, 5, 2, 5, .04);
        EventParticles.send(level, ParticleTypes.CLOUD, targetPointX, targetPointY + 3, targetPointZ,
            80, 8, 4, 8, .16);
    }

    private void renderBlackHole(double t) {
        double phase = t - DownfallTimeline.BLACK_HOLE_OPEN;
        double radius = 2.0 + Math.sin(phase * .7) * .5;
        double cx = targetPointX + dx * DownfallTimeline.sternRestDistance(playerDistance);
        double cz = targetPointZ + dz * DownfallTimeline.sternRestDistance(playerDistance);
        double cy = targetPointY + 5;
        if (!level.hasChunkAt(new BlockPos((int)Math.floor(cx), target.getY(), (int)Math.floor(cz)))) return;
        for (int i = 0; i < 12; i++) {
            double a = phase * .8 + i * Math.PI / 6;
            EventParticles.send(level, ParticleTypes.PORTAL, cx + Math.cos(a) * radius * 3, cy + Math.sin(a) * radius,
                cz + Math.sin(a) * radius * 3, 2, .1, .1, .1, .02);
        }
        EventParticles.send(level, ParticleTypes.REVERSE_PORTAL, cx, cy, cz, 8, radius, radius, radius, .03);
    }
}
