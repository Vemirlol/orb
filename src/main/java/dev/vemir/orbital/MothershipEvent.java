/*
 * Server-authoritative Mothership timeline and sound cues.
 * All visible hull and beam geometry is rendered client-side from the synced event state.
 */
package dev.vemir.orbital;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

public final class MothershipEvent {
    private final ServerLevel level;
    private final BlockPos target;
    private int ageTicks;

    public MothershipEvent(ServerLevel level, BlockPos target, double targetPointX, double targetPointY,
                           double targetPointZ, double playerX, double playerZ) {
        this.level = level;
        this.target = target.immutable();
    }

    public boolean tick() {
        if (ageTicks == 60) EventSounds.play(level, target, EventSounds.MOTHERSHIP_ARRIVAL, 1.0F);
        if (ageTicks == 120) EventSounds.play(level, target, EventSounds.MOTHERSHIP_CHARGE, 0.9F);
        if (ageTicks == 164) EventSounds.play(level, target, EventSounds.MOTHERSHIP_FIRE, 1.0F);
        if (ageTicks == 460) EventSounds.play(level, target, EventSounds.MOTHERSHIP_DEPART, 0.9F);
        double time = ageTicks / 20.0;
        ageTicks++;
        return time < MothershipTimeline.END;
    }
}
