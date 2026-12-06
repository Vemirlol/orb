package dev.vemir.orbital;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import dev.vemir.orbital.network.EventSyncPayload;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.common.NeoForge;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

public final class StrikeController {
    private static final List<TsunamiWaveEvent> ACTIVE_TSUNAMIS = new ArrayList<>();
    private static final List<CrystalBloomEvent> ACTIVE_CRYSTAL_BLOOMS = new ArrayList<>();
    private static final List<MothershipEvent> ACTIVE_MOTHERSHIPS = new ArrayList<>();
    private static final List<DownfallEvent> ACTIVE_DOWNFALLS = new ArrayList<>();
    private static EventSyncPayload activeSync;
    private static ServerLevel activeLevel;

    private StrikeController() {}

    public static void register(IEventBus modBus) {
        NeoForge.EVENT_BUS.addListener(StrikeController::onServerTick);
        NeoForge.EVENT_BUS.addListener(StrikeController::onServerStopped);
        NeoForge.EVENT_BUS.addListener(StrikeController::onPlayerLoggedIn);
    }

    public static boolean queue(ServerLevel level, BlockPos pos, Vec3 hitPoint, StrikeType type, ServerPlayer player) {
        CampaignData data = CampaignData.get(level.getServer());
        if (isBusy(data)) return false;
        data.queue(level, pos.immutable(), hitPoint, type, player, 20 * 10);
        return true;
    }

    private static boolean isBusy(CampaignData data) {
        return data.hasQueuedEvent()
            || !ACTIVE_TSUNAMIS.isEmpty()
            || !ACTIVE_CRYSTAL_BLOOMS.isEmpty()
            || !ACTIVE_MOTHERSHIPS.isEmpty()
            || !ACTIVE_DOWNFALLS.isEmpty();
    }

    private static void onServerTick(ServerTickEvent.Post event) {
        var server = event.getServer();
        CampaignData campaign = CampaignData.get(server);
        if (campaign.hasQueuedEvent()) {
            campaign.tickQueue();
            if (campaign.ticksRemaining() <= 0) {
                ServerLevel level = campaign.resolveLevel(server);
                CampaignData.PendingEvent saved = level == null ? null : campaign.takePending();
                if (level != null && saved != null) {
                    execute(new Pending(level, new BlockPos(saved.x(), saved.y(), saved.z()),
                        saved.type(), saved.starter(), saved.targetX(), saved.targetY(), saved.targetZ(), saved.playerX(), saved.playerY(), saved.playerZ()));
                }
            }
        }
        Iterator<TsunamiWaveEvent> waves = ACTIVE_TSUNAMIS.iterator();
        while (waves.hasNext()) {
            if (!waves.next().tick()) waves.remove();
        }
        Iterator<CrystalBloomEvent> blooms = ACTIVE_CRYSTAL_BLOOMS.iterator();
        while (blooms.hasNext()) {
            if (!blooms.next().tick()) blooms.remove();
        }
        Iterator<MothershipEvent> motherships = ACTIVE_MOTHERSHIPS.iterator();
        while (motherships.hasNext()) {
            if (!motherships.next().tick()) motherships.remove();
        }
        Iterator<DownfallEvent> downfalls = ACTIVE_DOWNFALLS.iterator();
        while (downfalls.hasNext()) {
            if (!downfalls.next().tick()) downfalls.remove();
        }
        if (activeSync != null && ACTIVE_TSUNAMIS.isEmpty() && ACTIVE_CRYSTAL_BLOOMS.isEmpty()
            && ACTIVE_MOTHERSHIPS.isEmpty() && ACTIVE_DOWNFALLS.isEmpty()) {
            PacketDistributor.sendToPlayersInDimension(activeLevel, EventSyncPayload.stop(activeSync.dimension()));
            activeSync = null;
            activeLevel = null;
        }
    }

