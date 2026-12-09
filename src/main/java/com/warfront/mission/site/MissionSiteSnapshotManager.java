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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Registry and lifecycle controller for active temporary mission site snapshots.
 * Persists snapshots via {@link MissionSiteSnapshotStorage} so original seabed/shore/ice states survive
 * server restarts and unloaded-chunk demolition waits safely until chunks reload.
 */
public final class MissionSiteSnapshotManager {

    private static final Map<UUID, MissionSiteSnapshot> ACTIVE_SNAPSHOTS = new ConcurrentHashMap<>();
    private static final List<ActiveDemolitionTask> ACTIVE_TASKS = new CopyOnWriteArrayList<>();
    private static volatile boolean pendingRestorationsRehydrated = false;

    public static final class ActiveDemolitionTask {
        private final ServerLevel level;
        private final UUID storageId;
        private final ArrayDeque<MissionSiteSnapshot.BlockRestoreEntry> activeDestruction;
        private final List<MissionSiteSnapshot.BlockRestoreEntry> deferredDestruction = new ArrayList<>();
        private final Set<BlockPos> pendingDestructionPositions = new HashSet<>();
        private final ArrayDeque<MissionSiteSnapshot.BlockRestoreEntry> activeReplacement;
        private final List<MissionSiteSnapshot.BlockRestoreEntry> deferredReplacement = new ArrayList<>();
        private final Map<BlockPos, BlockState> replacementLookup;
        private final Set<BlockPos> completedReplacements = new HashSet<>();
        private final BlockPos centerPos;

        public ActiveDemolitionTask(ServerLevel level, List<MissionSiteSnapshot.BlockRestoreEntry> resolvedEntries, BlockPos centerPos) {
            this(level, null, resolvedEntries, centerPos);
        }

        public ActiveDemolitionTask(
                ServerLevel level,
                UUID storageId,
                List<MissionSiteSnapshot.BlockRestoreEntry> resolvedEntries,
                BlockPos centerPos
        ) {
            this(
                    level,
                    storageId,
                    resolvedEntries.stream().sorted(MissionSiteSnapshot::compareTopToBottom).toList(),
                    resolvedEntries.stream()
                            .filter(entry -> entry.targetState() != null && !entry.targetState().isAir())
                            .sorted(MissionSiteSnapshot::compareBottomToTop)
                            .toList(),
                    centerPos
            );
        }

        public ActiveDemolitionTask(
                ServerLevel level,
                UUID storageId,
                List<MissionSiteSnapshot.BlockRestoreEntry> destructionEntries,
                List<MissionSiteSnapshot.BlockRestoreEntry> replacementEntries,
                BlockPos centerPos
        ) {
            this.level = level;
            this.storageId = storageId;
            this.activeDestruction = new ArrayDeque<>(destructionEntries);
            for (MissionSiteSnapshot.BlockRestoreEntry e : destructionEntries) {
                this.pendingDestructionPositions.add(e.pos());
            }
            this.activeReplacement = new ArrayDeque<>(replacementEntries);
            this.replacementLookup = new HashMap<>(replacementEntries.size());
            for (MissionSiteSnapshot.BlockRestoreEntry entry : replacementEntries) {
                this.replacementLookup.put(entry.pos(), entry.targetState());
            }
            this.centerPos = centerPos;
        }

