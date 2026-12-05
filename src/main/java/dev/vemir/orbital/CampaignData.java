package dev.vemir.orbital;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/** World-persistent campaign queue. Stored globally in the Overworld data folder. */
public final class CampaignData extends SavedData {
    private static final String DATA_NAME = "orbital_events_campaign";
    public static final Factory<CampaignData> FACTORY =
        new Factory<>(CampaignData::new, CampaignData::load, null);

    private boolean queued;
    private String dimension = "";
    private String eventId = "";
    private String starter = "";
    private int x, y, z;
    private double targetX, targetY, targetZ;
    private double playerX, playerY, playerZ;
    private int ticksRemaining;

    public static CampaignData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
    }

    public static CampaignData load(CompoundTag tag, HolderLookup.Provider registries) {
        CampaignData data = new CampaignData();
        data.queued = tag.getBoolean("Queued");
        if (data.queued) {
            data.dimension = tag.getString("Dimension");
            data.eventId = tag.getString("Event");
            data.starter = tag.getString("Starter");
            data.x = tag.getInt("X");
            data.y = tag.getInt("Y");
            data.z = tag.getInt("Z");
            data.targetX = tag.contains("TargetX") ? tag.getDouble("TargetX") : data.x + 0.5;
            data.targetY = tag.contains("TargetY") ? tag.getDouble("TargetY") : data.y + 1.0;
            data.targetZ = tag.contains("TargetZ") ? tag.getDouble("TargetZ") : data.z + 0.5;
            data.playerX = tag.getDouble("PlayerX");
            data.playerY = tag.getDouble("PlayerY");
            data.playerZ = tag.getDouble("PlayerZ");
            data.ticksRemaining = Math.max(0, tag.getInt("TicksRemaining"));
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putBoolean("Queued", queued);
        if (queued) {
            tag.putString("Dimension", dimension);
            tag.putString("Event", eventId);
            tag.putString("Starter", starter);
            tag.putInt("X", x);
            tag.putInt("Y", y);
            tag.putInt("Z", z);
            tag.putDouble("TargetX", targetX);
            tag.putDouble("TargetY", targetY);
            tag.putDouble("TargetZ", targetZ);
            tag.putDouble("PlayerX", playerX);
            tag.putDouble("PlayerY", playerY);
            tag.putDouble("PlayerZ", playerZ);
            tag.putInt("TicksRemaining", ticksRemaining);
        }
        return tag;
    }

    public void queue(ServerLevel level, net.minecraft.core.BlockPos pos, Vec3 hitPoint, StrikeType type,
                      net.minecraft.server.level.ServerPlayer player, int ticks) {
        queued = true;
        dimension = level.dimension().location().toString();
        eventId = type.id;
        starter = player.getUUID().toString();
        x = pos.getX(); y = pos.getY(); z = pos.getZ();
        targetX = hitPoint.x; targetY = hitPoint.y; targetZ = hitPoint.z;
        playerX = player.getX(); playerY = player.getY(); playerZ = player.getZ();
        ticksRemaining = Math.max(0, ticks);
        setDirty();
    }

    public void tickQueue() {
        if (queued && ticksRemaining > 0) {
            ticksRemaining--;
            if (ticksRemaining % 20 == 0 || ticksRemaining == 0) setDirty();
        }
    }

    public boolean hasQueuedEvent() { return queued; }
    public int ticksRemaining() { return ticksRemaining; }

    public ServerLevel resolveLevel(MinecraftServer server) {
        if (!queued) return null;
        ResourceLocation id = ResourceLocation.tryParse(dimension);
        if (id == null) return null;
        return server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
    }

    public PendingEvent takePending() {
        if (!queued) return null;
        PendingEvent result;
        try {
            result = new PendingEvent(StrikeType.valueOf(eventId.toUpperCase(java.util.Locale.ROOT)),
                UUID.fromString(starter), x, y, z, targetX, targetY, targetZ, playerX, playerY, playerZ);
        } catch (IllegalArgumentException ex) {
            clearQueue();
            return null;
        }
        clearQueue();
        return result;
    }

    public void clearQueue() {
        queued = false;
        dimension = eventId = starter = "";
        ticksRemaining = 0;
        setDirty();
    }

    public record PendingEvent(StrikeType type, UUID starter, int x, int y, int z, double targetX, double targetY, double targetZ, double playerX, double playerY, double playerZ) {}
}
