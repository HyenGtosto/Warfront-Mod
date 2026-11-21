package com.warfront.region.base.hq;

import com.warfront.Warfront;
import com.warfront.ai.goal.PatrolNavigationHelper;
import com.warfront.entity.AlliedFactionHelper;
import com.warfront.entity.ai.goal.HQGroundPatrolGoal;
import com.warfront.region.BaseType;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.base.HQGateAccessBuilder;
import com.warfront.region.base.HQLayoutGeometry;
import com.warfront.region.base.garrison.PillagerHQGarrisonDefinition;
import com.warfront.spawn.EnemyEncounterSpawner;
import com.warfront.spawn.ManagedSquadLifecycle;
import com.warfront.spawn.SubregionPatrolManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent;
import net.neoforged.neoforge.event.entity.living.MobDespawnEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages dedicated Pillager Headquarters ground patrol squads.
 */
public final class HQSquadPatrolManager {

    public static final int MAX_SQUADS_PER_HQ = 2;
    public static final long SQUAD_RESPAWN_COOLDOWN_TICKS = SubregionPatrolManager.SPAWN_COOLDOWN_TICKS; // 90 seconds
    public static final double PLAYER_SCAN_DIST_SQ = 160.0D * 160.0D;
    public static final float COURTYARD_ENTRY_CHANCE = 0.35F;

    private static volatile UUID SESSION_ID = UUID.randomUUID();

    private static final Map<BlockPos, List<HQSquad>> ACTIVE_HQ_SQUADS = new ConcurrentHashMap<>();
    private static final Map<UUID, HQSquad> SQUAD_BY_ID = new ConcurrentHashMap<>();
    private static final Map<UUID, HQSquad> MOB_TO_SQUAD = new ConcurrentHashMap<>();
    private static final Map<BlockPos, Long> SQUAD_COOLDOWNS = new ConcurrentHashMap<>();
    private static final Map<BlockPos, Boolean> NEXT_SPAWN_FLIP_CLOCKWISE = new ConcurrentHashMap<>();

    static void registerMobSquad(UUID mobUuid, HQSquad squad) {
        MOB_TO_SQUAD.put(mobUuid, squad);
    }

    static void unregisterMobSquad(UUID mobUuid, HQSquad squad) {
        MOB_TO_SQUAD.remove(mobUuid, squad);
    }

    static void unregisterSquadById(UUID squadId, HQSquad squad) {
        SQUAD_BY_ID.remove(squadId, squad);
    }

    private HQSquadPatrolManager() {
    }

    public static void cleanup() {
        ACTIVE_HQ_SQUADS.clear();
        SQUAD_BY_ID.clear();
        MOB_TO_SQUAD.clear();
        SQUAD_COOLDOWNS.clear();
        NEXT_SPAWN_FLIP_CLOCKWISE.clear();
        SESSION_ID = UUID.randomUUID();
    }

    public static void attachOrRehydrateGoals(Mob mob, HQSquad squad, int offsetX, int offsetZ) {
        PatrolNavigationHelper.ensurePatrolFollowRange(mob);
        ManagedSquadLifecycle.stripRandomStrollGoals(mob);

        boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                .anyMatch(w -> w.getGoal() instanceof HQGroundPatrolGoal);
        if (!hasGoal) {
            mob.goalSelector.addGoal(1, new HQGroundPatrolGoal(mob, squad, offsetX, offsetZ));
        }
    }

    /**
     * Rehydrates HQ squad goals after chunk unload/reload or discards stale prior-session mobs.
     *
     * @return true if the entity should be discarded/cancelled.
     */
    public static boolean onManagedMobJoin(Mob mob, ServerLevel level) {
        CompoundTag data = mob.getPersistentData();
        if (!data.getBoolean("isHQSquadMob") && !mob.getTags().contains("warfront_hq_patrol")) {
            return false;
        }
        if (!ManagedSquadLifecycle.isSessionMobEligible(mob, level, SESSION_ID) || !data.hasUUID("squadId")) {
            return true;
        }
        HQSquad squad = SQUAD_BY_ID.get(data.getUUID("squadId"));
        if (squad == null || squad.isRetired() || !squad.containsMember(mob.getUUID())) {
            return true;
        }
        int ox = data.getInt("patrolOffsetX");
        int oz = data.getInt("patrolOffsetZ");
        attachOrRehydrateGoals(mob, squad, ox, oz);
        MOB_TO_SQUAD.put(mob.getUUID(), squad);
        squad.onMemberLoaded();
        return false;
    }

