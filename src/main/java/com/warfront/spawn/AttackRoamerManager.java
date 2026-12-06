package com.warfront.spawn;

import com.warfront.Warfront;
import com.warfront.ai.goal.AdvanceToLocationGoal;
import com.warfront.ai.goal.HoldGroundGoal;
import com.warfront.ai.strategy.FrontlineShape;
import com.warfront.entity.AlliedFactionHelper;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent;
import net.neoforged.neoforge.event.entity.living.MobDespawnEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages Attack Roamer squads for active Pillager siege campaigns.
 *
 * Directs squads to spawn at random points along attacking borders and advance in formation
 * toward the closest point on the dynamically calculated frontline shape, spreading out to hold an 8x8 area.
 *
 * Features:
 *   - Continuous timer-based squad spawning (every 12 seconds) up to a concurrent squad cap of 6.
 *   - Each spawn adds 1 squad to the active total.
 *   - When >= 75% of a squad is eliminated (<= 25% alive), the squad is marked as wiped and removed,
 *     deducting 1 from the active total to open capacity for future wave spawns.
 *   - On defense conclusion (siege expired, defended, or conquered), all leftover squad mobs enter a terminal
 *     dispersal state (distant mobs > 64 blocks despawn immediately; nearby mobs <= 64 blocks disperse one-by-one with POOF particles).
 */
public final class AttackRoamerManager {

    /** How often (in server ticks) squad lifecycle evaluation runs (30 ticks = 1.5s). */
    private static final int EVAL_INTERVAL_TICKS = 30;

    /** Interval in ticks between squad spawns during an active siege (240 ticks = 12.0s). */
    public static final long SQUAD_SPAWN_INTERVAL_TICKS = 240L;

    /** Maximum concurrent active squads allowed in a single besieged region. */
    public static final int MAX_CONCURRENT_SQUADS = 6;

    /** Distance threshold in blocks beyond which terminal squad mobs despawn immediately. */
    public static final double TERMINAL_DESPAWN_RADIUS_SQ = 64.0D * 64.0D;

    /** Holding box half-extent around selected frontline goal spot (8x8 holding area). */
    private static final double GOAL_BOX_HALF_EXTENT = 4.0D;

    /** Minimum horizontal separation between concurrent active squad frontline goals in the same region. */
    public static final double MIN_GOAL_SEPARATION_BLOCKS = 24.0D;
    private static final double MIN_GOAL_SEPARATION_SQ = MIN_GOAL_SEPARATION_BLOCKS * MIN_GOAL_SEPARATION_BLOCKS;

    private static volatile UUID SESSION_ID = UUID.randomUUID();

    public static UUID getSessionId() {
        return SESSION_ID;
    }

    public static final class ActiveSquad {
        private final UUID squadId;
        private int initialSize;
        private final List<UUID> memberUuids;
        private final long spawnGameTime;
        private final int goalX;
        private final int goalZ;
        private long lastDirectCombatGameTime = 0L;
        private long leashDisengagedUntilGameTime = 0L;
        private boolean wasTargetingLastCheck = false;
        private volatile boolean retired = false;

        public ActiveSquad(UUID squadId, int initialSize, List<UUID> memberUuids, long spawnGameTime, int goalX, int goalZ) {
            this.squadId = squadId;
            this.initialSize = initialSize;
            this.memberUuids = new CopyOnWriteArrayList<>(memberUuids);
            this.spawnGameTime = spawnGameTime;
            this.goalX = goalX;
            this.goalZ = goalZ;
        }

        public UUID squadId() { return squadId; }
        public int initialSize() { return initialSize; }
        public void setInitialSize(int initialSize) { this.initialSize = initialSize; }
        public List<UUID> memberUuids() { return memberUuids; }
        public int goalX() { return goalX; }
        public int goalZ() { return goalZ; }
        public long spawnGameTime() { return spawnGameTime; }
        public boolean isRetired() { return retired; }
        public void markRetired() { this.retired = true; }

        public boolean isWithinSoftLeash(LivingEntity target) {
            if (target == null) return true;
            return ManagedSquadLifecycle.isWithinBoxLeash(
                    target.getX(), target.getZ(),
                    goalX - GOAL_BOX_HALF_EXTENT, goalX + GOAL_BOX_HALF_EXTENT,
                    goalZ - GOAL_BOX_HALF_EXTENT, goalZ + GOAL_BOX_HALF_EXTENT,
                    ManagedSquadLifecycle.BORDER_SOFT_LEASH_BLOCKS);
        }

