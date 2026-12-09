package com.warfront.spawn;

import com.warfront.Warfront;
import com.warfront.ai.goal.PatrolNavigationHelper;
import com.warfront.ai.goal.SubregionPatrolGoal;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.CampaignPresenceTracker;
import com.warfront.mission.MissionProfile;
import com.warfront.mission.MissionType;
import com.warfront.region.BaseTier;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent;
import net.neoforged.neoforge.event.entity.living.MobDespawnEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages Subregion Patrolling Squads for hostile factions (replacing legacy random spawns).
 */
public final class SubregionPatrolManager {

    public static final int MAX_SQUADS_PER_SUBREGION = 2;
    public static final long SPAWN_COOLDOWN_TICKS = 90L * 20L;
    static final int EVAL_INTERVAL_TICKS = 20;
    private static final int PLAYER_SCAN_RADIUS_BLOCKS = 64;

    private static volatile UUID SESSION_ID = UUID.randomUUID();

    public static UUID getSessionId() {
        return SESSION_ID;
    }

    public static int[][] getSpreadOffsets() {
        return SQUAD_SPREAD_OFFSETS;
    }

    private static final int[][] SQUAD_SPREAD_OFFSETS = new int[][] {
            {  0,  0 }, // Center (Leader)
            { -2, -2 },
            {  2, -2 },
            { -2,  2 },
            {  2,  2 },
            {  0, -3 },
            {  0,  3 },
            { -3,  0 },
            {  3,  0 },
            { -3, -3 },
            {  3, -3 },
            { -3,  3 },
            {  3,  3 },
            { -1,  2 },
            {  1, -2 },
            {  2, -1 }
    };

    private static final Map<Long, List<PatrolSquad>> ACTIVE_PATROLS = new ConcurrentHashMap<>();
    private static final Map<UUID, PatrolSquad> SQUAD_BY_ID = new ConcurrentHashMap<>();
    private static final Map<UUID, PatrolSquad> MOB_TO_SQUAD = new ConcurrentHashMap<>();
    private static final Map<Long, Long> LAST_SPAWN_TIME = new ConcurrentHashMap<>();
    private static final Map<Long, BlockPos> OCCUPATION_HUBS = new ConcurrentHashMap<>();

    public static final int TERMINAL_DESPAWN_INTERVAL_TICKS = 50;
    public static final double TERMINAL_DESPAWN_RADIUS_SQ = 64.0D * 64.0D;

    private static final List<UUID> TERMINAL_PATROL_MOBS = new CopyOnWriteArrayList<>();
    private static long lastTerminalDespawnTick = 0L;

    static void registerMobSquad(UUID mobUuid, PatrolSquad squad) {
        MOB_TO_SQUAD.put(mobUuid, squad);
    }

    static void unregisterMobSquad(UUID mobUuid, PatrolSquad squad) {
        MOB_TO_SQUAD.remove(mobUuid, squad);
    }

    static List<PatrolSquad> getMutableSquadsForSubregion(ServerLevel level, long subKey) {
        List<PatrolSquad> squads = ACTIVE_PATROLS.computeIfAbsent(subKey, k -> new CopyOnWriteArrayList<>());
        squads.removeIf(s -> s.countLiving(level) == 0);
        return squads;
    }

    static void spawnReinforcementSquadAndHome(ServerLevel level, int rx, int rz, int sx, int sz, long gameTime, ServerPlayer targetPlayer) {
        long taskSubKey = makeSubKey(rx, rz, sx, sz);
        List<PatrolSquad> subSquads = ACTIVE_PATROLS.computeIfAbsent(taskSubKey, k -> new CopyOnWriteArrayList<>());
        subSquads.removeIf(s -> s.countLiving(level) == 0);

        RegionData regions = RegionData.get(level);
        PatrolSquad spawned = spawnPatrolSquad(level, regions, rx, rz, sx, sz, Faction.PILLAGER_CONQUERORS);
        if (spawned != null) {
            LAST_SPAWN_TIME.put(taskSubKey, gameTime);
            dispatchSquadHoming(level, spawned, targetPlayer);
            Warfront.LOGGER.info("[SCOUT REINFORCE] Spawned reinforcement squad {} against player {}",
                    spawned.getSquadId(), targetPlayer.getName().getString());
        }
    }

    static void dispatchExistingSquadToPlayer(ServerLevel level, int rx, int rz, int sx, int sz, UUID squadIdToAggro, ServerPlayer targetPlayer) {
        long taskSubKey = makeSubKey(rx, rz, sx, sz);
        List<PatrolSquad> subSquads = ACTIVE_PATROLS.computeIfAbsent(taskSubKey, k -> new CopyOnWriteArrayList<>());
        subSquads.removeIf(s -> s.countLiving(level) == 0);
        for (PatrolSquad s : subSquads) {
            if (s.getSquadId().equals(squadIdToAggro) && s.countLiving(level) > 0) {
                dispatchSquadHoming(level, s, targetPlayer);
                Warfront.LOGGER.info("[SCOUT REINFORCE] Dispatched existing squad {} against player {}",
                        s.getSquadId(), targetPlayer.getName().getString());
                break;
            }
        }
    }

