package com.warfront.region.base.hq;

import com.warfront.Warfront;
import com.warfront.entity.AlliedFactionHelper;
import com.warfront.entity.ai.goal.HQGroundPatrolGoal;
import com.warfront.region.BaseType;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.base.PillagerHeadquartersGenerator;
import com.warfront.region.base.garrison.PillagerHQGarrisonDefinition;
import com.warfront.spawn.EnemyEncounterSpawner;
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
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent;
import net.neoforged.neoforge.event.entity.living.MobDespawnEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages dedicated Pillager Headquarters ground patrol squads.
 *
 * <p>Unified Mechanics:</p>
 * <ul>
 *   <li>Squad composition, tier scaling (3–16), doctrine weights, and quadratic Rifleman/Legionnaire
 *       upgrades come directly from {@link SubregionPatrolManager#generateRoamerSquadMobs}.</li>
 *   <li>Chase leash uses {@link SubregionPatrolManager}'s border-relative limits (+32m soft / +48m hard)
 *       around the HQ perimeter instead of a custom HQ-only boundary.</li>
 *   <li>Supports reliable portcullis opening/closing across North &amp; South gates, waiting for
 *       trailing members before shutting gates and persisting across chunk unload/reload.</li>
 * </ul>
 */
public final class HQSquadPatrolManager {

    public static final int MAX_SQUADS_PER_HQ = 2;
    public static final long SQUAD_RESPAWN_COOLDOWN_TICKS = SubregionPatrolManager.SPAWN_COOLDOWN_TICKS; // 90 seconds
    public static final double PLAYER_SCAN_DIST_SQ = 160.0D * 160.0D;
    public static final float COURTYARD_ENTRY_CHANCE = 0.35F;

    private static volatile UUID SESSION_ID = UUID.randomUUID();

    public enum PatrolMode {
        PERIMETER,
        COURTYARD_DETOUR
    }

    public static class HQSquad {
        private final UUID squadId;
        private final BlockPos hqAnchor;
        private final boolean clockwise;
        private final double borderMinX, borderMaxX, borderMinZ, borderMaxZ;
        private final Set<UUID> memberUuids = ConcurrentHashMap.newKeySet();
        private UUID leaderUuid;

        private PatrolMode mode = PatrolMode.PERIMETER;
        private List<BlockPos> currentRoute = new ArrayList<>();
        private int routeIndex = 0;
        private BlockPos currentWaypoint = null;
        private LivingEntity sharedTarget = null;
        private int arrivalCooldown = 0;

        // Explicit gate transition state (immune to Y-delta distance checks)
        private boolean detourEnteredFromNorth = false;
        private HQGatePortcullisController.GateId pendingCloseGate = null;
        private boolean pendingCloseWaitInside = true;

        // Unified roamer border-leash & chunk-unload lifecycle state
        private volatile boolean retired = false;
        private long unloadedSinceGameTime = -1L;
        private long lastDirectCombatGameTime = 0L;
        private long leashDisengagedUntilGameTime = 0L;
        private boolean wasTargetingLastCheck = false;
        private HQGatePortcullisController CONTROLLER_REF;

        public HQSquad(UUID squadId, BlockPos hqAnchor, boolean clockwise) {
            this.squadId = squadId;
            this.hqAnchor = hqAnchor;
            this.clockwise = clockwise;
            boolean isEastWest = PillagerHeadquartersGenerator.isEastWest(hqAnchor);
            double halfX = isEastWest ? 26.0D : 46.0D;
            double halfZ = isEastWest ? 46.0D : 26.0D;
            this.borderMinX = hqAnchor.getX() - halfX;
            this.borderMaxX = hqAnchor.getX() + halfX;
            this.borderMinZ = hqAnchor.getZ() - halfZ;
            this.borderMaxZ = hqAnchor.getZ() + halfZ;
        }

        public UUID getSquadId() {
            return squadId;
        }

        public BlockPos getHqAnchor() {
            return hqAnchor;
        }

        public boolean isRetired() {
            return retired;
        }

        public synchronized void markRetired() {
            this.retired = true;
        }

        public long getUnloadedSinceGameTime() {
            return unloadedSinceGameTime;
        }

        public synchronized void onMemberLoaded() {
            this.unloadedSinceGameTime = -1L;
        }

        public synchronized void addMember(UUID uuid) {
            memberUuids.add(uuid);
            MOB_TO_SQUAD.put(uuid, this);
        }

        public synchronized void removeMember(UUID uuid) {
            memberUuids.remove(uuid);
            MOB_TO_SQUAD.remove(uuid, this);
        }

        public boolean containsMember(UUID uuid) {
            return uuid != null && memberUuids.contains(uuid);
        }

        public synchronized boolean onMemberPermanentlyRemoved(UUID uuid) {
            if (uuid != null) {
                memberUuids.remove(uuid);
                MOB_TO_SQUAD.remove(uuid, this);
            }
            return memberUuids.isEmpty();
        }

        public boolean isLeader(Mob mob) {
            return leaderUuid != null && leaderUuid.equals(mob.getUUID());
        }

        public BlockPos getCurrentWaypoint() {
            return currentWaypoint;
        }

        public void clearTarget() {
            this.sharedTarget = null;
        }

        public boolean isWithinSoftLeash(LivingEntity target) {
            if (target == null) return true;
            return SubregionPatrolManager.isWithinBoxLeash(
                    target.getX(), target.getZ(),
                    borderMinX, borderMaxX, borderMinZ, borderMaxZ,
                    SubregionPatrolManager.BORDER_SOFT_LEASH_BLOCKS);
        }

        public boolean isWithinHardLeash(LivingEntity target) {
            if (target == null) return true;
            return SubregionPatrolManager.isWithinBoxLeash(
                    target.getX(), target.getZ(),
                    borderMinX, borderMaxX, borderMinZ, borderMaxZ,
                    SubregionPatrolManager.BORDER_HARD_LEASH_BLOCKS);
        }

        public boolean shouldSuppressTargetAcquisition(Level level, LivingEntity mob, LivingEntity newTarget) {
            if (level == null || newTarget == null) return false;
            if (!isWithinHardLeash(newTarget)) {
                return true;
            }
            boolean directlyHurtMob = mob instanceof Mob m
                    && m.getLastHurtByMob() == newTarget
                    && m.getLastHurtByMobTimestamp() > 0
                    && (m.tickCount - m.getLastHurtByMobTimestamp()) <= 40;
            if (directlyHurtMob) {
                return false;
            }
            if (level.getGameTime() < this.leashDisengagedUntilGameTime) {
                return true;
            }
            return !isWithinSoftLeash(newTarget);
        }

        public LivingEntity getSquadTarget(Level level) {
            if (sharedTarget != null && !sharedTarget.isAlive()) {
                sharedTarget = null;
            }
            if (sharedTarget != null) {
                return sharedTarget;
            }
            if (level instanceof ServerLevel sl) {
                for (UUID id : memberUuids) {
                    Entity e = sl.getEntity(id);
                    if (e instanceof Mob m) {
                        LivingEntity t = m.getTarget();
                        if (t != null && t.isAlive() && !AlliedFactionHelper.isAllied(m, t)
                                && !shouldSuppressTargetAcquisition(sl, m, t)) {
                            sharedTarget = t;
                            return t;
                        }
                    }
                }
            }
            return null;
        }

        public void alertSquadToTarget(Level level, LivingEntity target) {
            if (target == null || !target.isAlive()) return;
            this.sharedTarget = target;
            if (level instanceof ServerLevel serverLevel) {
                for (UUID id : memberUuids) {
                    Entity e = serverLevel.getEntity(id);
                    if (e instanceof Mob mob && mob.isAlive() && (mob.getTarget() == null || !mob.getTarget().isAlive())) {
                        if (!AlliedFactionHelper.isAllied(mob, target)
                                && !shouldSuppressTargetAcquisition(serverLevel, mob, target)) {
                            mob.setTarget(target);
                        }
                    }
                }
            }
        }

        public synchronized void enforceChaseLeash(ServerLevel level, long gameTime) {
            List<Mob> living = getLivingMembers(level);
            if (living.isEmpty()) {
                this.wasTargetingLastCheck = false;
                return;
            }

            LivingEntity activeTarget = getSquadTarget(level);
            for (Mob mob : living) {
                if ((mob.getLastHurtByMobTimestamp() > 0 && (mob.tickCount - mob.getLastHurtByMobTimestamp()) <= 20)
                        || (mob.getLastHurtMobTimestamp() > 0 && (mob.tickCount - mob.getLastHurtMobTimestamp()) <= 20)) {
                    this.lastDirectCombatGameTime = gameTime;
                }
                if (activeTarget == null) {
                    LivingEntity t = mob.getTarget();
                    if (t != null && t.isAlive() && !AlliedFactionHelper.isAllied(mob, t)) {
                        activeTarget = t;
                    }
                }
            }

            if (activeTarget == null) {
                this.wasTargetingLastCheck = false;
                return;
            }

            if (!this.wasTargetingLastCheck) {
                this.wasTargetingLastCheck = true;
                this.lastDirectCombatGameTime = Math.max(this.lastDirectCombatGameTime, gameTime);
            }

            if (!isWithinHardLeash(activeTarget)
                    || (!isWithinSoftLeash(activeTarget)
                        && (gameTime - this.lastDirectCombatGameTime >= SubregionPatrolManager.LEASH_NO_COMBAT_DISENGAGE_TICKS))) {
                this.sharedTarget = null;
                this.leashDisengagedUntilGameTime = gameTime + SubregionPatrolManager.LEASH_RETURN_COOLDOWN_TICKS;
                this.wasTargetingLastCheck = false;
                for (Mob mob : living) {
                    mob.setTarget(null);
                    mob.setLastHurtByMob(null);
                    mob.setAggressive(false);
                    mob.getNavigation().stop();
                }
                Warfront.LOGGER.debug("[HQ SQUAD] Squad {} exceeded border leash; disengaging.", squadId);
            }
        }

        private List<Mob> getLivingMembers(ServerLevel level) {
            List<Mob> list = new ArrayList<>();
            for (UUID id : memberUuids) {
                Entity e = level.getEntity(id);
                if (e instanceof Mob mob && mob.isAlive()) {
                    list.add(mob);
                }
            }
            return list;
        }

        public boolean isNearGate(BlockPos pos) {
            if (pos == null) return false;
            HQGatePortcullisController controller = CONTROLLER_REF;
            if (controller == null) return false;

            HQGatePortcullisController.GateState n = controller.getGate(HQGatePortcullisController.GateId.NORTH);
            if (n != null && horizontalDistSq(pos, n.getCenterPos()) <= 64.0D) return true;

            HQGatePortcullisController.GateState s = controller.getGate(HQGatePortcullisController.GateId.SOUTH);
            return s != null && horizontalDistSq(pos, s.getCenterPos()) <= 64.0D;
        }

        public void setControllerRef(HQGatePortcullisController controller) {
            this.CONTROLLER_REF = controller;
        }

        public void initRoute(ServerLevel level) {
            this.mode = PatrolMode.PERIMETER;
            this.currentRoute = buildPerimeterRoute(level, hqAnchor, clockwise);
            this.routeIndex = 0;
            this.pendingCloseGate = null;
            if (!currentRoute.isEmpty()) {
                this.currentWaypoint = currentRoute.get(0);
            }
        }

        public void tickLeader(Mob leaderMob) {
            if (currentWaypoint == null || currentRoute.isEmpty()) return;

            ServerLevel level = (ServerLevel) leaderMob.level();
            evaluatePendingGateClosure(level);

            if (arrivalCooldown > 0) {
                arrivalCooldown--;
                return;
            }

            double dx = leaderMob.getX() - (currentWaypoint.getX() + 0.5D);
            double dz = leaderMob.getZ() - (currentWaypoint.getZ() + 0.5D);
            double distSq2D = dx * dx + dz * dz;

            if (distSq2D <= 9.0D) {
                advanceWaypoint(level);
            }
        }

        private void evaluatePendingGateClosure(ServerLevel level) {
            if (pendingCloseGate == null) return;
            HQGatePortcullisController controller = HQGatePortcullisController.getOrCreate(level, hqAnchor);
            HQGatePortcullisController.GateState gate = controller.getGate(pendingCloseGate);
            if (gate == null || !gate.isOpen()) {
                pendingCloseGate = null;
                return;
            }

            // Wait until every nearby living squad member has stepped past the 4-block archway zone
            // (or fallback safely once leader has progressed deep into the opposite half)
            boolean safetyAdvance = (mode == PatrolMode.COURTYARD_DETOUR && pendingCloseWaitInside && routeIndex >= 3);
            if (!safetyAdvance) {
                for (Mob mob : getLivingMembers(level)) {
                    if (horizontalDistSq(mob.blockPosition(), gate.getCenterPos()) <= 36.0D) {
                        return; // Follower still in/near archway; keep open
                    }
                    if (pendingCloseWaitInside && !isMobOnCourtyardSide(mob.blockPosition())) {
                        return; // Trailing follower has not entered courtyard yet
                    }
                    if (!pendingCloseWaitInside && isMobOnCourtyardSide(mob.blockPosition())) {
                        return; // Trailing follower has not exited outer perimeter yet
                    }
                }
            }

            controller.requestClose(level, pendingCloseGate, squadId);
            pendingCloseGate = null;
        }

        private boolean isMobOnCourtyardSide(BlockPos pos) {
            return pos.getX() >= borderMinX + 5 && pos.getX() <= borderMaxX - 5
                    && pos.getZ() >= borderMinZ + 5 && pos.getZ() <= borderMaxZ - 5;
        }

        private void advanceWaypoint(ServerLevel level) {
            HQGatePortcullisController controller = HQGatePortcullisController.getOrCreate(level, hqAnchor);

            if (mode == PatrolMode.PERIMETER) {
                boolean isNorthApproach = isNearPosXZ(currentWaypoint, toWorldPos(level, hqAnchor, 25, -4));
                boolean isSouthApproach = isNearPosXZ(currentWaypoint, toWorldPos(level, hqAnchor, 25, 96));

                if ((isNorthApproach || isSouthApproach) && level.getRandom().nextFloat() < COURTYARD_ENTRY_CHANCE) {
                    this.mode = PatrolMode.COURTYARD_DETOUR;
                    this.detourEnteredFromNorth = isNorthApproach;
                    this.pendingCloseGate = null;
                    this.currentRoute = buildCourtyardDetourRoute(level, hqAnchor, isNorthApproach);
                    this.routeIndex = 0;
                    this.currentWaypoint = currentRoute.get(0);
                    this.arrivalCooldown = 15;

                    HQGatePortcullisController.GateId enterGate = isNorthApproach
                            ? HQGatePortcullisController.GateId.NORTH
                            : HQGatePortcullisController.GateId.SOUTH;
                    controller.requestOpen(level, enterGate, squadId);
                    return;
                }

                routeIndex = (routeIndex + 1) % currentRoute.size();
                currentWaypoint = currentRoute.get(routeIndex);
                arrivalCooldown = 15;

            } else {
                // Courtyard Detour Indices:
                // 0: Entry Outer Archway  -> keep entry gate open while crossing!
                // 1: Entry Inner Archway  -> schedule close of entry gate once trailing followers clear inside
                // 2: Entry Plaza
                // 3: Central Courtyard Road
                // 4: Exit Plaza           -> open exit gate
                // 5: Exit Inner Archway   -> keep exit gate open while crossing!
                // 6: Exit Outer Approach  -> schedule close of exit gate once trailing followers clear outside, resume perimeter
                HQGatePortcullisController.GateId enterGate = detourEnteredFromNorth
                        ? HQGatePortcullisController.GateId.NORTH
                        : HQGatePortcullisController.GateId.SOUTH;
                HQGatePortcullisController.GateId exitGate = detourEnteredFromNorth
                        ? HQGatePortcullisController.GateId.SOUTH
                        : HQGatePortcullisController.GateId.NORTH;

                if (routeIndex == 0) {
                    // Approached outer archway: refresh open state so squad crosses unhindered
                    controller.requestOpen(level, enterGate, squadId);
                } else if (routeIndex == 1) {
                    // Leader crossed inside inner archway -> close entry gate once all followers clear inside
                    this.pendingCloseGate = enterGate;
                    this.pendingCloseWaitInside = true;
                } else if (routeIndex == 4) {
                    // Approaching exit archway from inside -> open exit gate
                    controller.requestOpen(level, exitGate, squadId);
                } else if (routeIndex == 5) {
                    // Crossing exit inner archway -> refresh exit gate open timeout for trailing followers
                    controller.requestOpen(level, exitGate, squadId);
                } else if (routeIndex == 6) {
                    // Reached exterior approach after crossing exit gate -> close exit gate once followers clear outside
                    this.pendingCloseGate = exitGate;
                    this.pendingCloseWaitInside = false;

                    this.mode = PatrolMode.PERIMETER;
                    this.currentRoute = buildPerimeterRoute(level, hqAnchor, clockwise);
                    this.routeIndex = detourEnteredFromNorth
                            ? (clockwise ? 5 : 3)  // Exiting South -> next South/East/West perimeter segment
                            : (clockwise ? 1 : 7); // Exiting North -> next North/East/West perimeter segment
                    this.routeIndex = (this.routeIndex + 1) % this.currentRoute.size();
                    this.currentWaypoint = currentRoute.get(routeIndex);
                    this.arrivalCooldown = 15;
                    return;
                }

                routeIndex++;
                if (routeIndex < currentRoute.size()) {
                    currentWaypoint = currentRoute.get(routeIndex);
                    arrivalCooldown = 15;
                } else {
                    this.mode = PatrolMode.PERIMETER;
                    this.currentRoute = buildPerimeterRoute(level, hqAnchor, clockwise);
                    this.routeIndex = 0;
                    this.currentWaypoint = currentRoute.get(0);
                }
            }
        }

        public synchronized boolean evaluateLifecycle(ServerLevel level, long gameTime) {
            if (retired) {
                return true;
            }
            int loadedLiving = 0;
            UUID activeLeader = null;

            for (UUID id : new ArrayList<>(memberUuids)) {
                Entity e = level.getEntity(id);
                if (e instanceof Mob mob) {
                    Entity.RemovalReason reason = mob.getRemovalReason();
                    if (!mob.isAlive() || reason == Entity.RemovalReason.KILLED
                            || (mob.isRemoved() && (reason == null || reason.shouldDestroy()))) {
                        memberUuids.remove(id);
                        MOB_TO_SQUAD.remove(id, this);
                    } else {
                        loadedLiving++;
                        if (id.equals(leaderUuid)) {
                            activeLeader = id;
                        }
                    }
                } else if (e != null) {
                    memberUuids.remove(id);
                    MOB_TO_SQUAD.remove(id, this);
                }
            }

            if (memberUuids.isEmpty()) {
                this.retired = true;
                return true;
            }

            // Promote successor if leader died
            if (activeLeader == null) {
                for (UUID id : memberUuids) {
                    Entity e = level.getEntity(id);
                    if (e instanceof Mob mob && mob.isAlive()) {
                        leaderUuid = id;
                        break;
                    }
                }
            }

            if (loadedLiving > 0) {
                this.unloadedSinceGameTime = -1L;
                return false;
            }

            if (this.unloadedSinceGameTime < 0L) {
                this.unloadedSinceGameTime = gameTime;
            }
            if ((gameTime - this.unloadedSinceGameTime) >= SubregionPatrolManager.UNLOADED_EXPIRY_TICKS) {
                this.retired = true;
                return true;
            }
            return false;
        }

        public synchronized int countLiving(ServerLevel level) {
            if (retired) return 0;
            for (UUID id : new ArrayList<>(memberUuids)) {
                Entity e = level.getEntity(id);
                if (e instanceof Mob mob) {
                    Entity.RemovalReason reason = mob.getRemovalReason();
                    if (!mob.isAlive() || reason == Entity.RemovalReason.KILLED
                            || (mob.isRemoved() && (reason == null || reason.shouldDestroy()))) {
                        memberUuids.remove(id);
                        MOB_TO_SQUAD.remove(id, this);
                    }
                }
            }
            return memberUuids.size();
        }

        public void disband(ServerLevel level) {
            this.retired = true;
            SQUAD_BY_ID.remove(squadId, this);
            for (UUID id : memberUuids) {
                MOB_TO_SQUAD.remove(id, this);
                Entity e = level.getEntity(id);
                if (e instanceof Mob mob) {
                    mob.discard();
                }
            }
            memberUuids.clear();
        }
    }

    private static final Map<BlockPos, List<HQSquad>> ACTIVE_HQ_SQUADS = new ConcurrentHashMap<>();
    private static final Map<UUID, HQSquad> SQUAD_BY_ID = new ConcurrentHashMap<>();
    private static final Map<UUID, HQSquad> MOB_TO_SQUAD = new ConcurrentHashMap<>();
    private static final Map<BlockPos, Long> SQUAD_COOLDOWNS = new ConcurrentHashMap<>();

    private HQSquadPatrolManager() {
    }

    public static void cleanup() {
        ACTIVE_HQ_SQUADS.clear();
        SQUAD_BY_ID.clear();
        MOB_TO_SQUAD.clear();
        SQUAD_COOLDOWNS.clear();
        SESSION_ID = UUID.randomUUID();
    }

    public static void attachOrRehydrateGoals(Mob mob, HQSquad squad, int offsetX, int offsetZ) {
        mob.goalSelector.getAvailableGoals().removeIf(w ->
                w.getGoal() instanceof WaterAvoidingRandomStrollGoal
                        || w.getGoal() instanceof RandomStrollGoal);

        boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                .anyMatch(w -> w.getGoal() instanceof HQGroundPatrolGoal);
        if (!hasGoal) {
            mob.goalSelector.addGoal(1, new HQGroundPatrolGoal(mob, squad, offsetX, offsetZ));
        }
        mob.setPersistenceRequired();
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
        if (level.getDifficulty() == Difficulty.PEACEFUL) {
            return true;
        }
        if (!data.hasUUID("warfrontSession") || !SESSION_ID.equals(data.getUUID("warfrontSession"))) {
            return true;
        }
        if (!data.hasUUID("squadId")) {
            return true;
        }
        HQSquad squad = SQUAD_BY_ID.get(data.getUUID("squadId"));
        if (squad == null || squad.isRetired() || !squad.containsMember(mob.getUUID()) || !mob.isAlive()) {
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
        if (level.getDifficulty() == Difficulty.PEACEFUL) return;
        for (ServerPlayer player : level.players()) {
            double dx = mob.getX() - player.getX();
            double dz = mob.getZ() - player.getZ();
            if ((dx * dx + dz * dz) <= SubregionPatrolManager.CONTROLLED_DESPAWN_RADIUS_SQ) {
                event.setResult(MobDespawnEvent.Result.DENY);
                return;
            }
        }
    }

    public static void onEntityLeaveLevel(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide() || !(event.getEntity() instanceof Mob mob)) return;
        Entity.RemovalReason reason = mob.getRemovalReason();
        if (reason == null || !reason.shouldDestroy()) return;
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

            // Evaluate squad lifecycle & roamer border leash
            squads.removeIf(s -> {
                if (s.evaluateLifecycle(level, gameTime)) {
                    SQUAD_BY_ID.remove(s.getSquadId(), s);
                    SQUAD_COOLDOWNS.put(anchor, gameTime);
                    Warfront.LOGGER.info("[HQ SQUAD] Squad {} at HQ {} eliminated/expired. Cooldown started.", s.getSquadId(), anchor);
                    return true;
                }
                s.enforceChaseLeash(level, gameTime);
                return false;
            });

            // Evaluate squad spawning
            if (squads.size() < MAX_SQUADS_PER_HQ) {
                Long lastWipeout = SQUAD_COOLDOWNS.get(anchor);
                if (lastWipeout == null || (gameTime - lastWipeout) >= SQUAD_RESPAWN_COOLDOWN_TICKS) {
                    boolean clockwise = squads.isEmpty();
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

        // Spawn origin: outside North gate for clockwise, outside South gate for counter-clockwise
        BlockPos spawnOrigin = clockwise
                ? toWorldPos(level, hqAnchor, 25, -4)
                : toWorldPos(level, hqAnchor, 25, 96);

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
        squad.initRoute(level);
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

        if (squad.memberUuids.isEmpty()) {
            squad.markRetired();
            SQUAD_BY_ID.remove(squadId, squad);
            return null;
        }
        return squad;
    }

    public static BlockPos toWorldPos(ServerLevel level, BlockPos hqAnchor, int lx, int lz) {
        boolean isEastWest = PillagerHeadquartersGenerator.isEastWest(hqAnchor);
        BlockPos shellBoxMin = PillagerHeadquartersGenerator.getShellBoxMin(hqAnchor);
        Direction targetShellFacing = isEastWest ? Direction.SOUTH : Direction.WEST;
        Rotation shellRot = PillagerHeadquartersGenerator.getRotationBetween(
                PillagerHeadquartersGenerator.SHELL_INITIAL_FACING, targetShellFacing);
        BlockPos shellOrigin = PillagerHeadquartersGenerator.getRotatedOrigin(
                shellBoxMin, PillagerHQGarrisonDefinition.SHELL_SIZE, shellRot);

        BlockPos rawWorld = shellOrigin.offset(
                StructureTemplate.transform(new BlockPos(lx, 1, lz), Mirror.NONE, shellRot, BlockPos.ZERO));

        // Inside fortress shell (ground is flat at hqAnchor Y level)
        if (lx >= 0 && lx <= 51 && lz >= 0 && lz <= 92) {
            return new BlockPos(rawWorld.getX(), hqAnchor.getY() + 1, rawWorld.getZ());
        }

        // Outside fortress shell: sample surface ground
        int groundY = EnemyEncounterSpawner.findDryLandSurfaceY(level, rawWorld.getX(), rawWorld.getZ());
        if (groundY == Integer.MIN_VALUE) {
            groundY = hqAnchor.getY() + 1;
        }
        return new BlockPos(rawWorld.getX(), groundY, rawWorld.getZ());
    }

    private static List<BlockPos> buildPerimeterRoute(ServerLevel level, BlockPos hqAnchor, boolean clockwise) {
        List<BlockPos> list = new ArrayList<>(8);
        if (clockwise) {
            list.add(toWorldPos(level, hqAnchor, -4, -4)); // NW
            list.add(toWorldPos(level, hqAnchor, 25, -4)); // North Approach
            list.add(toWorldPos(level, hqAnchor, 56, -4)); // NE
            list.add(toWorldPos(level, hqAnchor, 56, 46)); // East Flank
            list.add(toWorldPos(level, hqAnchor, 56, 96)); // SE
            list.add(toWorldPos(level, hqAnchor, 25, 96)); // South Approach
            list.add(toWorldPos(level, hqAnchor, -4, 96)); // SW
            list.add(toWorldPos(level, hqAnchor, -4, 46)); // West Flank
        } else {
            list.add(toWorldPos(level, hqAnchor, -4, -4)); // NW
            list.add(toWorldPos(level, hqAnchor, -4, 46)); // West Flank
            list.add(toWorldPos(level, hqAnchor, -4, 96)); // SW
            list.add(toWorldPos(level, hqAnchor, 25, 96)); // South Approach
            list.add(toWorldPos(level, hqAnchor, 56, 96)); // SE
            list.add(toWorldPos(level, hqAnchor, 56, 46)); // East Flank
            list.add(toWorldPos(level, hqAnchor, 56, -4)); // NE
            list.add(toWorldPos(level, hqAnchor, 25, -4)); // North Approach
        }
        return list;
    }

    private static List<BlockPos> buildCourtyardDetourRoute(ServerLevel level, BlockPos hqAnchor, boolean enterFromNorth) {
        List<BlockPos> list = new ArrayList<>(7);
        if (enterFromNorth) {
            list.add(toWorldPos(level, hqAnchor, 25, 0));  // 0: Approach North Gate Outer Archway
            list.add(toWorldPos(level, hqAnchor, 25, 6));  // 1: North Gate Inner Archway (Inside)
            list.add(toWorldPos(level, hqAnchor, 25, 20)); // 2: North Courtyard Plaza
            list.add(toWorldPos(level, hqAnchor, 25, 46)); // 3: Central Courtyard Road
            list.add(toWorldPos(level, hqAnchor, 25, 72)); // 4: South Courtyard Plaza
            list.add(toWorldPos(level, hqAnchor, 25, 86)); // 5: South Gate Inner Archway
            list.add(toWorldPos(level, hqAnchor, 25, 96)); // 6: South Gate Outer Approach (Exit)
        } else {
            list.add(toWorldPos(level, hqAnchor, 25, 92)); // 0: Approach South Gate Outer Archway
            list.add(toWorldPos(level, hqAnchor, 25, 86)); // 1: South Gate Inner Archway (Inside)
            list.add(toWorldPos(level, hqAnchor, 25, 72)); // 2: South Courtyard Plaza
            list.add(toWorldPos(level, hqAnchor, 25, 46)); // 3: Central Courtyard Road
            list.add(toWorldPos(level, hqAnchor, 25, 20)); // 4: North Courtyard Plaza
            list.add(toWorldPos(level, hqAnchor, 25, 6));  // 5: North Gate Inner Archway
            list.add(toWorldPos(level, hqAnchor, 25, -4)); // 6: North Gate Outer Approach (Exit)
        }
        return list;
    }

    private static boolean isNearPosXZ(BlockPos p1, BlockPos p2) {
        if (p1 == null || p2 == null) return false;
        return horizontalDistSq(p1, p2) <= 16.0D;
    }

    private static double horizontalDistSq(BlockPos p1, BlockPos p2) {
        double dx = p1.getX() - p2.getX();
        double dz = p1.getZ() - p2.getZ();
        return dx * dx + dz * dz;
    }
}
