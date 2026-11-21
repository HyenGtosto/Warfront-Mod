package com.warfront.region.base.hq;

import com.warfront.Warfront;
import com.warfront.region.base.PillagerHeadquartersGenerator;
import com.warfront.region.base.garrison.PillagerHQGarrisonDefinition;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dynamic iron-bar portcullis controller for Pillager Headquarters Fortress gates.
 *
 * <p>Mechanics:</p>
 * <ul>
 *   <li>Governs North Gate ($Z \in \{2, 4\}$) and South Gate ($Z \in \{88, 90\}$),
 *       each comprising 32 {@code minecraft:iron_bars} blocks across two parallel barrier layers.</li>
 *   <li>Persists open/breached flags in {@link HQGateSavedData} and restores all 32 canonical bars
 *       atomically from the HQ template rotation rather than volatile RAM snapshots.</li>
 *   <li>Maintains per-squad open leases so multiple squads can cross safely without locking each other out.</li>
 *   <li><b>Integrity Rule:</b> If $\ge 25\%$ of a closed gate's iron bars ($\ge 8$ blocks) are destroyed by players
 *       or explosions, the portcullis mechanism marks {@code breached = true} until base repair restores it.</li>
 * </ul>
 */
public class HQGatePortcullisController {

    public static final int TOTAL_BARS_PER_GATE = 32;
    public static final int BREACH_THRESHOLD_BARS = 8; // 25% of 32
    public static final long AUTO_CLOSE_TIMEOUT_TICKS = 300L; // 15 seconds
    private static final UUID ANON_LEASE_UUID = new UUID(0L, 0L);

    public enum GateId {
        NORTH,
        SOUTH
    }

    public static class GateState {
        private final GateId id;
        private final List<BlockPos> barPositions;
        private final Set<BlockPos> barPosSet;
        private final BlockPos centerPos;
        private final BlockState canonicalBarState;
        private boolean breached = false;
        private boolean open = false;
        private boolean pendingReloadClose = false;
        private final Map<UUID, Long> openLeases = new HashMap<>();

        public GateState(GateId id, List<BlockPos> barPositions, BlockPos centerPos, BlockState canonicalBarState) {
            this.id = id;
            this.barPositions = barPositions;
            this.barPosSet = new HashSet<>(barPositions);
            this.centerPos = centerPos;
            this.canonicalBarState = canonicalBarState;
        }

        public GateId getId() {
            return id;
        }

        public boolean isBreached() {
            return breached;
        }

        public boolean isOpen() {
            return open;
        }

        public BlockPos getCenterPos() {
            return centerPos;
        }

        public List<BlockPos> getBarPositions() {
            return barPositions;
        }
    }

    private static final Map<BlockPos, HQGatePortcullisController> CONTROLLERS = new ConcurrentHashMap<>();

    private final BlockPos hqAnchor;
    private final Map<GateId, GateState> gates = new EnumMap<>(GateId.class);

    public HQGatePortcullisController(ServerLevel level, BlockPos hqAnchor) {
        this.hqAnchor = hqAnchor;

        boolean isEastWest = PillagerHeadquartersGenerator.isEastWest(hqAnchor);
        BlockPos shellBoxMin = PillagerHeadquartersGenerator.getShellBoxMin(hqAnchor);
        Direction targetShellFacing = isEastWest ? Direction.SOUTH : Direction.WEST;
        Rotation shellRot = PillagerHeadquartersGenerator.getRotationBetween(
                PillagerHeadquartersGenerator.SHELL_INITIAL_FACING, targetShellFacing);
        BlockPos shellOrigin = PillagerHeadquartersGenerator.getRotatedOrigin(
                shellBoxMin, PillagerHQGarrisonDefinition.SHELL_SIZE, shellRot);

        BlockState canonicalBar = Blocks.IRON_BARS.defaultBlockState()
                .setValue(IronBarsBlock.EAST, true)
                .setValue(IronBarsBlock.WEST, true)
                .setValue(IronBarsBlock.NORTH, false)
                .setValue(IronBarsBlock.SOUTH, false)
                .rotate(shellRot);

        HQGateSavedData saved = HQGateSavedData.get(level);
        HQGateSavedData.GateRecord rec = saved.getOrCreateRecord(hqAnchor);

        // Initialize North Gate (Z = 2 and 4, X = 24..27, Y = 1..4)
        List<BlockPos> northPositions = calculateWorldPositions(shellOrigin, shellRot, GateId.NORTH);
        BlockPos northCenter = shellOrigin.offset(
                StructureTemplate.transform(new BlockPos(25, 2, 3), Mirror.NONE, shellRot, BlockPos.ZERO));
        GateState northState = new GateState(GateId.NORTH, northPositions, northCenter, canonicalBar);
        northState.breached = rec.northBreached;
        if (rec.northOpen && !rec.northBreached) {
            // World reloaded while North gate was open: defer atomic restoration until chunks are ready
            northState.pendingReloadClose = true;
        }
        gates.put(GateId.NORTH, northState);

        // Initialize South Gate (Z = 88 and 90, X = 24..27, Y = 1..4)
        List<BlockPos> southPositions = calculateWorldPositions(shellOrigin, shellRot, GateId.SOUTH);
        BlockPos southCenter = shellOrigin.offset(
                StructureTemplate.transform(new BlockPos(25, 2, 89), Mirror.NONE, shellRot, BlockPos.ZERO));
        GateState southState = new GateState(GateId.SOUTH, southPositions, southCenter, canonicalBar);
        southState.breached = rec.southBreached;
        if (rec.southOpen && !rec.southBreached) {
            southState.pendingReloadClose = true;
        }
        gates.put(GateId.SOUTH, southState);
    }