    public static void resetSessionState() {
        ACTIVE_PATROLS.clear();
        SQUAD_BY_ID.clear();
        MOB_TO_SQUAD.clear();
        LAST_SPAWN_TIME.clear();
        OCCUPATION_HUBS.clear();
        RegionScoutManager.resetSessionState();
        TERMINAL_PATROL_MOBS.clear();
        lastTerminalDespawnTick = 0L;
        SESSION_ID = UUID.randomUUID();
    }

    private SubregionPatrolManager() {
    }

    public static long makeRegionKey(int rx, int rz) {
        return ChunkPos.asLong(rx, rz);
    }

    public static long makeSubKey(int rx, int rz, int sx, int sz) {
        return (ChunkPos.asLong(rx, rz) << 2) | ((sz & 1) << 1) | (sx & 1);
    }

    public static void onSubregionCaptured(ServerLevel level, int rx, int rz, int sx, int sz) {
        long subKey = makeSubKey(rx, rz, sx, sz);
        List<PatrolSquad> squads = ACTIVE_PATROLS.remove(subKey);
        LAST_SPAWN_TIME.remove(subKey);
        OCCUPATION_HUBS.remove(subKey);
        RegionScoutManager.onSubregionCaptured(level, rx, rz, sx, sz);
        if (squads != null) {
            for (PatrolSquad squad : squads) {
                squad.markRetired();
                SQUAD_BY_ID.remove(squad.getSquadId(), squad);
                removeSquadMembersFromLookup(squad);
                for (UUID id : squad.getMemberUuidsView()) {
                    if (!TERMINAL_PATROL_MOBS.contains(id)) {
                        TERMINAL_PATROL_MOBS.add(id);
                    }
                }
            }
        }
    }

    private static void removeSquadMembersFromLookup(PatrolSquad squad) {
        if (squad == null) return;
        for (UUID id : squad.getMemberUuidsView()) {
            MOB_TO_SQUAD.remove(id, squad);
        }
    }

    private static void retireSquad(ServerLevel level, long subKey, PatrolSquad squad, String reason) {
        if (squad == null) return;
        squad.markRetired();
        SQUAD_BY_ID.remove(squad.getSquadId(), squad);
        List<PatrolSquad> squads = ACTIVE_PATROLS.get(subKey);
        if (squads != null) {
            squads.remove(squad);
        }
        removeSquadMembersFromLookup(squad);
        boolean forceRefund = "stuck-timeout".equals(reason);
        if (level != null
                && (forceRefund || !squad.wasEngagedInCombat())
                && level.getDifficulty() != Difficulty.PEACEFUL
                && squad.claimCooldownRefund()) {
            LAST_SPAWN_TIME.remove(subKey);
            Warfront.LOGGER.debug("[PATROL] Squad {} retired ({}) in Subregion ({}, {} - {}, {}). Cooldown refunded.",
                    squad.getSquadId(), reason, squad.getRegionX(), squad.getRegionZ(), squad.getSubX(), squad.getSubZ());
        }
    }

    public static void onLivingChangeTarget(LivingChangeTargetEvent event) {
        LivingEntity entity = event.getEntity();
        LivingEntity newTarget = event.getNewAboutToBeSetTarget();
        if (entity == null || newTarget == null || entity.level().isClientSide()) {
            return;
        }
        PatrolSquad squad = MOB_TO_SQUAD.get(entity.getUUID());
        if (squad != null && squad.shouldSuppressTargetAcquisition(entity.level(), entity, newTarget)) {
            event.setNewAboutToBeSetTarget(null);
            event.setCanceled(true);
        }
    }

