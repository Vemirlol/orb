package dev.vemir.orbital.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server-authoritative event state shared with every client in the event dimension.
 * The timestamp is the server level game-time at which the event actually began.
 */
public record EventSyncPayload(
    boolean active,
    String eventId,
    String dimension,
    int x,
    int y,
    int z,
    double targetX,
    double targetY,
    double targetZ,
    double playerX,
    double playerY,
    double playerZ,
    int shaderSeed,
    int planSeed,
    long startGameTime,
    int durationTicks
) implements CustomPacketPayload {
    public static final Type<EventSyncPayload> TYPE = new Type<>(
        ResourceLocation.fromNamespaceAndPath("orbital_events", "event_state")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, EventSyncPayload> STREAM_CODEC =
        StreamCodec.of(
            (buf, value) -> {
                buf.writeBoolean(value.active());
                buf.writeUtf(value.eventId(), 64);
                buf.writeUtf(value.dimension(), 128);
                buf.writeInt(value.x());
                buf.writeInt(value.y());
                buf.writeInt(value.z());
                buf.writeDouble(value.targetX());
                buf.writeDouble(value.targetY());
                buf.writeDouble(value.targetZ());
                buf.writeDouble(value.playerX());
                buf.writeDouble(value.playerY());
                buf.writeDouble(value.playerZ());
                buf.writeInt(value.shaderSeed());
                buf.writeInt(value.planSeed());
                buf.writeLong(value.startGameTime());
                buf.writeInt(value.durationTicks());
            },
            buf -> new EventSyncPayload(
                buf.readBoolean(),
                buf.readUtf(64),
                buf.readUtf(128),
                buf.readInt(),
                buf.readInt(),
                buf.readInt(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readInt(),
                buf.readInt(),
                buf.readLong(),
                buf.readInt()
            )
        );

    public EventSyncPayload {
        if (eventId.length() > 64 || dimension.length() > 128) {
            throw new IllegalArgumentException("Orbital event payload string exceeds its wire limit");
        }
        if (durationTicks < 0) {
            throw new IllegalArgumentException("Event duration cannot be negative");
        }
    }

    public static EventSyncPayload stop(String dimension) {
        return new EventSyncPayload(false, "", dimension, 0, 0, 0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0, 0, 0L, 0);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
