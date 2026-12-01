package com.warfront.mission.site;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Registry and lifecycle controller for active temporary mission site snapshots.
 * Executes gradual two-phase cleanup: top-to-bottom structure demolition with POOF effects first,
 * followed by bottom-to-top original terrain/plant replacement.
 */
public final class MissionSiteSnapshotManager {

    private static final Map<UUID, MissionSiteSnapshot> ACTIVE_SNAPSHOTS = new ConcurrentHashMap<>();
    private static final List<ActiveDemolitionTask> ACTIVE_TASKS = new CopyOnWriteArrayList<>();

    public static final class ActiveDemolitionTask {
        private final ServerLevel level;
        private final List<MissionSiteSnapshot.BlockRestoreEntry> destructionEntries;
        private final List<MissionSiteSnapshot.BlockRestoreEntry> replacementEntries;
        private final Map<BlockPos, BlockState> replacementLookup;
        private final Set<BlockPos> completedReplacements = new HashSet<>();
        private final BlockPos centerPos;
        private int destructionIndex = 0;
        private int replacementIndex = 0;

        public ActiveDemolitionTask(ServerLevel level, List<MissionSiteSnapshot.BlockRestoreEntry> resolvedEntries, BlockPos centerPos) {
            this.level = level;
            this.destructionEntries = resolvedEntries.stream()
                    .sorted(MissionSiteSnapshot::compareTopToBottom)
                    .toList();
            this.replacementEntries = resolvedEntries.stream()
                    .filter(entry -> entry.targetState() != null && !entry.targetState().isAir())
                    .sorted(MissionSiteSnapshot::compareBottomToTop)
                    .toList();
            this.replacementLookup = new HashMap<>(this.replacementEntries.size());
            for (MissionSiteSnapshot.BlockRestoreEntry entry : this.replacementEntries) {
                this.replacementLookup.put(entry.pos(), entry.targetState());
            }
            this.centerPos = centerPos;
        }

        public boolean tick() {
            if (level == null || (destructionIndex >= destructionEntries.size() && replacementIndex >= replacementEntries.size())) {
                return true;
            }

            boolean hasPlayerNearby = false;
            for (ServerPlayer player : level.players()) {
                if (player.level() != level) continue;
                if (centerPos == null || player.distanceToSqr(centerPos.getX() + 0.5D, centerPos.getY() + 0.5D, centerPos.getZ() + 0.5D) <= 64.0D * 64.0D) {
                    hasPlayerNearby = true;
                    break;
                }
            }

            // Distant structures finish quickly; nearby structures dissolve gradually with POOF particles (2 blocks/tick)
            int batchSize = hasPlayerNearby ? 2 : 25;
            int processedThisTick = 0;

            // Phase 1: Mission building destruction (top-to-bottom) must finish completely before Phase 2 starts
            while (destructionIndex < destructionEntries.size() && processedThisTick < batchSize) {
                MissionSiteSnapshot.BlockRestoreEntry entry = destructionEntries.get(destructionIndex++);
                BlockPos pos = entry.pos();
                BlockState targetState = entry.targetState() != null ? entry.targetState() : Blocks.AIR.defaultBlockState();

                if (!level.hasChunkAt(pos)) {
                    continue;
                }

                BlockState current = level.getBlockState(pos);
                if (MissionSiteSnapshot.shouldSkipDestruction(current, targetState)) {
                    continue;
                }

                processedThisTick++;
                if (hasPlayerNearby) {
                    level.sendParticles(
                            ParticleTypes.POOF,
                            pos.getX() + 0.5D,
                            pos.getY() + 0.5D,
                            pos.getZ() + 0.5D,
                            6,
                            0.25D, 0.25D, 0.25D, 0.04D
                    );
                    if (processedThisTick == 1 || (destructionIndex % 6 == 0)) {
                        level.playSound(null, pos, SoundEvents.CHICKEN_EGG, SoundSource.BLOCKS, 0.6F, 1.2F);
                    }
                }
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), MissionSiteSnapshot.DESTRUCTION_FLAGS);
            }

            if (destructionIndex < destructionEntries.size()) {
                return false;
            }

            // Phase 2: Original / backfill block replacement (bottom-to-top)
            while (replacementIndex < replacementEntries.size() && processedThisTick < batchSize) {
                MissionSiteSnapshot.BlockRestoreEntry entry = replacementEntries.get(replacementIndex++);
                BlockPos pos = entry.pos();
                if (completedReplacements.contains(pos) || !level.hasChunkAt(pos)) {
                    continue;
                }

                BlockState targetState = entry.targetState();
                BlockState current = level.getBlockState(pos);
                if (current.equals(targetState)) {
                    continue;
                }

                processedThisTick++;
                MissionSiteSnapshot.placeReplacementBlock(level, pos, targetState, replacementLookup, completedReplacements);
            }

