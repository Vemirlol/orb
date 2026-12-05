/*
 * Crystal Bloom placement/timing port from Orbital Laser (MIT, Copyright (c) 2026 Stink-O).
 * Original source: mod/src/strike/crystal.rs. Owns the server timeline and staged terrain aftermath;
 * the client renderer owns the live 3D spires.
 */
package dev.vemir.orbital;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class CrystalBloomEvent {
    private static final double DETONATION = 22.0;
    private static final int BLAST_RADIUS = 130;
    private static final int BLAST_ABOVE = 24;
    private static final int CORE_RADIUS = 16;
    private static final int CHUNK_WORK_PER_TICK = 1;

    private final ServerLevel level;
    private final BlockPos target;
    private final List<CrystalBloomGeometry.Spire> spires;
    private final List<ChunkPos> digOrder;
    private final double targetX, targetY, targetZ;
    private final int shaderSeed;
    private int ageTicks;
    private int nextChunk;
    private boolean shattered;

    public CrystalBloomEvent(ServerLevel level, BlockPos target, double targetX, double targetY, double targetZ, int seed) {
        this.level = level;
        this.target = target.immutable();
        this.targetX = targetX;
        this.targetY = targetY;
        this.targetZ = targetZ;
        this.shaderSeed = seed;
        this.spires = CrystalBloomGeometry.layout(seed);
        this.digOrder = buildDigOrder();
    }

    /** @return true while the event or its staged crater is still active. */
    public boolean tick() {
        double time = ageTicks / 20.0;
        if (ageTicks == 70) EventSounds.play(level, target, EventSounds.CRYSTAL_WAKE, 0.9F);
        if (ageTicks == 152) EventSounds.play(level, target, EventSounds.CRYSTAL_BLOOM, 1.0F);
        if (ageTicks == 280) EventSounds.play(level, target, EventSounds.CRYSTAL_RESONANCE, 0.9F);
        if (ageTicks == 440) EventSounds.play(level, target, EventSounds.CRYSTAL_SHATTER, 1.0F);

        if (!shattered && time >= DETONATION) {
            shattered = true;
            discardNearbyNonPlayers();
        }
        if (shattered && nextChunk < digOrder.size()) {
            for (int i = 0; i < CHUNK_WORK_PER_TICK && nextChunk < digOrder.size(); i++) {
                digChunk(digOrder.get(nextChunk++));
            }
        }
        ageTicks++;
        return ageTicks < 60 * 20 || nextChunk < digOrder.size();
    }

    /**
     * Original CB_BLAST crater is worked from the middle outward, one chunk column
     * at a time. Unloaded chunks are deliberately not force-loaded.
     */
    private List<ChunkPos> buildDigOrder() {
        int centerChunkX = BlockPos.containing(targetX, targetY, targetZ).getX() >> 4;
        int centerChunkZ = BlockPos.containing(targetX, targetY, targetZ).getZ() >> 4;
        int reach = (BLAST_RADIUS >> 4) + 2;
        List<ChunkPos> chunks = new ArrayList<>();
        for (int cz = centerChunkZ - reach; cz <= centerChunkZ + reach; cz++) {
            for (int cx = centerChunkX - reach; cx <= centerChunkX + reach; cx++) {
                double dx = (cx * 16.0 + 8.0) - targetX;
                double dz = (cz * 16.0 + 8.0) - targetZ;
                if (Math.hypot(dx, dz) <= BLAST_RADIUS + 24.0) chunks.add(new ChunkPos(cx, cz));
            }
        }
        chunks.sort(Comparator.comparingDouble(chunk -> {
            double dx = chunk.getMinBlockX() + 8.0 - targetX;
            double dz = chunk.getMinBlockZ() + 8.0 - targetZ;
            return dx * dx + dz * dz;
        }));
        return List.copyOf(chunks);
    }

    private void digChunk(ChunkPos chunk) {
        int minX = chunk.getMinBlockX();
        int minZ = chunk.getMinBlockZ();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int bottom = Math.max(0, target.getY() - level.getMinBuildHeight() - 1);
        int top = Math.min(level.getMaxBuildHeight() - 1, target.getY() + BLAST_ABOVE);

        for (int z = minZ; z < minZ + 16; z++) {
            for (int x = minX; x < minX + 16; x++) {
                double dx = x + 0.5 - targetX;
                double dz = z + 0.5 - targetZ;
                double radius = Math.hypot(dx, dz);
                if (radius > BLAST_RADIUS * 1.12) continue;

                double blast = BLAST_RADIUS * (0.93
                    + 0.14 * CrystalBloomGeometry.terrainNoise(dx, dz, 50.0, shaderSeed ^ 0x505));
                int depth = CrystalBloomGeometry.depth(dx, dz, shaderSeed, bottom);
                boolean blasted = radius < blast || depth > 0;
                if (!blasted) continue;

                int floorY = target.getY() - depth;
                int clearFrom = depth > 0 ? floorY + 1 : target.getY() + 1;
                int clearTo = radius < CORE_RADIUS ? level.getMaxBuildHeight() - 1 : top;
                for (int y = clearFrom; y <= clearTo; y++) {
                    pos.set(x, y, z);
                    BlockState old = level.getBlockState(pos);
                    if (!old.isAir() && !old.hasBlockEntity()) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                    }
                }

                if (depth <= 0) continue;
                int rimDepth = 14;
                boolean rim = depth < rimDepth;
                if (depth >= bottom) {
                    pos.set(x, level.getMinBuildHeight(), z);
                    BlockState old = level.getBlockState(pos);
                    if (!old.hasBlockEntity()) {
                        double n = CrystalBloomGeometry.terrainNoise(x + 0.5, z + 0.5, 4.0, shaderSeed ^ 0x508);
                        BlockState pool = n > 0.45 ? Blocks.PEARLESCENT_FROGLIGHT.defaultBlockState()
                            : n > 0.25 ? Blocks.SEA_LANTERN.defaultBlockState()
                            : Blocks.AMETHYST_BLOCK.defaultBlockState();
                        level.setBlock(pos, pool, 3);
                    }
                    continue;
                }

                // The original bowl has a layered geode shell: smooth basalt,
                // calcite, then a family-coloured inner face.
                double zone = CrystalBloomGeometry.terrainNoise(x + 0.5, z + 0.5, 40.0, shaderSeed ^ 0x507);
                BlockState inner = zone > 0.72 ? Blocks.SMOOTH_QUARTZ.defaultBlockState()
                    : zone < 0.2 ? Blocks.PINK_STAINED_GLASS.defaultBlockState()
                    : Blocks.AMETHYST_BLOCK.defaultBlockState();
                placeTerrainLayer(pos, x, z, floorY - 5, floorY - 3, Blocks.SMOOTH_BASALT.defaultBlockState());
                placeTerrainLayer(pos, x, z, floorY - 2, floorY - 1, Blocks.CALCITE.defaultBlockState());
                placeTerrainLayer(pos, x, z, floorY, floorY, inner);

                if (radius < 80.0 && Math.abs(CrystalBloomGeometry.terrainNoise(x + 0.5, z + 0.5,
                    11.0, shaderSeed ^ 0x509) - 0.5) < 0.04) {
                    placeTerrainLayer(pos, x, z, floorY, floorY, Blocks.PEARLESCENT_FROGLIGHT.defaultBlockState());
                }

                // Small floor crystals are actual block geometry, not particle substitutes.
                double h = CrystalBloomGeometry.terrainRandom(x * 73 ^ z * 179, shaderSeed, 0x50a);
                if (h > 0.985 - 0.02 * (1.0 - radius / 88.0)) {
                    int height = 1 + (int)((h - 0.96) * 160.0) % 4;
                    BlockState crystal = zone > 0.5 ? Blocks.PURPLE_STAINED_GLASS.defaultBlockState()
                        : Blocks.AMETHYST_BLOCK.defaultBlockState();
                    if (!rim) {
                        placeTerrainLayer(pos, x, z, floorY + 1, floorY + height, crystal);
                        placeTerrainLayer(pos, x, z, floorY + height + 1, floorY + height + 1,
                            Blocks.AMETHYST_CLUSTER.defaultBlockState());
                    }
                }
            }
        }
    }

    private void placeTerrainLayer(BlockPos.MutableBlockPos pos, int x, int z, int fromY, int toY, BlockState state) {
        int from = Math.max(level.getMinBuildHeight(), fromY);
        int to = Math.min(level.getMaxBuildHeight() - 1, toY);
        for (int y = from; y <= to; y++) {
            pos.set(x, y, z);
            BlockState old = level.getBlockState(pos);
            if (!old.hasBlockEntity() && (old.isAir() || old.isSolid())) {
                level.setBlock(pos, state, 3);
            }
        }
    }

    private void discardNearbyNonPlayers() {
        var area = new net.minecraft.world.phys.AABB(
            targetX - 160.0, level.getMinBuildHeight(), targetZ - 160.0,
            targetX + 160.0, level.getMaxBuildHeight(), targetZ + 160.0);
        for (var entity : level.getEntities((net.minecraft.world.entity.Entity)null, area,
            entity -> !(entity instanceof net.minecraft.world.entity.player.Player)
                && !(entity instanceof net.minecraft.world.entity.item.FallingBlockEntity))) {
            entity.discard();
        }
    }
}
