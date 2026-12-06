/*
 * Crystal Bloom placement/timing port from Orbital Laser (MIT, Copyright (c) 2026 Stink-O).
 * Original source: mod/src/strike/crystal.rs. Owns the server timeline and staged terrain aftermath;
 * the client renderer owns the live 3D spires.
 */
package dev.vemir.orbital;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import dev.vemir.orbital.client.geometry.CrystalBloomDebris;
import dev.vemir.orbital.client.geometry.CrystalBloomStumps;
import dev.vemir.orbital.client.geometry.CrystalSpireMesh;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.HashMap;
import java.util.HashSet;

public final class CrystalBloomEvent {
    private static final double DETONATION = 70.0;
    private static final double PLAYER_FIELD_RADIUS = 300.0;
    private static final double PLAYER_FLOAT_END = 67.0;
    private static final int SLOW_FALLING_TICKS = 240;
    private static final int BLAST_RADIUS = 130;
    private static final int BLAST_ABOVE = 24;
    private static final int CORE_RADIUS = 16;
    private static final int TERRAIN_WORK_PER_TICK = 16;
    private static final int CORE_SKY_SLICE = 32;
    private static final double[] CLEANUP_TIMES = {70.1, 70.8, 72.0, 74.0, 77.0};

    private final ServerLevel level;
    private final BlockPos target;
    private final List<TerrainStep> terrainSteps;
    private final List<SoundCue> soundCues;
    private final List<CrystalBloomDebris.Piece> landedPieces;
    private final List<CrystalBloomStumps.Solid> stumpSolids;
    private int nextLandedPiece;
    private final double targetX, targetY, targetZ;
    private final int shaderSeed;
    private int ageTicks;
    private int nextTerrainStep;
    private int cleanupIndex;
    private boolean shattered;
    private boolean coreWellDug;
    private final Set<Integer> pushedSpires = new HashSet<>();
    private boolean startImpulseApplied;
    private boolean detonationImpulseApplied;

    public CrystalBloomEvent(ServerLevel level, BlockPos target, double targetX, double targetY, double targetZ, int seed) {
        this.level = level;
        this.target = target.immutable();
        this.targetX = targetX;
        this.targetY = targetY;
        this.targetZ = targetZ;
        this.shaderSeed = seed;
        this.terrainSteps = buildTerrainSteps();
        this.soundCues = buildSoundCues(seed);
        this.stumpSolids = CrystalBloomStumps.solids(seed);
        this.landedPieces = CrystalBloomDebris.layout(seed).stream()
            .sorted(Comparator.comparingDouble(CrystalBloomDebris.Piece::restTime)).toList();
    }

    /** @return true while the event or its staged crater is still active. */
    public boolean tick() {
        double time = ageTicks / 20.0;
        playDueSounds();
        maintainPlayerFloatField(time);
        if (!startImpulseApplied) {
            pushPlayersFromCenter(0.85, 0.22, PLAYER_FIELD_RADIUS, 0.0);
            startImpulseApplied = true;
        }
        pushPlayersFromEmergingSpires(time);
        if (!detonationImpulseApplied && time >= DETONATION) {
            pushPlayersFromCenter(0.48, 0.10, PLAYER_FIELD_RADIUS, 0.0);
            detonationImpulseApplied = true;
        }

        if (!coreWellDug && time >= DETONATION + 0.1) {
            digCentralWell();
            coreWellDug = true;
        }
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
            else if (step.spireIndex() == -2) buildStumpSolidsInChunk(step.chunk());
            else if (step.spireIndex() >= 0) {
                if (step.spireHalf() == -2) buildSpireMound(step.spireIndex());
                else digSpireFoot(step.spireIndex(), step.spireHalf());
            }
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
        return ageTicks < 108 * 20 || nextTerrainStep < terrainSteps.size()
            || nextLandedPiece < landedPieces.size();
    }