        public boolean isWithinHardLeash(LivingEntity target) {
            if (target == null) return true;
            return ManagedSquadLifecycle.isWithinBoxLeash(
                    target.getX(), target.getZ(),
                    goalX - GOAL_BOX_HALF_EXTENT, goalX + GOAL_BOX_HALF_EXTENT,
                    goalZ - GOAL_BOX_HALF_EXTENT, goalZ + GOAL_BOX_HALF_EXTENT,
                    ManagedSquadLifecycle.BORDER_HARD_LEASH_BLOCKS);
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

        public synchronized void enforceChaseLeash(ServerLevel level, long gameTime) {
            List<Mob> living = getLivingMobs(level);
            if (living.isEmpty()) {
                this.wasTargetingLastCheck = false;
                return;
            }

            LivingEntity activeTarget = null;
            for (Mob mob : living) {
                if ((mob.getLastHurtByMobTimestamp() > 0 && (mob.tickCount - mob.getLastHurtByMobTimestamp()) <= EVAL_INTERVAL_TICKS)
                        || (mob.getLastHurtMobTimestamp() > 0 && (mob.tickCount - mob.getLastHurtMobTimestamp()) <= EVAL_INTERVAL_TICKS)) {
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
                        && (gameTime - this.lastDirectCombatGameTime >= ManagedSquadLifecycle.LEASH_NO_COMBAT_DISENGAGE_TICKS))) {
                this.leashDisengagedUntilGameTime = gameTime + ManagedSquadLifecycle.LEASH_RETURN_COOLDOWN_TICKS;
                this.wasTargetingLastCheck = false;
                for (Mob mob : living) {
                    mob.setTarget(null);
                    mob.setLastHurtByMob(null);
                    mob.setAggressive(false);
                    mob.getNavigation().stop();
                }
                Warfront.LOGGER.debug("[ATTACK ROAMER] Squad {} exceeded goal-spot leash; returning to ({}, {}).", squadId, goalX, goalZ);
            }
        }

        public int countLiving(ServerLevel level) {
            int living = 0;
            for (UUID id : memberUuids) {
                Entity entity = level.getEntity(id);
                if (entity instanceof Mob mob && mob.isAlive()) {
                    living++;
                }
            }
            return living;
        }

        public boolean isWiped(ServerLevel level) {
            int living = countLiving(level);
            int threshold = Math.max(1, (int) Math.floor(initialSize * 0.25D));
            return living <= threshold;
        }

        public List<Mob> getLivingMobs(ServerLevel level) {
            List<Mob> living = new ArrayList<>();
            for (UUID id : memberUuids) {
                Entity entity = level.getEntity(id);
                if (entity instanceof Mob mob && mob.isAlive()) {
                    living.add(mob);
                }
            }
            return living;
        }
    }

    /** Active squads per siege region: RegionKey -> List of ActiveSquads */
    private static final Map<Long, List<ActiveSquad>> ACTIVE_SQUADS_BY_REGION = new ConcurrentHashMap<>();

    /** Fast lookup by squad ID */
    private static final Map<UUID, ActiveSquad> SQUAD_BY_ID = new ConcurrentHashMap<>();

    /** Reverse index from living Attack Roamer mob UUID to owning ActiveSquad */
    private static final Map<UUID, ActiveSquad> MOB_TO_SQUAD = new ConcurrentHashMap<>();

    /** Terminal squads from concluded sieges awaiting staggered dispersal: RegionKey -> List of ActiveSquads */
    private static final Map<Long, List<ActiveSquad>> TERMINAL_SQUADS_BY_REGION = new ConcurrentHashMap<>();

    /** Last spawn game time per siege region: RegionKey -> gameTime */
    private static final Map<Long, Long> LAST_SPAWN_TIME_BY_REGION = new ConcurrentHashMap<>();

    private AttackRoamerManager() {
    }

    public static void resetSessionState() {
        ACTIVE_SQUADS_BY_REGION.clear();
        SQUAD_BY_ID.clear();
        MOB_TO_SQUAD.clear();
        TERMINAL_SQUADS_BY_REGION.clear();
        LAST_SPAWN_TIME_BY_REGION.clear();
        lastTerminalDispersalTick = 0L;
        SESSION_ID = UUID.randomUUID();
    }

