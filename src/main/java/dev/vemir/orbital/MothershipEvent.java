/*
 * Server-authoritative Mothership timeline, terrain cut and sound cues.
 * Visible hull and beam geometry is rendered client-side from the synced event state.
 */
package dev.vemir.orbital;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class MothershipEvent {
    private static final int TRENCH_LENGTH = 100;
    private static final int TRENCH_COLUMNS_PER_TICK = 2;
    private static final int CRATER_SKY_SLICE = 16;

    private static final double[] STEP_WIDTH = {7.0, 5.0, 3.0};
    private static final int[] STEP_TOP = {0, -6, -12};
    private static final int[] STEP_BOTTOM = {-5, -11, -16};

    private final ServerLevel level;
    private final BlockPos target;
    private final double targetX, targetY, targetZ;
    private final double[] axis;
    private final boolean alongX;
    private final double major, minor, majorPoint, minorPoint;
    private final List<TrenchColumn> trenchColumns;

    private int ageTicks;
    private int nextTrenchColumn;
    private int nextCraterSkySlice;
    private int craterSkySlices;
    private boolean craterDug;

    private record TrenchColumn(int column, double distance, double minorCenter, double at) {}

    public MothershipEvent(ServerLevel level, BlockPos target, double targetPointX, double targetPointY,
                           double targetPointZ, double playerX, double playerZ) {
        this.level = level;
        this.target = target.immutable();
        this.targetX = targetPointX;
        this.targetY = targetPointY;
        this.targetZ = targetPointZ;
        this.axis = MothershipTimeline.beamAxis(targetPointX, targetPointZ, playerX, playerZ);
        this.alongX = Math.abs(axis[0]) >= Math.abs(axis[1]);
        this.major = alongX ? axis[0] : axis[1];
        this.minor = alongX ? axis[1] : axis[0];
        this.majorPoint = alongX ? targetPointX : targetPointZ;
        this.minorPoint = alongX ? targetPointZ : targetPointX;
        this.trenchColumns = buildTrenchColumns();
        int skyStart = target.getY() + 41;
        this.craterSkySlices = Math.max(0,
            (level.getMaxBuildHeight() - skyStart + CRATER_SKY_SLICE - 1) / CRATER_SKY_SLICE);
    }

    public boolean tick() {
        double time = ageTicks / 20.0;
        if (ageTicks == 60) EventSounds.play(level, target, EventSounds.MOTHERSHIP_ARRIVAL, 1.0F);
        if (ageTicks == 80) EventSounds.play(level, target, EventSounds.MOTHERSHIP_CHARGE, 0.9F);
        if (ageTicks == 164) EventSounds.play(level, target, EventSounds.MOTHERSHIP_FIRE, 1.0F);
        if (ageTicks == 444) EventSounds.play(level, target, EventSounds.MOTHERSHIP_DEPART, 0.9F);

        if (!craterDug && time >= 8.1) {
            digCrater();
            craterDug = true;
        }
        if (ageTicks == 166 || ageTicks == 180 || ageTicks == 196 || ageTicks == 224) {
            discardNonPlayersAt(targetX, targetY, targetZ, 40.0);
        }
        if (ageTicks >= 168 && ageTicks < 400 && (ageTicks - 168) % 5 == 0) {
            double distance = MothershipTimeline.sweepFraction(time) * TRENCH_LENGTH;
            discardNonPlayersAt(targetX + axis[0] * distance, targetY, targetZ + axis[1] * distance, 16.0);
        }
        if (craterDug && nextCraterSkySlice < craterSkySlices) {
            clearCraterSkySlice(nextCraterSkySlice++);
        }
        for (int i = 0; i < TRENCH_COLUMNS_PER_TICK && nextTrenchColumn < trenchColumns.size(); i++) {
            TrenchColumn column = trenchColumns.get(nextTrenchColumn);
            if (column.at() > time) break;
            nextTrenchColumn++;
            digTrenchColumn(column);
        }

        ageTicks++;
        return time < MothershipTimeline.END;
    }

    private void discardNonPlayersAt(double x, double y, double z, double radius) {
        var bounds = new net.minecraft.world.phys.AABB(
            x - radius, y - radius, z - radius,
            x + radius, y + radius, z + radius);
        for (var entity : level.getEntities((net.minecraft.world.entity.Entity)null, bounds,
            entity -> !(entity instanceof net.minecraft.world.entity.player.Player)
                && entity.distanceToSqr(x, y, z) <= radius * radius)) {
            entity.discard();
        }
    }

    private List<TrenchColumn> buildTrenchColumns() {
        if (Math.abs(major) < 1.0e-6) return List.of();
        double end = majorPoint + major * TRENCH_LENGTH;
        int lo = (int)Math.floor(Math.min(majorPoint, end) - 0.5) - 1;
        int hi = (int)Math.ceil(Math.max(majorPoint, end) - 0.5) + 1;
        List<TrenchColumn> columns = new ArrayList<>(TRENCH_LENGTH + 4);
        for (int column = lo; column <= hi; column++) {
            double distance = (column + 0.5 - majorPoint) / major;
            if (distance < 0.0 || distance >= TRENCH_LENGTH) continue;
            double minorCenter = minorPoint + minor * distance;
            double at = MothershipTimeline.timeAtSweepFraction(distance / TRENCH_LENGTH) - 0.3;
            columns.add(new TrenchColumn(column, distance, minorCenter, at));
        }
        columns.sort(Comparator.comparingDouble(TrenchColumn::at));
        return List.copyOf(columns);
    }

    /** Source laser parameters: scorch radii 40/36/34, bowl 22x14, shaft 7->5. */
    private void digCrater() {
        int by = target.getY();
        int floorY = level.getMinBuildHeight() + 1;
        int maxY = Math.min(level.getMaxBuildHeight() - 1, by + 40);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        // Original two-band blast, radius 34, followed by the separately sliced sky clear.
        for (int z = target.getZ() - 34; z <= target.getZ() + 34; z++) {
            for (int x = target.getX() - 34; x <= target.getX() + 34; x++) {
                if (Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ) >= 34.0
                    || !level.hasChunkAt(new BlockPos(x, by, z))) continue;
                clearColumn(pos, x, z, by + 1, maxY);
            }
        }

        // Original scorch bands only replace their corresponding surface materials.
        for (int z = target.getZ() - 40; z <= target.getZ() + 40; z++) {
            for (int x = target.getX() - 40; x <= target.getX() + 40; x++) {
                if (!level.hasChunkAt(new BlockPos(x, by, z))) continue;
                double radius = Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ);
                if (radius >= 40.0) continue;
                for (int y = by - 3; y <= by + 1; y++) {
                    pos.set(x, y, z);
                    BlockState old = level.getBlockState(pos);
                    if (old.hasBlockEntity() || terrainHash(x + y, z - y) < 0.12) continue;
                    if (old.is(Blocks.GRASS_BLOCK)) {
                        level.setBlock(pos, Blocks.BLACKSTONE.defaultBlockState(), 3);
                    } else if (radius < 36.0 && old.is(Blocks.SAND)) {
                        level.setBlock(pos, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
                    } else if (radius < 34.0 && old.is(Blocks.DIRT)) {
                        level.setBlock(pos, Blocks.COARSE_DIRT.defaultBlockState(), 3);
                    }
                }
            }
        }

        // Bowl: 22-block radius, 14-block depth, two-block terraces with fused mixed lining.
        for (int depth = 0; depth < 14; depth += 2) {
            int radius = Math.max(3, (int)(22.0
                * Math.sqrt(1.0 - (double)depth / 14.5)));
            int minX = (int)Math.floor(targetX - radius - 1);
            int maxX = (int)Math.ceil(targetX + radius + 1);
            int minZ = (int)Math.floor(targetZ - radius - 1);
            int maxZ = (int)Math.ceil(targetZ + radius + 1);
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    if (!level.hasChunkAt(new BlockPos(x, by, z))) continue;
                    if (Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ) >= radius) continue;
                    clearColumn(pos, x, z, by - depth - 1, by - depth);
                    if (depth > 0 && Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ) >= radius - 1.5) {
                        BlockState lining = liningBlock(x, z, depth);
                        setNatural(pos, x, by - depth - 2, z, lining);
                    }
                }
            }
        }
        // The bowl floor is magma with irregular obsidian patches, matching MOTHERSHIP.bowl_floor.
        fillDisc(pos, 18, by - 14, by - 13, Blocks.MAGMA_BLOCK.defaultBlockState(), 0.25, 0x41);

        // Shaft drilled to the world floor; its radius tapers from 7 to 5 exactly as the source plan.
        int shaftIndex = 0;
        int yHigh = by - 14;
        while (yHigh >= floorY) {
            int radius = Math.max(5, (int)Math.round(7.0 - shaftIndex * 0.25));
            int yLow = Math.max(floorY, yHigh - 3);
            int minX = (int)Math.floor(targetX - radius - 1);
            int maxX = (int)Math.ceil(targetX + radius + 1);
            int minZ = (int)Math.floor(targetZ - radius - 1);
            int maxZ = (int)Math.ceil(targetZ + radius + 1);
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    if (!level.hasChunkAt(new BlockPos(x, by, z))
                        || Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ) >= radius) continue;
                    clearColumn(pos, x, z, yLow, yHigh);
                    if (Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ) >= radius - 1.0) {
                        for (int y = yLow; y <= yHigh; y++) {
                            placeIfSafe(pos, x, y, z, liningBlock(x, z, shaftIndex));
                        }
                    }
                }
            }
            yHigh -= 4;
            shaftIndex++;
        }

        // Original bottom set: a four-block magma pad and a three-block lava core.
        fillDisc(pos, 4, floorY, floorY, Blocks.MAGMA_BLOCK.defaultBlockState(), 0.0, 0x77);
        fillDisc(pos, 3, floorY + 1, Math.min(level.getMaxBuildHeight() - 1, floorY + 3),
            Blocks.LAVA.defaultBlockState(), 0.0, 0x78);
    }

    private void fillDisc(BlockPos.MutableBlockPos pos, int radius, int minY, int maxY,
                          BlockState block, double roughness, int salt) {
        for (int z = target.getZ() - radius; z <= target.getZ() + radius; z++) {
            for (int x = target.getX() - radius; x <= target.getX() + radius; x++) {
                if (!level.hasChunkAt(new BlockPos(x, target.getY(), z))
                    || Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ) >= radius) continue;
                for (int y = minY; y <= maxY; y++) {
                    pos.set(x, y, z);
                    BlockState old = level.getBlockState(pos);
                    if (old.hasBlockEntity()) continue;
                    BlockState placed = roughness > 0.0 && terrainHash(x + salt, z - salt) < roughness
                        ? Blocks.OBSIDIAN.defaultBlockState() : block;
                    level.setBlock(pos, placed, 3);
                }
            }
        }
    }

    private BlockState liningBlock(int x, int z, int layer) {
        double roll = terrainHash(x + layer * 31, z - layer * 17);
        if (roll < 0.35) return Blocks.OBSIDIAN.defaultBlockState();
        if (roll < 0.57) return Blocks.MAGMA_BLOCK.defaultBlockState();
        if (roll < 0.75) return Blocks.TINTED_GLASS.defaultBlockState();
        if (roll < 0.90) return Blocks.SMOOTH_BASALT.defaultBlockState();
        return Blocks.CYAN_STAINED_GLASS.defaultBlockState();
    }

    private void clearCraterSkySlice(int slice) {
        int by = target.getY();
        int minY = by + 41 + slice * CRATER_SKY_SLICE;
        int maxY = Math.min(level.getMaxBuildHeight() - 1, minY + CRATER_SKY_SLICE - 1);
        if (minY > maxY) return;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = target.getZ() - 34; z <= target.getZ() + 34; z++) {
            for (int x = target.getX() - 34; x <= target.getX() + 34; x++) {
                if (Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ) >= 34.0
                    || !level.hasChunkAt(new BlockPos(x, by, z))) continue;
                clearColumn(pos, x, z, minY, maxY);
            }
        }
    }

    /** One beam-swept column, cut in three descending steps and lined as it advances. */
    private void digTrenchColumn(TrenchColumn column) {
        int c = column.column();
        double nc = column.minorCenter();
        int by = target.getY();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int steps = column.distance() > 95.0 ? 1 : column.distance() > 89.0 ? 2 : 3;
        int deepest = by;

        for (int step = 0; step < steps; step++) {
            int[] span = span(nc, STEP_WIDTH[step]);
            int n0 = span[0], n1 = span[1];
            int y0 = by + STEP_BOTTOM[step], y1 = by + STEP_TOP[step];
            // Fused primary lining on the walls and floor, replacing natural terrain only.
            for (int q = n0 - 2; q <= n0 - 1; q++) {
                for (int y = y0 - 1; y <= y1; y++) setNaturalAtColumn(pos, c, q, y, Blocks.OBSIDIAN.defaultBlockState());
            }
            for (int q = n1 + 1; q <= n1 + 2; q++) {
                for (int y = y0 - 1; y <= y1; y++) setNaturalAtColumn(pos, c, q, y, Blocks.OBSIDIAN.defaultBlockState());
            }
            for (int q = n0 - 1; q <= n1 + 1; q++) {
                setNaturalAtColumn(pos, c, q, y0 - 1, Blocks.OBSIDIAN.defaultBlockState());
            }

            for (int q = n0; q <= n1; q++) {
                int x = alongX ? c : q;
                int z = alongX ? q : c;
                clearColumn(pos, x, z, y0, y1);
            }
            deepest = y0;

            if (Math.floorMod(c + step * 7, 11) == 0) {
                int side = (Math.floorMod(c, 2) == 0) ? n0 - 1 : n1 + 1;
                setNaturalAtColumn(pos, c, side, y0 + 1, Blocks.CALCITE.defaultBlockState());
                setNaturalAtColumn(pos, c, side, y0 + 2, Blocks.AMETHYST_BLOCK.defaultBlockState());
            }
        }

        // Two deterministic inlays selected from the source's weighted secondary lining palette.
        for (int patch = 0; patch < 2; patch++) {
            double h0 = terrainHash(c + patch * 17, (int)Math.floor(nc) - patch * 13);
            int selected = Math.min(steps - 1, (int)(h0 * steps));
            int[] patchSpan = span(nc, STEP_WIDTH[selected]);
            int side = terrainHash(c - patch * 23, (int)Math.floor(nc) + patch * 29) < 0.5
                ? patchSpan[0] - 1 : patchSpan[1] + 1;
            int y = by + STEP_BOTTOM[selected] - 1
                + (int)(terrainHash(c + patch * 37, (int)Math.floor(nc) - patch * 41)
                * (STEP_TOP[selected] - STEP_BOTTOM[selected] + 2));
            double material = terrainHash(c - patch * 47, (int)Math.floor(nc) + patch * 53);
            BlockState inlay = material < 0.22 ? Blocks.MAGMA_BLOCK.defaultBlockState()
                : material < 0.40 ? Blocks.TINTED_GLASS.defaultBlockState()
                : material < 0.55 ? Blocks.SMOOTH_BASALT.defaultBlockState()
                : Blocks.CYAN_STAINED_GLASS.defaultBlockState();
            replaceIf(pos, alongX ? c : side, y, alongX ? side : c,
                Blocks.OBSIDIAN, inlay);
        }

        // The beam cuts through everything above the trench, not a tunnel beneath it.
        int[] airSpan = span(nc, 9.0);
        for (int q = airSpan[0]; q <= airSpan[1]; q++) {
            int x = alongX ? c : q;
            int z = alongX ? q : c;
            if (level.hasChunkAt(new BlockPos(x, by, z))) {
                clearColumn(pos, x, z, by + 1, level.getMaxBuildHeight() - 1);
            }
        }

        // Charred lips, molten floor pools and a few persistent fires.
        int[] lip = span(nc, 7.0);
        for (int q = lip[0] - 12; q <= lip[0] - 3; q++) scorchLip(pos, c, q, by);
        for (int q = lip[1] + 3; q <= lip[1] + 12; q++) scorchLip(pos, c, q, by);
        if (Math.floorMod(c, 5) == 0) {
            int mid = (int)Math.floor(nc);
            placeIfSafe(pos, alongX ? c : mid, deepest, alongX ? mid : c, Blocks.LAVA.defaultBlockState());
        }
        if (Math.floorMod(c, 3) == 0) {
            int fireQ = Math.floorMod(c, 2) == 0 ? lip[0] - 3 : lip[1] + 3;
            int x = alongX ? c : fireQ;
            int z = alongX ? fireQ : c;
            pos.set(x, by + 1, z);
            if (level.getBlockState(pos).isAir()) {
                pos.set(x, by, z);
                if (level.getBlockState(pos).isSolid()) {
                    pos.set(x, by + 1, z);
                    BlockState fire = Blocks.FIRE.defaultBlockState();
                    if (fire.canSurvive(level, pos)) level.setBlock(pos, fire, 3);
                }
            }
        }
    }

    private int[] span(double center, double halfWidth) {
        double extent = halfWidth / Math.abs(major);
        return new int[] {(int)Math.ceil(center - extent - 0.5),
            (int)Math.floor(center + extent - 0.5)};
    }

    private void scorchLip(BlockPos.MutableBlockPos pos, int majorCell, int minorCell, int by) {
        int x = alongX ? majorCell : minorCell;
        int z = alongX ? minorCell : majorCell;
        if (!level.hasChunkAt(new BlockPos(x, by, z))) return;
        for (int y = by - 3; y <= by + 1; y++) {
            pos.set(x, y, z);
            BlockState old = level.getBlockState(pos);
            if (old.hasBlockEntity() || terrainHash(x + y, z - y) < 0.12) continue;
            if (old.is(Blocks.GRASS_BLOCK)) {
                level.setBlock(pos, Blocks.BLACKSTONE.defaultBlockState(), 3);
            } else if (old.is(Blocks.SAND)) {
                level.setBlock(pos, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
            } else if (old.is(Blocks.DIRT)) {
                level.setBlock(pos, Blocks.COARSE_DIRT.defaultBlockState(), 3);
            }
        }
    }

    private void setNaturalAtColumn(BlockPos.MutableBlockPos pos, int majorCell, int minorCell,
                                    int y, BlockState replacement) {
        int x = alongX ? majorCell : minorCell;
        int z = alongX ? minorCell : majorCell;
        setNatural(pos, x, y, z, replacement);
    }

    private void replaceIf(BlockPos.MutableBlockPos pos, int x, int y, int z,
                           net.minecraft.world.level.block.Block expected, BlockState replacement) {
        if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()
            || !level.hasChunkAt(new BlockPos(x, y, z))) return;
        pos.set(x, y, z);
        if (level.getBlockState(pos).is(expected)) level.setBlock(pos, replacement, 3);
    }

    private void placeIfSafe(BlockPos.MutableBlockPos pos, int x, int y, int z, BlockState replacement) {
        if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()
            || !level.hasChunkAt(new BlockPos(x, y, z))) return;
        pos.set(x, y, z);
        if (!level.getBlockState(pos).hasBlockEntity()) level.setBlock(pos, replacement, 3);
    }

    private void setNatural(BlockPos.MutableBlockPos pos, int x, int y, int z, BlockState replacement) {
        if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()
            || !level.hasChunkAt(new BlockPos(x, y, z))) return;
        pos.set(x, y, z);
        BlockState old = level.getBlockState(pos);
        boolean natural = old.is(BlockTags.BASE_STONE_OVERWORLD)
            || old.is(BlockTags.DIRT)
            || old.is(BlockTags.SAND)
            || old.is(BlockTags.TERRACOTTA)
            || old.is(Blocks.GRAVEL);
        if (natural && !old.hasBlockEntity()) level.setBlock(pos, replacement, 3);
    }

    private void clearColumn(BlockPos.MutableBlockPos pos, int x, int z, int fromY, int toY) {
        if (!level.hasChunkAt(new BlockPos(x, target.getY(), z))) return;
        int from = Math.max(level.getMinBuildHeight(), fromY);
        int to = Math.min(level.getMaxBuildHeight() - 1, toY);
        for (int y = from; y <= to; y++) {
            pos.set(x, y, z);
            BlockState old = level.getBlockState(pos);
            if (!old.isAir() && !old.hasBlockEntity()) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
            }
        }
    }

    private double terrainHash(int x, int z) {
        int value = x * 73_856_093 ^ z * 19_349_663 ^ (int)targetX * 834_927_91;
        value ^= value >>> 16;
        value *= 0x7feb352d;
        value ^= value >>> 15;
        return Integer.toUnsignedLong(value) / 4294967295.0;
    }
}