        public boolean tick() {
            if (level == null) {
                return true;
            }
            if (isDone()) {
                markStorageCompleted();
                return true;
            }

            if (level.getGameTime() % 20L == 0L) {
                requeueLoadedDeferred();
            }

            boolean hasPlayerNearby = false;
            for (ServerPlayer player : level.players()) {
                if (player.level() != level) continue;
                if (centerPos == null || player.distanceToSqr(centerPos.getX() + 0.5D, centerPos.getY() + 0.5D, centerPos.getZ() + 0.5D) <= 64.0D * 64.0D) {
                    hasPlayerNearby = true;
                    break;
                }
            }

            int batchSize = hasPlayerNearby ? 2 : 25;
            int processedThisTick = 0;

            // Phase 1: Mission building destruction (top-to-bottom); defer unloaded chunks instead of dropping
            while (!activeDestruction.isEmpty() && processedThisTick < batchSize) {
                MissionSiteSnapshot.BlockRestoreEntry entry = activeDestruction.removeFirst();
                BlockPos pos = entry.pos();
                if (!level.hasChunkAt(pos)) {
                    deferredDestruction.add(entry);
                    continue;
                }
                pendingDestructionPositions.remove(pos);

                BlockState targetState = entry.targetState() != null ? entry.targetState() : Blocks.AIR.defaultBlockState();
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
                    if (processedThisTick == 1 || (activeDestruction.size() % 6 == 0)) {
                        level.playSound(null, pos, SoundEvents.CHICKEN_EGG, SoundSource.BLOCKS, 0.6F, 1.2F);
                    }
                }
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), MissionSiteSnapshot.DESTRUCTION_FLAGS);
            }

            if (!activeDestruction.isEmpty()) {
                return false;
            }

            // Phase 2: Original block replacement (bottom-to-top) for loaded positions whose Phase 1 has completed
            while (!activeReplacement.isEmpty() && processedThisTick < batchSize) {
                MissionSiteSnapshot.BlockRestoreEntry entry = activeReplacement.removeFirst();
                BlockPos pos = entry.pos();
                if (completedReplacements.contains(pos)) {
                    continue;
                }
                if (!level.hasChunkAt(pos) || pendingDestructionPositions.contains(pos)) {
                    deferredReplacement.add(entry);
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

            if (isDone()) {
                markStorageCompleted();
                return true;
            }
            return false;
        }

        private void requeueLoadedDeferred() {
            if (!deferredDestruction.isEmpty()) {
                Iterator<MissionSiteSnapshot.BlockRestoreEntry> it = deferredDestruction.iterator();
                List<MissionSiteSnapshot.BlockRestoreEntry> ready = null;
                while (it.hasNext()) {
                    MissionSiteSnapshot.BlockRestoreEntry entry = it.next();
                    if (level.hasChunkAt(entry.pos())) {
                        if (ready == null) ready = new ArrayList<>();
                        ready.add(entry);
                        it.remove();
                    }
                }
                if (ready != null) {
                    ready.sort(MissionSiteSnapshot::compareTopToBottom);
                    for (MissionSiteSnapshot.BlockRestoreEntry entry : ready) {
                        activeDestruction.addLast(entry);
                    }
                }
            }
            if (!deferredReplacement.isEmpty()) {
                Iterator<MissionSiteSnapshot.BlockRestoreEntry> it = deferredReplacement.iterator();
                List<MissionSiteSnapshot.BlockRestoreEntry> ready = null;
                while (it.hasNext()) {
                    MissionSiteSnapshot.BlockRestoreEntry entry = it.next();
                    BlockPos pos = entry.pos();
                    if (level.hasChunkAt(pos) && !pendingDestructionPositions.contains(pos)) {
                        if (ready == null) ready = new ArrayList<>();
                        ready.add(entry);
                        it.remove();
                    }
                }
                if (ready != null) {
                    ready.sort(MissionSiteSnapshot::compareBottomToTop);
                    for (MissionSiteSnapshot.BlockRestoreEntry entry : ready) {
                        activeReplacement.addLast(entry);
                    }
                }
            }
        }

        private boolean isDone() {
            return activeDestruction.isEmpty()
                    && deferredDestruction.isEmpty()
                    && activeReplacement.isEmpty()
                    && deferredReplacement.isEmpty();
        }

        private void markStorageCompleted() {
            if (storageId != null && level != null) {
                MissionSiteSnapshotStorage storage = MissionSiteSnapshotStorage.get(level);
                if (storage != null) {
                    storage.removePendingRestoration(storageId);
                }
            }
        }

        public void finishImmediately() {
            if (level == null) {
                return;
            }
            requeueLoadedDeferred();

            List<MissionSiteSnapshot.BlockRestoreEntry> stillDestruction = new ArrayList<>();
            while (!activeDestruction.isEmpty()) {
                MissionSiteSnapshot.BlockRestoreEntry entry = activeDestruction.removeFirst();
                BlockPos pos = entry.pos();
                if (!level.hasChunkAt(pos)) {
                    stillDestruction.add(entry);
                    continue;
                }
                pendingDestructionPositions.remove(pos);
                BlockState targetState = entry.targetState() != null ? entry.targetState() : Blocks.AIR.defaultBlockState();
                BlockState current = level.getBlockState(pos);
                if (!MissionSiteSnapshot.shouldSkipDestruction(current, targetState)) {
                    level.setBlock(pos, Blocks.AIR.defaultBlockState(), MissionSiteSnapshot.DESTRUCTION_FLAGS);
                }
            }
            stillDestruction.addAll(deferredDestruction);
            deferredDestruction.clear();

            List<MissionSiteSnapshot.BlockRestoreEntry> stillReplacement = new ArrayList<>();
            while (!activeReplacement.isEmpty()) {
                MissionSiteSnapshot.BlockRestoreEntry entry = activeReplacement.removeFirst();
                BlockPos pos = entry.pos();
                if (completedReplacements.contains(pos)) {
                    continue;
                }
                if (!level.hasChunkAt(pos) || pendingDestructionPositions.contains(pos)) {
                    stillReplacement.add(entry);
                    continue;
                }
                BlockState targetState = entry.targetState();
                if (!level.getBlockState(pos).equals(targetState)) {
                    MissionSiteSnapshot.placeReplacementBlock(level, pos, targetState, replacementLookup, completedReplacements);
                }
            }
            stillReplacement.addAll(deferredReplacement);
            deferredReplacement.clear();

            if (storageId != null) {
                MissionSiteSnapshotStorage storage = MissionSiteSnapshotStorage.get(level);
                if (storage != null) {
                    if (stillDestruction.isEmpty() && stillReplacement.isEmpty()) {
                        storage.removePendingRestoration(storageId);
                    } else {
                        storage.putPendingRestoration(storageId, centerPos, stillDestruction, stillReplacement);
                    }
                }
            }
        }
    }

    private MissionSiteSnapshotManager() {
    }

    public static void register(MissionSiteSnapshot snapshot) {
        if (snapshot != null && snapshot.missionInstanceId() != null) {
            ACTIVE_SNAPSHOTS.put(snapshot.missionInstanceId(), snapshot);
        }
    }

    public static MissionSiteSnapshot getOrCreate(UUID missionInstanceId, int regionX, int regionZ, int subX, int subZ) {
        if (missionInstanceId == null) {
            return new MissionSiteSnapshot(UUID.randomUUID(), regionX, regionZ, subX, subZ);
        }
        return ACTIVE_SNAPSHOTS.computeIfAbsent(missionInstanceId, id -> new MissionSiteSnapshot(id, regionX, regionZ, subX, subZ));
    }

    public static MissionSiteSnapshot getOrCreate(ServerLevel level, UUID missionInstanceId, int regionX, int regionZ, int subX, int subZ) {
        MissionSiteSnapshot existing = get(level, missionInstanceId);
        if (existing != null) {
            return existing;
        }
        return getOrCreate(missionInstanceId, regionX, regionZ, subX, subZ);
    }

    public static MissionSiteSnapshot get(UUID missionInstanceId) {
        return (missionInstanceId != null) ? ACTIVE_SNAPSHOTS.get(missionInstanceId) : null;
    }

    public static MissionSiteSnapshot get(ServerLevel level, UUID missionInstanceId) {
        if (missionInstanceId == null) return null;
        MissionSiteSnapshot snap = ACTIVE_SNAPSHOTS.get(missionInstanceId);
        if (snap != null) return snap;
        if (level != null) {
            MissionSiteSnapshotStorage storage = MissionSiteSnapshotStorage.get(level);
            if (storage != null) {
                MissionSiteSnapshot stored = storage.getActive(missionInstanceId);
                if (stored != null) {
                    ACTIVE_SNAPSHOTS.put(missionInstanceId, stored);
                    return stored;
                }
            }
        }
        return null;
    }

    public static void persist(ServerLevel level, MissionSiteSnapshot snapshot) {
        if (level != null && snapshot != null && snapshot.missionInstanceId() != null && !snapshot.isEmpty()) {
            MissionSiteSnapshotStorage storage = MissionSiteSnapshotStorage.get(level);
            if (storage != null) {
                storage.putActive(snapshot);
            }
        }
    }

    public static void restoreAndRemove(ServerLevel level, UUID missionInstanceId) {
        restoreAndRemove(level, missionInstanceId, null, null);
    }

    public static void restoreAndRemove(ServerLevel level, UUID missionInstanceId, Collection<BlockPos> fallbackPositions, BlockPos centerPos) {
        restoreAndRemove(level, missionInstanceId, fallbackPositions, centerPos, Integer.MIN_VALUE, null);
    }

    public static void restoreAndRemove(
            ServerLevel level,
            UUID missionInstanceId,
            Collection<BlockPos> fallbackPositions,
            BlockPos centerPos,
            int waterRestoreY,
            net.minecraft.world.level.levelgen.structure.BoundingBox dryLandBox
    ) {
        if (missionInstanceId == null || level == null) return;
        MissionSiteSnapshot snapshot = ACTIVE_SNAPSHOTS.remove(missionInstanceId);
        MissionSiteSnapshotStorage storage = MissionSiteSnapshotStorage.get(level);
        if (snapshot == null && storage != null) {
            snapshot = storage.getActive(missionInstanceId);
        }
        if (storage != null) {
            storage.removeActive(missionInstanceId);
        }

        if (snapshot != null) {
            List<MissionSiteSnapshot.BlockRestoreEntry> rawEntries = snapshot.getSortedRestoreEntries();
            if (!rawEntries.isEmpty()) {
                BlockPos center = centerPos != null ? centerPos : rawEntries.get(0).pos();
                List<MissionSiteSnapshot.BlockRestoreEntry> entries = rawEntries.stream()
                        .filter(entry -> {
                            BlockPos p = entry.pos();
                            BlockState s = entry.targetState();
                            if (level.hasChunkAt(p)) {
                                BlockState current = level.getBlockState(p);
                                if (current.isAir() && (s == null || s.isAir())) {
                                    return false;
                                }
                            }
                            return true;
                        })
                        .toList();
                if (!entries.isEmpty()) {
                    List<MissionSiteSnapshot.BlockRestoreEntry> dList = entries.stream()
                            .sorted(MissionSiteSnapshot::compareTopToBottom)
                            .toList();
                    List<MissionSiteSnapshot.BlockRestoreEntry> rList = entries.stream()
                            .filter(e -> e.targetState() != null && !e.targetState().isAir())
                            .sorted(MissionSiteSnapshot::compareBottomToTop)
                            .toList();
                    if (storage != null) {
                        storage.putPendingRestoration(missionInstanceId, center, dList, rList);
                    }
                    ACTIVE_TASKS.add(new ActiveDemolitionTask(level, missionInstanceId, dList, rList, center));
                }
                return;
            }
        }
        if (fallbackPositions != null && !fallbackPositions.isEmpty()) {
            queueGradualDemolition(level, missionInstanceId, fallbackPositions, centerPos, waterRestoreY, dryLandBox);
        }
    }

    public static void queueGradualDemolition(ServerLevel level, Collection<BlockPos> positions, BlockPos centerPos) {
        queueGradualDemolition(level, null, positions, centerPos, Integer.MIN_VALUE, null);
    }

    public static void queueGradualDemolition(
            ServerLevel level,
            Collection<BlockPos> positions,
            BlockPos centerPos,
            int waterRestoreY,
            net.minecraft.world.level.levelgen.structure.BoundingBox dryLandBox
    ) {
        queueGradualDemolition(level, null, positions, centerPos, waterRestoreY, dryLandBox);
    }

    private static void queueGradualDemolition(
            ServerLevel level,
            UUID storageId,
            Collection<BlockPos> positions,
            BlockPos centerPos,
            int waterRestoreY,
            net.minecraft.world.level.levelgen.structure.BoundingBox dryLandBox
    ) {
        if (level == null || positions == null || positions.isEmpty()) return;
        int floorY = centerPos != null ? centerPos.getY() : Integer.MIN_VALUE;
        Set<BlockPos> positionSet = new HashSet<>(positions.size());
        for (BlockPos pos : positions) {
            positionSet.add(pos.immutable());
        }
        List<MissionSiteSnapshot.BlockRestoreEntry> entries = positions.stream()
                .map(pos -> {
                    BlockPos imm = pos.immutable();
                    boolean inWaterDomain = (waterRestoreY != Integer.MIN_VALUE)
                            && (dryLandBox == null || !dryLandBox.isInside(imm));
                    if (inWaterDomain) {
                        if (imm.getY() <= waterRestoreY) {
                            BlockState restoreWater = Blocks.WATER.defaultBlockState();
                            if (imm.getY() == waterRestoreY) {
                                Holder<Biome> biome = level.getNoiseBiome(imm.getX() >> 2, imm.getY() >> 2, imm.getZ() >> 2);
                                String path = biome.unwrapKey().map(k -> k.location().getPath()).orElse("");
                                if (path.contains("frozen_river")) {
                                    restoreWater = Blocks.ICE.defaultBlockState();
                                }
                            }
                            return new MissionSiteSnapshot.BlockRestoreEntry(imm, restoreWater);
                        }
                        return new MissionSiteSnapshot.BlockRestoreEntry(imm, Blocks.AIR.defaultBlockState());
                    }
                    if (floorY != Integer.MIN_VALUE && imm.getY() == floorY - 1) {
                        return new MissionSiteSnapshot.BlockRestoreEntry(imm, resolveFallbackSurfaceBlock(level, imm, positionSet));
                    }
                    return new MissionSiteSnapshot.BlockRestoreEntry(imm, Blocks.AIR.defaultBlockState());
                })
                .toList();
        if (!entries.isEmpty()) {
            BlockPos center = centerPos != null ? centerPos : entries.get(0).pos();
            List<MissionSiteSnapshot.BlockRestoreEntry> dList = entries.stream()
                    .sorted(MissionSiteSnapshot::compareTopToBottom)
                    .toList();
            List<MissionSiteSnapshot.BlockRestoreEntry> rList = entries.stream()
                    .filter(e -> e.targetState() != null && !e.targetState().isAir())
                    .sorted(MissionSiteSnapshot::compareBottomToTop)
                    .toList();
            if (storageId != null) {
                MissionSiteSnapshotStorage storage = MissionSiteSnapshotStorage.get(level);
                if (storage != null) {
                    storage.putPendingRestoration(storageId, center, dList, rList);
                }
            }
            ACTIVE_TASKS.add(new ActiveDemolitionTask(level, storageId, dList, rList, center));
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

    public static void onServerTick(ServerTickEvent.Post event) {
        if (!pendingRestorationsRehydrated && event.getServer() != null) {
            pendingRestorationsRehydrated = true;
            ServerLevel overworld = event.getServer().overworld();
            MissionSiteSnapshotStorage storage = MissionSiteSnapshotStorage.get(overworld);
            if (overworld != null && storage != null) {
                for (MissionSiteSnapshotStorage.PendingRestorationRecord rec : storage.getPendingRestorations()) {
                    ACTIVE_TASKS.add(new ActiveDemolitionTask(
                            overworld, rec.missionInstanceId(),
                            rec.destructionEntries(), rec.replacementEntries(), rec.centerPos()));
                }
            }
        }
        if (ACTIVE_TASKS.isEmpty()) return;
        ACTIVE_TASKS.removeIf(ActiveDemolitionTask::tick);
    }

    public static void clearAll() {
        for (ActiveDemolitionTask task : ACTIVE_TASKS) {
            task.finishImmediately();
        }
        ACTIVE_TASKS.clear();
        ACTIVE_SNAPSHOTS.clear();
        pendingRestorationsRehydrated = false;
    }
}