    private static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (activeSync == null || !(event.getEntity() instanceof ServerPlayer player)) return;
        if (player.level().dimension().location().toString().equals(activeSync.dimension())) {
            PacketDistributor.sendToPlayer(player, activeSync);
        }
    }

    private static void onServerStopped(ServerStoppedEvent event) {
        ACTIVE_TSUNAMIS.clear();
        ACTIVE_CRYSTAL_BLOOMS.clear();
        ACTIVE_MOTHERSHIPS.clear();
        ACTIVE_DOWNFALLS.clear();
        activeSync = null;
        activeLevel = null;
    }

    private static void execute(Pending p) {
        switch (p.type) {
            case MOTHERSHIP -> startMothership(p);
            case DOWNFALL -> startDownfall(p);
            case CRYSTAL_BLOOM -> startCrystalBloom(p);
            case TSUNAMI -> startTsunami(p);
        }
    }

    private static void startTsunami(Pending p) {
        double px = p.playerX;
        double pz = p.playerZ;
        int shaderSeed = eventShaderSeed(p);
        int planSeed = eventPlanSeed(p);
        ACTIVE_TSUNAMIS.add(new TsunamiWaveEvent(p.level, p.pos, p.targetX, p.targetY, p.targetZ, px, p.playerY, pz, shaderSeed));
        broadcastStart(p, shaderSeed, planSeed, (int) Math.ceil(TsunamiGeometry.LENGTH * 20.0));
    }


    private static int eventPlanSeed(Pending p) {
        // Matches the original Rust plans' coordinate-derived seed exactly (wrapping i32 arithmetic).
        return (p.pos.getX() * 73_856_093) ^ (p.pos.getZ() * 19_349_663) ^ p.pos.getY();
    }

    private static double roundTargetPoint(double value) {
        return Math.rint(value * 100.0) / 100.0;
    }

    private static int eventShaderSeed(Pending p) {
        // Original Orbital Laser: fresh shader seed is game_time % 997 + 1.
        return (int) (p.level.getGameTime() % 997L) + 1;
    }

    private static void broadcastStart(Pending p, int shaderSeed, int planSeed, int durationTicks) {
        String dimension = p.level.dimension().location().toString();
        activeSync = new EventSyncPayload(true, p.type.id, dimension,
            p.pos.getX(), p.pos.getY(), p.pos.getZ(), p.targetX, p.targetY, p.targetZ, p.playerX, p.playerY, p.playerZ,
            shaderSeed, planSeed, p.level.getGameTime(), durationTicks);
        activeLevel = p.level;
        PacketDistributor.sendToPlayersInDimension(p.level, activeSync);
    }

    // Conservative server-side terrain operations. Never force-load chunks; skip block entities.
    private static boolean safeReplace(ServerLevel level, BlockPos pos, BlockState state) {
        if (!level.hasChunkAt(pos)) return false;
        BlockState old = level.getBlockState(pos);
        if (old.hasBlockEntity() || old.isAir()) return false;
        return level.setBlock(pos, state, 3);
    }

    private static void startMothership(Pending p) {
        double px = p.playerX;
        double pz = p.playerZ;
        ACTIVE_MOTHERSHIPS.add(new MothershipEvent(p.level, p.pos, p.targetX, p.targetY, p.targetZ, px, pz));
        broadcastStart(p, eventShaderSeed(p), eventPlanSeed(p), (int) (MothershipTimeline.END * 20.0));
    }

    private static void startDownfall(Pending p) {
        double px = p.playerX;
        double pz = p.playerZ;
        ACTIVE_DOWNFALLS.add(new DownfallEvent(p.level, p.pos, p.targetX, p.targetY, p.targetZ, px, pz));
        broadcastStart(p, eventShaderSeed(p), eventPlanSeed(p), (int) ((DownfallTimeline.BLACK_HOLE_OPEN + DownfallTimeline.BLACK_HOLE_LIFE + 1.0) * 20.0));
    }

    private static void startCrystalBloom(Pending p) {
        int shaderSeed = eventShaderSeed(p);
        int planSeed = eventPlanSeed(p);
        // Crystal Bloom is a ground excavation, not a point-in-air strike.
        // Use the clicked block's centre and the actual surface height so a
        // side-face click cannot put the crater plane below/inside the terrain.
        int surfaceX = p.pos.getX();
        int surfaceZ = p.pos.getZ();
        double targetX = surfaceX + 0.5;
        double targetZ = surfaceZ + 0.5;
        double targetY = p.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
            surfaceX, surfaceZ);
        ACTIVE_CRYSTAL_BLOOMS.add(new CrystalBloomEvent(p.level, p.pos,
            roundTargetPoint(targetX), roundTargetPoint(targetY), roundTargetPoint(targetZ), shaderSeed));
        broadcastStart(new Pending(p.level, p.pos, p.type, p.starter,
            targetX, targetY, targetZ, p.playerX, p.playerY, p.playerZ),
            shaderSeed, planSeed, 108 * 20);
    }

    private static void crater(ServerLevel level, BlockPos center, int radius, int depth, BlockState floor) {
        long max = (long) radius * radius;
        for (int x = -radius; x <= radius; x++) for (int z = -radius; z <= radius; z++) {
            int d2 = x * x + z * z;
            if (d2 > max) continue;
            int cut = (int) Math.round(depth * Math.sqrt(1.0 - (double) d2 / max));
            for (int y = 0; y <= cut; y++) {
                BlockPos at = center.offset(x, -y, z);
                if (!level.hasChunkAt(at)) break;
                BlockState old = level.getBlockState(at);
                if (old.hasBlockEntity()) continue;
                if (y == cut) level.setBlock(at, floor, 3);
                else if (!old.isAir()) level.setBlock(at, Blocks.AIR.defaultBlockState(), 3);
            }
        }
    }

    private static final class Pending {
        final ServerLevel level;
        final BlockPos pos;
        final StrikeType type;
        final UUID starter;
        final double targetX, targetY, targetZ;
        final double playerX, playerY, playerZ;

        Pending(ServerLevel level, BlockPos pos, StrikeType type, UUID starter,
                double targetX, double targetY, double targetZ, double playerX, double playerY, double playerZ) {
            this.level = level;
            this.pos = pos;
            this.type = type;
            this.starter = starter;
            this.targetX = targetX; this.targetY = targetY; this.targetZ = targetZ;
            this.playerX = playerX; this.playerY = playerY; this.playerZ = playerZ;
        }
    }
}
