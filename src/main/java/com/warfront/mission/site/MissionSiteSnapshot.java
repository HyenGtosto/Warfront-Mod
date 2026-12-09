package com.warfront.mission.site;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Encapsulates the before-and-after block state modifications for a temporary mission site.
 *
 * Provides safe two-phase rollback/restoration (top-to-bottom demolition followed by
 * bottom-to-top terrain/foliage replacement) when a mission completes, expires, or is cancelled.
 */
public final class MissionSiteSnapshot {

    public static final int DESTRUCTION_FLAGS =
            Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;

    private final UUID missionInstanceId;
    private final int regionX;
    private final int regionZ;
    private final int subX;
    private final int subZ;

    /** Map of target position -> original BlockState prior to site construction. */
    private final Map<BlockPos, BlockState> originalStates = new HashMap<>();

    public MissionSiteSnapshot(UUID missionInstanceId, int regionX, int regionZ, int subX, int subZ) {
        this.missionInstanceId = missionInstanceId;
        this.regionX = regionX;
        this.regionZ = regionZ;
        this.subX = subX;
        this.subZ = subZ;
    }

    public UUID missionInstanceId() {
        return missionInstanceId;
    }

    public int regionX() {
        return regionX;
    }

    public int regionZ() {
        return regionZ;
    }

    public int subX() {
        return subX;
    }

    public int subZ() {
        return subZ;
    }

    /**
     * Records an original block state before modifying it, if not already captured.
     */
    public void recordOriginalState(BlockPos pos, BlockState state) {
        originalStates.putIfAbsent(pos.immutable(), state);
    }

    /**
     * Sets a block in the level while automatically capturing its original state into this snapshot.
     */
    public boolean setBlock(ServerLevel level, BlockPos pos, BlockState newState, int flags) {
        BlockPos immutablePos = pos.immutable();
        if (!originalStates.containsKey(immutablePos)) {
            originalStates.put(immutablePos, level.getBlockState(immutablePos));
        }
        return level.setBlock(immutablePos, newState, flags);
    }

    public record BlockRestoreEntry(BlockPos pos, BlockState targetState) {}

    /**
     * Comparator sorting descending by Y level for top-to-bottom structure demolition.
     */
    public static int compareTopToBottom(BlockRestoreEntry a, BlockRestoreEntry b) {
        return Integer.compare(b.pos().getY(), a.pos().getY());
    }

    /**
     * Comparator sorting ascending by Y level for bottom-to-top terrain and foliage replacement.
     * At the same Y level, solid supporting blocks are placed before non-solid attachables/plants/fluids.
     */
    public static int compareBottomToTop(BlockRestoreEntry a, BlockRestoreEntry b) {
        int yCmp = Integer.compare(a.pos().getY(), b.pos().getY());
        if (yCmp != 0) {
            return yCmp;
        }
        boolean aSolid = a.targetState() != null && a.targetState().blocksMotion();
        boolean bSolid = b.targetState() != null && b.targetState().blocksMotion();
        return Boolean.compare(bSolid, aSolid);
    }

    /**
     * Returns true if a block does not need to be cleared to AIR during Phase 1 destruction
     * (already air, already matches the original block, or natural soil/water preserved in place).
     */
    public static boolean shouldSkipDestruction(BlockState current, BlockState target) {
        if (current.isAir()) {
            return true;
        }
        if (current.equals(target)) {
            return true;
        }
        if (current.is(Blocks.DIRT) && target.is(Blocks.GRASS_BLOCK)) {
            return true;
        }
        return current.is(Blocks.WATER) && target.is(Blocks.WATER);
    }