            return destructionIndex >= destructionEntries.size() && replacementIndex >= replacementEntries.size();
        }

        public void finishImmediately() {
            if (level == null) {
                return;
            }

            while (destructionIndex < destructionEntries.size()) {
                MissionSiteSnapshot.BlockRestoreEntry entry = destructionEntries.get(destructionIndex++);
                BlockPos pos = entry.pos();
                BlockState targetState = entry.targetState() != null ? entry.targetState() : Blocks.AIR.defaultBlockState();
                if (!level.hasChunkAt(pos)) {
                    continue;
                }
                BlockState current = level.getBlockState(pos);
                if (!MissionSiteSnapshot.shouldSkipDestruction(current, targetState)) {
                    level.setBlock(pos, Blocks.AIR.defaultBlockState(), MissionSiteSnapshot.DESTRUCTION_FLAGS);
                }
            }

            while (replacementIndex < replacementEntries.size()) {
                MissionSiteSnapshot.BlockRestoreEntry entry = replacementEntries.get(replacementIndex++);
                BlockPos pos = entry.pos();
                if (completedReplacements.contains(pos) || !level.hasChunkAt(pos)) {
                    continue;
                }
                BlockState targetState = entry.targetState();
                if (!level.getBlockState(pos).equals(targetState)) {
                    MissionSiteSnapshot.placeReplacementBlock(level, pos, targetState, replacementLookup, completedReplacements);
                }
            }
        }
    }

    private MissionSiteSnapshotManager() {
    }

    /**
     * Registers a new snapshot for an active mission instance.
     */
    public static void register(MissionSiteSnapshot snapshot) {
        if (snapshot != null && snapshot.missionInstanceId() != null) {
            ACTIVE_SNAPSHOTS.put(snapshot.missionInstanceId(), snapshot);
        }
    }

    /**
     * Gets or creates a snapshot for the specified mission instance.
     */
    public static MissionSiteSnapshot getOrCreate(UUID missionInstanceId, int regionX, int regionZ, int subX, int subZ) {
        if (missionInstanceId == null) {
            return new MissionSiteSnapshot(UUID.randomUUID(), regionX, regionZ, subX, subZ);
        }
        return ACTIVE_SNAPSHOTS.computeIfAbsent(missionInstanceId, id -> new MissionSiteSnapshot(id, regionX, regionZ, subX, subZ));
    }

    /**
     * Retrieves an active snapshot if present.
     */
    public static MissionSiteSnapshot get(UUID missionInstanceId) {
        return (missionInstanceId != null) ? ACTIVE_SNAPSHOTS.get(missionInstanceId) : null;
    }

    /**
     * Restores and unregisters the snapshot for a completed or cancelled mission instance,
     * queuing it for gradual top-to-bottom removal with POOF particles.
     */
    public static void restoreAndRemove(ServerLevel level, UUID missionInstanceId) {
        restoreAndRemove(level, missionInstanceId, null, null);
    }

    /**
     * Restores and unregisters the snapshot for a completed or cancelled mission instance.
     * If the snapshot in memory was lost (e.g. after a server restart), falls back to gradual demolition
     * using the saved block positions.
     */
    public static void restoreAndRemove(ServerLevel level, UUID missionInstanceId, Collection<BlockPos> fallbackPositions, BlockPos centerPos) {
        if (missionInstanceId == null || level == null) return;
        MissionSiteSnapshot snapshot = ACTIVE_SNAPSHOTS.remove(missionInstanceId);
        if (snapshot != null) {
            List<MissionSiteSnapshot.BlockRestoreEntry> rawEntries = snapshot.getSortedRestoreEntries();
            if (!rawEntries.isEmpty()) {
                BlockPos center = centerPos != null ? centerPos : rawEntries.get(0).pos();
                // Priority 1: Restore structure and stepped foundations uniformly from RAM snapshot
                // without overriding sub-floor AIR entries into synthetic stone/dirt/grass blocks.
                List<MissionSiteSnapshot.BlockRestoreEntry> entries = rawEntries.stream()
                        .filter(entry -> {
                            BlockPos p = entry.pos();
                            BlockState s = entry.targetState();
                            if (level.hasChunkAt(p)) {
                                BlockState current = level.getBlockState(p);
                                if (current.isAir() && (s == null || s.isAir())) {
                                    return false; // Skip empty air completely
                                }
                            }
                            return true;
                        })
                        .toList();
                if (!entries.isEmpty()) {
                    ACTIVE_TASKS.add(new ActiveDemolitionTask(level, entries, center));
                }
                return;
            }
        }
        if (fallbackPositions != null && !fallbackPositions.isEmpty()) {
            queueGradualDemolition(level, fallbackPositions, centerPos);
        }
    }

    /**
     * Fallback demolition when no RAM snapshot exists (e.g. post-restart salvage or conquered base cleanup).
     * Rebuilds strictly a single biome-appropriate surface layer at {@code floorY - 1}; all structure blocks
     * and deeper foundation columns revert to AIR.
     */
    public static void queueGradualDemolition(ServerLevel level, Collection<BlockPos> positions, BlockPos centerPos) {
        if (level == null || positions == null || positions.isEmpty()) return;
        int floorY = centerPos != null ? centerPos.getY() : Integer.MIN_VALUE;
        Set<BlockPos> positionSet = new HashSet<>(positions.size());
        for (BlockPos pos : positions) {
            positionSet.add(pos.immutable());
        }
        List<MissionSiteSnapshot.BlockRestoreEntry> entries = positions.stream()
                .map(pos -> {
                    BlockPos imm = pos.immutable();
                    if (floorY != Integer.MIN_VALUE && imm.getY() == floorY - 1) {
                        return new MissionSiteSnapshot.BlockRestoreEntry(imm, resolveFallbackSurfaceBlock(level, imm, positionSet));
                    }
                    return new MissionSiteSnapshot.BlockRestoreEntry(imm, Blocks.AIR.defaultBlockState());
                })
                .toList();
        if (!entries.isEmpty()) {
            BlockPos center = centerPos != null ? centerPos : entries.get(0).pos();
            ACTIVE_TASKS.add(new ActiveDemolitionTask(level, entries, center));
        }
    }

    public static BlockState resolveFallbackSurfaceBlock(ServerLevel level, BlockPos pos) {
        return resolveFallbackSurfaceBlock(level, pos, null);
    }

    public static BlockState resolveFallbackSurfaceBlock(ServerLevel level, BlockPos pos, Set<BlockPos> positionsBeingCleared) {
        BlockPos below = pos.below();
        boolean supportedBelow = (positionsBeingCleared == null || !positionsBeingCleared.contains(below))
                && level.hasChunkAt(below)
                && level.getBlockState(below).blocksMotion();

        Holder<Biome> biome = level.getNoiseBiome(pos.getX() >> 2, pos.getY() >> 2, pos.getZ() >> 2);
        String biomePath = biome.unwrapKey().map(k -> k.location().getPath()).orElse("");

        if (biome.is(BiomeTags.IS_BADLANDS)) {
            return supportedBelow ? Blocks.RED_SAND.defaultBlockState() : Blocks.RED_SANDSTONE.defaultBlockState();
        }
        if (biome.is(BiomeTags.IS_BEACH) || biomePath.contains("desert")) {
            return supportedBelow ? Blocks.SAND.defaultBlockState() : Blocks.SANDSTONE.defaultBlockState();
        }
        if (biomePath.contains("stony_peaks") || biomePath.contains("stony_shore")) {
            return Blocks.STONE.defaultBlockState();
        }
        if (biomePath.contains("frozen_peaks")
                || biomePath.contains("jagged_peaks")
                || biomePath.contains("snowy_slopes")
                || biomePath.contains("ice_spikes")) {
            return Blocks.SNOW_BLOCK.defaultBlockState();
        }
        if (biomePath.contains("mushroom_fields")) {
            return Blocks.MYCELIUM.defaultBlockState();
        }
        if (biomePath.contains("old_growth_pine_taiga") || biomePath.contains("old_growth_spruce_taiga")) {
            return Blocks.PODZOL.defaultBlockState();
        }
        return Blocks.GRASS_BLOCK.defaultBlockState();
    }

    /**
     * Server tick evaluation hook for gradual block demolition and restoration.
     */
    public static void onServerTick(ServerTickEvent.Post event) {
        if (ACTIVE_TASKS.isEmpty()) return;
        ACTIVE_TASKS.removeIf(ActiveDemolitionTask::tick);
    }

    /**
     * Clears all snapshots and finishes running demolition tasks (e.g. on server stop).
     */
    public static void clearAll() {
        for (ActiveDemolitionTask task : ACTIVE_TASKS) {
            task.finishImmediately();
        }
        ACTIVE_TASKS.clear();
        ACTIVE_SNAPSHOTS.clear();
    }
}