    public static void onLivingChangeTarget(LivingChangeTargetEvent event) {
        LivingEntity entity = event.getEntity();
        LivingEntity newTarget = event.getNewAboutToBeSetTarget();
        if (entity == null || newTarget == null || entity.level().isClientSide()) {
            return;
        }
        HQSquad squad = MOB_TO_SQUAD.get(entity.getUUID());
        if (squad != null && squad.shouldSuppressTargetAcquisition(entity.level(), entity, newTarget)) {
            event.setNewAboutToBeSetTarget(null);
            event.setCanceled(true);
        }
    }

    public static void onMobDespawn(MobDespawnEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        Mob mob = event.getEntity();
        if (!mob.getPersistentData().getBoolean("isHQSquadMob")) return;
        ManagedSquadLifecycle.denyDespawnWithinRadius(event, level, mob, false);
    }

    public static void onEntityLeaveLevel(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide() || !(event.getEntity() instanceof Mob mob)) return;
        if (!ManagedSquadLifecycle.shouldDestroyRemoval(mob)) return;
        HQSquad squad = MOB_TO_SQUAD.remove(mob.getUUID());
        if (squad != null && squad.onMemberPermanentlyRemoved(mob.getUUID())) {
            squad.markRetired();
            SQUAD_BY_ID.remove(squad.getSquadId(), squad);
        }
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        ServerLevel level = event.getServer().overworld();
        if (level == null) return;

        long gameTime = level.getGameTime();
        if (gameTime % 20L != 0L) return; // 1-second cadence

        // Peaceful mode: cleanup all squads
        if (level.getDifficulty() == Difficulty.PEACEFUL) {
            for (List<HQSquad> list : ACTIVE_HQ_SQUADS.values()) {
                for (HQSquad squad : list) {
                    squad.disband(level);
                }
            }
            ACTIVE_HQ_SQUADS.clear();
            return;
        }

        List<ServerPlayer> players = level.players();
        if (players.isEmpty()) return;

        RegionData regions = RegionData.get(level);
        if (regions == null) return;

        // Collect placed, AI-owned Headquarters near players
        Set<BlockPos> activeHqAnchors = new HashSet<>();
        for (RegionData.Region reg : regions.getAllPlacedBaseRegions()) {
            if (reg.baseType() != BaseType.HEADQUARTERS || reg.owner() != Faction.PILLAGER_CONQUERORS) {
                continue;
            }

            BlockPos anchor = reg.baseAnchor();
            if (anchor == null) continue;

            boolean nearPlayer = false;
            for (ServerPlayer player : players) {
                if (player.distanceToSqr(anchor.getX() + 0.5D, anchor.getY() + 0.5D, anchor.getZ() + 0.5D) <= PLAYER_SCAN_DIST_SQ) {
                    nearPlayer = true;
                    break;
                }
            }

            if (nearPlayer) {
                activeHqAnchors.add(anchor.immutable());
            }
        }