    /**
     * Places a Phase 2 replacement block, handling DoublePlantBlock lower+upper halves atomically
     * so two-tall plants never snap before the restoration cursor reaches Y + 1.
     */
    public static void placeReplacementBlock(
            ServerLevel level,
            BlockPos pos,
            BlockState targetState,
            Map<BlockPos, BlockState> replacementLookup,
            Set<BlockPos> completedPositions
    ) {
        if (targetState.getBlock() instanceof DoublePlantBlock
                && targetState.hasProperty(DoublePlantBlock.HALF)
                && targetState.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER) {
            BlockPos abovePos = pos.above();
            BlockState aboveTarget = replacementLookup != null ? replacementLookup.get(abovePos) : null;
            if (aboveTarget != null
                    && aboveTarget.is(targetState.getBlock())
                    && aboveTarget.hasProperty(DoublePlantBlock.HALF)
                    && aboveTarget.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.UPPER
                    && level.hasChunkAt(abovePos)) {
                level.setBlock(pos, targetState, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                level.setBlock(abovePos, aboveTarget, Block.UPDATE_ALL);
                if (completedPositions != null) {
                    completedPositions.add(abovePos.immutable());
                }
                return;
            }
        }
        level.setBlock(pos, targetState, Block.UPDATE_ALL);
    }

    /**
     * Returns all captured block states sorted descending by Y level for top-to-bottom demolition.
     */
    public List<BlockRestoreEntry> getSortedRestoreEntries() {
        return originalStates.entrySet().stream()
                .map(e -> new BlockRestoreEntry(e.getKey(), e.getValue()))
                .sorted(MissionSiteSnapshot::compareTopToBottom)
                .toList();
    }

    /**
     * Synchronously restores all modified blocks in two phases:
     * Phase 1 clears mission/modified blocks top-to-bottom;
     * Phase 2 replaces original non-air blocks bottom-to-top.
     */
    public void restore(ServerLevel level) {
        if (level == null || originalStates.isEmpty()) {
            return;
        }

        List<BlockRestoreEntry> allEntries = getSortedRestoreEntries();

        // Phase 1: Mission building destruction (top-to-bottom)
        for (BlockRestoreEntry entry : allEntries) {
            BlockPos pos = entry.pos();
            if (!level.hasChunkAt(pos)) {
                continue;
            }
            BlockState target = entry.targetState() != null ? entry.targetState() : Blocks.AIR.defaultBlockState();
            BlockState current = level.getBlockState(pos);
            if (!shouldSkipDestruction(current, target)) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), DESTRUCTION_FLAGS);
            }
        }

        // Phase 2: Original block replacement (bottom-to-top)
        List<BlockRestoreEntry> replacements = allEntries.stream()
                .filter(e -> e.targetState() != null && !e.targetState().isAir())
                .sorted(MissionSiteSnapshot::compareBottomToTop)
                .toList();
        Map<BlockPos, BlockState> replacementLookup = new HashMap<>(replacements.size());
        for (BlockRestoreEntry entry : replacements) {
            replacementLookup.put(entry.pos(), entry.targetState());
        }
        Set<BlockPos> completed = new HashSet<>();

        for (BlockRestoreEntry entry : replacements) {
            BlockPos pos = entry.pos();
            if (completed.contains(pos) || !level.hasChunkAt(pos)) {
                continue;
            }
            BlockState target = entry.targetState();
            if (!level.getBlockState(pos).equals(target)) {
                placeReplacementBlock(level, pos, target, replacementLookup, completed);
            }
        }

        originalStates.clear();
    }

    public int size() {
        return originalStates.size();
    }

    public boolean isEmpty() {
        return originalStates.isEmpty();
    }

    public Map<BlockPos, BlockState> getOriginalStatesView() {
        return java.util.Collections.unmodifiableMap(originalStates);
    }

    public void loadEntries(Map<BlockPos, BlockState> entries) {
        if (entries == null || entries.isEmpty()) {
            return;
        }
        for (Map.Entry<BlockPos, BlockState> e : entries.entrySet()) {
            if (e.getKey() != null && e.getValue() != null) {
                originalStates.putIfAbsent(e.getKey().immutable(), e.getValue());
            }
        }
    }
}
