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
import java.util.UUID;

public final class StrikeController {
    private static Pending pending;
    private StrikeController() {}
    public static void register(IEventBus modBus) { NeoForge.EVENT_BUS.addListener(StrikeController::onServerTick); }
    public static boolean queue(ServerLevel level, BlockPos pos, StrikeType type, ServerPlayer player) {
        if (pending != null) return false;
        pending = new Pending(level, pos.immutable(), type, player.getUUID(), 20 * 180);
        return true;
    }
    private static void onServerTick(ServerTickEvent.Post event) {
        if (pending == null) return;
        if (--pending.ticks > 0) return;
        Pending p = pending; pending = null;
        if (p.level.getServer() == null || p.level.isClientSide) return;
        execute(p);
    }
    private static void execute(Pending p) {
        switch (p.type) {
            case MOTHERSHIP -> mothership(p.level, p.pos);
            case DOWNFALL -> downfall(p.level, p.pos);
            case CRYSTAL_BLOOM -> crystalBloom(p.level, p.pos);
            case TSUNAMI -> tsunami(p.level, p.pos);
        }
    }
    // Conservative server-side terrain operations. Never force-load chunks; skip block entities.
    private static boolean safeReplace(ServerLevel level, BlockPos pos, BlockState state) {
        if (!level.hasChunkAt(pos)) return false;
        BlockState old = level.getBlockState(pos);
        if (old.hasBlockEntity() || old.isAir()) return false;
        return level.setBlock(pos, state, 3);
    }
    private static void mothership(ServerLevel level, BlockPos center) {
        // A vertical beam column and a restrained impact bowl. Work is bounded to loaded chunks.
        int top = Math.min(level.getMaxBuildHeight() - 2, center.getY() + 80);
        for (int y = top; y > level.getMinBuildHeight(); y -= 1) {
            BlockPos at = new BlockPos(center.getX(), y, center.getZ());
            if (level.hasChunkAt(at)) level.sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD, at.getX()+.5, y, at.getZ()+.5, 3, .15, .2, .15, .01);
        }
        crater(level, center, 14, 7, Blocks.MAGMA_BLOCK.defaultBlockState());
    }
    private static void downfall(ServerLevel level, BlockPos center) {
        // Meteor impact: compact crater with a scorched core; existing block entities are protected.
        crater(level, center, 18, 10, Blocks.BLACKSTONE.defaultBlockState());
        level.explode(null, center.getX()+.5, center.getY()+2, center.getZ()+.5, 5.5f, Level.ExplosionInteraction.NONE);
    }
    private static void crystalBloom(ServerLevel level, BlockPos center) {
        int[][] offsets = {{0,0},{4,1},{-4,1},{2,4},{-2,-4},{-5,-3},{5,-3},{0,7}};
        for (int i=0;i<offsets.length;i++) {
            int x=center.getX()+offsets[i][0], z=center.getZ()+offsets[i][1];
            int h=5+(i%4)*3;
            for (int y=0;y<h;y++) {
                BlockPos at=new BlockPos(x, center.getY()+y, z);
                if (!level.hasChunkAt(at)) break;
                if (y==0) safeReplace(level, at, Blocks.CALCITE.defaultBlockState());
                else if (level.getBlockState(at).isAir() || level.getBlockState(at).canBeReplaced()) level.setBlock(at, (y%3==0?Blocks.AMETHYST_BLOCK:Blocks.BUDDING_AMETHYST).defaultBlockState(), 3);
            }
        }
        level.sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD, center.getX()+.5, center.getY()+4, center.getZ()+.5, 160, 5, 4, 5, .08);
    }
    private static void tsunami(ServerLevel level, BlockPos center) {
        // Broad advancing front, one bounded segment per tick would be used in the full port.
        // This initial safe pass only affects replaceable blocks in a narrow 48x5 strip.
        for (int x=-24;x<=24;x++) for (int y=0;y<5;y++) {
            BlockPos at=center.offset(x,y,0);
            if (!level.hasChunkAt(at)) continue;
            if (level.getBlockState(at).isAir() || level.getBlockState(at).canBeReplaced())
                level.setBlock(at, Blocks.WATER.defaultBlockState(), 3);
        }
        level.sendParticles(net.minecraft.core.particles.ParticleTypes.SPLASH, center.getX()+.5, center.getY()+3, center.getZ()+.5, 240, 25, 3, 2, .4);
    }
    private static void crater(ServerLevel level, BlockPos center, int radius, int depth, BlockState floor) {
        long max = (long)radius*radius;
        for (int x=-radius;x<=radius;x++) for (int z=-radius;z<=radius;z++) {
            int d2=x*x+z*z; if (d2>max) continue;
            int cut=(int)Math.round(depth*Math.sqrt(1.0-(double)d2/max));
            for (int y=0;y<=cut;y++) {
                BlockPos at=center.offset(x,-y,z);
                if (!level.hasChunkAt(at)) break;
                BlockState old=level.getBlockState(at);
                if (old.hasBlockEntity()) continue;
                if (y==cut) level.setBlock(at,floor,3);
                else if (!old.isAir()) level.setBlock(at,Blocks.AIR.defaultBlockState(),3);
            }
        }
    }
    private static final class Pending {
        final ServerLevel level; final BlockPos pos; final StrikeType type; final UUID starter; int ticks;
        Pending(ServerLevel l, BlockPos p, StrikeType t, UUID s, int n) { level=l; pos=p; type=t; starter=s; ticks=n; }
    }
}
