package dev.vemir.orbital;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.Level;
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

    private StrikeController() {}

    public static void register(IEventBus modBus) {
        NeoForge.EVENT_BUS.addListener(StrikeController::onServerTick);
        NeoForge.EVENT_BUS.addListener(StrikeController::onServerStopped);
    }

    public static boolean queue(ServerLevel level, BlockPos pos, StrikeType type, ServerPlayer player) {
        CampaignData data = CampaignData.get(level.getServer());
        if (isBusy(data)) return false;
        data.queue(level, pos.immutable(), type, player, 20 * 180);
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
                        saved.type(), saved.starter(), saved.playerX(), saved.playerZ()));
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
    }

    private static void onServerStopped(ServerStoppedEvent event) {
        ACTIVE_TSUNAMIS.clear();
        ACTIVE_CRYSTAL_BLOOMS.clear();
        ACTIVE_MOTHERSHIPS.clear();
        ACTIVE_DOWNFALLS.clear();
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
        int seed = p.pos.getX() * 73_856_093 ^ p.pos.getZ() * 19_349_663 ^ p.pos.getY();
        float shaderSeed = Math.floorMod(seed, 100_000) / 1000.0f;
        ACTIVE_TSUNAMIS.add(new TsunamiWaveEvent(p.level, p.pos, px, pz, shaderSeed));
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
        ACTIVE_MOTHERSHIPS.add(new MothershipEvent(p.level, p.pos, px, pz));
    }

    private static void startDownfall(Pending p) {
        double px = p.playerX;
        double pz = p.playerZ;
        ACTIVE_DOWNFALLS.add(new DownfallEvent(p.level, p.pos, px, pz));
    }

    private static void startCrystalBloom(Pending p) {
        int seed = p.pos.getX() * 31 ^ p.pos.getZ() * 17 ^ p.pos.getY();
        ACTIVE_CRYSTAL_BLOOMS.add(new CrystalBloomEvent(p.level, p.pos, seed));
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
        final double playerX, playerZ;

        Pending(ServerLevel level, BlockPos pos, StrikeType type, UUID starter, double playerX, double playerZ) {
            this.level = level;
            this.pos = pos;
            this.type = type;
            this.starter = starter;
            this.playerX = playerX;
            this.playerZ = playerZ;
        }
    }
}
