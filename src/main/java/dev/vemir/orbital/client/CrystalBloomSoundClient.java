package dev.vemir.orbital.client;

import dev.vemir.orbital.network.CrystalBloomSoundPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;

/** Runs sound playback directly through the receiving client's SoundManager. */
public final class CrystalBloomSoundClient {
    private CrystalBloomSoundClient() {}

    public static void play(CrystalBloomSoundPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.execute(() -> {
            if (minecraft.level == null) return;
            SoundEvent sound = BuiltInRegistries.SOUND_EVENT.get(payload.soundId());
            if (sound == null) {
                System.err.println("[Orbital Events] Unknown Crystal Bloom sound: " + payload.soundId());
                return;
            }
            minecraft.level.playLocalSound(
                payload.x(), payload.y(), payload.z(), sound,
                SoundSource.MASTER, payload.volume(), payload.pitch(), false
            );
        });
    }
}
