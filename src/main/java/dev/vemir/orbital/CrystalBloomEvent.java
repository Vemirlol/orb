/*
 * Crystal Bloom placement/timing port from Orbital Laser (MIT, Copyright (c) 2026 Stink-O).
 * Original source: mod/src/strike/crystal.rs. Owns the server timeline and staged terrain aftermath;
 * the client renderer owns the live 3D spires.
 */
package dev.vemir.orbital;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.levelgen.Heightmap;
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
    private static final int TERRAIN_WORK_PER_TICK = 16;
    private static final int CORE_SKY_SLICE = 32;
    private static final double[] CLEANUP_TIMES = {22.1, 22.8, 24.0, 26.0, 29.0};

    private final ServerLevel level;
    private final BlockPos target;
    private final List<TerrainStep> terrainSteps;
    private final double targetX, targetY, targetZ;
    private final int shaderSeed;
    private int ageTicks;
    private int nextTerrainStep;
    private int cleanupIndex;
    private boolean shattered;

    public CrystalBloomEvent(ServerLevel level, BlockPos target, double targetX, double targetY, double targetZ, int seed) {
        this.level = level;
        this.target = target.immutable();
        this.targetX = targetX;
        this.targetY = targetY;
        this.targetZ = targetZ;
        this.shaderSeed = seed;
        this.terrainSteps = buildTerrainSteps();
    }

    /** @return true while the event or its staged crater is still active. */
    public boolean tick() {
        double time = ageTicks / 20.0;
        if (ageTicks == 0) EventSounds.play(level, target, EventSounds.CRYSTAL_WAKE, 0.9F);
        if (ageTicks == 146) EventSounds.play(level, target, EventSounds.CRYSTAL_BLOOM, 1.0F);
        if (ageTicks == 280) EventSounds.play(level, target, EventSounds.CRYSTAL_RESONANCE, 0.9F);
        if (ageTicks == 420) EventSounds.play(level, target, EventSounds.CRYSTAL_SHATTER, 1.0F);

        if (!shattered && time >= DETONATION) shattered = true;
        if (shattered) {
            while (cleanupIndex < CLEANUP_TIMES.length && time >= CLEANUP_TIMES[cleanupIndex]) {
                discardNearbyNonPlayers();
                cleanupIndex++;
            }
        }
        for (int i = 0; i < TERRAIN_WORK_PER_TICK && nextTerrainStep < terrainSteps.size(); i++) {
            TerrainStep step = terrainSteps.get(nextTerrainStep);
            if (step.at() > time) break;
            nextTerrainStep++;
            if (step.frostPart() >= 0) frostAndStrew(step.chunk(), step.frostPart());
            else if (step.skySlice() >= 0) clearCoreSkyChunk(step.chunk(), step.skySlice());
            else if (step.spireIndex() >= 0) digSpireFoot(step.spireIndex(), step.spireHalf());
            else if (step.chunk() != null) digChunk(step.chunk());
            else digFissureSegment(step.fissureIndex(), step.radius());
        }
        ageTicks++;
        return ageTicks < 60 * 20 || nextTerrainStep < terrainSteps.size();
    }

    private record TerrainStep(double at, ChunkPos chunk, int fissureIndex, double radius, int spireIndex, int spireHalf, int skySlice, int frostPart) {}

    /**
     * Source schedule: chunk columns are dug from the centre outward, while nine
     * wandering fissures open behind the shock and only after the crater is cleared.
     */
    private List<TerrainStep> buildTerrainSteps() {
        int centerChunkX = BlockPos.containing(targetX, targetY, targetZ).getX() >> 4;
        int centerChunkZ = BlockPos.containing(targetX, targetY, targetZ).getZ() >> 4;
        int reach = (BLAST_RADIUS >> 4) + 2;
        List<TerrainStep> steps = new ArrayList<>();
        for (int i = 0; i < CrystalBloomGeometry.SPIRE_COUNT; i++) {
            CrystalBloomGeometry.Spire spire = CrystalBloomGeometry.place(i, shaderSeed);
            CrystalBloomGeometry.SpireForm form = CrystalBloomGeometry.form(i, shaderSeed);
            double holeRadius = form.radius() * 1.15 + 1.0;
            int extent = (int)Math.ceil(holeRadius + 4.0);
            if (extent > 22) {
                steps.add(new TerrainStep(spire.startsAt(), null, -1, 0.0, i, 0, -1, -1));
                steps.add(new TerrainStep(spire.startsAt() - 0.25, null, -1, 0.0, i, 1, -1, -1));
            } else {
                steps.add(new TerrainStep(spire.startsAt(), null, -1, 0.0, i, -1, -1, -1));
            }
        }
        record DigCell(ChunkPos chunk, double radius) {}
        List<DigCell> digCells = new ArrayList<>();
        for (int cz = centerChunkZ - reach; cz <= centerChunkZ + reach; cz++) {
            for (int cx = centerChunkX - reach; cx <= centerChunkX + reach; cx++) {
                double dx = (cx * 16.0 + 8.0) - targetX;
                double dz = (cz * 16.0 + 8.0) - targetZ;
                double radius = Math.hypot(dx, dz);
                if (radius <= BLAST_RADIUS * 1.1 + 4.0) {
                    digCells.add(new DigCell(new ChunkPos(cx, cz), radius));
                }
            }
        }
        digCells.sort(Comparator.comparingDouble(DigCell::radius));
        double previousDigTime = 0.0;
        for (DigCell cell : digCells) {
            double digTime = CrystalBloomGeometry.craterDigTime(cell.radius(), previousDigTime);
            previousDigTime = digTime;
            steps.add(new TerrainStep(digTime, cell.chunk(), -1, 0.0, -1, -1, -1, -1));
            if (cell.radius() <= CORE_RADIUS + 12.0) {
                int top = Math.min(level.getMaxBuildHeight() - 1, target.getY() + BLAST_ABOVE);
                int slices = (level.getMaxBuildHeight() - 1 - top + CORE_SKY_SLICE - 1) / CORE_SKY_SLICE;
                for (int slice = 0; slice < slices; slice++) {
                    steps.add(new TerrainStep(digTime + 0.05 + slice * 0.02,
                        cell.chunk(), -1, 0.0, -1, -1, slice, -1));
                }
            }
        }
        for (int i = 0; i < CrystalBloomGeometry.CRACK_COUNT; i++) {
            CrystalBloomGeometry.Fissure fissure = CrystalBloomGeometry.fissure(i, shaderSeed);
            for (double radius = CrystalBloomGeometry.CRACK_START_RADIUS;
                 radius < fissure.length(); radius += 3.0) {
                steps.add(new TerrainStep(CrystalBloomGeometry.fissureOpenTime(radius),
                    null, i, radius, -1, -1, -1, -1));
            }
        }
        // Source cb_strew: twelve concentric passes frost the land and scatter small crystal remains.
        for (int part = 0; part < 12; part++) {
            double outer = 88.0 * 0.9 + (235.0 - 88.0 * 0.9) * (part + 1) / 12.0;
            int frostReach = (int)Math.ceil(outer);
            int minChunkX = Math.floorDiv((int)Math.floor(targetX) - frostReach, 16);
            int maxChunkX = Math.floorDiv((int)Math.floor(targetX) + frostReach, 16);
            int minChunkZ = Math.floorDiv((int)Math.floor(targetZ) - frostReach, 16);
            int maxChunkZ = Math.floorDiv((int)Math.floor(targetZ) + frostReach, 16);
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                for (int cx = minChunkX; cx <= maxChunkX; cx++) {
                    double dx = cx * 16.0 + 8.0 - targetX;
                    double dz = cz * 16.0 + 8.0 - targetZ;
                    if (Math.hypot(dx, dz) <= frostReach + 12.0) {
                        steps.add(new TerrainStep(24.8 + part * 0.25, new ChunkPos(cx, cz),
                            -1, 0.0, -1, -1, -1, part));
                    }
                }
            }
        }
        steps.sort(Comparator.comparingDouble(TerrainStep::at));
        return List.copyOf(steps);
    }

    /** Upper sky over the centre is cleared in 32-block slices to avoid a single enormous server tick. */
    private void clearCoreSkyChunk(ChunkPos chunk, int slice) {
        if (!level.hasChunkAt(new BlockPos(chunk.getMinBlockX(), target.getY(), chunk.getMinBlockZ()))) return;
        int minY = Math.min(level.getMaxBuildHeight() - 1,
            target.getY() + BLAST_ABOVE + 1 + slice * CORE_SKY_SLICE);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, minY + CORE_SKY_SLICE - 1);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = chunk.getMinBlockZ(); z < chunk.getMinBlockZ() + 16; z++) {
            for (int x = chunk.getMinBlockX(); x < chunk.getMinBlockX() + 16; x++) {
                double dx = x + 0.5 - targetX, dz = z + 0.5 - targetZ;
                double core = CORE_RADIUS * (0.9 + 0.2
                    * CrystalBloomGeometry.terrainNoise(dx, dz, 20.0, shaderSeed ^ 0x506));
                if (Math.hypot(dx, dz) >= core) continue;
                for (int y = minY; y <= maxY; y++) {
                    pos.set(x, y, z);
                    BlockState old = level.getBlockState(pos);
                    if (!old.isAir() && !old.hasBlockEntity()) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                    }
                }
            }
        }
    }

    /** Original cb_punch: the spire breaks through a small hole and heaves rough earth around its foot. */
    private void digSpireFoot(int index, int half) {
        CrystalBloomGeometry.Spire spire = CrystalBloomGeometry.place(index, shaderSeed);
        CrystalBloomGeometry.SpireForm form = CrystalBloomGeometry.form(index, shaderSeed);
        double centerX = targetX + spire.x();
        double centerZ = targetZ + spire.z();
        double holeRadius = form.radius() * 1.15 + 1.0;
        int depth = (int)Math.round(2.0 + form.radius() * 0.25);
        int extent = (int)Math.ceil(holeRadius + 4.0);
        int cx = (int)Math.floor(centerX);
        int cz = (int)Math.floor(centerZ);
        int minZ = half == 0 ? cz - extent : half == 1 ? cz + 1 : cz - extent;
        int maxZ = half == 0 ? cz : half == 1 ? cz + extent : cz + extent;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int z = minZ; z <= maxZ; z++) {
            for (int x = cx - extent; x <= cx + extent; x++) {
                if (!level.hasChunkAt(new BlockPos(x, target.getY(), z))) continue;
                double distance = Math.hypot(x + 0.5 - centerX, z + 0.5 - centerZ);
                double noise = CrystalBloomGeometry.terrainNoise(x, z, 3.0, shaderSeed ^ 0x511);
                if (distance < holeRadius) {
                    for (int y = target.getY() - depth; y < target.getY(); y++) {
                        pos.set(x, y, z);
                        BlockState old = level.getBlockState(pos);
                        if (!old.isAir() && !old.hasBlockEntity()) {
                            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                        }
                    }
                } else if (distance < holeRadius + 1.5 + 2.0 * noise) {
                    BlockState rim = noise > 0.7 ? Blocks.COBBLESTONE.defaultBlockState()
                        : noise > 0.4 ? Blocks.COARSE_DIRT.defaultBlockState()
                        : Blocks.ROOTED_DIRT.defaultBlockState();
                    int top = distance < holeRadius + 1.0 ? 1 : 0;
                    for (int y = target.getY(); y <= target.getY() + top; y++) {
                        pos.set(x, y, z);
                        BlockState old = level.getBlockState(pos);
                        if (!old.hasBlockEntity() && (old.isAir() || old.isSolid())) {
                            level.setBlock(pos, rim, 3);
                        }
                    }
                }
            }
        }
    }

    /** One original cb_fissure segment: a narrow cut, glowing floor and calcite/amethyst walls. */
    private void digFissureSegment(int index, double radius) {
        CrystalBloomGeometry.Fissure fissure = CrystalBloomGeometry.fissure(index, shaderSeed);
        double share = Math.max(0.0, Math.min(1.0,
            1.0 - (radius - 88.0) / (fissure.length() - 88.0)));
        double halfWidth = 1.0 + 2.2 * share;
        int depth = (int)Math.round(5.0 + 13.0 * share);
        double angle = CrystalBloomGeometry.fissureAngle(index, radius, shaderSeed);
        double centerX = targetX + Math.cos(angle) * radius;
        double centerZ = targetZ + Math.sin(angle) * radius;
        int extent = (int)Math.ceil(halfWidth) + 2;
        int xc = (int)Math.floor(centerX);
        int zc = (int)Math.floor(centerZ);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int z = zc - extent; z <= zc + extent; z++) {
            for (int x = xc - extent; x <= xc + extent; x++) {
                double dx = x + 0.5 - targetX;
                double dz = z + 0.5 - targetZ;
                double radial = Math.hypot(dx, dz);
                if (radial < CrystalBloomGeometry.CRACK_START_RADIUS || radial > fissure.length()) continue;
                double localAngle = CrystalBloomGeometry.fissureAngle(index, radial, shaderSeed);
                double lateral = Math.abs(dx * Math.sin(localAngle) - dz * Math.cos(localAngle));
                double along = Math.abs(dx * Math.cos(localAngle) + dz * Math.sin(localAngle) - radius);
                if (along > 2.0 || !level.hasChunkAt(new BlockPos(x, target.getY(), z))) continue;

                double noise = CrystalBloomGeometry.terrainNoise(x, z, 5.0, shaderSeed ^ 0x50b);
                if (lateral < halfWidth) {
                    pos.set(x, target.getY() - depth - 1, z);
                    BlockState floor = noise > 0.72 ? Blocks.PEARLESCENT_FROGLIGHT.defaultBlockState()
                        : Blocks.AMETHYST_BLOCK.defaultBlockState();
                    if (!level.getBlockState(pos).hasBlockEntity()) level.setBlock(pos, floor, 3);
                    for (int y = target.getY() - depth; y <= target.getY() - 1; y++) {
                        pos.set(x, y, z);
                        BlockState old = level.getBlockState(pos);
                        if (!old.isAir() && !old.hasBlockEntity()) level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                    }
                } else if (lateral < halfWidth + 1.5) {
                    BlockState wall = noise > 0.5 ? Blocks.AMETHYST_BLOCK.defaultBlockState()
                        : Blocks.CALCITE.defaultBlockState();
                    placeTerrainLayer(pos, x, z, target.getY() - depth, target.getY() - 1, wall);
                }
            }
        }
    }

    private void digChunk(ChunkPos chunk) {
        int minX = chunk.getMinBlockX();
        int minZ = chunk.getMinBlockZ();
        if (!level.hasChunkAt(new BlockPos(minX, target.getY(), minZ))) return;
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
                int clearTo = top;
                for (int y = clearFrom; y <= clearTo; y++) {
                    pos.set(x, y, z);
                    BlockState old = level.getBlockState(pos);
                    if (!old.isAir() && !old.hasBlockEntity()) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                    }
                }

                int dmax = Math.max(
                    Math.max(CrystalBloomGeometry.depth(dx - 1.0, dz, shaderSeed, bottom),
                        CrystalBloomGeometry.depth(dx + 1.0, dz, shaderSeed, bottom)),
                    Math.max(CrystalBloomGeometry.depth(dx, dz - 1.0, shaderSeed, bottom),
                        CrystalBloomGeometry.depth(dx, dz + 1.0, shaderSeed, bottom)));
                double zone = CrystalBloomGeometry.terrainNoise(x + 0.5, z + 0.5, 40.0, shaderSeed ^ 0x507);
                BlockState inner = zone > 0.72 ? Blocks.SMOOTH_QUARTZ.defaultBlockState()
                    : zone < 0.2 ? Blocks.PINK_STAINED_GLASS.defaultBlockState()
                    : Blocks.AMETHYST_BLOCK.defaultBlockState();

                if (depth <= 0) {
                    if (dmax > 0) {
                        placeTerrainLayer(pos, x, z, target.getY() - dmax + 1, target.getY(), inner);
                    }
                    continue;
                }

                int rimDepth = 14;
                boolean rim = depth < rimDepth;
                if (depth >= bottom) {
                    placeTerrainLayer(pos, x, z, floorY - 1, floorY - 1, Blocks.CALCITE.defaultBlockState());
                    pos.set(x, floorY, z);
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
                boolean seam = radius < 80.0 && Math.abs(CrystalBloomGeometry.terrainNoise(
                    x + 0.5, z + 0.5, 11.0, shaderSeed ^ 0x509) - 0.5) < 0.04;
                double lampRoll = CrystalBloomGeometry.terrainRandom(x * 97 ^ z * 61, shaderSeed, 0x50f);
                BlockState topBlock = seam ? Blocks.PEARLESCENT_FROGLIGHT.defaultBlockState()
                    : lampRoll > 0.993 ? Blocks.VERDANT_FROGLIGHT.defaultBlockState()
                    : lampRoll > 0.986 ? Blocks.OCHRE_FROGLIGHT.defaultBlockState() : inner;
                placeTerrainLayer(pos, x, z, floorY - 5, floorY - 3, Blocks.SMOOTH_BASALT.defaultBlockState());
                placeTerrainLayer(pos, x, z, floorY - 2, floorY - 1, Blocks.CALCITE.defaultBlockState());
                placeTerrainLayer(pos, x, z, floorY, floorY, topBlock);

                // Exposed faces where adjacent terrain was originally lower.
                if (dmax > depth) {
                    placeTerrainLayer(pos, x, z, target.getY() - dmax + 1, floorY - 1, inner);
                }

                // The central well is lined concentrically in the same geode materials.
                double directionX = dx / Math.max(radius, 1.0e-6);
                double directionZ = dz / Math.max(radius, 1.0e-6);
                double wellRadius = CrystalBloomGeometry.wellRadius(directionX, directionZ, shaderSeed);
                if (radius < wellRadius + 3.5) {
                    BlockState wall = radius < wellRadius + 1.2 ? inner
                        : radius < wellRadius + 2.4 ? Blocks.CALCITE.defaultBlockState()
                        : Blocks.SMOOTH_BASALT.defaultBlockState();
                    placeTerrainLayer(pos, x, z, level.getMinBuildHeight() + 1, floorY - 1, wall);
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

    
    /** Source cb_strew: persistent calcite/amethyst frost and sparse small crystal deposits. */
    private void frostAndStrew(ChunkPos chunk, int part) {
        final double bowl = 88.0;
        final double frost = 165.0;
        final double strewn = 235.0;
        double inner = bowl * 0.9 + (strewn - bowl * 0.9) * part / 12.0;
        double outer = bowl * 0.9 + (strewn - bowl * 0.9) * (part + 1) / 12.0;
        int minX = chunk.getMinBlockX(), minZ = chunk.getMinBlockZ();
        for (int z = minZ; z < minZ + 16; z++) {
            double dz = z + 0.5 - targetZ;
            for (int x = minX; x < minX + 16; x++) {
                double dx = x + 0.5 - targetX;
                double radius = Math.hypot(dx, dz);
                if (radius < inner || radius >= outer || !level.hasChunkAt(new BlockPos(x, target.getY(), z))) continue;
                int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                if (surfaceY <= level.getMinBuildHeight()) continue;
                double thin = 1.0 - smoothstep(bowl, frost, radius);
                double noise = CrystalBloomGeometry.terrainNoise(x + 0.5, z + 0.5, 16.0, shaderSeed ^ 0x50c);
                BlockPos surface = new BlockPos(x, surfaceY - 1, z);
                BlockState ground = level.getBlockState(surface);
                if (radius < frost && noise > 0.6 - 0.25 * thin && ground.is(BlockTags.DIRT)
                    && !ground.hasBlockEntity()) {
                    BlockState frostBlock = CrystalBloomGeometry.terrainNoise(x + 0.5, z + 0.5,
                        4.0, shaderSeed ^ 0x50d) > 0.82
                        ? Blocks.AMETHYST_BLOCK.defaultBlockState() : Blocks.CALCITE.defaultBlockState();
                    level.setBlock(surface, frostBlock, 3);
                }
                double roll = CrystalBloomGeometry.terrainRandom(x * 31 ^ z * 97, shaderSeed, 0x50e);
                double scatter = 0.02 * (1.0 - smoothstep(bowl, strewn, radius));
                if (scatter <= 0.0 || roll >= scatter) continue;
                int kind = (int)((roll / scatter) * 100.0);
                BlockPos base = new BlockPos(x, surfaceY, z);
                if (!level.getBlockState(base).isAir()) continue;
                if (kind < 35) {
                    level.setBlock(base, Blocks.AMETHYST_CLUSTER.defaultBlockState(), 3);
                } else if (kind < 60) {
                    level.setBlock(base, Blocks.LARGE_AMETHYST_BUD.defaultBlockState(), 3);
                } else if (kind < 85) {
                    level.setBlock(base, Blocks.PURPLE_STAINED_GLASS.defaultBlockState(), 3);
                    if (level.getBlockState(base.above()).isAir())
                        level.setBlock(base.above(), Blocks.AMETHYST_CLUSTER.defaultBlockState(), 3);
                } else {
                    level.setBlock(base, Blocks.AMETHYST_BLOCK.defaultBlockState(), 3);
                    if (level.getBlockState(base.above()).isAir())
                        level.setBlock(base.above(), Blocks.AMETHYST_BLOCK.defaultBlockState(), 3);
                    if (level.getBlockState(base.above(2)).isAir())
                        level.setBlock(base.above(2), Blocks.MEDIUM_AMETHYST_BUD.defaultBlockState(), 3);
                }
            }
        }
        // One deterministic, persistent broken-spire ruin per selected chunk.
        // These are placed as ordinary world blocks and are not tied to the client renderer.
        int formationPart = formationPartForChunk(chunk);
        if (part == formationPart) placeBrokenCrystalFormation(chunk);
    }

    private int formationPartForChunk(ChunkPos chunk) {
        double dx = chunk.getMinBlockX() + 8.0 - targetX;
        double dz = chunk.getMinBlockZ() + 8.0 - targetZ;
        double radius = Math.hypot(dx, dz);
        return Math.max(0, Math.min(11, (int)(Math.max(0.0, radius - 35.0) / 200.0 * 12.0)));
    }

    private void placeBrokenCrystalFormation(ChunkPos chunk) {
        int minChunkX = chunk.getMinBlockX();
        int minChunkZ = chunk.getMinBlockZ();
        for (int index = 0; index < CrystalBloomGeometry.SPIRE_COUNT; index++) {
            CrystalBloomGeometry.Spire spire = CrystalBloomGeometry.place(index, shaderSeed);
            int x = (int)Math.floor(targetX + spire.x());
            int z = (int)Math.floor(targetZ + spire.z());
            if (Math.floorDiv(x, 16) != Math.floorDiv(minChunkX, 16)
                || Math.floorDiv(z, 16) != Math.floorDiv(minChunkZ, 16)) continue;
            if (!level.hasChunkAt(new BlockPos(x, target.getY(), z))) continue;

            CrystalBloomGeometry.SpireForm form = CrystalBloomGeometry.form(index, shaderSeed);
            int groundY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            if (groundY <= level.getMinBuildHeight() || groundY >= level.getMaxBuildHeight() - 12) continue;

            // The ruin is anchored to the exact original spire site, not scattered at arbitrary positions.
            int shardCount = 1 + (int)(CrystalBloomGeometry.terrainRandom(index, shaderSeed, 0x51a) * 3.0);
            for (int shard = 0; shard < shardCount; shard++) {
                int shardKey = index * 7919 + shard * 104729;
                double angle = form.heading()
                    + (CrystalBloomGeometry.terrainRandom(shardKey, shaderSeed, 0x51d) - 0.5) * 2.2;
                double dx = Math.cos(angle);
                double dz = Math.sin(angle);
                double lean = -0.12
                    + CrystalBloomGeometry.terrainRandom(shardKey, shaderSeed, 0x51e) * 0.68;
                int length = Math.min(10, 3 + (int)(form.radius() * 0.22)
                    + (int)(CrystalBloomGeometry.terrainRandom(shardKey, shaderSeed, 0x51f) * 4.0));
                double width = 0.55 + Math.min(0.8, form.radius() * 0.04);
                double offset = shard == 0 ? 0.0 : 1.0 + shard * 0.8;
                int startX = x + (int)Math.round(-dz * offset);
                int startZ = z + (int)Math.round(dx * offset);
                placeBrokenCrystalShard(startX, groundY, startZ, dx, dz, lean,
                    length, width, shardKey);
            }

            // A fractured foot ties the splinters into the remains of their parent spire.
            for (int oy = 0; oy < 2; oy++) {
                for (int ox = -1; ox <= 1; ox++) {
                    int bx = x + ox;
                    int bz = z + (ox == 0 ? 0 : (ox > 0 ? 1 : -1));
                    BlockPos base = new BlockPos(bx, groundY + oy, bz);
                    if (level.isEmptyBlock(base)) {
                        BlockState state = ((ox + oy + index) & 3) == 0
                            ? Blocks.PURPLE_STAINED_GLASS.defaultBlockState()
                            : Blocks.AMETHYST_BLOCK.defaultBlockState();
                        level.setBlock(base, state, 3);
                    }
                }
            }
        }
    }

    /** Builds a jagged, tapered, persistent block shard lying or leaning on the terrain. */
    private void placeBrokenCrystalShard(int startX, int startY, int startZ,
                                         double dirX, double dirZ, double rise,
                                         int length, double width, int key) {
        double sideX = -dirZ;
        double sideZ = dirX;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int step = 0; step <= length; step++) {
            double t = step / (double)length;
            int cx = startX + (int)Math.round(dirX * step);
            int cz = startZ + (int)Math.round(dirZ * step);
            int cy = startY + (int)Math.round(rise * step);
            double taper = Math.max(0.0, width * (1.0 - t) + 0.12);
            int sideBlocks = taper > 0.88 && step < length - 1 ? 1 : 0;
            for (int side = -sideBlocks; side <= sideBlocks; side++) {
                int bx = cx + (int)Math.round(sideX * side);
                int bz = cz + (int)Math.round(sideZ * side);
                if (!level.hasChunkAt(new BlockPos(bx, startY, bz))) continue;
                int terrainY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
                int by = Math.max(cy, terrainY);
                pos.set(bx, by, bz);
                if (!level.isEmptyBlock(pos)) continue;

                int material = Math.floorMod(step * 7 + side * 3 + key, 11);
                BlockState block = material == 0 || material == 7
                    ? Blocks.CALCITE.defaultBlockState()
                    : material == 3 || material == 9
                        ? Blocks.PURPLE_STAINED_GLASS.defaultBlockState()
                        : Blocks.AMETHYST_BLOCK.defaultBlockState();
                level.setBlock(pos, block, 3);

                // Occasional raised splinters make the cross-section visibly broken, not a straight beam.
                if (side == 0 && step > 1 && step < length - 1
                    && Math.floorMod(step * 13 + key, 5) == 0) {
                    pos.set(bx, by + 1, bz);
                    if (level.isEmptyBlock(pos)) {
                        level.setBlock(pos, Blocks.AMETHYST_BLOCK.defaultBlockState(), 3);
                    }
                }
            }
        }
    }

    private static double smoothstep(double a, double b, double value) {
        double t = Math.max(0.0, Math.min(1.0, (value - a) / (b - a)));
        return t * t * (3.0 - 2.0 * t);
    }

    private void discardNearbyNonPlayers() {
        var area = new net.minecraft.world.phys.AABB(
            targetX - 160.0, level.getMinBuildHeight(), targetZ - 160.0,
            targetX + 160.0, level.getMaxBuildHeight(), targetZ + 160.0);
        for (var entity : level.getEntities((net.minecraft.world.entity.Entity)null, area,
            entity -> !(entity instanceof net.minecraft.world.entity.player.Player)
                && !(entity instanceof net.minecraft.world.entity.item.FallingBlockEntity)
                && entity.distanceToSqr(targetX, targetY, targetZ) <= 160.0 * 160.0)) {
            entity.discard();
        }
    }
}
