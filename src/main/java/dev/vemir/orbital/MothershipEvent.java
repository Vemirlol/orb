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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class MothershipEvent {
    private static final int TRENCH_LENGTH = 100;
    private static final int TRENCH_COLUMNS_PER_TICK = 2;
    private static final int CRATER_SKY_SLICE = 16;
    private static final int CRATER_WORK_PER_TICK = 8;

    private static final double[] STEP_WIDTH = {7.0, 5.0, 3.0};
    private static final int[] STEP_TOP = {0, -6, -12};
    private static final int[] STEP_BOTTOM = {-5, -11, -16};

    private final ServerLevel level;
    private final BlockPos target;
    private final double targetX, targetY, targetZ;
    private final double playerX, playerZ;
    private final double[] axis;
    private final boolean alongX;
    private final double major, minor, majorPoint, minorPoint;
    private final List<TrenchColumn> trenchColumns;
    private final ArrayDeque<Runnable> craterWork = new ArrayDeque<>();

    private int ageTicks;
    private int nextTrenchColumn;
    private boolean craterDug;

    private record TrenchColumn(int column, double distance, double minorCenter, double at) {}

    public MothershipEvent(ServerLevel level, BlockPos target, double targetPointX, double targetPointY,
                           double targetPointZ, double playerX, double playerZ) {
        this.level = level;
        this.target = target.immutable();
        this.targetX = targetPointX;
        this.targetY = targetPointY;
        this.targetZ = targetPointZ;
        this.playerX = playerX;
        this.playerZ = playerZ;
        this.axis = MothershipTimeline.beamAxis(targetPointX, targetPointZ, playerX, playerZ);
        this.alongX = Math.abs(axis[0]) >= Math.abs(axis[1]);
        this.major = alongX ? axis[0] : axis[1];
        this.minor = alongX ? axis[1] : axis[0];
        this.majorPoint = alongX ? targetPointX : targetPointZ;
        this.minorPoint = alongX ? targetPointZ : targetPointX;
        this.trenchColumns = buildTrenchColumns();
    }

    private void playAt(double seconds, int tick, net.neoforged.neoforge.registries.DeferredHolder<net.minecraft.sounds.SoundEvent, net.minecraft.sounds.SoundEvent> sound, float volume) {
        if (tick == Math.round(seconds * 20.0)) EventSounds.play(level, target, sound, volume);
    }

    public boolean tick() {
        double time = ageTicks / 20.0;
        double shipDelay = Math.sqrt(Math.pow(targetX - playerX, 2.0)
            + Math.pow(targetZ - playerZ, 2.0) + 420.0 * 420.0) / 343.0;
        double beamDelay = Math.hypot(targetX - playerX, targetZ - playerZ) / 343.0;
        playAt(2.98, ageTicks, EventSounds.MOTHERSHIP_ARRIVAL, 1.0F);
        playAt(3.0 + shipDelay, ageTicks, EventSounds.MOTHERSHIP_BOOM, 1.0F);
        playAt(3.3 + shipDelay, ageTicks, EventSounds.MOTHERSHIP_HUM, 0.8F);
        playAt(4.0, ageTicks, EventSounds.MOTHERSHIP_CHARGE, 1.0F);
        playAt(8.35, ageTicks, EventSounds.MOTHERSHIP_BEAM1, 1.0F);
        playAt(14.1, ageTicks, EventSounds.MOTHERSHIP_BEAM2, 1.0F);
        playAt(8.2 + beamDelay + 1.2, ageTicks, EventSounds.MOTHERSHIP_RUMBLE, 0.9F);
        playAt(8.2 + beamDelay + 7.4, ageTicks, EventSounds.MOTHERSHIP_RUMBLE, 0.8F);
        for (int k = 0; k < 7; k++) {
            double sweepAt = 9.4 + k * 1.35 + beamDelay;
            if (ageTicks == Math.round(sweepAt * 20.0)) {
                EventSounds.play(level, target, k % 2 == 0
                    ? EventSounds.MOTHERSHIP_SWEEP1 : EventSounds.MOTHERSHIP_SWEEP2, 0.7F);
            }
        }
        playAt(20.0 + beamDelay, ageTicks, EventSounds.MOTHERSHIP_CUTOFF, 0.9F);
        playAt(22.2, ageTicks, EventSounds.MOTHERSHIP_DEPART, 1.0F);
        playAt(23.0 + shipDelay, ageTicks, EventSounds.MOTHERSHIP_BOOM, 0.8F);

        if (!craterDug && time >= 8.1) {
            buildCraterWork();
            craterDug = true;
        }
        for (int i = 0; i < CRATER_WORK_PER_TICK && !craterWork.isEmpty(); i++) {
            craterWork.removeFirst().run();
        }
        if (ageTicks == 166 || ageTicks == 180 || ageTicks == 196 || ageTicks == 224) {
            discardNonPlayersAt(targetX, targetY, targetZ, 40.0);
        }
        if (ageTicks >= 168 && ageTicks < 400 && (ageTicks - 168) % 5 == 0) {
            double distance = MothershipTimeline.sweepFraction(time) * TRENCH_LENGTH;
            discardNonPlayersAt(targetX + axis[0] * distance, targetY, targetZ + axis[1] * distance, 16.0);
        }
        for (int i = 0; i < TRENCH_COLUMNS_PER_TICK && nextTrenchColumn < trenchColumns.size(); i++) {
            TrenchColumn column = trenchColumns.get(nextTrenchColumn);
            if (column.at() > time) break;
            nextTrenchColumn++;
            digTrenchColumn(column);
        }

        ageTicks++;
        return time < MothershipTimeline.END || !craterWork.isEmpty() || nextTrenchColumn < trenchColumns.size();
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

    /** Queue the source crater as small layer/chunk jobs instead of one server-stalling tick. */
    private void buildCraterWork() {
        int by = target.getY();
        int floorY = level.getMinBuildHeight() + 1;
        for (int y = by + 1; y <= by + 40; y++) {
            final int layer = y;
            craterWork.add(() -> clearBlastLayer(layer));
        }
        for (int y = by - 3; y <= by + 1; y++) {
            final int layer = y;
            craterWork.add(() -> scorchLayer(layer));
        }
        for (int depth = 0; depth < 14; depth += 2) {
            final int layer = depth;
            craterWork.add(() -> digBowlLayer(layer));
        }
        int index = 0;
        for (int yHigh = by - 14; yHigh >= floorY; yHigh -= 4, index++) {
            final int high = yHigh;
            final int low = Math.max(floorY, yHigh - 3);
            final int shaftIndex = index;
            final int radius = Math.max(5, (int)Math.round(7.0 - shaftIndex * 0.25));
            craterWork.add(() -> digShaftSlice(high, low, radius, shaftIndex));
        }
        craterWork.add(() -> fillBottomLayer(floorY, 4, Blocks.MAGMA_BLOCK.defaultBlockState(), 0.0, 0x77));
        for (int y = floorY + 1; y <= Math.min(level.getMaxBuildHeight() - 1, floorY + 3); y++) {
            final int layer = y;
            craterWork.add(() -> fillBottomLayer(layer, 3, Blocks.LAVA.defaultBlockState(), 0.0, 0x78));
        }

        int minChunkX = Math.floorDiv((int)Math.floor(targetX - 34.0), 16);
        int maxChunkX = Math.floorDiv((int)Math.floor(targetX + 34.0), 16);
        int minChunkZ = Math.floorDiv((int)Math.floor(targetZ - 34.0), 16);
        int maxChunkZ = Math.floorDiv((int)Math.floor(targetZ + 34.0), 16);
        int skyStart = by + 41;
        for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
            for (int cx = minChunkX; cx <= maxChunkX; cx++) {
                ChunkPos chunk = new ChunkPos(cx, cz);
                if (!chunkTouchesCircle(chunk, 34.0)) continue;
                for (int y = skyStart; y < level.getMaxBuildHeight(); y += CRATER_SKY_SLICE) {
                    final int low = y;
                    final int high = Math.min(level.getMaxBuildHeight() - 1, y + CRATER_SKY_SLICE - 1);
                    craterWork.add(() -> clearSkyChunkSlice(chunk, low, high));
                }
            }
        }
    }

    private boolean chunkTouchesCircle(ChunkPos chunk, double radius) {
        double minX = chunk.getMinBlockX(), maxX = minX + 16.0;
        double minZ = chunk.getMinBlockZ(), maxZ = minZ + 16.0;
        double nearestX = Math.max(minX, Math.min(targetX, maxX));
        double nearestZ = Math.max(minZ, Math.min(targetZ, maxZ));
        return Math.hypot(nearestX - targetX, nearestZ - targetZ) <= radius;
    }

    private void clearBlastLayer(int y) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = target.getZ() - 34; z <= target.getZ() + 34; z++) {
            for (int x = target.getX() - 34; x <= target.getX() + 34; x++) {
                if (Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ) < 34.0) {
                    clearColumn(pos, x, z, y, y);
                }
            }
        }
    }

    private void scorchLayer(int y) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = target.getZ() - 40; z <= target.getZ() + 40; z++) {
            for (int x = target.getX() - 40; x <= target.getX() + 40; x++) {
                if (!level.hasChunkAt(new BlockPos(x, target.getY(), z))) continue;
                double radius = Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ);
                if (radius >= 40.0) continue;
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

    private void digBowlLayer(int depth) {
        int by = target.getY();
        int radius = Math.max(3, (int)(22.0 * Math.sqrt(1.0 - (double)depth / 14.5)));
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = target.getZ() - radius; z <= target.getZ() + radius; z++) {
            for (int x = target.getX() - radius; x <= target.getX() + radius; x++) {
                if (!level.hasChunkAt(new BlockPos(x, by, z))) continue;
                double distance = Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ);
                if (distance >= radius) continue;
                clearColumn(pos, x, z, by - depth - 1, by - depth);
                if (depth > 0 && distance >= radius - 1.5) {
                    setNatural(pos, x, by - depth - 2, z, liningBlock(x, z, depth));
                }
            }
        }
    }

    private void digShaftSlice(int yHigh, int yLow, int radius, int index) {
        int cx = (int)Math.floor(targetX), cz = (int)Math.floor(targetZ);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = cz - radius - 1; z <= cz + radius + 1; z++) {
            for (int x = cx - radius - 1; x <= cx + radius + 1; x++) {
                if (!level.hasChunkAt(new BlockPos(x, target.getY(), z))) continue;
                double distance = Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ);
                if (distance >= radius) continue;
                clearColumn(pos, x, z, yLow, yHigh);
                if (distance >= radius - 1.0) {
                    for (int y = yLow; y <= yHigh; y++) {
                        placeIfSafe(pos, x, y, z, liningBlock(x, z, index));
                    }
                }
            }
        }
    }

    private void fillBottomLayer(int y, int radius, BlockState block, double roughness, int salt) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = target.getZ() - radius; z <= target.getZ() + radius; z++) {
            for (int x = target.getX() - radius; x <= target.getX() + radius; x++) {
                if (!level.hasChunkAt(new BlockPos(x, target.getY(), z))
                    || Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ) >= radius) continue;
                if (roughness > 0.0 && terrainHash(x + salt, z - salt) < roughness) continue;
                placeIfSafe(pos, x, y, z, block);
            }
        }
    }

    private void clearSkyChunkSlice(ChunkPos chunk, int minY, int maxY) {
        if (!level.hasChunkAt(new BlockPos(chunk.getMinBlockX(), target.getY(), chunk.getMinBlockZ()))) return;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = chunk.getMinBlockZ(); z < chunk.getMinBlockZ() + 16; z++) {
            for (int x = chunk.getMinBlockX(); x < chunk.getMinBlockX() + 16; x++) {
                if (Math.hypot(x + 0.5 - targetX, z + 0.5 - targetZ) < 34.0) {
                    clearColumn(pos, x, z, minY, maxY);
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