    public static void onRegionCaptured(ServerLevel level, int rx, int rz) {
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                onSubregionCaptured(level, rx, rz, sx, sz);
            }
        }
        RegionScoutManager.retireRegionScout(rx, rz);
    }

    public static void onMobDespawn(MobDespawnEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        Mob mob = event.getEntity();
        CompoundTag data = mob.getPersistentData();
        boolean isManaged = !data.getBoolean("isAttackRoamer")
                && !mob.getTags().contains("warfront_attack_roamer")
                && !data.getBoolean("isHQSquadMob")
                && !mob.getTags().contains("warfront_hq_patrol")
                && (data.getBoolean("isPatrolMob")
                    || data.getBoolean("isScoutMob")
                    || (data.getBoolean("warfront_roaming")
                        && !data.getBoolean("warfront_garrison")
                        && !data.getBoolean("isMissionMob")));
        if (!isManaged) {
            return;
        }
        ManagedSquadLifecycle.denyDespawnWithinRadius(event, level, mob, true);
    }

    public static void onEntityLeaveLevel(EntityLeaveLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        if (!(event.getEntity() instanceof Mob mob)) {
            return;
        }
        if (!ManagedSquadLifecycle.shouldDestroyRemoval(mob)) {
            return;
        }

        UUID mobId = mob.getUUID();
        RoamingEntityTracker.unregister(mobId);

        boolean killed = (mob.getRemovalReason() == Entity.RemovalReason.KILLED) || !mob.isAlive();
        PatrolSquad squad = MOB_TO_SQUAD.remove(mobId);
        if (squad != null) {
            boolean emptied = squad.onMemberPermanentlyRemoved(mobId, killed);
            if (emptied) {
                long subKey = makeSubKey(squad.getRegionX(), squad.getRegionZ(), squad.getSubX(), squad.getSubZ());
                retireSquad(level, subKey, squad, killed ? "casualties" : "despawned/discarded");
            }
        }

        RegionScoutManager.onScoutDestroyed(mobId);
    }

    public static void attachOrRehydratePatrolGoals(Mob mob, PatrolSquad squad, int offsetX, int offsetZ) {
        PatrolNavigationHelper.ensurePatrolFollowRange(mob);
        ManagedSquadLifecycle.stripRandomStrollGoals(mob);

        boolean hasPatrolGoal = mob.goalSelector.getAvailableGoals().stream()
                .anyMatch(g -> g.getGoal() instanceof SubregionPatrolGoal);
        if (!hasPatrolGoal) {
            mob.goalSelector.addGoal(2, new SubregionPatrolGoal(mob, squad, offsetX, offsetZ));
        }

        if (mob instanceof PathfinderMob pfm) {
            boolean hasHurtBy = mob.targetSelector.getAvailableGoals().stream()
                    .anyMatch(g -> g.getGoal() instanceof HurtByTargetGoal);
            if (!hasHurtBy) {
                mob.targetSelector.addGoal(1, new HurtByTargetGoal(pfm, Raider.class));
            }
        }

        boolean hasPlayerTarget = mob.targetSelector.getAvailableGoals().stream()
                .anyMatch(g -> g.getGoal() instanceof NearestAttackableTargetGoal<?>);
        if (!hasPlayerTarget) {
            mob.targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(mob, Player.class, true));
        }
    }

    public static boolean isActiveHuntSquadMob(UUID mobUuid) {
        if (mobUuid == null) {
            return false;
        }
        PatrolSquad squad = MOB_TO_SQUAD.get(mobUuid);
        if (squad == null || squad.isRetired()) {
            return false;
        }
        if (squad.isHuntModeActive()) {
            return true;
        }
        ActiveSubRegionProgress progress = ActiveCampaignMissionManager.getActiveProgress(
                squad.getRegionX(), squad.getRegionZ(), squad.getSubX(), squad.getSubZ());
        return progress != null && !progress.isCompleted() && progress.missionType().isEliminateHostiles();
    }

    public static boolean onManagedMobJoin(Mob mob, ServerLevel level) {
        CompoundTag data = mob.getPersistentData();
        if (data.getBoolean("warfront_garrison")
                || data.getBoolean("isMissionMob")
                || data.getBoolean("isAttackRoamer")
                || mob.getTags().contains("warfront_attack_roamer")
                || data.getBoolean("isHQSquadMob")
                || mob.getTags().contains("warfront_hq_patrol")) {
            return false;
        }

        boolean isPatrol = data.getBoolean("isPatrolMob") || mob.getTags().contains("warfront_patrol");
        boolean isScout = data.getBoolean("isScoutMob") || mob.getTags().contains("warfront_scout");
        boolean isRoaming = data.getBoolean("warfront_roaming") || mob.getTags().contains("warfront_roaming");
        if (!isPatrol && !isScout && !isRoaming) {
            return false;
        }

        if (!ManagedSquadLifecycle.isSessionMobEligible(mob, level, SESSION_ID)) {
            return true;
        }

        if (isPatrol) {
            if (!data.hasUUID("squadId")
                    || !data.contains("patrolOffsetX")
                    || !data.contains("patrolOffsetZ")) {
                return true;
            }
            UUID squadId = data.getUUID("squadId");
            PatrolSquad squad = SQUAD_BY_ID.get(squadId);
            if (squad == null || squad.isRetired() || !squad.containsMember(mob.getUUID())) {
                return true;
            }
            int offsetX = data.getInt("patrolOffsetX");
            int offsetZ = data.getInt("patrolOffsetZ");
            attachOrRehydratePatrolGoals(mob, squad, offsetX, offsetZ);
            MOB_TO_SQUAD.put(mob.getUUID(), squad);
            squad.onMemberLoaded();
            Faction faction = Faction.byId(data.getInt("faction"));
            RoamingEntityTracker.registerWandering(mob, squad.getRegionX(), squad.getRegionZ(), squad.getSubX(), squad.getSubZ(), faction);
            return false;
        }

        if (isScout) {
            return RegionScoutManager.shouldRejectRejoiningScout(mob, data);
        }

        int rx = data.getInt("originRegionX");
        int rz = data.getInt("originRegionZ");
        int sx = data.getInt("originSubX");
        int sz = data.getInt("originSubZ");
        Faction faction = Faction.byId(data.getInt("faction"));
        RoamingEntityTracker.registerWandering(mob, rx, rz, sx, sz, faction);
        return false;
    }

    public static void notifySquadDistanceDespawned(ServerLevel level, UUID mobUuid, UUID squadId, int rx, int rz, int sx, int sz) {
        long subKey = makeSubKey(rx, rz, sx, sz);
        PatrolSquad squad = SQUAD_BY_ID.get(squadId);
        if (squad != null && mobUuid != null) {
            MOB_TO_SQUAD.remove(mobUuid, squad);
            if (squad.onMemberPermanentlyRemoved(mobUuid, false)) {
                retireSquad(level, subKey, squad, "distance-despawned");
            }
        }
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        ServerLevel level = event.getServer().overworld();
        if (level == null) return;

        if (level.getDifficulty() == Difficulty.PEACEFUL) {
            if (!ACTIVE_PATROLS.isEmpty()) ACTIVE_PATROLS.clear();
            if (!SQUAD_BY_ID.isEmpty()) SQUAD_BY_ID.clear();
            if (!MOB_TO_SQUAD.isEmpty()) MOB_TO_SQUAD.clear();
            RegionScoutManager.clearOnPeaceful();
            if (!TERMINAL_PATROL_MOBS.isEmpty()) TERMINAL_PATROL_MOBS.clear();
            return;
        }

        long gameTime = level.getGameTime();
        List<ServerPlayer> players = level.players();
        if (players.isEmpty()) return;

        if (!TERMINAL_PATROL_MOBS.isEmpty() && (gameTime - lastTerminalDespawnTick >= TERMINAL_DESPAWN_INTERVAL_TICKS)) {
            lastTerminalDespawnTick = gameTime;
            while (!TERMINAL_PATROL_MOBS.isEmpty()) {
                UUID mobId = TERMINAL_PATROL_MOBS.remove(0);
                Entity e = level.getEntity(mobId);
                if (!(e instanceof Mob mob) || !mob.isAlive()) {
                    continue;
                }

                double minDistSq = Double.MAX_VALUE;
                for (ServerPlayer player : players) {
                    double dSq = mob.distanceToSqr(player);
                    if (dSq < minDistSq) {
                        minDistSq = dSq;
                    }
                }

                if (minDistSq > TERMINAL_DESPAWN_RADIUS_SQ) {
                    mob.discard();
                    continue;
                } else {
                    level.sendParticles(
                            ParticleTypes.POOF,
                            mob.getX(),
                            mob.getY() + Math.max(0.5D, mob.getBbHeight() / 2.0D),
                            mob.getZ(),
                            12,
                            0.35D, 0.45D, 0.35D, 0.05D
                    );
                    level.playSound(
                            null,
                            mob.blockPosition(),
                            SoundEvents.CHICKEN_EGG,
                            SoundSource.HOSTILE,
                            0.8F,
                            1.2F
                    );
                    mob.discard();
                    break;
                }
            }
        }

        RegionScoutManager.processPendingReinforcements(level, gameTime);

        if (gameTime % EVAL_INTERVAL_TICKS != 0) return;

        RegionData regions = RegionData.get(level);

        for (Map.Entry<Long, List<PatrolSquad>> entry : ACTIVE_PATROLS.entrySet()) {
            long subKey = entry.getKey();
            List<PatrolSquad> squads = entry.getValue();
            for (PatrolSquad squad : new ArrayList<>(squads)) {
                if (squad.evaluateLifecycle(level, gameTime)) {
                    retireSquad(level, subKey, squad,
                            squad.getUnloadedSinceGameTime() >= 0L ? "unloaded-expired" : "empty");
                    continue;
                }
                double refX = !Double.isNaN(squad.getCentroidX()) ? squad.getCentroidX() : squad.getHomeCenterX();
                double refZ = !Double.isNaN(squad.getCentroidZ()) ? squad.getCentroidZ() : squad.getHomeCenterZ();
                updateEliminateHostilesHuntTarget(level, squad, refX, refZ);
                if (squad.tickStuckReachTimer(level, gameTime)) {
                    squad.discardMembers(level);
                    retireSquad(level, subKey, squad, "stuck-timeout");
                    continue;
                }
                squad.refreshCohesionState(level, gameTime);
                squad.enforceChaseLeash(level, gameTime);
                squad.tickHoldTimer(level);
                squad.syncSquadTarget(level);
            }
        }

        Map<Long, int[]> nearbySubRegions = new ConcurrentHashMap<>();
        for (ServerPlayer player : players) {
            int px = player.getBlockX();
            int pz = player.getBlockZ();

            int minX = px - PLAYER_SCAN_RADIUS_BLOCKS;
            int maxX = px + PLAYER_SCAN_RADIUS_BLOCKS;
            int minZ = pz - PLAYER_SCAN_RADIUS_BLOCKS;
            int maxZ = pz + PLAYER_SCAN_RADIUS_BLOCKS;

            int minChunkX = Math.floorDiv(minX, 16);
            int maxChunkX = Math.floorDiv(maxX, 16);
            int minChunkZ = Math.floorDiv(minZ, 16);
            int maxChunkZ = Math.floorDiv(maxZ, 16);

            for (int cx = minChunkX; cx <= maxChunkX; cx += 4) {
                for (int cz = minChunkZ; cz <= maxChunkZ; cz += 4) {
                    int rx = Math.floorDiv(cx, 8);
                    int rz = Math.floorDiv(cz, 8);
                    int localCx = Math.floorMod(cx, 8);
                    int localCz = Math.floorMod(cz, 8);
                    int sx = localCx >= 4 ? 1 : 0;
                    int sz = localCz >= 4 ? 1 : 0;

                    long key = makeSubKey(rx, rz, sx, sz);
                    nearbySubRegions.putIfAbsent(key, new int[]{rx, rz, sx, sz});
                }
            }
        }

        for (int[] sub : nearbySubRegions.values()) {
            int rx = sub[0];
            int rz = sub[1];
            int sx = sub[2];
            int sz = sub[3];

            long subKey = makeSubKey(rx, rz, sx, sz);
            if (RegionScoutManager.isNaturalSpawnSuppressed(subKey, gameTime)) {
                continue;
            }

            RegionData.Region parentReg = regions.regionAt(rx, rz);
            if (parentReg.baseTier() == BaseTier.BASE_TIER_2 || parentReg.baseTier() == BaseTier.BASE_TIER_3) {
                int occupiedMask = MissionProfile.getOccupiedBaseSubRegionsMask(
                        rx, rz, parentReg.baseTier(), parentReg.baseAnchor());
                int subBit = (sz & 1) * 2 + (sx & 1);
                if (parentReg.baseAnchor() == null || (occupiedMask & (1 << subBit)) != 0) {
                    continue;
                }
            }

            RegionData.SubRegionState state = regions.subRegionAt(rx, rz, sx, sz);
            ActiveSubRegionProgress progress =
                    ActiveCampaignMissionManager.getActiveProgress(rx, rz, sx, sz);

            int maxSquads;
            long cooldownTicks;
            Faction targetFaction;

            if (progress != null && !progress.isCompleted()) {
                targetFaction = progress.targetFaction();
                if (!targetFaction.isAI()) {
                    continue;
                }
                if (!ActiveCampaignMissionManager.isAttackingPlayerPresentInRegion(level, rx, rz)) {
                    continue;
                }
                if (progress.missionType() == MissionType.WARHORN_TOWER
                        || progress.missionType().isDefense()) {
                    continue;
                }
                if (progress.missionType() == MissionType.ELIMINATE_HOSTILES_EASY) {
                    maxSquads = 3;
                    cooldownTicks = 30L * 20L;
                } else if (progress.missionType() == MissionType.ELIMINATE_HOSTILES_HARD) {
                    maxSquads = 3;
                    cooldownTicks = 20L * 20L;
                } else if (progress.missionType() == MissionType.MOUNTAIN_BEACON_BASTION
                        && progress.secondaryCurrentProgress() < Math.max(1, progress.secondaryTargetProgress())) {
                    maxSquads = 2;
                    cooldownTicks = 60L * 20L;
                } else {
                    maxSquads = 2;
                    cooldownTicks = 90L * 20L;
                }
            } else {
                Faction owner = state.owner();
                if (!owner.isAI() || state.underSiege()) {
                    continue;
                }
                targetFaction = owner;
                maxSquads = MAX_SQUADS_PER_SUBREGION;
                cooldownTicks = SPAWN_COOLDOWN_TICKS;
            }

            cooldownTicks = com.warfront.region.WarfrontDifficultyHelper.scalePatrolCooldownTicks(level, cooldownTicks);

            List<PatrolSquad> squads = ACTIVE_PATROLS.computeIfAbsent(subKey, k -> new CopyOnWriteArrayList<>());

            if (squads.size() < maxSquads) {
                Long lastSpawn = LAST_SPAWN_TIME.get(subKey);
                if (lastSpawn == null || (gameTime - lastSpawn) >= cooldownTicks) {
                    PatrolSquad spawned = spawnPatrolSquad(level, regions, rx, rz, sx, sz, targetFaction);
                    if (spawned != null) {
                        LAST_SPAWN_TIME.put(subKey, gameTime);
                        Warfront.LOGGER.info("[PATROL] Spawned squad {} in Subregion ({}, {} - {}, {}). Active squads: {}/{}",
                                spawned.getSquadId(), rx, rz, sx, sz, squads.size(), maxSquads);
                    } else {
                        LAST_SPAWN_TIME.put(subKey, gameTime - cooldownTicks + 200L);
                    }
                }
            }
        }

        RegionScoutManager.tickActiveScoutsAndSpawns(level, regions, gameTime, nearbySubRegions);
    }

    /**
     * Generates a fresh roamer/patrol squad roster adhering to unified resistance-tier sizing,
     * terrain doctrine weights, role caps, and Rifleman/Legionnaire quadratic upgrades.
     * Returned mobs are positioned &amp; finalized cleanly without being added to the level yet.
     */
    public static List<Mob> generateRoamerSquadMobs(
            ServerLevel level,
            RegionData regions,
            int rx, int rz,
            int sx, int sz,
            Faction faction,
            BlockPos spawnOrigin,
            int scatterRadius) {

        if (level == null || spawnOrigin == null || level.getDifficulty() == Difficulty.PEACEFUL) {
            return List.of();
        }

        float resistance = (regions != null) ? regions.calculateEffectiveResistance(rx, rz) : 0.0F;
        EnemyResistanceTier tier = EnemyResistanceTier.fromResistance(resistance);

        // Size matches resistance tier scaled by Warfront difficulty modifier
        int rawSize = tier.minSpawn() + level.getRandom().nextInt(Math.max(1, tier.maxSpawn() - tier.minSpawn() + 1));
        int squadSize = com.warfront.region.WarfrontDifficultyHelper.scaleSquadSize(level, rawSize);

        com.warfront.region.terrain.TerrainClassifier.SubRegionTerrainData subTerrain =
                com.warfront.region.terrain.TerrainClassifier.getSubRegionTerrain(level, rx, rz, sx, sz);
        int elevation = com.warfront.region.terrain.BiomeElevation.getSubRegionElevation(level, rx, rz, sx, sz);

        List<Object> rolePool = TerrainSpawnDoctrine.buildPatrolRolePool(
                faction, tier, subTerrain.primary(), subTerrain.secondary(), elevation);
        if (rolePool.isEmpty()) {
            rolePool = buildPatrolRolePool(faction, tier);
        }
        if (rolePool.isEmpty()) {
            return List.of();
        }

        List<Mob> spawnedMobs = new ArrayList<>(squadSize);
        SquadUpgradeTracker upgradeTracker = SquadUpgradeTracker.forSquadSize(squadSize);
        boolean hasCommander = false;
        int eliteCount = 0;
        int rangedCount = 0;
        final int maxElites = 2;
        final int maxRanged = Math.max(1, (int) Math.ceil(squadSize * 0.55));

        for (int i = 0; i < squadSize; i++) {
            Object role = null;

            // In HIGH / EXTREME tiers, squad leader has 65% chance to be a Commander
            if (i == 0 && (tier == EnemyResistanceTier.HIGH || tier == EnemyResistanceTier.EXTREME)) {
                if (level.getRandom().nextFloat() < 0.65F) {
                    role = PillagerEnemyRole.COMMANDER;
                    hasCommander = true;
                }
            }

            if (role == null) {
                role = rolePool.get(level.getRandom().nextInt(rolePool.size()));
                if (role == PillagerEnemyRole.COMMANDER) {
                    if (hasCommander) {
                        role = PillagerEnemyRole.FIGHTER;
                    } else {
                        hasCommander = true;
                    }
                }
            }

            // Cap Armored Elites to max 2 per squad
            if (role == PillagerEnemyRole.ARMORED_ELITE) {
                if (eliteCount >= maxElites) {
                    role = PillagerEnemyRole.FIGHTER;
                } else {
                    eliteCount++;
                }
            }

            // Cap Ranged units to preserve melee infantry core
            if (role == PillagerEnemyRole.RANGED) {
                if (rangedCount >= maxRanged) {
                    role = PillagerEnemyRole.FIGHTER;
                } else {
                    rangedCount++;
                }
            }

            // EXCLUSION: Never spawn scouts in patrol squads
            if (role == PillagerEnemyRole.SCOUT) {
                role = PillagerEnemyRole.FIGHTER;
            }

            int spawnX = spawnOrigin.getX();
            int spawnZ = spawnOrigin.getZ();
            int spawnY = Integer.MIN_VALUE;
            if (scatterRadius > 0) {
                for (int attempt = 0; attempt < 8; attempt++) {
                    int candidateX = spawnOrigin.getX() + level.getRandom().nextInt(2 * scatterRadius + 1) - scatterRadius;
                    int candidateZ = spawnOrigin.getZ() + level.getRandom().nextInt(2 * scatterRadius + 1) - scatterRadius;
                    int candidateY = EnemyEncounterSpawner.findDryLandSurfaceY(level, candidateX, candidateZ);
                    if (candidateY != Integer.MIN_VALUE) {
                        spawnX = candidateX;
                        spawnZ = candidateZ;
                        spawnY = candidateY;
                        break;
                    }
                }
            }
            if (spawnY == Integer.MIN_VALUE) {
                spawnY = EnemyEncounterSpawner.findDryLandSurfaceY(level, spawnX, spawnZ);
            }
            if (spawnY == Integer.MIN_VALUE) {
                spawnY = spawnOrigin.getY();
            }

            Entity entity = resolveEntity(faction, role, level, resistance, upgradeTracker);
            if (!(entity instanceof Mob mob)) continue;

            mob.moveTo(spawnX + 0.5D, spawnY, spawnZ + 0.5D, level.getRandom().nextFloat() * 360.0F, 0.0F);
            net.neoforged.neoforge.event.EventHooks.finalizeMobSpawn(
                    mob, level, level.getCurrentDifficultyAt(new BlockPos(spawnX, spawnY, spawnZ)), MobSpawnType.EVENT, null);
            spawnedMobs.add(mob);
        }

        return spawnedMobs;
    }

    private static PatrolSquad spawnPatrolSquad(
            ServerLevel level,
            RegionData regions,
            int rx, int rz,
            int sx, int sz,
            Faction faction) {

        if (level.getDifficulty() == Difficulty.PEACEFUL) {
            return null;
        }

        BlockPos spawnBorder = PatrolNavigationHelper.pickRandomBorderPoint(level, rx, rz, sx, sz);
        if (spawnBorder == null) return null;

        BlockPos destBorder = PatrolNavigationHelper.pickNextBorderWaypoint(level, rx, rz, sx, sz, spawnBorder);
        if (destBorder == null) {
            destBorder = spawnBorder;
        }

        List<Mob> squadMobs = generateRoamerSquadMobs(level, regions, rx, rz, sx, sz, faction, spawnBorder, 3);
        if (squadMobs.isEmpty()) {
            return null;
        }

        long subKey = makeSubKey(rx, rz, sx, sz);
        BlockPos occupationHub = OCCUPATION_HUBS.get(subKey);
        BlockPos initialWaypoint = occupationHub != null ? occupationHub : destBorder;
        UUID squadId = UUID.randomUUID();
        PatrolSquad squad = new PatrolSquad(squadId, rx, rz, sx, sz, initialWaypoint);
        if (occupationHub != null) {
            squad.setOccupationHub(level, occupationHub);
        }
        squad.resetWaypointReachTimer(spawnBorder);
        // Pre-register squad BEFORE addFreshEntity so synchronous EntityJoinLevelEvent sees an active record
        ACTIVE_PATROLS.computeIfAbsent(subKey, k -> new CopyOnWriteArrayList<>()).add(squad);
        SQUAD_BY_ID.put(squadId, squad);

        for (int i = 0; i < squadMobs.size(); i++) {
            Mob mob = squadMobs.get(i);
            int[] offset = SQUAD_SPREAD_OFFSETS[i % SQUAD_SPREAD_OFFSETS.length];
            attachOrRehydratePatrolGoals(mob, squad, offset[0], offset[1]);

            // Populate identity tags, NBT, and squad membership BEFORE addFreshEntity fires EntityJoinLevelEvent
            mob.addTag("warfront_patrol");
            mob.addTag("warfront_squad_" + squadId);
            CompoundTag data = mob.getPersistentData();
            data.putBoolean("warfront_roaming", true);
            data.putBoolean("isMissionMob", false);
            data.putBoolean("isPatrolMob", true);
            data.putUUID("squadId", squadId);
            data.putUUID("warfrontSession", SESSION_ID);
            data.putInt("patrolOffsetX", offset[0]);
            data.putInt("patrolOffsetZ", offset[1]);
            data.putInt("faction", faction.id());
            data.putInt("originRegionX", rx);
            data.putInt("originRegionZ", rz);
            data.putInt("originSubX", sx);
            data.putInt("originSubZ", sz);

            squad.addMember(mob.getUUID());
            if (level.addFreshEntity(mob)) {
                RoamingEntityTracker.registerWandering(mob, rx, rz, sx, sz, faction);
            } else {
                squad.removeMember(mob.getUUID());
            }
        }

        if (squad.countLiving(level) <= 0) {
            squad.markRetired();
            SQUAD_BY_ID.remove(squadId, squad);
            List<PatrolSquad> subSquads = ACTIVE_PATROLS.get(subKey);
            if (subSquads != null) {
                subSquads.remove(squad);
            }
            return null;
        }
        updateEliminateHostilesHuntTarget(level, squad, spawnBorder.getX() + 0.5D, spawnBorder.getZ() + 0.5D);
        return squad;
    }

    private static void updateEliminateHostilesHuntTarget(
            ServerLevel level,
            PatrolSquad squad,
            double refX,
            double refZ
    ) {
        if (level == null || squad == null) {
            return;
        }
        ActiveSubRegionProgress progress = ActiveCampaignMissionManager.getActiveProgress(
                squad.getRegionX(), squad.getRegionZ(), squad.getSubX(), squad.getSubZ());
        if (progress == null || progress.isCompleted() || !progress.missionType().isEliminateHostiles()) {
            squad.clearHuntMode();
            return;
        }

        ServerPlayer closest = CampaignPresenceTracker.getClosestAttackingPlayerForSubregion(
                level, squad.getRegionX(), squad.getRegionZ(), squad.getSubX(), squad.getSubZ(), refX, refZ);
        if (closest == null) {
            squad.clearHuntMode();
            return;
        }

        int subMinX = squad.getRegionX() * RegionData.REGION_SIZE_BLOCKS + squad.getSubX() * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMaxX = subMinX + SubRegionPos.SUBREGION_SIZE_BLOCKS - 1;
        int subMinZ = squad.getRegionZ() * RegionData.REGION_SIZE_BLOCKS + squad.getSubZ() * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMaxZ = subMinZ + SubRegionPos.SUBREGION_SIZE_BLOCKS - 1;

        int targetX = Math.clamp(closest.getBlockX(), subMinX + 2, subMaxX - 2);
        int targetZ = Math.clamp(closest.getBlockZ(), subMinZ + 2, subMaxZ - 2);
        squad.updatePlayerHuntWaypoint(level, new BlockPos(targetX, closest.getBlockY(), targetZ));
    }

    /**
     * Builds role pool excluding SCOUT and base-defense roles.
     */
    private static List<Object> buildPatrolRolePool(Faction faction, EnemyResistanceTier tier) {
        List<Object> pool = new ArrayList<>();
        if (faction == Faction.PILLAGER_CONQUERORS) {
            for (PillagerEnemyRole role : PillagerEnemyRole.values()) {
                // EXCLUSION: Explicitly exclude SCOUT and base-defense roles (CANNONEER, RAPIDBOW, IRONCLAD)
                if (role == PillagerEnemyRole.SCOUT || role.isBaseDefenseOnly()) {
                    continue;
                }
                if (role.isAvailableForRoaming(tier)) {
                    for (int w = 0; w < role.weight(); w++) {
                        pool.add(role);
                    }
                }
            }
        } else if (faction == Faction.UNDEAD_HORDE) {
            for (UndeadEnemyRole role : UndeadEnemyRole.values()) {
                if (role.isAvailableAt(tier)) {
                    for (int w = 0; w < role.weight(); w++) {
                        pool.add(role);
                    }
                }
            }
        }
        return pool;
    }

    private static Entity resolveEntity(Faction faction, Object role, ServerLevel level, float resistance, SquadUpgradeTracker tracker) {
        if (faction == Faction.PILLAGER_CONQUERORS && role instanceof PillagerEnemyRole pr) {
            return EnemyEntityResolver.resolvePillagerRole(pr, level, resistance, tracker);
        }
        if (faction == Faction.UNDEAD_HORDE && role instanceof UndeadEnemyRole zr) {
            return EnemyEntityResolver.resolveUndeadRole(zr, level);
        }
        return null;
    }

    private static Entity resolveEntity(Faction faction, Object role, ServerLevel level, float resistance) {
        return resolveEntity(faction, role, level, resistance, null);
    }

    /**
     * Directs an entire patrol squad to track and converge directly upon the player's position.
     */
    public static void dispatchSquadHoming(ServerLevel level, PatrolSquad squad, Player player) {
        if (squad == null || player == null || !player.isAlive()) return;
        squad.enableHoming(player.getUUID());
        squad.alertSquadToTarget(level, player);
        for (Mob mob : squad.getLivingMembers(level)) {
            if (mob.getAttribute(Attributes.FOLLOW_RANGE) != null) {
                mob.getAttribute(Attributes.FOLLOW_RANGE).setBaseValue(64.0D);
            }
            mob.setTarget(player);
            mob.getNavigation().moveTo(player, 1.25D);
        }
    }

    /**
     * Redirects active non-engaged patrol squads in a subregion toward a dynamic mission target
     * (optionally seeding 1 patrol squad immediately if none are currently active).
     */
    public static void redirectSubregionSquadsToTarget(
            ServerLevel level,
            int rx, int rz,
            int sx, int sz,
            BlockPos targetPos,
            boolean ensureAtLeastOneSquad
    ) {
        if (level == null || targetPos == null) {
            return;
        }
        long subKey = makeSubKey(rx, rz, sx, sz);
        List<PatrolSquad> subSquads = getMutableSquadsForSubregion(level, subKey);

        if (ensureAtLeastOneSquad && subSquads.isEmpty() && level.getDifficulty() != Difficulty.PEACEFUL) {
            RegionData regions = RegionData.get(level);
            PatrolSquad spawned = spawnPatrolSquad(level, regions, rx, rz, sx, sz, Faction.PILLAGER_CONQUERORS);
            if (spawned != null) {
                LAST_SPAWN_TIME.put(subKey, level.getGameTime());
                subSquads = getMutableSquadsForSubregion(level, subKey);
            }
        }

        for (PatrolSquad squad : subSquads) {
            squad.redirectToWaypoint(level, targetPos);
        }
    }

    /**
     * Binds all ambient patrol squads in the subregion to an occupation loop alternating between
     * the mission structure hub and the subregion borders (middle -> border -> middle).
     */
    public static void configureSubregionOccupationLoop(
            ServerLevel level,
            int rx, int rz,
            int sx, int sz,
            BlockPos hubPos,
            boolean ensureAtLeastOneSquad
    ) {
        if (level == null || hubPos == null) {
            return;
        }
        long subKey = makeSubKey(rx, rz, sx, sz);
        BlockPos immutableHub = hubPos.immutable();
        OCCUPATION_HUBS.put(subKey, immutableHub);

        List<PatrolSquad> subSquads = getMutableSquadsForSubregion(level, subKey);
        if (ensureAtLeastOneSquad && subSquads.isEmpty() && level.getDifficulty() != Difficulty.PEACEFUL) {
            RegionData regions = RegionData.get(level);
            PatrolSquad spawned = spawnPatrolSquad(level, regions, rx, rz, sx, sz, Faction.PILLAGER_CONQUERORS);
            if (spawned != null) {
                LAST_SPAWN_TIME.put(subKey, level.getGameTime());
                subSquads = getMutableSquadsForSubregion(level, subKey);
            }
        }

        for (PatrolSquad squad : subSquads) {
            squad.setOccupationHub(level, immutableHub);
        }
    }

    /**
     * Clears any mission structure occupation hub so subregion patrols resume normal border routes.
     */
    public static void clearSubregionOccupationLoop(ServerLevel level, int rx, int rz, int sx, int sz) {
        long subKey = makeSubKey(rx, rz, sx, sz);
        OCCUPATION_HUBS.remove(subKey);
        List<PatrolSquad> subSquads = ACTIVE_PATROLS.get(subKey);
        if (subSquads != null) {
            for (PatrolSquad squad : subSquads) {
                squad.clearOccupationHub();
            }
        }
    }
}
