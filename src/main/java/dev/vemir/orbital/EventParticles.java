package dev.vemir.orbital;

import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * Delivers event particles to every player in the event dimension.
 * The force flag prevents the normal short-range particle packet culling.
 */
public final class EventParticles {
    private EventParticles() {}

    public static <T extends ParticleOptions> void send(
            ServerLevel level, T particle,
            double x, double y, double z, int count,
            double offsetX, double offsetY, double offsetZ, double speed) {
        for (ServerPlayer player : level.players()) {
            level.sendParticles(player, particle, true, x, y, z, count,
                offsetX, offsetY, offsetZ, speed);
        }
    }
}