    public static void attachOrRehydrateGoals(Mob mob, int destX, int destZ) {
        ManagedSquadLifecycle.stripRandomStrollGoals(mob);

        boolean hasAdvance = mob.goalSelector.getAvailableGoals().stream()
                .anyMatch(g -> g.getGoal() instanceof AdvanceToLocationGoal);
        if (!hasAdvance) {
            mob.goalSelector.addGoal(2, new AdvanceToLocationGoal(mob, destX, destZ, 0.7D));
        }

        boolean hasHold = mob.goalSelector.getAvailableGoals().stream()
                .anyMatch(g -> g.getGoal() instanceof HoldGroundGoal);
        if (!hasHold) {
            mob.goalSelector.addGoal(3, new HoldGroundGoal(mob, destX, destZ));
        }

        boolean hasTarget = mob.targetSelector.getAvailableGoals().stream()
                .anyMatch(g -> g.getGoal() instanceof NearestAttackableTargetGoal<?>);
        if (!hasTarget) {
            mob.targetSelector.addGoal(1, new NearestAttackableTargetGoal<>(mob, Player.class, true));
        }
    }

    public static boolean onManagedMobJoin(Mob mob, ServerLevel level) {
        CompoundTag data = mob.getPersistentData();
        if (!data.getBoolean("isAttackRoamer") && !mob.getTags().contains("warfront_attack_roamer")) {
            return false;
        }
        if (!ManagedSquadLifecycle.isSessionMobEligible(mob, level, SESSION_ID) || !data.hasUUID("squadId")) {
            return true;
        }
        ActiveSquad squad = SQUAD_BY_ID.get(data.getUUID("squadId"));
        if (squad == null || squad.isRetired()) {
            return true;
        }
        int destX = data.getInt("destPosX");
        int destZ = data.getInt("destPosZ");
        attachOrRehydrateGoals(mob, destX, destZ);
        MOB_TO_SQUAD.put(mob.getUUID(), squad);
        return false;
    }

    public static void onLivingChangeTarget(LivingChangeTargetEvent event) {
        LivingEntity entity = event.getEntity();
        LivingEntity newTarget = event.getNewAboutToBeSetTarget();
        if (entity == null || newTarget == null || entity.level().isClientSide()) {
            return;
        }
        ActiveSquad squad = MOB_TO_SQUAD.get(entity.getUUID());
        if (squad != null && squad.shouldSuppressTargetAcquisition(entity.level(), entity, newTarget)) {
            event.setNewAboutToBeSetTarget(null);
            event.setCanceled(true);
        }
    }

    public static void onEntityLeaveLevel(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide() || !(event.getEntity() instanceof Mob mob)) return;
        if (!ManagedSquadLifecycle.shouldDestroyRemoval(mob)) return;
        MOB_TO_SQUAD.remove(mob.getUUID());
    }

    public static void onMobDespawn(MobDespawnEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        Mob mob = event.getEntity();
        if (!mob.getPersistentData().getBoolean("isAttackRoamer")) return;
        ManagedSquadLifecycle.denyDespawnWithinRadius(event, level, mob, false);
    }

    private static long lastTerminalDispersalTick = 0L;