        // Fast O(1) 3x3 region neighborhood scan around each player for immediate discovery
        for (ServerPlayer player : players) {
            int prx = Math.floorDiv(player.getBlockX(), RegionData.REGION_SIZE_BLOCKS);
            int prz = Math.floorDiv(player.getBlockZ(), RegionData.REGION_SIZE_BLOCKS);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    RegionData.Region nearReg = regions.regionAt(prx + dx, prz + dz);
                    if (nearReg.baseType() == BaseType.HEADQUARTERS && nearReg.owner() == Faction.PILLAGER_CONQUERORS) {
                        BlockPos anchor = nearReg.baseAnchor();
                        if (anchor != null && nearReg.basePlaced()) {
                            activeHqAnchors.add(anchor.immutable());
                        }
                    }
                }
            }
        }

        // Clean up squads for HQs that are no longer active
        ACTIVE_HQ_SQUADS.keySet().removeIf(anchor -> {
            if (!activeHqAnchors.contains(anchor)) {
                List<HQSquad> squads = ACTIVE_HQ_SQUADS.get(anchor);
                if (squads != null) {
                    for (HQSquad s : squads) s.disband(level);
                }
                return true;
            }
            return false;
        });

        // Tick active HQs
        for (BlockPos anchor : activeHqAnchors) {
            HQGatePortcullisController controller = HQGatePortcullisController.getOrCreate(level, anchor);
            controller.tick(level);

            List<HQSquad> squads = ACTIVE_HQ_SQUADS.computeIfAbsent(anchor, a -> new CopyOnWriteArrayList<>());

            // Evaluate squad lifecycle, stuck reach timeouts, & roamer border leash
            squads.removeIf(s -> {
                if (s.evaluateLifecycle(level, gameTime)) {
                    SQUAD_BY_ID.remove(s.getSquadId(), s);
                    SQUAD_COOLDOWNS.put(anchor, gameTime);
                    Warfront.LOGGER.info("[HQ SQUAD] Squad {} at HQ {} eliminated/expired. Cooldown started.", s.getSquadId(), anchor);
                    return true;
                }
                if (s.tickStuckReachTimer(level)) {
                    s.disband(level);
                    SQUAD_COOLDOWNS.remove(anchor);
                    NEXT_SPAWN_FLIP_CLOCKWISE.put(anchor, !s.clockwise);
                    Warfront.LOGGER.info("[HQ SQUAD] Squad {} at HQ {} timed out after predicted ETA + grace; discarded and respawn cooldown refunded.",
                            s.getSquadId(), anchor);
                    return true;
                }
                s.enforceChaseLeash(level, gameTime);
                return false;
            });

            // Evaluate squad spawning
            if (squads.size() < MAX_SQUADS_PER_HQ) {
                Long lastWipeout = SQUAD_COOLDOWNS.get(anchor);
                if (lastWipeout == null || (gameTime - lastWipeout) >= SQUAD_RESPAWN_COOLDOWN_TICKS) {
                    Boolean preferredClockwise = NEXT_SPAWN_FLIP_CLOCKWISE.remove(anchor);
                    boolean clockwise = (preferredClockwise != null) ? preferredClockwise : squads.isEmpty();
                    HQSquad newSquad = spawnHQSquad(level, anchor, clockwise);
                    if (newSquad != null) {
                        newSquad.setControllerRef(controller);
                        squads.add(newSquad);
                        Warfront.LOGGER.info("[HQ SQUAD] Deployed HQ patrol squad {} ({} mode) at {}.",
                                newSquad.getSquadId(), clockwise ? "Clockwise" : "Counter-Clockwise", anchor);
                    }
                }
            }
        }
    }

    private static HQSquad spawnHQSquad(ServerLevel level, BlockPos hqAnchor, boolean clockwise) {
        RegionData regions = RegionData.get(level);
        int rx = Math.floorDiv(hqAnchor.getX(), RegionData.REGION_SIZE_BLOCKS);
        int rz = Math.floorDiv(hqAnchor.getZ(), RegionData.REGION_SIZE_BLOCKS);
        int subX = Math.floorMod(hqAnchor.getX(), RegionData.REGION_SIZE_BLOCKS) / 64;
        int subZ = Math.floorMod(hqAnchor.getZ(), RegionData.REGION_SIZE_BLOCKS) / 64;

        // Spawn origin: accessible ground/stair-foot outside North gate (clockwise) or South gate (counter-clockwise)
        List<BlockPos> spawnAccess = getGateAccessPositions(level, hqAnchor, clockwise);
        BlockPos spawnOrigin = !spawnAccess.isEmpty()
                ? spawnAccess.get(0)
                : (clockwise ? toWorldPos(level, hqAnchor, 25, -6) : toWorldPos(level, hqAnchor, 25, 98));

        if (!level.hasChunkAt(spawnOrigin)) {
            return null;
        }

        List<Mob> squadMobs = SubregionPatrolManager.generateRoamerSquadMobs(
                level, regions, rx, rz, subX, subZ, Faction.PILLAGER_CONQUERORS, spawnOrigin, 2);
        if (squadMobs.isEmpty()) {
            return null;
        }

        UUID squadId = UUID.randomUUID();
        HQSquad squad = new HQSquad(squadId, hqAnchor, clockwise);
        squad.initRoute(level, spawnOrigin);
        SQUAD_BY_ID.put(squadId, squad);

        int[][] spreadOffsets = SubregionPatrolManager.getSpreadOffsets();
        for (int i = 0; i < squadMobs.size(); i++) {
            Mob mob = squadMobs.get(i);
            int[] offset = spreadOffsets[i % spreadOffsets.length];
            int ox = offset[0];
            int oz = offset[1];

            mob.addTag("warfront_hq_patrol");
            mob.addTag("warfront_squad_" + squadId);
            CompoundTag data = mob.getPersistentData();
            data.putBoolean("isHQSquadMob", true);
            data.putUUID("squadId", squadId);
            data.putUUID("warfrontSession", SESSION_ID);
            data.putInt("patrolOffsetX", ox);
            data.putInt("patrolOffsetZ", oz);
            data.putInt("faction", Faction.PILLAGER_CONQUERORS.id());

            attachOrRehydrateGoals(mob, squad, ox, oz);
            squad.addMember(mob.getUUID());
            if (level.addFreshEntity(mob)) {
                if (i == 0) {
                    squad.leaderUuid = mob.getUUID();
                }
            } else {
                squad.removeMember(mob.getUUID());
            }
        }

        if (!squad.hasMembers()) {
            squad.markRetired();
            SQUAD_BY_ID.remove(squadId, squad);
            return null;
        }
        return squad;
    }

    public static BlockPos toWorldPos(ServerLevel level, BlockPos hqAnchor, int lx, int lz) {
        boolean isEastWest = HQLayoutGeometry.isEastWest(hqAnchor);
        BlockPos shellBoxMin = HQLayoutGeometry.getShellBoxMin(hqAnchor);
        Direction targetShellFacing = isEastWest ? Direction.SOUTH : Direction.WEST;
        Rotation shellRot = HQLayoutGeometry.getRotationBetween(
                HQLayoutGeometry.SHELL_INITIAL_FACING, targetShellFacing);
        BlockPos shellOrigin = HQLayoutGeometry.getRotatedOrigin(
                shellBoxMin, PillagerHQGarrisonDefinition.SHELL_SIZE, shellRot);

        BlockPos rawWorld = shellOrigin.offset(
                StructureTemplate.transform(new BlockPos(lx, 1, lz), Mirror.NONE, shellRot, BlockPos.ZERO));

        if (lx >= 0 && lx <= 51 && lz >= 0 && lz <= 92) {
            return new BlockPos(rawWorld.getX(), hqAnchor.getY() + 1, rawWorld.getZ());
        }

        double halfX = isEastWest ? 26.0D : 46.0D;
        double halfZ = isEastWest ? 46.0D : 26.0D;
        AABB exclBox = new AABB(
                hqAnchor.getX() - halfX - 1.0D, -64.0D, hqAnchor.getZ() - halfZ - 1.0D,
                hqAnchor.getX() + halfX + 1.0D, 320.0D, hqAnchor.getZ() + halfZ + 1.0D);
        BlockPos safe = PatrolNavigationHelper.resolveSafeWalkTarget(
                level, rawWorld.getX(), rawWorld.getZ(), hqAnchor.getY() + 1, 5, exclBox);
        if (safe != null) {
            return safe;
        }
        int groundY = EnemyEncounterSpawner.findDryLandSurfaceY(level, rawWorld.getX(), rawWorld.getZ());
        if (groundY == Integer.MIN_VALUE) {
            groundY = hqAnchor.getY() + 1;
        }
        return new BlockPos(rawWorld.getX(), groundY, rawWorld.getZ());
    }

    static List<BlockPos> getGateAccessPositions(ServerLevel level, BlockPos hqAnchor, boolean isNorth) {
        boolean isEastWest = HQLayoutGeometry.isEastWest(hqAnchor);
        List<HQLayoutGeometry.HQGate> gates = HQLayoutGeometry.getHQGates(
                hqAnchor, hqAnchor.getY(), isEastWest);
        BlockPos expectedOuter = toWorldPos(level, hqAnchor, 25, isNorth ? 0 : 92);

        HQLayoutGeometry.HQGate matched = null;
        double bestDist = Double.MAX_VALUE;
        for (HQLayoutGeometry.HQGate g : gates) {
            double d = horizontalDistSq(g.thresholdCenter(), expectedOuter);
            if (d < bestDist) {
                bestDist = d;
                matched = g;
            }
        }
        if (matched == null) {
            return List.of(toWorldPos(level, hqAnchor, 25, isNorth ? -6 : 98));
        }
        return HQGateAccessBuilder.getGateAccessWaypoints(level, hqAnchor, matched);
    }

    static List<HQSquad.RouteWaypoint> buildPerimeterRoute(ServerLevel level, BlockPos hqAnchor, boolean clockwise) {
        List<HQSquad.RouteWaypoint> list = new ArrayList<>(12);
        if (clockwise) {
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, -6, -6), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, -6), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 58, -6), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 58, 20), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 58, 46), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 58, 72), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 58, 98), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 98), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, -6, 98), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, -6, 72), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, -6, 46), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, -6, 20), HQSquad.WaypointRole.PERIMETER_GROUND));
        } else {
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, -6, -6), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, -6, 20), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, -6, 46), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, -6, 72), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, -6, 98), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 98), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 58, 98), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 58, 72), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 58, 46), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 58, 20), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 58, -6), HQSquad.WaypointRole.PERIMETER_GROUND));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, -6), HQSquad.WaypointRole.PERIMETER_GROUND));
        }
        return list;
    }

    static List<HQSquad.RouteWaypoint> buildCourtyardDetourRoute(ServerLevel level, BlockPos hqAnchor, boolean enterFromNorth) {
        List<HQSquad.RouteWaypoint> list = new ArrayList<>(16);
        List<BlockPos> entryAccess = getGateAccessPositions(level, hqAnchor, enterFromNorth);
        List<BlockPos> exitAccess = getGateAccessPositions(level, hqAnchor, !enterFromNorth);

        for (int i = 0; i < entryAccess.size(); i++) {
            HQSquad.WaypointRole role = (i == 0) ? HQSquad.WaypointRole.GATE_ACCESS_GROUND : HQSquad.WaypointRole.GATE_ACCESS_ELEVATED;
            list.add(new HQSquad.RouteWaypoint(entryAccess.get(i), role));
        }

        if (enterFromNorth) {
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 0), HQSquad.WaypointRole.GATE_OPEN_ENTRY));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 6), HQSquad.WaypointRole.GATE_CLOSE_ENTRY));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 20), HQSquad.WaypointRole.COURTYARD));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 46), HQSquad.WaypointRole.COURTYARD));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 72), HQSquad.WaypointRole.GATE_OPEN_EXIT));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 86), HQSquad.WaypointRole.GATE_OPEN_EXIT));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 92), HQSquad.WaypointRole.GATE_CLOSE_EXIT));
        } else {
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 92), HQSquad.WaypointRole.GATE_OPEN_ENTRY));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 86), HQSquad.WaypointRole.GATE_CLOSE_ENTRY));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 72), HQSquad.WaypointRole.COURTYARD));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 46), HQSquad.WaypointRole.COURTYARD));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 20), HQSquad.WaypointRole.GATE_OPEN_EXIT));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 6), HQSquad.WaypointRole.GATE_OPEN_EXIT));
            list.add(new HQSquad.RouteWaypoint(toWorldPos(level, hqAnchor, 25, 0), HQSquad.WaypointRole.GATE_CLOSE_EXIT));
        }

        for (int i = exitAccess.size() - 1; i >= 0; i--) {
            HQSquad.WaypointRole role = (i == 0) ? HQSquad.WaypointRole.GATE_ACCESS_GROUND : HQSquad.WaypointRole.GATE_ACCESS_ELEVATED;
            list.add(new HQSquad.RouteWaypoint(exitAccess.get(i), role));
        }
        return list;
    }

    static int findNearestWaypointIndex(List<HQSquad.RouteWaypoint> route, BlockPos target) {
        if (route.isEmpty() || target == null) return 0;
        int bestIdx = 0;
        double bestDistSq = Double.MAX_VALUE;
        for (int i = 0; i < route.size(); i++) {
            BlockPos p = route.get(i).pos();
            double dx = p.getX() - target.getX();
            double dy = p.getY() - target.getY();
            double dz = p.getZ() - target.getZ();
            double d = dx * dx + dy * dy + dz * dz;
            if (d < bestDistSq) {
                bestDistSq = d;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    static double horizontalDistSq(BlockPos p1, BlockPos p2) {
        double dx = p1.getX() - p2.getX();
        double dz = p1.getZ() - p2.getZ();
        return dx * dx + dz * dz;
    }
}
