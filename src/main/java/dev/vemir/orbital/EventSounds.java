package dev.vemir.orbital;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class EventSounds {
    public static final DeferredRegister<SoundEvent> SOUNDS =
        DeferredRegister.create(Registries.SOUND_EVENT, OrbitalEvents.MOD_ID);

    public static final DeferredHolder<SoundEvent, SoundEvent> MOTHERSHIP_ARRIVAL = register("mothership_arrival", "mothership/arrival");
    public static final DeferredHolder<SoundEvent, SoundEvent> MOTHERSHIP_CHARGE = register("mothership_charge", "mothership/charge");
    public static final DeferredHolder<SoundEvent, SoundEvent> MOTHERSHIP_FIRE = register("mothership_fire", "mothership/fire");
    public static final DeferredHolder<SoundEvent, SoundEvent> MOTHERSHIP_DEPART = register("mothership_depart", "mothership/depart");
    public static final DeferredHolder<SoundEvent, SoundEvent> MOTHERSHIP_BOOM = register("mothership_boom", "mothership/boom");
    public static final DeferredHolder<SoundEvent, SoundEvent> MOTHERSHIP_HUM = register("mothership_hum", "mothership/hum");
    public static final DeferredHolder<SoundEvent, SoundEvent> MOTHERSHIP_BEAM1 = register("mothership_beam1", "mothership/beam1");
    public static final DeferredHolder<SoundEvent, SoundEvent> MOTHERSHIP_BEAM2 = register("mothership_beam2", "mothership/beam2");
    public static final DeferredHolder<SoundEvent, SoundEvent> MOTHERSHIP_RUMBLE = register("mothership_rumble", "mothership/rumble");
    public static final DeferredHolder<SoundEvent, SoundEvent> MOTHERSHIP_CUTOFF = register("mothership_cutoff", "mothership/cutoff");
    public static final DeferredHolder<SoundEvent, SoundEvent> MOTHERSHIP_SWEEP1 = register("mothership_sweep1", "mothership/sweep1");
    public static final DeferredHolder<SoundEvent, SoundEvent> MOTHERSHIP_SWEEP2 = register("mothership_sweep2", "mothership/sweep2");

    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_APPROACH = register("downfall_approach", "downfall/approach");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_BATTERY = register("downfall_battery", "downfall/battery1");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_BATTERY2 = register("downfall_battery2", "downfall/battery2");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_FALL = register("downfall_fall", "downfall/fall");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_VORTEX = register("downfall_vortex", "downfall/vortex");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_DIVERT = register("downfall_divert", "downfall/divert");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_SPLIT = register("downfall_split", "downfall/split");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_CRASH = register("downfall_crash", "downfall/crash");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_GROAN1 = register("downfall_groan1", "downfall/groan1");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_GROAN2 = register("downfall_groan2", "downfall/groan2");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_RUPTURE = register("downfall_rupture", "downfall/rupture");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_EVAPORATE = register("downfall_evaporate", "downfall/evaporate");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_AFTER = register("downfall_after", "downfall/after");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_HIT1 = register("downfall_hit1", "downfall/hit1");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_HIT2 = register("downfall_hit2", "downfall/hit2");
    public static final DeferredHolder<SoundEvent, SoundEvent> DOWNFALL_HIT3 = register("downfall_hit3", "downfall/hit3");

    public static final DeferredHolder<SoundEvent, SoundEvent> CRYSTAL_WAKE = register("crystal_wake", "crystalbloom/wake");
    public static final DeferredHolder<SoundEvent, SoundEvent> CRYSTAL_PUNCH1 = register("crystal_punch1", "crystalbloom/wake");
    public static final DeferredHolder<SoundEvent, SoundEvent> CRYSTAL_PUNCH2 = register("crystal_punch2", "crystalbloom/bloom");
    public static final DeferredHolder<SoundEvent, SoundEvent> CRYSTAL_PUNCH3 = register("crystal_punch3", "crystalbloom/resonance");
    public static final DeferredHolder<SoundEvent, SoundEvent> CRYSTAL_BLOOM = register("crystal_bloom", "crystalbloom/bloom");
    public static final DeferredHolder<SoundEvent, SoundEvent> CRYSTAL_RESONANCE = register("crystal_resonance", "crystalbloom/resonance");
    public static final DeferredHolder<SoundEvent, SoundEvent> CRYSTAL_SHATTER = register("crystal_shatter", "crystalbloom/shatter");
    public static final DeferredHolder<SoundEvent, SoundEvent> CRYSTAL_TINKLE = register("crystal_tinkle", "crystalbloom/resonance");
    public static final DeferredHolder<SoundEvent, SoundEvent> CRYSTAL_AFTER = register("crystal_after", "crystalbloom/shatter");

    public static final DeferredHolder<SoundEvent, SoundEvent> TSUNAMI_RUPTURE = register("tsunami_rupture", "tsunami/rupture");
    public static final DeferredHolder<SoundEvent, SoundEvent> TSUNAMI_RUMBLE = register("tsunami_rumble", "tsunami/rumble");
    public static final DeferredHolder<SoundEvent, SoundEvent> TSUNAMI_ROAR = register("tsunami_roar", "tsunami/roar_near");
    public static final DeferredHolder<SoundEvent, SoundEvent> TSUNAMI_CRASH = register("tsunami_crash", "tsunami/crash");
    public static final DeferredHolder<SoundEvent, SoundEvent> TSUNAMI_DRAIN = register("tsunami_drain", "tsunami/drain");

    private EventSounds() {}

    private static DeferredHolder<SoundEvent, SoundEvent> register(String id, String soundPath) {
        ResourceLocation location = ResourceLocation.fromNamespaceAndPath(OrbitalEvents.MOD_ID, soundPath);
        return SOUNDS.register(id, () -> SoundEvent.createVariableRangeEvent(location));
    }

    public static void play(ServerLevel level, BlockPos pos,
                            DeferredHolder<SoundEvent, SoundEvent> sound, float volume) {
        if (level.hasChunkAt(pos)) {
            level.playSound(null, pos, sound.get(), SoundSource.MASTER, volume, 1.0F);
        }
    }
}