    public static void onServerTick(ServerTickEvent.Post event) {
        ServerLevel level = event.getServer().overworld();
        if (level == null) {
            return;
        }

        if (level.getDifficulty() == Difficulty.PEACEFUL) {
            if (!ACTIVE_SQUADS_BY_REGION.isEmpty()) ACTIVE_SQUADS_BY_REGION.clear();
            if (!TERMINAL_SQUADS_BY_REGION.isEmpty()) TERMINAL_SQUADS_BY_REGION.clear();
            return;
        }

        long gameTime = level.getGameTime();
        if (gameTime % EVAL_INTERVAL_TICKS != 0) {
            return;
        }

        RegionData regions = RegionData.get(level);
        Map<Long, RegionData.SiegeCampaign> activeSieges = regions.getActiveSieges();

        List<ServerPlayer> players = level.players();

        // 1. Detect concluded sieges and transfer active squads to terminal dispersal
        Set<Long> concludedRegions = new HashSet<>();
        for (Long regionKey : ACTIVE_SQUADS_BY_REGION.keySet()) {
            if (!activeSieges.containsKey(regionKey)) {
                concludedRegions.add(regionKey);
            }
        }
        for (Long regionKey : concludedRegions) {
            List<ActiveSquad> squads = ACTIVE_SQUADS_BY_REGION.remove(regionKey);
            LAST_SPAWN_TIME_BY_REGION.remove(regionKey);
            if (squads != null && !squads.isEmpty()) {
                TERMINAL_SQUADS_BY_REGION.computeIfAbsent(regionKey, k -> new CopyOnWriteArrayList<>()).addAll(squads);
                Warfront.LOGGER.info("Siege concluded for region key {}. {} Attack Roamer squad(s) entered terminal dispersal.",
                        regionKey, squads.size());
            }
        }

        // 2. Process terminal dispersal for concluded sieges (2.5s per mob)
        if (!TERMINAL_SQUADS_BY_REGION.isEmpty() && !players.isEmpty() && (gameTime - lastTerminalDispersalTick >= 50L)) {
            lastTerminalDispersalTick = gameTime;
            List<Long> emptyTerminalRegions = new ArrayList<>();

            for (Map.Entry<Long, List<ActiveSquad>> entry : TERMINAL_SQUADS_BY_REGION.entrySet()) {
                Long regionKey = entry.getKey();
                List<ActiveSquad> terminalSquads = entry.getValue();

                List<Mob> allLivingMobs = new ArrayList<>();
                for (ActiveSquad squad : terminalSquads) {
                    allLivingMobs.addAll(squad.getLivingMobs(level));
                }

                if (allLivingMobs.isEmpty()) {
                    emptyTerminalRegions.add(regionKey);
                    continue;
                }

                List<Mob> nearbyLeftovers = new ArrayList<>();
                for (Mob mob : allLivingMobs) {
                    double minDistSq = getMinDistanceSqToPlayers(mob, players, level);
                    if (minDistSq > TERMINAL_DESPAWN_RADIUS_SQ) {
                        // Despawn distant leftover mob immediately
                        mob.discard();
                    } else {
                        nearbyLeftovers.add(mob);
                    }
                }

                // Staggered Dispersal: Disperse 1 nearby leftover mob per interval with POOF particles
                if (!nearbyLeftovers.isEmpty()) {
                    Mob chosenToDisperse = nearbyLeftovers.get(0);
                    level.sendParticles(
                            ParticleTypes.POOF,
                            chosenToDisperse.getX(),
                            chosenToDisperse.getY() + 1.0D,
                            chosenToDisperse.getZ(),
                            10,
                            0.3D, 0.5D, 0.3D, 0.05D
                    );
                    chosenToDisperse.discard();
                }
            }

            for (Long emptyKey : emptyTerminalRegions) {
                TERMINAL_SQUADS_BY_REGION.remove(emptyKey);
            }
        }

        if (activeSieges.isEmpty() || players.isEmpty()) {
            return;
        }

        // 3. Evaluate active Pillager sieges
        for (RegionData.SiegeCampaign campaign : activeSieges.values()) {
            if (campaign.attacker() != Faction.PILLAGER_CONQUERORS) {
                continue; // Exclusive to Pillagers (Zombies deferred)
            }

            int rx = campaign.targetRegionX();
            int rz = campaign.targetRegionZ();
            long regionKey = ChunkPos.asLong(rx, rz);

            // Verify a player is in or near the attacked region (within 2 regions = 256 blocks)
            if (!isPlayerNearRegion(rx, rz, players)) {
                continue;
            }

            List<ActiveSquad> squads = ACTIVE_SQUADS_BY_REGION.computeIfAbsent(regionKey, k -> new CopyOnWriteArrayList<>());

            // Clean up squads where >= 75% are killed (wiped trigger removes squad and deducts 1 from active count)
            List<ActiveSquad> wipedSquads = new ArrayList<>();
            for (ActiveSquad squad : squads) {
                if (squad.isWiped(level)) {
                    squad.markRetired();
                    SQUAD_BY_ID.remove(squad.squadId(), squad);
                    for (UUID id : squad.memberUuids()) {
                        MOB_TO_SQUAD.remove(id, squad);
                    }
                    wipedSquads.add(squad);
                } else {
                    squad.enforceChaseLeash(level, gameTime);
                }
            }
            int maxSquads = com.warfront.region.WarfrontDifficultyHelper.getRoamerMaxSquads(level, MAX_CONCURRENT_SQUADS);
            long spawnInterval = com.warfront.region.WarfrontDifficultyHelper.getRoamerSpawnIntervalTicks(level, SQUAD_SPAWN_INTERVAL_TICKS);

            if (!wipedSquads.isEmpty()) {
                squads.removeAll(wipedSquads);
                Warfront.LOGGER.debug("Region ({}, {}) eliminated {} Attack Roamer squad(s). Active squads now: {}/{}",
                        rx, rz, wipedSquads.size(), squads.size(), maxSquads);
            }

            // Pause new Attack Roamer squad spawns while any defense mission is active in this region,
            // leaving pre-existing Attack Roamer squads alive on the field.
            if (com.warfront.mission.ActiveCampaignMissionManager.getActiveSubRegionsMask(rx, rz) != 0) {
                continue;
            }

            // Check if we can spawn a new squad (below cap and timer ready)
            if (squads.size() < maxSquads) {
                Long lastSpawn = LAST_SPAWN_TIME_BY_REGION.get(regionKey);
                boolean timerReady = (lastSpawn == null) || ((gameTime - lastSpawn) >= spawnInterval);

                if (timerReady) {
                    ActiveSquad newSquad = spawnNewSquadForSiege(level, regions, rx, rz, campaign, squads);
                    if (newSquad != null) {
                        squads.add(newSquad);
                        LAST_SPAWN_TIME_BY_REGION.put(regionKey, gameTime);
                        Warfront.LOGGER.info("Attack Roamer squad spawned for Region ({}, {}). Active squads: {}/{}",
                                rx, rz, squads.size(), maxSquads);
                    }
                }
            }
        }
    }

