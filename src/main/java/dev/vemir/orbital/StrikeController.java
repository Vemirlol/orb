package dev.vemir.orbital;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

public final class StrikeController {
    private static Pending pending;
    private static final List<TsunamiWaveEvent> ACTIVE_TSUNAMIS = new ArrayList<>();

    private StrikeController() {}

    public static void register(IEventBus modBus) {
        NeoForge.EVENT_BUS.addListener(StrikeController::onServerTick);
    }

    public static boolean queue(ServerLevel level, BlockPos pos, StrikeType type, ServerPlayer player) {
        if (pending != null) return false;
        pending = new Pending(level, pos.immutable(), type, player.getUUID(), 20 * 180);
        return true;
    }

    private static void onServerTick(ServerTickEvent.Post event) {
        if (pending != null) {
            pending.ticks--;
            if (pending.ticks <= 0) {
                Pending p = pending;
                pending = null;
                if (p.level.getServer() != null && !p.level.isClientSide) execute(p);
            }
        }
        Iterator<TsunamiWaveEvent> waves = ACTIVE_TSUNAMIS.iterator();
        while (waves.hasNext()) {
            if (!waves.next().tick()) waves.remove();
        }
    }

    private static void execute(Pending p) {
        switch (p.type) {
            case MOTHERSHIP -> mothership(p.level, p.pos);
            case DOWNFALL -> downfall(p.level, p.pos);
            case CRYSTAL_BLOOM -> crystalBloom(p.level, p.pos);
            case TSUNAMI -> startTsunami(p);
        }
    }

    private static void startTsunami(Pending p) {
        ServerPlayer player = p.level.getServer().getPlayerList().getPlayer(p.starter);
        double px = player == null ? p.pos.getX() + 400.0 : player.getX();
        double pz = player == null ? p.pos.getZ() : player.getZ();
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

    private static void mothership(ServerLevel level, BlockPos center) {
        int top = Math.min(level.getMaxBuildHeight() - 2, center.getY() + 80);
        for (int y = top; y > level.getMinBuildHeight(); y -= 1) {
            BlockPos at = new BlockPos(center.getX(), y, center.getZ());
            if (level.hasChunkAt(at))
                level.sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD,
                    at.getX() + .5, y, at.getZ() + .5, 3, .15, .2, .15, .01);
        }
        crater(level, center, 14, 7, Blocks.MAGMA_BLOCK.defaultBlockState());
    }

    private static void downfall(ServerLevel level, BlockPos center) {
        crater(level, center, 18, 10, Blocks.BLACKSTONE.defaultBlockState());
        level.explode(null, center.getX() + .5, center.getY() + 2,
            center.getZ() + .5, 5.5f, Level.ExplosionInteraction.NONE);
    }

    private static void crystalBloom(ServerLevel level, BlockPos center) {
        for (CrystalBloomGeometry.Spire spire : CrystalBloomGeometry.layout(
            center.getX() * 31 ^ center.getZ() * 17 ^ center.getY())) {
            int x = center.getX() + (int) Math.round(spire.x());
            int z = center.getZ() + (int) Math.round(spire.z());
            BlockPos base = new BlockPos(x, center.getY(), z);
            if (!level.hasChunkAt(base)) continue;
            if (level.getBlockState(base).isAir() || level.getBlockState(base).canBeReplaced()) {
                int h = Math.max(2, Math.min(7, (int) Math.round(spire.height() / 45.0)));
                for (int y = 0; y < h; y++) {
                    BlockPos at = base.above(y);
                    if (!level.hasChunkAt(at)) break;
                    if (!level.getBlockState(at).isAir() && !level.getBlockState(at).canBeReplaced()) break;
                    level.setBlock(at, (y % 3 == 0 ? Blocks.AMETHYST_BLOCK : Blocks.CALCITE).defaultBlockState(), 3);
                }
                level.sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD,
                    x + .5, center.getY() + h, z + .5, 8, 1.2, 2.0, 1.2, .05);
            }
        }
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
        int ticks;

        Pending(ServerLevel level, BlockPos pos, StrikeType type, UUID starter, int ticks) {
            this.level = level;
            this.pos = pos;
            this.type = type;
            this.starter = starter;
            this.ticks = ticks;
        }
    }
}
