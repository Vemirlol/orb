/*
 * Server-authoritative Mothership timeline, terrain cut and sound cues.
 * Visible hull and beam geometry is rendered client-side from the synced event state.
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
        if (ageTicks == 120) EventSounds.play(level, target, EventSounds.MOTHERSHIP_CHARGE, 0.9F);
        if (ageTicks == 164) EventSounds.play(level, target, EventSounds.MOTHERSHIP_FIRE, 1.0F);
        if (ageTicks == 460) EventSounds.play(level, target, EventSounds.MOTHERSHIP_DEPART, 0.9F);

        if (!craterDug && time >= 8.1) {
            digCrater();
            craterDug = true;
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

    /** First blast, bowl, shaft and lava well under the mothership's beam focus. */
    private void digCrater() {
        int by = target.getY();
        int minY = level.getMinBuildHeight() + 1;
        int maxY = Math.min(level.getMaxBuildHeight() - 1, by + 40);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int z = target.getZ() - 40; z <= target.getZ() + 40; z++) {
            for (int x = target.getX() - 40; x <= target.getX() + 40; x++) {
                if (!level.hasChunkAt(new BlockPos(x, by, z))) continue;
                double radius = Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ);
                if (radius > 40.0) continue;

                if (radius < 34.0) {
                    clearColumn(pos, x, z, by + 1, maxY);
                    for (int depth = 0; depth < 16; depth += 2) {
                        double bowlRadius = Math.max(3.0,
                            30.0 * Math.sqrt(Math.max(0.0, 1.0 - depth / 16.5)));
                        if (radius < bowlRadius) {
                            clearColumn(pos, x, z, by - depth - 1, by - depth);
                            setNatural(pos, x, by - depth - 2, z, Blocks.SMOOTH_BASALT.defaultBlockState());
                        }
                    }
                    if (radius < 7.0) {
                        int shaftIndex = 0;
                        for (int y = by - 16; y >= minY; y -= 4, shaftIndex++) {
                            int shaftRadius = Math.max(5, (int)Math.round(7.0 - shaftIndex * 0.25));
                            if (radius < shaftRadius) clearColumn(pos, x, z, Math.max(minY, y - 3), y);
                        }
                        if (radius < 5.0) {
                            pos.set(x, minY, z);
                            if (!level.getBlockState(pos).hasBlockEntity()) {
                                level.setBlock(pos, Blocks.LAVA.defaultBlockState(), 3);
                            }
                            setNatural(pos, x, minY - 1, z, Blocks.OBSIDIAN.defaultBlockState());
                        }
                    }
                } else {
                    double roll = terrainHash(x, z);
                    BlockState scorch = roll > 0.66 ? Blocks.MAGMA_BLOCK.defaultBlockState()
                        : roll > 0.33 ? Blocks.BLACKSTONE.defaultBlockState()
                        : Blocks.POLISHED_BLACKSTONE.defaultBlockState();
                    for (int y = by - 3; y <= by + 1; y++) {
                        setNatural(pos, x, y, z, scorch);
                    }
                }
            }
        }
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
                for (int y = y0 - 1; y <= y1; y++) setNaturalAtColumn(pos, c, q, y, Blocks.SMOOTH_BASALT.defaultBlockState());
            }
            for (int q = n1 + 1; q <= n1 + 2; q++) {
                for (int y = y0 - 1; y <= y1; y++) setNaturalAtColumn(pos, c, q, y, Blocks.SMOOTH_BASALT.defaultBlockState());
            }
            for (int q = n0 - 1; q <= n1 + 1; q++) {
                setNaturalAtColumn(pos, c, q, y0 - 1, Blocks.SMOOTH_BASALT.defaultBlockState());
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
            setNaturalAtColumn(pos, c, mid, deepest, Blocks.LAVA.defaultBlockState());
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
        double n = terrainHash(x, z);
        BlockState scorch = n > 0.6 ? Blocks.MAGMA_BLOCK.defaultBlockState()
            : n > 0.3 ? Blocks.BLACKSTONE.defaultBlockState()
            : Blocks.POLISHED_BLACKSTONE.defaultBlockState();
        for (int y = by - 3; y <= by + 1; y++) setNatural(pos, x, y, z, scorch);
    }

    private void setNaturalAtColumn(BlockPos.MutableBlockPos pos, int majorCell, int minorCell,
                                    int y, BlockState replacement) {
        int x = alongX ? majorCell : minorCell;
        int z = alongX ? minorCell : majorCell;
        setNatural(pos, x, y, z, replacement);
    }

    private void setNatural(BlockPos.MutableBlockPos pos, int x, int y, int z, BlockState replacement) {
        if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()
            || !level.hasChunkAt(new BlockPos(x, y, z))) return;
        pos.set(x, y, z);
        BlockState old = level.getBlockState(pos);
        if (!old.isAir() && old.isSolid() && !old.hasBlockEntity()) {
            level.setBlock(pos, replacement, 3);
        }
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