    private static ActiveSquad spawnNewSquadForSiege(
            ServerLevel level,
            RegionData regions,
            int rx, int rz,
            RegionData.SiegeCampaign campaign,
            List<ActiveSquad> existingSquads) {

        FrontlineShape shape = new FrontlineShape(
                rx, rz, campaign.sources(),
                campaign.lostSubRegionsMask(), campaign.defendedSubRegionsMask());

        BlockPos borderSpawnPos = null;
        BlockPos destPos = null;
        double bestMinDistSq = -1.0D;

        for (int candidate = 0; candidate < 12; candidate++) {
            BlockPos candSpawn = shape.getRandomBorderSpawnPos(level, level.getRandom());
            if (candSpawn == null) {
                continue;
            }
            BlockPos candDest = shape.calculateFrontlineDestination(candSpawn.getX(), candSpawn.getZ(), level);

            double minDistSq = Double.MAX_VALUE;
            if (existingSquads != null) {
                for (ActiveSquad existing : existingSquads) {
                    if (existing == null || existing.isRetired()) {
                        continue;
                    }
                    double dx = candDest.getX() - existing.goalX();
                    double dz = candDest.getZ() - existing.goalZ();
                    double dSq = dx * dx + dz * dz;
                    if (dSq < minDistSq) {
                        minDistSq = dSq;
                    }
                }
            }

            if (minDistSq > bestMinDistSq) {
                bestMinDistSq = minDistSq;
                borderSpawnPos = candSpawn;
                destPos = candDest;
            }
            if (minDistSq >= MIN_GOAL_SEPARATION_SQ) {
                break;
            }
        }

        if (borderSpawnPos == null || destPos == null) {
            return null;
        }

        // Determine attacking source resistance from an external edge source if adjacent, otherwise max of campaign sources
        int minX = rx * RegionData.REGION_SIZE_BLOCKS;
        int maxX = minX + RegionData.REGION_SIZE_BLOCKS - 1;
        int minZ = rz * RegionData.REGION_SIZE_BLOCKS;
        int maxZ = minZ + RegionData.REGION_SIZE_BLOCKS - 1;

        int distNorth = Math.abs(borderSpawnPos.getZ() - minZ);
        int distSouth = Math.abs(borderSpawnPos.getZ() - maxZ);
        int distWest = Math.abs(borderSpawnPos.getX() - minX);
        int distEast = Math.abs(borderSpawnPos.getX() - maxX);

        int srcX = rx;
        int srcZ = rz;
        int minDist = Math.min(Math.min(distNorth, distSouth), Math.min(distWest, distEast));
        float attackerResistance = 0.0F;

        if (minDist <= 8) {
            if (minDist == distNorth) {
                srcZ = rz - 1;
            } else if (minDist == distSouth) {
                srcZ = rz + 1;
            } else if (minDist == distWest) {
                srcX = rx - 1;
            } else {
                srcX = rx + 1;
            }
            if (campaign.sources() != null) {
                for (RegionData.SourcePos declared : campaign.sources()) {
                    if (declared.x() == srcX && declared.z() == srcZ) {
                        attackerResistance = regions.calculateEffectiveResistance(srcX, srcZ);
                        break;
                    }
                }
            }
        }

        // Fallback: If spawn is from an internal lost-subregion breach or source has non-positive resistance, use max declared source resistance
        if (attackerResistance <= 0.0F && campaign.sources() != null && !campaign.sources().isEmpty()) {
            for (RegionData.SourcePos src : campaign.sources()) {
                float r = regions.calculateEffectiveResistance(src.x(), src.z());
                if (r > attackerResistance) {
                    attackerResistance = r;
                    srcX = src.x();
                    srcZ = src.z();
                }
            }
        }

        // Baseline fallback: Ensure at least LOW resistance (35.0F) so attack forces can field melee combatants
        if (attackerResistance <= 0.0F) {
            attackerResistance = 35.0F;
        }

        UUID newSquadId = UUID.randomUUID();
        ActiveSquad activeSquad = new ActiveSquad(
                newSquadId, 0, List.of(), level.getGameTime(), destPos.getX(), destPos.getZ());
        // Pre-register BEFORE addFreshEntity so synchronous EntityJoinLevelEvent sees an active squad
        SQUAD_BY_ID.put(newSquadId, activeSquad);

        List<Mob> spawned = EnemyEncounterSpawner.spawnPillagerAttackRoamerSquad(
                level,
                rx, rz,
                attackerResistance,
                borderSpawnPos.getX(), borderSpawnPos.getZ(),
                destPos.getX(), destPos.getZ(),
                newSquadId
        );

        if (spawned.isEmpty()) {
            activeSquad.markRetired();
            SQUAD_BY_ID.remove(newSquadId, activeSquad);
            return null;
        }

        EnemyResistanceTier tier = EnemyResistanceTier.fromResistance(attackerResistance);
        Warfront.LOGGER.info("[ATTACK ROAMER] Spawned squad {} (size {}) for Siege at Region ({}, {}) from Source Region ({}, {}) [Attacker Res: {} -> Tier: {}]",
                newSquadId, spawned.size(), rx, rz, srcX, srcZ, String.format("%.1f", attackerResistance), tier.name());

        activeSquad.setInitialSize(spawned.size());
        for (Mob mob : spawned) {
            activeSquad.memberUuids().add(mob.getUUID());
            MOB_TO_SQUAD.put(mob.getUUID(), activeSquad);
        }
        return activeSquad;
    }

    private static double getMinDistanceSqToPlayers(Mob mob, List<ServerPlayer> players, ServerLevel level) {
        double minDistSq = Double.MAX_VALUE;
        for (ServerPlayer player : players) {
            if (player.level() != level) continue;
            double dSq = mob.distanceToSqr(player);
            if (dSq < minDistSq) {
                minDistSq = dSq;
            }
        }
        return minDistSq;
    }

    private static boolean isPlayerNearRegion(int rx, int rz, List<ServerPlayer> players) {
        int regionMinX = rx * RegionData.REGION_SIZE_BLOCKS;
        int regionMaxX = regionMinX + RegionData.REGION_SIZE_BLOCKS;
        int regionMinZ = rz * RegionData.REGION_SIZE_BLOCKS;
        int regionMaxZ = regionMinZ + RegionData.REGION_SIZE_BLOCKS;

        for (ServerPlayer player : players) {
            int px = player.getBlockX();
            int pz = player.getBlockZ();
            int dx = Math.max(0, Math.max(regionMinX - px, px - regionMaxX));
            int dz = Math.max(0, Math.max(regionMinZ - pz, pz - regionMaxZ));
            if (Math.hypot(dx, dz) <= 256.0D) {
                return true;
            }
        }
        return false;
    }
}
