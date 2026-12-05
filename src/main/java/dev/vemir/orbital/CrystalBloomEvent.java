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
import dev.vemir.orbital.client.geometry.CrystalBloomDebris;
import dev.vemir.orbital.client.geometry.CrystalSpireMesh;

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
    private final List<CrystalBloomDebris.Piece> landedPieces;
    private int nextLandedPiece;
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
        this.landedPieces = CrystalBloomDebris.layout(seed).stream()
            .sorted(Comparator.comparingDouble(CrystalBloomDebris.Piece::restTime)).toList();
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
        // Original cb_landed: each clipped flying shard becomes a permanent block shell
        // at its computed rest pose. Keep this staged so a burst cannot monopolize a tick.
        for (int i = 0; i < 2 && nextLandedPiece < landedPieces.size(); i++) {
            CrystalBloomDebris.Piece piece = landedPieces.get(nextLandedPiece);
            if (DETONATION + piece.restTime() > time) break;
            buildLandedPiece(piece, nextLandedPiece);
            nextLandedPiece++;
        }
        ageTicks++;
        return ageTicks < 60 * 20 || nextTerrainStep < terrainSteps.size()
            || nextLandedPiece < landedPieces.size();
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
    }


    /**
     * Port of cb_draped_blocks: voxelizes the very same convex fragment planes
     * used by the client flight mesh. Only the one-block outer shell is built;
     * the source does not leave a solid opaque cuboid.
     */
    private void buildLandedPiece(CrystalBloomDebris.Piece piece, int ordinal) {
        // Source cb_rest_on: settle the rigid fragment against the ground as it
        // exists when it lands, rather than leaving it at a fixed target-height.
        double dy = estimateRestOffset(piece);
        CrystalBloomDebris.RestPose pose = piece.restPose(dy);
        List<CrystalSpireMesh.PlaneSpec> planes = pose.planes();
        List<CrystalSpireMesh.PlaneSpec> innerPlanes = new ArrayList<>(planes.size());
        for (CrystalSpireMesh.PlaneSpec plane : planes) {
            double inset = Math.max(Math.abs(plane.nx()),
                Math.max(Math.abs(plane.ny()), Math.abs(plane.nz())));
            innerPlanes.add(new CrystalSpireMesh.PlaneSpec(plane.nx(), plane.ny(),
                plane.nz(), plane.distance() - inset));
        }

        double reach = (0.62 * piece.length() + 1.1 * piece.width() + 2.0) * 0.5 + 1.0;
        int x0 = (int)Math.floor(targetX + pose.x() - reach);
        int x1 = (int)Math.ceil(targetX + pose.x() + reach);
        int z0 = (int)Math.floor(targetZ + pose.z() - reach);
        int z1 = (int)Math.ceil(targetZ + pose.z() + reach);
        int seed = shaderSeed ^ ordinal * 0x9e37;
        String[] palette = landedPalette(piece.family());
        double highest = Double.NEGATIVE_INFINITY;
        int highestX = 0, highestZ = 0, highestGround = 0;
        boolean built = false;

        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                if (!level.hasChunkAt(new BlockPos(x, target.getY(), z))) continue;
                int groundY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                double fx = x + 0.5 - targetX;
                double fz = z + 0.5 - targetZ;
                double[] span = verticalSpan(planes, fx, fz);
                if (span == null) continue;

                double groundRelative = groundY - targetY;
                if (span[1] - groundRelative > highest) {
                    highest = span[1] - groundRelative;
                    highestX = x;
                    highestZ = z;
                    highestGround = groundY;
                }
                int lo = Math.max((int)Math.ceil(span[0] + targetY - 0.5), groundY);
                int hi = (int)Math.floor(span[1] + targetY - 0.5);
                if (hi < lo) continue;

                double[] innerSpan = verticalSpan(innerPlanes, fx, fz);
                double patchNoise = CrystalBloomGeometry.terrainNoise(
                    fx + targetX, fz + targetZ, 3.0, seed ^ 0x540);
                for (int y = lo; y <= hi; y++) {
                    double fy = y + 0.5 - targetY;
                    if (innerSpan != null && fy >= innerSpan[0] && fy <= innerSpan[1]) continue;

                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState old = level.getBlockState(pos);
                    if (old.hasBlockEntity() || (!old.isAir() && !old.canBeReplaced())) continue;

                    int yp = y - (int)Math.floor(targetY);
                    String block = patchNoise > 0.72 && (yp + (x ^ z)) % 3 != 0
                        ? palette[2] : ((yp ^ x ^ z) % 4 == 0 ? palette[1] : palette[0]);
                    level.setBlock(pos, landedBlock(block), 3);
                    built = true;
                }
            }
        }
        // Source cb_rested_blocks keeps a single visible glassy voxel if the
        // fragment is thinner than the block grid and its shell has no voxels.
        if (!built && highest > 0.15
            && level.hasChunkAt(new BlockPos(highestX, target.getY(), highestZ))) {
            BlockPos fallback = new BlockPos(highestX, highestGround, highestZ);
            BlockState old = level.getBlockState(fallback);
            if (!old.hasBlockEntity() && (old.isAir() || old.canBeReplaced())) {
                level.setBlock(fallback, landedBlock(palette[1]), 3);
            }
        }
    }

    /** Direct port of cb_rest_on's low-quarter contact and wedge constraints. */
    private double estimateRestOffset(CrystalBloomDebris.Piece piece) {
        CrystalBloomDebris.RestPose base = piece.restPose(0.0);
        double levelAtLanding = piece.y() + piece.vy() * piece.flightTime()
            - 0.5 * 22.0 * piece.flightTime() * piece.flightTime()
            - Math.min(piece.y(), 0.0);
        double reach = (0.62 * piece.length() + 1.1 * piece.width() + 2.0) * 0.5 + 1.0;
        int x0 = (int)Math.floor(targetX + base.x() - reach);
        int x1 = (int)Math.ceil(targetX + base.x() + reach);
        int z0 = (int)Math.floor(targetZ + base.z() - reach);
        int z1 = (int)Math.ceil(targetZ + base.z() + reach);

        record GroundColumn(double low, double high, double ground) {}
        List<GroundColumn> columns = new ArrayList<>();
        int all = 0;
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                double fx = x + 0.5 - targetX;
                double fz = z + 0.5 - targetZ;
                double[] span = verticalSpan(base.planes(), fx, fz);
                if (span == null) continue;
                all++;
                if (!level.hasChunkAt(new BlockPos(x, target.getY(), z))) continue;
                int groundY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                columns.add(new GroundColumn(span[0], span[1], groundY - targetY));
            }
        }
        if (columns.isEmpty() || columns.size() * 10 < all * 7) return 0.0;

        List<GroundColumn> contact = columns.stream()
            .filter(column -> column.low() - levelAtLanding <= 0.5).toList();
        if (contact.isEmpty()) contact = columns;
        List<Double> heights = contact.stream().map(GroundColumn::ground).sorted().toList();
        double dy = heights.get(heights.size() / 4) - levelAtLanding;
        for (GroundColumn column : contact) {
            dy = Math.min(dy, column.ground() + 0.5 - column.low());
        }
        double out = columns.stream().mapToDouble(column -> column.high() - levelAtLanding)
            .max().orElse(0.0);
        double over = columns.stream().mapToDouble(column -> column.high() - column.ground())
            .max().orElse(0.0);
        if (out > 0.0) dy = Math.max(dy, 0.5 * out - over);
        return Math.max(-60.0, Math.min(60.0, dy));
    }

    private static double[] verticalSpan(List<CrystalSpireMesh.PlaneSpec> planes, double x, double z) {
        double low = -1.0e9, high = 1.0e9;
        for (CrystalSpireMesh.PlaneSpec plane : planes) {
            double numerator = plane.distance() - plane.nx() * x - plane.nz() * z;
            if (Math.abs(plane.ny()) < 1.0e-9) {
                if (numerator < 0.0) return null;
                continue;
            }
            double y = numerator / plane.ny();
            if (plane.ny() < 0.0) low = Math.max(low, y);
            else high = Math.min(high, y);
        }
        return low <= high ? new double[]{low, high} : null;
    }

    private static double bowlDepth(double radius) {
        return radius < 88.0
            ? 28.0 * Math.pow(1.0 - (radius / 88.0) * (radius / 88.0), 0.75) : 0.0;
    }

    private static String[] landedPalette(int family) {
        return switch (family) {
            case 0 -> new String[]{"minecraft:amethyst_block", "minecraft:purple_stained_glass", "minecraft:tinted_glass"};
            case 1 -> new String[]{"minecraft:amethyst_block", "minecraft:magenta_stained_glass", "minecraft:purple_stained_glass"};
            case 2 -> new String[]{"minecraft:calcite", "minecraft:pink_stained_glass", "minecraft:magenta_stained_glass"};
            case 3 -> new String[]{"minecraft:quartz_block", "minecraft:light_gray_stained_glass", "minecraft:light_blue_stained_glass"};
            case 4 -> new String[]{"minecraft:packed_ice", "minecraft:cyan_stained_glass", "minecraft:light_blue_stained_glass"};
            default -> new String[]{"minecraft:blue_ice", "minecraft:blue_stained_glass", "minecraft:tinted_glass"};
        };
    }

    private static BlockState landedBlock(String id) {
        return switch (id) {
            case "minecraft:amethyst_block" -> Blocks.AMETHYST_BLOCK.defaultBlockState();
            case "minecraft:purple_stained_glass" -> Blocks.PURPLE_STAINED_GLASS.defaultBlockState();
            case "minecraft:tinted_glass" -> Blocks.TINTED_GLASS.defaultBlockState();
            case "minecraft:magenta_stained_glass" -> Blocks.MAGENTA_STAINED_GLASS.defaultBlockState();
            case "minecraft:pink_stained_glass" -> Blocks.PINK_STAINED_GLASS.defaultBlockState();
            case "minecraft:calcite" -> Blocks.CALCITE.defaultBlockState();
            case "minecraft:quartz_block" -> Blocks.QUARTZ_BLOCK.defaultBlockState();
            case "minecraft:light_gray_stained_glass" -> Blocks.LIGHT_GRAY_STAINED_GLASS.defaultBlockState();
            case "minecraft:light_blue_stained_glass" -> Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState();
            case "minecraft:packed_ice" -> Blocks.PACKED_ICE.defaultBlockState();
            case "minecraft:cyan_stained_glass" -> Blocks.CYAN_STAINED_GLASS.defaultBlockState();
            case "minecraft:blue_ice" -> Blocks.BLUE_ICE.defaultBlockState();
            case "minecraft:blue_stained_glass" -> Blocks.BLUE_STAINED_GLASS.defaultBlockState();
            default -> Blocks.AMETHYST_BLOCK.defaultBlockState();
        };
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