    private static List<BlockPos> calculateWorldPositions(BlockPos shellOrigin, Rotation shellRot, GateId id) {
        List<BlockPos> list = new ArrayList<>(TOTAL_BARS_PER_GATE);
        int[] zLayers = (id == GateId.NORTH) ? new int[]{2, 4} : new int[]{88, 90};

        for (int z : zLayers) {
            for (int x = 24; x <= 27; x++) {
                for (int y = 1; y <= 4; y++) {
                    BlockPos local = new BlockPos(x, y, z);
                    BlockPos world = shellOrigin.offset(
                            StructureTemplate.transform(local, Mirror.NONE, shellRot, BlockPos.ZERO));
                    list.add(world.immutable());
                }
            }
        }
        return list;
    }

    public static HQGatePortcullisController getOrCreate(ServerLevel level, BlockPos hqAnchor) {
        return CONTROLLERS.computeIfAbsent(hqAnchor.immutable(), a -> new HQGatePortcullisController(level, a));
    }

    /**
     * Returns true for any portcullis block currently governed by an HQ controller so batched
     * 16-block repair slices never partially rebuild half a gate (e.g. bottom 2 rows only).
     */
    public static boolean isGatePositionManaged(BlockPos pos) {
        for (HQGatePortcullisController controller : CONTROLLERS.values()) {
            for (GateState state : controller.gates.values()) {
                if (state.barPosSet.contains(pos)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static void cleanup() {
        CONTROLLERS.clear();
    }

    public GateState getGate(GateId id) {
        return gates.get(id);
    }

    private static boolean areAllBarChunksLoaded(ServerLevel level, GateState state) {
        for (BlockPos pos : state.barPositions) {
            if (!level.hasChunkAt(pos)) {
                return false;
            }
        }
        return true;
    }

    private void persistState(ServerLevel level, GateState state) {
        HQGateSavedData.get(level).updateGate(hqAnchor, state.id, state.open, state.breached);
    }

    private void restoreAllBarsAtomically(ServerLevel level, GateState state) {
        for (BlockPos pos : state.barPositions) {
            BlockState current = level.getBlockState(pos);
            if (!current.is(Blocks.IRON_BARS) && (current.isAir() || current.canBeReplaced())) {
                level.setBlock(pos, state.canonicalBarState, Block.UPDATE_ALL);
            }
        }
    }

    private int clearAllBarsAtomically(ServerLevel level, GateState state) {
        int cleared = 0;
        for (BlockPos pos : state.barPositions) {
            if (level.getBlockState(pos).is(Blocks.IRON_BARS)) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                cleared++;
            }
        }
        return cleared;
    }

    /**
     * Option P1 event-driven breach handler invoked on player block break or explosion detonation.
     * Ignores open gates and counts destroyed bars across the affected set; breaches at >= 8 missing bars.
     */
    public static void onBlocksDestroyed(ServerLevel level, Collection<BlockPos> destroyedPositions) {
        if (level == null || destroyedPositions == null || destroyedPositions.isEmpty()) {
            return;
        }
        Set<BlockPos> destroyedSet = (destroyedPositions instanceof Set<BlockPos> s)
                ? s
                : new HashSet<>(destroyedPositions);

        for (HQGatePortcullisController controller : CONTROLLERS.values()) {
            for (GateState state : controller.gates.values()) {
                if (state.open || state.pendingReloadClose || state.breached) {
                    continue;
                }
                boolean touchedGate = false;
                for (BlockPos pos : destroyedSet) {
                    if (state.barPosSet.contains(pos) && level.hasChunkAt(pos) && level.getBlockState(pos).is(Blocks.IRON_BARS)) {
                        touchedGate = true;
                        break;
                    }
                }
                if (!touchedGate || !areAllBarChunksLoaded(level, state)) {
                    continue;
                }

                int missingAfterBreak = 0;
                for (BlockPos barPos : state.barPositions) {
                    boolean willBreak = destroyedSet.contains(barPos);
                    if (willBreak || !level.getBlockState(barPos).is(Blocks.IRON_BARS)) {
                        missingAfterBreak++;
                    }
                }

                if (missingAfterBreak >= BREACH_THRESHOLD_BARS) {
                    state.breached = true;
                    controller.persistState(level, state);
                    Warfront.LOGGER.info("[HQ GATE] {} gate at anchor {} BREACHED! ({} / {} iron bars destroyed >= 25% threshold).",
                            state.id, controller.hqAnchor, missingAfterBreak, TOTAL_BARS_PER_GATE);
                    level.playSound(null, state.centerPos, SoundEvents.ANVIL_DESTROY, SoundSource.BLOCKS, 0.9F, 0.7F);
                    level.playSound(null, state.centerPos, SoundEvents.IRON_GOLEM_DAMAGE, SoundSource.HOSTILE, 1.0F, 0.6F);
                }
            }
        }
    }

    public static void onBlockBroken(ServerLevel level, BlockPos pos) {
        onBlocksDestroyed(level, List.of(pos));
    }

    /**
     * Atomically restores closed, unbreached gates (and resets breach state on full out-of-war / instant repair).
     */
    public void resetBreachesAndRepairClosedGates(ServerLevel level) {
        for (GateState state : gates.values()) {
            if (!areAllBarChunksLoaded(level, state)) {
                continue;
            }
            if (!state.open && !state.pendingReloadClose) {
                state.breached = false;
                restoreAllBarsAtomically(level, state);
                persistState(level, state);
            }
        }
    }

    /**
     * Requests portcullis opening with a per-squad lease so multiple squads can share a gate safely.
     */
    public boolean requestOpen(ServerLevel level, GateId id, UUID squadId) {
        GateState state = gates.get(id);
        if (state == null) return false;

        if (state.breached) {
            return true;
        }

        if (!areAllBarChunksLoaded(level, state)) {
            return false;
        }

        state.pendingReloadClose = false;
        UUID holderKey = (squadId != null) ? squadId : ANON_LEASE_UUID;
        state.openLeases.put(holderKey, level.getGameTime() + AUTO_CLOSE_TIMEOUT_TICKS);

        // Always clear any lingering IRON_BARS across all 32 positions even if already marked open
        clearAllBarsAtomically(level, state);

        if (!state.open) {
            state.open = true;
            persistState(level, state);
            level.playSound(null, state.centerPos, SoundEvents.IRON_TRAPDOOR_OPEN, SoundSource.BLOCKS, 1.2F, 0.6F);
            level.playSound(null, state.centerPos, SoundEvents.CHAIN_FALL, SoundSource.BLOCKS, 1.0F, 0.8F);
        }
        return true;
    }

    /**
     * Releases a squad's open lease and atomically restores all 32 canonical iron bars once no active lease remains.
     */
    public boolean requestClose(ServerLevel level, GateId id, UUID squadId) {
        GateState state = gates.get(id);
        if (state == null) return false;

        if (squadId != null) {
            state.openLeases.remove(squadId);
        } else {
            state.openLeases.clear();
        }

        long now = level.getGameTime();
        state.openLeases.entrySet().removeIf(e -> e.getValue() <= now);

        if (!state.openLeases.isEmpty()) {
            return false; // Another squad is still holding an active lease to cross
        }

        if (state.breached) {
            state.open = false;
            state.pendingReloadClose = false;
            persistState(level, state);
            return false;
        }

        if (!state.open && !state.pendingReloadClose) {
            return false;
        }

        if (!areAllBarChunksLoaded(level, state)) {
            state.pendingReloadClose = true;
            return false;
        }

        restoreAllBarsAtomically(level, state);
        boolean wasOpen = state.open;
        state.open = false;
        state.pendingReloadClose = false;
        persistState(level, state);

        if (wasOpen) {
            level.playSound(null, state.centerPos, SoundEvents.IRON_DOOR_CLOSE, SoundSource.BLOCKS, 1.2F, 0.6F);
            level.playSound(null, state.centerPos, SoundEvents.ANVIL_LAND, SoundSource.BLOCKS, 0.7F, 0.5F);
        }
        return true;
    }

    /**
     * Periodic tick handling reload closures, expired squad open leases, and closed-gate atomic restoration.
     */
    public void tick(ServerLevel level) {
        long gameTime = level.getGameTime();
        for (GateState state : gates.values()) {
            if (state.breached) {
                if (state.open || state.pendingReloadClose) {
                    state.open = false;
                    state.pendingReloadClose = false;
                    state.openLeases.clear();
                    persistState(level, state);
                }
                continue;
            }

            if (state.pendingReloadClose) {
                if (areAllBarChunksLoaded(level, state)) {
                    restoreAllBarsAtomically(level, state);
                    state.open = false;
                    state.pendingReloadClose = false;
                    persistState(level, state);
                }
                continue;
            }

            if (state.open) {
                state.openLeases.entrySet().removeIf(e -> e.getValue() <= gameTime);
                if (state.openLeases.isEmpty()) {
                    requestClose(level, state.id, null);
                }
            } else if (gameTime % 40L == 0L && areAllBarChunksLoaded(level, state)) {
                // Ensure closed, unbreached gates always remain completely intact atomically (never half-repaired)
                restoreAllBarsAtomically(level, state);
            }
        }
    }
}
