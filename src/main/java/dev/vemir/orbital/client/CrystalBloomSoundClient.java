package dev.vemir.orbital.client;

import dev.vemir.orbital.network.CrystalBloomSoundPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;

/** Starts Crystal Bloom cues directly in the receiving client's SoundManager. */
public final class CrystalBloomSoundClient {
    private CrystalBloomSoundClient() {}

    public static void play(CrystalBloomSoundPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.execute(() -> {
            if (minecraft.level == null) {
                System.err.println("[Orbital Events] Crystal Bloom sound arrived without a client level: " + payload.soundId());
                return;
            }
            SoundEvent sound = BuiltInRegistries.SOUND_EVENT.get(payload.soundId());
            if (sound == null) {
                System.err.println("[Orbital Events] Unknown Crystal Bloom sound: " + payload.soundId());
                return;
            }
            SimpleSoundInstance instance = new SimpleSoundInstance(
                sound, SoundSource.MASTER, payload.volume(), payload.pitch(),
                RandomSource.create(), payload.x(), payload.y(), payload.z()
            );
            minecraft.getSoundManager().play(instance);
            System.out.println("[Orbital Events] Playing Crystal Bloom cue " + payload.soundId()
                + " at " + payload.x() + ", " + payload.y() + ", " + payload.z());
        });
    }
}