    /**
     * Shulker-like lift across the whole event field. The effect is refreshed
     * server-side so every player within 300 blocks stays in the same safe
     * low-gravity window. Near the end it transitions to Slow Falling.
     */
    private void maintainPlayerFloatField(double time) {
        for (ServerPlayer player : level.players()) {
            double dx = player.getX() - targetX;
            double dz = player.getZ() - targetZ;
            if (dx * dx + dz * dz > PLAYER_FIELD_RADIUS * PLAYER_FIELD_RADIUS
                || Math.abs(player.getY() - targetY) > 180.0) continue;
            if (time < PLAYER_FLOAT_END) {
                MobEffectInstance levitation = player.getEffect(MobEffects.LEVITATION);
                if (levitation == null || levitation.getDuration() < 10) {
                    player.addEffect(new MobEffectInstance(MobEffects.LEVITATION, 30, 0,
                        false, false, true));
                }
                player.removeEffect(MobEffects.SLOW_FALLING);
            } else if (time < PLAYER_FLOAT_END + 0.1) {
                player.removeEffect(MobEffects.LEVITATION);
                player.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING,
                    SLOW_FALLING_TICKS, 0, false, false, true));
            }
        }
    }

    /** One-shot radial impulse. Horizontal force tapers smoothly with distance. */
    private void pushPlayersFromCenter(double strength, double lift, double radius, double innerDeadZone) {
        for (ServerPlayer player : level.players()) {
            double dx = player.getX() - targetX;
            double dz = player.getZ() - targetZ;
            double distance = Math.hypot(dx, dz);
            if (distance >= radius || Math.abs(player.getY() - targetY) > 180.0) continue;
            double falloff = 1.0 - distance / radius;
            if (distance < innerDeadZone || distance < 1.0e-4) {
                double angle = (player.getId() * 2.399963229728653);
                dx = Math.cos(angle);
                dz = Math.sin(angle);
                distance = 1.0;
            }
            double impulse = strength * (0.35 + 0.65 * falloff);
            var velocity = player.getDeltaMovement();
            player.setDeltaMovement(velocity.x + dx / distance * impulse,
                Math.max(velocity.y, lift * (0.35 + 0.65 * falloff)),
                velocity.z + dz / distance * impulse);
            player.hurtMarked = true;
        }
    }

    private void pushPlayersFromEmergingSpires(double time) {
        for (int i = 0; i < CrystalBloomGeometry.SPIRE_COUNT; i++) {
            CrystalBloomGeometry.Spire spire = CrystalBloomGeometry.place(i, shaderSeed);
            if (time < spire.startsAt() || !pushedSpires.add(i)) continue;
            double cx = targetX + spire.x();
            double cz = targetZ + spire.z();
            final double radius = 10.0;
            for (ServerPlayer player : level.players()) {
                double dx = player.getX() - cx;
                double dz = player.getZ() - cz;
                double distance = Math.hypot(dx, dz);
                if (distance >= radius || Math.abs(player.getY() - targetY) > 8.0) continue;
                if (distance < 1.0e-4) {
                    double angle = i * 2.399963229728653;
                    dx = Math.cos(angle);
                    dz = Math.sin(angle);
                    distance = 1.0;
                }
                double strength = 0.55 + 1.15 * (1.0 - distance / radius);
                var velocity = player.getDeltaMovement();
                player.setDeltaMovement(velocity.x + dx / distance * strength,
                    Math.max(velocity.y, 0.28 + 0.18 * (1.0 - distance / radius)),
                    velocity.z + dz / distance * strength);
                player.hurtMarked = true;
            }
        }
    }

    private record TerrainStep(double at, ChunkPos chunk, int fissureIndex, double radius, int spireIndex, int spireHalf, int skySlice, int frostPart) {}

    /** Per-listener sound schedule; the original event includes distance / 343 propagation delay. */
    private static final class SoundCue {
        final double seconds;
        final double x, y, z;
        final DeferredHolder<SoundEvent, SoundEvent> sound;
        final SoundSource source;
        final float volume, pitch;
        final boolean positional;
        final Map<UUID, Integer> dueTicks = new HashMap<>();
        final Set<UUID> played = new HashSet<>();

        SoundCue(double seconds, double x, double y, double z,
                 DeferredHolder<SoundEvent, SoundEvent> sound, SoundSource source,
                 float volume, float pitch, boolean positional) {
            this.seconds = seconds; this.x = x; this.y = y; this.z = z;
            this.sound = sound; this.source = source; this.volume = volume; this.pitch = pitch;
            this.positional = positional;
        }
    }

    private List<SoundCue> buildSoundCues(int seed) {
        List<SoundCue> cues = new ArrayList<>();
        cues.add(new SoundCue(0.0, targetX, targetY, targetZ, EventSounds.CRYSTAL_WAKE, SoundSource.MASTER, 10.0F, 1.0F, false));
        long planSeed = ((long)target.getX() * 73_856_093L)
            ^ ((long)target.getZ() * 19_349_663L) ^ target.getY();
        long[] randomState = {planSeed * 0x9E3779B97F4A7C15L | 1L};
        for (int i = 0; i < 6; i++) {
            CrystalBloomGeometry.Spire spire = CrystalBloomGeometry.place(i, seed);
            DeferredHolder<SoundEvent, SoundEvent> sound = switch (1 + i % 3) {
                case 1 -> EventSounds.CRYSTAL_PUNCH1;
                case 2 -> EventSounds.CRYSTAL_PUNCH2;
                default -> EventSounds.CRYSTAL_PUNCH3;
            };
            float pitch = i == 5 ? 0.82F : (float)(0.94 + nextPlanRandom(randomState) * 0.14);
            cues.add(new SoundCue(spire.startsAt() - 0.7, targetX + spire.x(), targetY,
                targetZ + spire.z(), sound, SoundSource.MASTER, 4.0F, pitch, true));
        }
        cues.add(new SoundCue(7.3, targetX, targetY, targetZ, EventSounds.CRYSTAL_BLOOM, SoundSource.MASTER, 10.0F, 1.0F, false));
        cues.add(new SoundCue(14.0, targetX, targetY, targetZ, EventSounds.CRYSTAL_RESONANCE, SoundSource.MASTER, 10.0F, 1.0F, false));
        // Distinct accents mark the three later bloom surges without turning
        // the whole sequence into a repetitive metronome.
        cues.add(new SoundCue(27.5, targetX, targetY, targetZ, EventSounds.CRYSTAL_PUNCH2, SoundSource.MASTER, 3.2F, 0.88F, false));
        cues.add(new SoundCue(42.0, targetX, targetY, targetZ, EventSounds.CRYSTAL_PUNCH3, SoundSource.MASTER, 3.6F, 0.76F, false));
        cues.add(new SoundCue(56.0, targetX, targetY, targetZ, EventSounds.CRYSTAL_PUNCH1, SoundSource.MASTER, 4.0F, 0.72F, false));
        // One decisive shatter cue ends the sequence; no trailing tinkle/after stingers.
        cues.add(new SoundCue(69.0, targetX, targetY, targetZ, EventSounds.CRYSTAL_SHATTER, SoundSource.MASTER, 10.0F, 1.0F, false));
        cues.sort(Comparator.comparingDouble(cue -> cue.seconds));
        return cues;
    }

    /** Same xorshift64* stream and seed used by the original strike Plan RNG. */
    private static double nextPlanRandom(long[] state) {
        long x = state[0];
        x ^= x >>> 12;
        x ^= x << 25;
        x ^= x >>> 27;
        state[0] = x;
        return (x * 0x2545F4914F6CDD1DL >>> 11) / (double)(1L << 53);
    }

    private void playDueSounds() {
        for (SoundCue cue : soundCues) {
            for (ServerPlayer player : level.players()) {
                UUID id = player.getUUID();
                if (cue.played.contains(id)) continue;
                int due = cue.dueTicks.computeIfAbsent(id, ignored -> {
                    double distance = Math.sqrt(player.distanceToSqr(cue.x, cue.y, cue.z));
                    return (int)Math.round(cue.seconds * 20.0 + distance / 343.0 * 20.0);
                });
                if (ageTicks < due) continue;
                // Do not replay an old cue to a player who joined long after it ended.
                if (ageTicks - due > 200) { cue.played.add(id); continue; }
                // Send an explicit mod payload and start the sound on the client.
                // This bypasses server-side attenuation/notification paths entirely.
                double sx = cue.positional ? cue.x : player.getX();
                double sy = cue.positional ? cue.y : player.getY() + 1.6;
                double sz = cue.positional ? cue.z : player.getZ();
                // Use Minecraft's native sound packet rather than a custom mod payload.
                // This is the same playback path used by vanilla world sounds and is
                // delivered directly to the player who owns this scheduled cue.
                player.connection.send(new ClientboundSoundPacket(
                    BuiltInRegistries.SOUND_EVENT.wrapAsHolder(cue.sound.get()),
                    cue.source, sx, sy, sz, cue.volume, cue.pitch, level.random.nextLong()));
                cue.played.add(id);
            }
        }
    }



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
            // The earth swells into a rough mound first. The small central
            // opening is punched only just before the crystal begins to emerge.
            steps.add(new TerrainStep(Math.max(0.0, spire.startsAt() - 1.25),
                null, -1, 0.0, i, -2, -1, -1));
            if (extent > 22) {
                steps.add(new TerrainStep(spire.startsAt() - 0.25, null, -1, 0.0, i, 0, -1, -1));
                steps.add(new TerrainStep(spire.startsAt(), null, -1, 0.0, i, 1, -1, -1));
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
            double scheduledDigTime = digTime + (DETONATION - 22.0);
            steps.add(new TerrainStep(scheduledDigTime, cell.chunk(), -1, 0.0, -1, -1, -1, -1));
            steps.add(new TerrainStep(scheduledDigTime + 0.05, cell.chunk(), -1, 0.0, -2, -1, -1, -1));
            if (cell.radius() <= CORE_RADIUS + 12.0) {
                int top = Math.min(level.getMaxBuildHeight() - 1, groundY() + BLAST_ABOVE);
                int slices = (level.getMaxBuildHeight() - 1 - top + CORE_SKY_SLICE - 1) / CORE_SKY_SLICE;
                for (int slice = 0; slice < slices; slice++) {
                    steps.add(new TerrainStep(scheduledDigTime + 0.05 + slice * 0.02,
                        cell.chunk(), -1, 0.0, -1, -1, slice, -1));
                }
            }
        }
        for (int i = 0; i < CrystalBloomGeometry.CRACK_COUNT; i++) {
            CrystalBloomGeometry.Fissure fissure = CrystalBloomGeometry.fissure(i, shaderSeed);
            for (double radius = CrystalBloomGeometry.CRACK_START_RADIUS;
                 radius < fissure.length(); radius += 3.0) {
                steps.add(new TerrainStep(CrystalBloomGeometry.fissureOpenTime(radius) + (DETONATION - 22.0),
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
                        steps.add(new TerrainStep(24.8 + (DETONATION - 22.0) + part * 0.25, new ChunkPos(cx, cz),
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
            groundY() + BLAST_ABOVE + 1 + slice * CORE_SKY_SLICE);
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

    /**
     * Raises a broken ring of real earth blocks around the crystal site.
     * It is deliberately scheduled before cb_punch so the mound is visible
     * for a short beat before the crystal breaks through its centre.
     */
    private void buildSpireMound(int index) {
        CrystalBloomGeometry.Spire spire = CrystalBloomGeometry.place(index, shaderSeed);
        CrystalBloomGeometry.SpireForm form = CrystalBloomGeometry.form(index, shaderSeed);
        double centerX = targetX + spire.x();
        double centerZ = targetZ + spire.z();
        double innerRadius = 1.8 + form.radius() * 0.035;
        double outerRadius = 6.0 + Math.min(4.0, form.radius() * 0.12);
        int maxHeight = 2 + (int)Math.round(CrystalBloomGeometry.terrainRandom(index, shaderSeed, 0x52A) * 2.0);
        int extent = (int)Math.ceil(outerRadius + 1.0);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int z = (int)Math.floor(centerZ) - extent; z <= (int)Math.floor(centerZ) + extent; z++) {
            for (int x = (int)Math.floor(centerX) - extent; x <= (int)Math.floor(centerX) + extent; x++) {
                if (!level.hasChunkAt(new BlockPos(x, target.getY(), z))) continue;
                double distance = Math.hypot(x + 0.5 - centerX, z + 0.5 - centerZ);
                if (distance <= innerRadius || distance >= outerRadius) continue;

                double radial = (distance - innerRadius) / (outerRadius - innerRadius);
                double profile = Math.sin(Math.PI * radial);
                double noise = CrystalBloomGeometry.terrainNoise(x, z, 2.8, shaderSeed ^ (0x52B + index));
                int moundHeight = Math.max(1, (int)Math.round(profile * maxHeight + (noise - 0.5) * 1.4));
                int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                BlockState ground = level.getBlockState(new BlockPos(x, surfaceY - 1, z));
                if (!ground.isSolid() || ground.hasBlockEntity()) continue;

                BlockState material = noise > 0.78 ? Blocks.GRAVEL.defaultBlockState()
                    : noise > 0.48 ? Blocks.COARSE_DIRT.defaultBlockState()
                    : Blocks.ROOTED_DIRT.defaultBlockState();
                for (int layer = 0; layer < moundHeight; layer++) {
                    pos.set(x, surfaceY + layer, z);
                    BlockState old = level.getBlockState(pos);
                    if (!old.isAir() && !old.canBeReplaced()) break;
                    BlockState placed = layer == moundHeight - 1 && noise < 0.32
                        ? Blocks.DIRT.defaultBlockState() : material;
                    level.setBlock(pos, placed, 3);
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
                    for (int y = groundY() - depth; y < groundY(); y++) {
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
                    for (int y = groundY(); y <= groundY() + top; y++) {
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
                    pos.set(x, groundY() - depth - 1, z);
                    BlockState floor = noise > 0.72 ? Blocks.PEARLESCENT_FROGLIGHT.defaultBlockState()
                        : Blocks.AMETHYST_BLOCK.defaultBlockState();
                    if (!level.getBlockState(pos).hasBlockEntity()) level.setBlock(pos, floor, 3);
                    for (int y = groundY() - depth; y <= groundY() - 1; y++) {
                        pos.set(x, y, z);
                        BlockState old = level.getBlockState(pos);
                        if (!old.isAir() && !old.hasBlockEntity()) level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                    }
                } else if (lateral < halfWidth + 1.5) {
                    BlockState wall = noise > 0.5 ? Blocks.AMETHYST_BLOCK.defaultBlockState()
                        : Blocks.CALCITE.defaultBlockState();
                    placeTerrainLayer(pos, x, z, groundY() - depth, groundY() - 1, wall);
                }
            }
        }
    }

    private void digChunk(ChunkPos chunk) {
        int minX = chunk.getMinBlockX();
        int minZ = chunk.getMinBlockZ();
        if (!level.hasChunkAt(new BlockPos(minX, target.getY(), minZ))) return;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int bottom = Math.max(0, groundY() - bedrockTop());
        int top = Math.min(level.getMaxBuildHeight() - 1, groundY() + BLAST_ABOVE);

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

                int floorY = depth >= bottom ? bedrockTop() : groundY() - depth;
                int clearFrom = depth > 0 ? floorY + 1 : groundY() + 1;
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
                        placeTerrainLayer(pos, x, z, groundY() - dmax + 1, groundY(), inner);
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
                    placeTerrainLayer(pos, x, z, groundY() - dmax + 1, floorY - 1, inner);
                }

                // The central well is lined concentrically in the same geode materials.
                double directionX = dx / Math.max(radius, 1.0e-6);
                double directionZ = dz / Math.max(radius, 1.0e-6);
                double wellRadius = CrystalBloomGeometry.wellRadius(directionX, directionZ, shaderSeed);
                if (radius < wellRadius + 3.5) {
                    BlockState wall = radius < wellRadius + 1.2 ? inner
                        : radius < wellRadius + 2.4 ? Blocks.CALCITE.defaultBlockState()
                        : Blocks.SMOOTH_BASALT.defaultBlockState();
                    placeTerrainLayer(pos, x, z, bedrockTop() + 1, floorY - 1, wall);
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

    /** Explicit central-well pass. Keeps the original bedrock-deep core independent
     * of chunk-ring scheduling and uses the clicked block's resolved surface Y. */
    private void digCentralWell() {
        int floorY = bedrockTop();
        int topY = Math.min(level.getMaxBuildHeight() - 1, groundY() + BLAST_ABOVE);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int extent = 14;
        int bottom = Math.max(0, groundY() - floorY);
        for (int z = (int)Math.floor(targetZ) - extent; z <= (int)Math.floor(targetZ) + extent; z++) {
            for (int x = (int)Math.floor(targetX) - extent; x <= (int)Math.floor(targetX) + extent; x++) {
                double dx = x + 0.5 - targetX;
                double dz = z + 0.5 - targetZ;
                double radius = Math.hypot(dx, dz);
                double well = CrystalBloomGeometry.wellRadius(
                    dx / Math.max(radius, 1.0e-6), dz / Math.max(radius, 1.0e-6), shaderSeed);
                if (radius >= well + 3.0 || !level.hasChunkAt(new BlockPos(x, target.getY(), z))) continue;
                int surface = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                int clearTo = Math.min(topY, Math.max(surface + 1, groundY() + 1));
                for (int y = floorY + 1; y <= clearTo; y++) {
                    pos.set(x, y, z);
                    BlockState old = level.getBlockState(pos);
                    if (!old.isAir() && !old.hasBlockEntity()) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                    }
                }
                pos.set(x, floorY, z);
                BlockState old = level.getBlockState(pos);
                if (!old.hasBlockEntity()) {
                    double n = CrystalBloomGeometry.terrainNoise(dx, dz, 4.0, shaderSeed ^ 0x508);
                    BlockState pool = radius < well
                        ? (n > 0.45 ? Blocks.PEARLESCENT_FROGLIGHT.defaultBlockState()
                            : n > 0.25 ? Blocks.SEA_LANTERN.defaultBlockState()
                            : Blocks.AMETHYST_BLOCK.defaultBlockState())
                        : radius < well + 1.5 ? Blocks.CALCITE.defaultBlockState()
                            : Blocks.SMOOTH_BASALT.defaultBlockState();
                    level.setBlock(pos, pool, 3);
                }
            }
        }
    }

    private int groundY() { return (int)Math.floor(targetY); }

    private int bedrockTop() {
        return switch (level.dimension().location().toString()) {
            case "minecraft:overworld" -> -59;
            case "minecraft:the_nether" -> 5;
            default -> 1;
        };
    }

    /** Source CbLand::at with the crater's completed dig applied to each column. */
    private int stumpGroundAt(int x, int z, int floorY, int bottom) {
        int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        double dx = x + 0.5 - targetX;
        double dz = z + 0.5 - targetZ;
        double radius = Math.hypot(dx, dz);
        double blast = 130.0 * (0.93
            + 0.14 * CrystalBloomGeometry.terrainNoise(dx, dz, 50.0, shaderSeed ^ 0x505));
        int depth = CrystalBloomGeometry.depth(dx, dz, shaderSeed, bottom);
        if (radius < blast || depth > 0) {
            int top = depth >= bottom ? floorY + 1 : groundY() - depth + 1;
            ground = Math.min(ground, top);
        }
        return ground;
    }

    /**
     * Voxelizes the original CbSolid stumps and cb_hex foot crystals in the
     * post-dig pass (CB_DIG_T + 0.05). These are permanent block constructions,
     * not client-only display meshes.
     */
    private void buildStumpSolidsInChunk(ChunkPos chunk) {
        int minX = chunk.getMinBlockX(), minZ = chunk.getMinBlockZ();
        int maxX = minX + 15, maxZ = minZ + 15;
        int floorY = bedrockTop();
        int bottom = Math.max(0, groundY() - floorY);
        int sky = level.getMaxBuildHeight() - 1;

        for (CrystalBloomStumps.Solid solid : stumpSolids) {
            double bx = targetX + solid.x();
            double bz = targetZ + solid.z();
            if (bx + solid.reach() < minX || bx - solid.reach() > maxX + 1.0
                || bz + solid.reach() < minZ || bz - solid.reach() > maxZ + 1.0) continue;

            double by = targetY + solid.y();
            if (solid.rests()) {
                int footX = (int)Math.floor(bx), footZ = (int)Math.floor(bz);
                if (level.hasChunkAt(new BlockPos(footX, target.getY(), footZ))) {
                    by = stumpGroundAt(footX, footZ, floorY, bottom);
                }
            }

            int x0 = Math.max(minX, (int)Math.floor(bx - solid.reach()));
            int x1 = Math.min(maxX, (int)Math.ceil(bx + solid.reach()));
            int z0 = Math.max(minZ, (int)Math.floor(bz - solid.reach()));
            int z1 = Math.min(maxZ, (int)Math.ceil(bz + solid.reach()));
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    if (!level.hasChunkAt(new BlockPos(x, target.getY(), z))) continue;
                    int ground = stumpGroundAt(x, z, floorY, bottom);
                    int floor = Math.max(ground - 3, floorY + 1);
                    double fx = x + 0.5;
                    double fz = z + 0.5;
                    double dx = fx - bx, dz = fz - bz;
                    double o0 = dx * solid.e1x() + dz * solid.e1z();
                    double o2 = dx * solid.e2x() + dz * solid.e2z();
                    double d0 = solid.e1y(), d1 = solid.ay(), d2 = solid.e2y();
                    double lift = 0.0;
                    if (solid.jag() > 0.0) {
                        double ax = Math.hypot(o0, o2) / Math.max(solid.radius(), 1.0);
                        double n1 = CrystalBloomGeometry.terrainNoise(fx, fz, 2.3, solid.seed() ^ 0x530);
                        double n2 = CrystalBloomGeometry.terrainNoise(fx, fz, 5.5, solid.seed() ^ 0x531);
                        lift = solid.jag() * (0.35 * n2 + 0.65 * n1 * n1)
                            * (1.0 - 0.6 * Math.min(ax, 1.0));
                    }

                    double low = -1.0e9, high = 1.0e9;
                    List<CrystalSpireMesh.PlaneSpec> planes = solid.planes();
                    for (int p = 0; p < planes.size(); p++) {
                        CrystalSpireMesh.PlaneSpec plane = planes.get(p);
                        double w = plane.distance() + (p == planes.size() - 1 ? lift : 0.0);
                        double dn = plane.nx() * d0 + plane.ny() * d1 + plane.nz() * d2;
                        double numerator = w - plane.nx() * o0 - plane.nz() * o2;
                        if (Math.abs(dn) < 1.0e-9) {
                            if (numerator < 0.0) { low = 1.0; high = 0.0; break; }
                            continue;
                        }
                        double t = numerator / dn;
                        if (dn < 0.0) low = Math.max(low, t);
                        else high = Math.min(high, t);
                    }
                    if (low >= high) continue;
                    int lo = Math.max((int)Math.ceil(by + low - 0.5), floor);
                    int hi = Math.min((int)Math.floor(by + high - 0.5), sky);
                    if (hi < lo) continue;

                    double mid = (low + high) * 0.5;
                    double q0 = o0 + solid.e1y() * mid;
                    double q1 = solid.ay() * mid;
                    double q2 = o2 + solid.e2y() * mid;
                    double side = Double.POSITIVE_INFINITY;
                    for (int p = 0; p < 6; p++) {
                        CrystalSpireMesh.PlaneSpec plane = planes.get(p);
                        double normalLength = Math.sqrt(plane.nx() * plane.nx()
                            + plane.ny() * plane.ny() + plane.nz() * plane.nz());
                        double distance = plane.distance()
                            - plane.nx() * q0 - plane.ny() * q1 - plane.nz() * q2;
                        side = Math.min(side, distance / Math.max(normalLength, 1.0e-12));
                    }
                    double axisDistance = Math.hypot(q0, q2);
                    double zoneNoise = CrystalBloomGeometry.terrainNoise(fx, fz, 6.0,
                        solid.seed() ^ 0x532 ^ solid.family());
                    int y = lo;
                    while (y <= hi) {
                        double fy = y;
                        double triA = Math.abs((fy * 0.12 + fx * 0.07 - fz * 0.06)
                            - 2.0 * Math.floor((fy * 0.12 + fx * 0.07 - fz * 0.06) / 2.0) - 1.0);
                        double triB = Math.abs((fy * 0.04 - fx * 0.035 + fz * 0.09 + 0.5)
                            - 2.0 * Math.floor((fy * 0.04 - fx * 0.035 + fz * 0.09 + 0.5) / 2.0) - 1.0);
                        double zone = 0.6 * zoneNoise + 0.4 * triA * triB * 1.6;
                        int material = side < 1.3 ? (zone > 0.68 ? 2 : 1)
                            : axisDistance < solid.radius() * 0.22 ? 3 : (zone > 0.78 ? 2 : 0);
                        int endY = Math.min(y + 2 - Math.floorMod(y, 3), hi);
                        BlockState state = stumpBlock(solid.family(), material);
                        for (int putY = y; putY <= endY; putY++) {
                            BlockPos pos = new BlockPos(x, putY, z);
                            BlockState old = level.getBlockState(pos);
                            if (!old.hasBlockEntity() && (old.isAir() || old.canBeReplaced() || old.isSolid())) {
                                level.setBlock(pos, state, 3);
                            }
                        }
                        y = endY + 1;
                    }
                }
            }
        }
    }

    private static BlockState stumpBlock(int family, int material) {
        return switch (family) {
            case 0 -> switch (material) {
                case 1 -> Blocks.PURPLE_STAINED_GLASS.defaultBlockState();
                case 2 -> Blocks.MAGENTA_STAINED_GLASS.defaultBlockState();
                case 3 -> Blocks.PEARLESCENT_FROGLIGHT.defaultBlockState();
                default -> Blocks.AMETHYST_BLOCK.defaultBlockState();
            };
            case 1 -> switch (material) {
                case 1 -> Blocks.MAGENTA_STAINED_GLASS.defaultBlockState();
                case 2 -> Blocks.PINK_STAINED_GLASS.defaultBlockState();
                case 3 -> Blocks.PEARLESCENT_FROGLIGHT.defaultBlockState();
                default -> Blocks.AMETHYST_BLOCK.defaultBlockState();
            };
            case 2 -> switch (material) {
                case 1 -> Blocks.PINK_STAINED_GLASS.defaultBlockState();
                case 2 -> Blocks.MAGENTA_STAINED_GLASS.defaultBlockState();
                case 3 -> Blocks.PEARLESCENT_FROGLIGHT.defaultBlockState();
                default -> Blocks.CALCITE.defaultBlockState();
            };
            case 3 -> switch (material) {
                case 1 -> Blocks.WHITE_STAINED_GLASS.defaultBlockState();
                case 2 -> Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState();
                case 3 -> Blocks.SEA_LANTERN.defaultBlockState();
                default -> Blocks.QUARTZ_BLOCK.defaultBlockState();
            };
            case 4 -> switch (material) {
                case 1 -> Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState();
                case 2 -> Blocks.CYAN_STAINED_GLASS.defaultBlockState();
                case 3 -> Blocks.SEA_LANTERN.defaultBlockState();
                default -> Blocks.PACKED_ICE.defaultBlockState();
            };
            default -> switch (material) {
                case 1 -> Blocks.BLUE_STAINED_GLASS.defaultBlockState();
                case 2 -> Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState();
                case 3 -> Blocks.SEA_LANTERN.defaultBlockState();
                default -> Blocks.BLUE_ICE.defaultBlockState();
            };
        };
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
        double dy = CrystalBloomDebris.restOffset(piece, targetX, targetY, targetZ,
            (x, z) -> pieceGroundY(piece, x, z));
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
                int groundY = pieceGroundY(piece, x, z);
                if (groundY == Integer.MIN_VALUE) continue;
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

    /** Source CbLand::at for a fragment at CB_DET + piece.tp. */
    private int pieceGroundY(CrystalBloomDebris.Piece piece, int x, int z) {
        BlockPos column = new BlockPos(x, target.getY(), z);
        if (!level.hasChunkAt(column)) return Integer.MIN_VALUE;
        int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        double dx = x + 0.5 - targetX;
        double dz = z + 0.5 - targetZ;
        double radius = Math.hypot(dx, dz);
        double landingTime = DETONATION + piece.restTime();
        if (radius > BLAST_RADIUS * 1.07 + 1.0
            || DETONATION + 0.1 + radius / 70.0 + 0.06 > landingTime) return ground;

        int floorY = bedrockTop();
        int bottom = groundY() - floorY;
        int depth = CrystalBloomGeometry.depth(dx, dz, shaderSeed, bottom);
        double blast = BLAST_RADIUS * (0.93
            + 0.14 * CrystalBloomGeometry.terrainNoise(dx, dz, 50.0, shaderSeed ^ 0x505));
        if (radius < blast || depth > 0) {
            int top = depth >= bottom ? floorY + 1 : groundY() - depth + 1;
            ground = Math.min(ground, top);
        }
        return ground;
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
