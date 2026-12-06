package dev.vemir.orbital.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Explicit client-local playback for Crystal Bloom cues. */
public record CrystalBloomSoundPayload(ResourceLocation soundId,
                                       double x, double y, double z,
                                       float volume, float pitch,
                                       boolean positional) implements CustomPacketPayload {
    public static final Type<CrystalBloomSoundPayload> TYPE = new Type<>(
        ResourceLocation.fromNamespaceAndPath("orbital_events", "crystal_bloom_sound")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, CrystalBloomSoundPayload> STREAM_CODEC =
        StreamCodec.of(
            (buf, value) -> {
                buf.writeResourceLocation(value.soundId());
                buf.writeDouble(value.x());
                buf.writeDouble(value.y());
                buf.writeDouble(value.z());
                buf.writeFloat(value.volume());
                buf.writeFloat(value.pitch());
                buf.writeBoolean(value.positional());
            },
            buf -> new CrystalBloomSoundPayload(
                buf.readResourceLocation(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readFloat(),
                buf.readFloat(),
                buf.readBoolean()
            )
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
