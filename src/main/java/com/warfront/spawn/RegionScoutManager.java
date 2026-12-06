package com.warfront.spawn;

import com.warfront.Warfront;
import com.warfront.ai.goal.PatrolNavigationHelper;
import com.warfront.entity.ModEntities;
import com.warfront.entity.PillagerScoutEntity;
import com.warfront.mission.MissionProfile;
import com.warfront.region.BaseTier;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.generator.ProceduralRegionGenerator;
import com.warfront.region.terrain.BiomeElevation;
import com.warfront.region.terrain.TerrainClassifier;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.event.EventHooks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages region-scoped autonomous {@link PillagerScoutEntity} allocation, terrain-accelerated
 * respawn cooldowns, and horn-triggered scheduled reinforcement tasks.
 */
public final class RegionScoutManager {

    public static final long SCOUT_SPAWN_COOLDOWN_TICKS = 5L * 60L * 20L;
    public static final long REINFORCEMENT_COOLDOWN_TICKS = 3L * 60L * 20L;

    public static final class ScoutEntry {
        public final UUID scoutUuid;
        public final int regionX;
        public final int regionZ;
        public final int subX;
        public final int subZ;
        public long unloadedSinceGameTime = -1L;
        public volatile boolean retired = false;

        public ScoutEntry(UUID scoutUuid, int regionX, int regionZ, int subX, int subZ) {
            this.scoutUuid = scoutUuid;
            this.regionX = regionX;
            this.regionZ = regionZ;
            this.subX = subX;
            this.subZ = subZ;
        }
    }

    public static class ScheduledReinforcementTask {
        public final long executeAtTick;
        public final int rx, rz, sx, sz;
        public final UUID targetPlayerUuid;
        public final boolean isSpawn;
        public final UUID squadIdToAggro;

        public ScheduledReinforcementTask(long executeAtTick, int rx, int rz, int sx, int sz, UUID targetPlayerUuid, boolean isSpawn, UUID squadIdToAggro) {
            this.executeAtTick = executeAtTick;
            this.rx = rx;
            this.rz = rz;
            this.sx = sx;
            this.sz = sz;
            this.targetPlayerUuid = targetPlayerUuid;
            this.isSpawn = isSpawn;
            this.squadIdToAggro = squadIdToAggro;
        }
    }

    private static final Map<Long, ScoutEntry> ACTIVE_SCOUTS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> SCOUT_UUID_TO_REGION_KEY = new ConcurrentHashMap<>();
    private static final Map<Long, Long> LAST_SCOUT_SPAWN_TIME = new ConcurrentHashMap<>();
    private static final Map<Long, Long> NATURAL_SPAWN_SUPPRESSION_UNTIL = new ConcurrentHashMap<>();
    private static final Map<Long, Long> LAST_REINFORCEMENT_HORN_TIME = new ConcurrentHashMap<>();
    private static final List<ScheduledReinforcementTask> PENDING_REINFORCEMENTS = new CopyOnWriteArrayList<>();

    private RegionScoutManager() {
    }

    public static void resetSessionState() {
        ACTIVE_SCOUTS.clear();
        SCOUT_UUID_TO_REGION_KEY.clear();
        LAST_SCOUT_SPAWN_TIME.clear();
        NATURAL_SPAWN_SUPPRESSION_UNTIL.clear();
        LAST_REINFORCEMENT_HORN_TIME.clear();
        PENDING_REINFORCEMENTS.clear();
    }

    public static void clearOnPeaceful() {
        if (!ACTIVE_SCOUTS.isEmpty()) ACTIVE_SCOUTS.clear();
        if (!SCOUT_UUID_TO_REGION_KEY.isEmpty()) SCOUT_UUID_TO_REGION_KEY.clear();
        if (!PENDING_REINFORCEMENTS.isEmpty()) PENDING_REINFORCEMENTS.clear();
    }

    public static boolean isEligibleScoutSubRegion(RegionData regions, int rx, int rz, int sx, int sz) {
        if (regions == null) {
            return false;
        }
        RegionData.SubRegionState state = regions.subRegionAt(rx, rz, sx, sz);
        if (state.owner() != Faction.PILLAGER_CONQUERORS) {
            return false;
        }
        RegionData.Region parentReg = regions.regionAt(rx, rz);
        if (parentReg.baseTier() == BaseTier.BASE_TIER_2 || parentReg.baseTier() == BaseTier.BASE_TIER_3) {
            int occupiedMask = MissionProfile.getOccupiedBaseSubRegionsMask(
                    rx, rz, parentReg.baseTier(), parentReg.baseAnchor());
            int subBit = (sz & 1) * 2 + (sx & 1);
            if (parentReg.baseAnchor() == null || (occupiedMask & (1 << subBit)) != 0) {
                return false;
            }
        }
        return true;
    }

    static boolean hasAnyEligibleScoutSubRegion(RegionData regions, int rx, int rz) {
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                if (isEligibleScoutSubRegion(regions, rx, rz, sx, sz)) {
                    return true;
                }
            }
        }
        return false;
    }

    static void retireRegionScout(int rx, int rz) {
        long regionKey = SubregionPatrolManager.makeRegionKey(rx, rz);
        ScoutEntry scoutEntry = ACTIVE_SCOUTS.remove(regionKey);
        if (scoutEntry != null) {
            scoutEntry.retired = true;
            SCOUT_UUID_TO_REGION_KEY.remove(scoutEntry.scoutUuid, regionKey);
        }
        LAST_SCOUT_SPAWN_TIME.remove(regionKey);
    }

    static void onSubregionCaptured(ServerLevel level, int rx, int rz, int sx, int sz) {
        long subKey = SubregionPatrolManager.makeSubKey(rx, rz, sx, sz);
        if (level == null || !hasAnyEligibleScoutSubRegion(RegionData.get(level), rx, rz)) {
            retireRegionScout(rx, rz);
        }
        NATURAL_SPAWN_SUPPRESSION_UNTIL.remove(subKey);
        PENDING_REINFORCEMENTS.removeIf(task -> task.rx == rx && task.rz == rz && task.sx == sx && task.sz == sz);
    }

    static void onScoutDestroyed(UUID mobId) {
        Long scoutRegionKey = SCOUT_UUID_TO_REGION_KEY.remove(mobId);
        if (scoutRegionKey != null) {
            ScoutEntry scoutEntry = ACTIVE_SCOUTS.get(scoutRegionKey);
            if (scoutEntry != null && scoutEntry.scoutUuid.equals(mobId)) {
                scoutEntry.retired = true;
                ACTIVE_SCOUTS.remove(scoutRegionKey, scoutEntry);
            }
        }
    }

    static boolean shouldRejectRejoiningScout(Mob mob, CompoundTag data) {
        if (!data.contains("originRegionX")
                || !data.contains("originRegionZ")
                || !data.contains("originSubX")
                || !data.contains("originSubZ")) {
            return true;
        }
        int rx = data.getInt("originRegionX");
        int rz = data.getInt("originRegionZ");
        int sx = data.getInt("originSubX");
        int sz = data.getInt("originSubZ");
        long regionKey = SubregionPatrolManager.makeRegionKey(rx, rz);
        ScoutEntry entry = ACTIVE_SCOUTS.get(regionKey);
        if (entry == null || entry.retired || !entry.scoutUuid.equals(mob.getUUID()) || !mob.isAlive()) {
            return true;
        }
        entry.unloadedSinceGameTime = -1L;
        SCOUT_UUID_TO_REGION_KEY.put(mob.getUUID(), regionKey);
        Faction faction = Faction.byId(data.getInt("faction"));
        RoamingEntityTracker.registerWandering(mob, rx, rz, sx, sz, faction);
        return false;
    }

    static boolean isNaturalSpawnSuppressed(long subKey, long gameTime) {
        Long suppressedUntil = NATURAL_SPAWN_SUPPRESSION_UNTIL.get(subKey);
        if (suppressedUntil != null) {
            if (gameTime < suppressedUntil) {
                return true;
            }
            NATURAL_SPAWN_SUPPRESSION_UNTIL.remove(subKey);
        }
        return false;
    }

    static void processPendingReinforcements(ServerLevel level, long gameTime) {
        if (PENDING_REINFORCEMENTS.isEmpty()) {
            return;
        }
        List<ScheduledReinforcementTask> ready = new ArrayList<>();
        for (ScheduledReinforcementTask task : PENDING_REINFORCEMENTS) {
            if (gameTime >= task.executeAtTick) {
                ready.add(task);
            }
        }
        for (ScheduledReinforcementTask task : ready) {
            PENDING_REINFORCEMENTS.remove(task);
            ServerPlayer targetPlayer = level.getServer().getPlayerList().getPlayer(task.targetPlayerUuid);
            if (targetPlayer == null || !targetPlayer.isAlive()) continue;

            if (task.isSpawn) {
                SubregionPatrolManager.spawnReinforcementSquadAndHome(level, task.rx, task.rz, task.sx, task.sz, gameTime, targetPlayer);
            } else {
                SubregionPatrolManager.dispatchExistingSquadToPlayer(level, task.rx, task.rz, task.sx, task.sz, task.squadIdToAggro, targetPlayer);
            }
        }
    }

    static void tickActiveScoutsAndSpawns(ServerLevel level, RegionData regions, long gameTime, Map<Long, int[]> nearbySubRegions) {
        for (Map.Entry<Long, ScoutEntry> scoutMapEntry : new ArrayList<>(ACTIVE_SCOUTS.entrySet())) {
            long regionKey = scoutMapEntry.getKey();
            ScoutEntry scoutEntry = scoutMapEntry.getValue();
            Entity e = level.getEntity(scoutEntry.scoutUuid);
            if (e instanceof PillagerScoutEntity scout) {
                Entity.RemovalReason removalReason = scout.getRemovalReason();
                if (!scout.isAlive() || (scout.isRemoved() && (removalReason == null || removalReason.shouldDestroy()))) {
                    scoutEntry.retired = true;
                    ACTIVE_SCOUTS.remove(regionKey, scoutEntry);
                    SCOUT_UUID_TO_REGION_KEY.remove(scoutEntry.scoutUuid, regionKey);
                } else {
                    scoutEntry.unloadedSinceGameTime = -1L;
                }
            } else if (e == null) {
                if (scoutEntry.unloadedSinceGameTime < 0L) {
                    scoutEntry.unloadedSinceGameTime = gameTime;
                }
                if (ManagedSquadLifecycle.isUnloadExpired(scoutEntry.unloadedSinceGameTime, gameTime)) {
                    scoutEntry.retired = true;
                    ACTIVE_SCOUTS.remove(regionKey, scoutEntry);
                    SCOUT_UUID_TO_REGION_KEY.remove(scoutEntry.scoutUuid, regionKey);
                    Warfront.LOGGER.debug("[SCOUT] Region scout {} retired after >= {} ticks continuously unloaded.",
                            scoutEntry.scoutUuid, ManagedSquadLifecycle.UNLOADED_EXPIRY_TICKS);
                }
            } else {
                scoutEntry.retired = true;
                ACTIVE_SCOUTS.remove(regionKey, scoutEntry);
                SCOUT_UUID_TO_REGION_KEY.remove(scoutEntry.scoutUuid, regionKey);
            }
        }

        Map<Long, List<int[]>> eligibleRegionsForScouts = new LinkedHashMap<>();
        for (int[] sub : nearbySubRegions.values()) {
            int rx = sub[0];
            int rz = sub[1];
            int sx = sub[2];
            int sz = sub[3];
            if (isEligibleScoutSubRegion(regions, rx, rz, sx, sz)) {
                eligibleRegionsForScouts.computeIfAbsent(SubregionPatrolManager.makeRegionKey(rx, rz), k -> new ArrayList<>()).add(sub);
            }
        }

        for (Map.Entry<Long, List<int[]>> regEntry : eligibleRegionsForScouts.entrySet()) {
            long regionKey = regEntry.getKey();
            ScoutEntry existingScout = ACTIVE_SCOUTS.get(regionKey);
            if (existingScout != null && !existingScout.retired) {
                continue;
            }

            List<int[]> candidates = regEntry.getValue();
            int[] chosenSub = pickPreferredSubregion(level, candidates);
            int rx = chosenSub[0];
            int rz = chosenSub[1];
            int sx = chosenSub[2];
            int sz = chosenSub[3];

            Long lastSpawn = LAST_SCOUT_SPAWN_TIME.get(regionKey);
            long minCooldown = com.warfront.region.WarfrontDifficultyHelper.scaleScoutCooldownTicks(level, 3L * 60L * 20L);
            if (lastSpawn != null && (gameTime - lastSpawn) < minCooldown) {
                continue;
            }
            long scoutCooldown = com.warfront.region.WarfrontDifficultyHelper.scaleScoutCooldownTicks(level, SCOUT_SPAWN_COOLDOWN_TICKS);
            TerrainClassifier.SubRegionTerrainData subTerrain = TerrainClassifier.getSubRegionTerrain(level, rx, rz, sx, sz);
            int elevation = BiomeElevation.getSubRegionElevation(level, rx, rz, sx, sz);
            if (TerrainSpawnDoctrine.isScoutAcceleratedTerrain(subTerrain.primary(), elevation)) {
                scoutCooldown = minCooldown;
            }

            if (lastSpawn == null || (gameTime - lastSpawn) >= scoutCooldown) {
                PillagerScoutEntity spawnedScout = spawnRegionScout(level, rx, rz, sx, sz);
                if (spawnedScout != null) {
                    LAST_SCOUT_SPAWN_TIME.put(regionKey, gameTime);
                    Warfront.LOGGER.info("[SCOUT] Spawned autonomous region scout {} for Region ({}, {}) in Subregion ({}, {})",
                            spawnedScout.getUUID(), rx, rz, sx, sz);
                } else {
                    LAST_SCOUT_SPAWN_TIME.put(regionKey, gameTime - scoutCooldown + 200L);
                }
            }
        }
    }

    public static boolean isReinforcementOnCooldown(ServerLevel level, long gameTime, int rx, int rz, int sx, int sz) {
        long subKey = SubregionPatrolManager.makeSubKey(rx, rz, sx, sz);
        long lastHorn = LAST_REINFORCEMENT_HORN_TIME.getOrDefault(subKey, 0L);
        long reinforcementCooldown = com.warfront.region.WarfrontDifficultyHelper.scaleScoutCooldownTicks(level, REINFORCEMENT_COOLDOWN_TICKS);
        return gameTime < lastHorn + reinforcementCooldown;
    }

    private static int[] pickPreferredSubregion(ServerLevel level, List<int[]> candidates) {
        if (candidates.size() <= 1 || level.getServer() == null) {
            return candidates.get(level.getRandom().nextInt(candidates.size()));
        }
        int[] best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int[] sub : candidates) {
            double centerX = sub[0] * 128.0D + sub[2] * 64.0D + 32.0D;
            double centerZ = sub[1] * 128.0D + sub[3] * 64.0D + 32.0D;
            for (ServerPlayer player : level.players()) {
                if (!player.isAlive() || player.isSpectator() || player.isCreative()) {
                    continue;
                }
                double dx = player.getX() - centerX;
                double dz = player.getZ() - centerZ;
                double distSq = dx * dx + dz * dz;
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    best = sub;
                }
            }
        }
        return best != null ? best : candidates.get(level.getRandom().nextInt(candidates.size()));
    }

    public static void triggerScoutReinforcements(ServerLevel level, int rx, int rz, int sx, int sz, Player player) {
        if (level == null || player == null || !player.isAlive()) return;
        if (level.getDifficulty() == Difficulty.PEACEFUL) return;

        RegionData regions = RegionData.get(level);
        RegionData.SubRegionState state = regions.subRegionAt(rx, rz, sx, sz);
        if (state.owner() != Faction.PILLAGER_CONQUERORS) {
            return;
        }

        long gameTime = level.getGameTime();
        long subKey = SubregionPatrolManager.makeSubKey(rx, rz, sx, sz);
        long lastHorn = LAST_REINFORCEMENT_HORN_TIME.getOrDefault(subKey, 0L);
        long reinforcementCooldown = com.warfront.region.WarfrontDifficultyHelper.scaleScoutCooldownTicks(level, REINFORCEMENT_COOLDOWN_TICKS);
        if (gameTime < lastHorn + reinforcementCooldown) {
            Warfront.LOGGER.info("[SCOUT REINFORCE] Horn ignored in Subregion ({}, {} - {}, {}): On cooldown ({}s remaining).",
                    rx, rz, sx, sz, (lastHorn + reinforcementCooldown - gameTime) / 20L);
            return;
        }
        LAST_REINFORCEMENT_HORN_TIME.put(subKey, gameTime);

        List<PatrolSquad> squads = SubregionPatrolManager.getMutableSquadsForSubregion(level, subKey);
        int currentSquadCount = squads.size();
        UUID playerUuid = player.getUUID();

        Warfront.LOGGER.info("[SCOUT REINFORCE] Horn sounded in Subregion ({}, {} - {}, {}). Current squads: {}",
                rx, rz, sx, sz, currentSquadCount);

        if (currentSquadCount <= 1) {
            NATURAL_SPAWN_SUPPRESSION_UNTIL.put(subKey, gameTime + 800L);
            PENDING_REINFORCEMENTS.add(new ScheduledReinforcementTask(gameTime + 200L, rx, rz, sx, sz, playerUuid, true, null));
            PENDING_REINFORCEMENTS.add(new ScheduledReinforcementTask(gameTime + 800L, rx, rz, sx, sz, playerUuid, true, null));
        } else if (currentSquadCount == 2) {
            SubregionPatrolManager.dispatchSquadHoming(level, squads.get(0), player);
            NATURAL_SPAWN_SUPPRESSION_UNTIL.put(subKey, gameTime + 600L);
            PENDING_REINFORCEMENTS.add(new ScheduledReinforcementTask(gameTime + 600L, rx, rz, sx, sz, playerUuid, true, null));
        } else {
            SubregionPatrolManager.dispatchSquadHoming(level, squads.get(0), player);
            PatrolSquad secondSquad = squads.size() > 1 ? squads.get(1) : squads.get(0);
            PENDING_REINFORCEMENTS.add(new ScheduledReinforcementTask(gameTime + 600L, rx, rz, sx, sz, playerUuid, false, secondSquad.getSquadId()));
        }
    }

    private static PillagerScoutEntity spawnRegionScout(ServerLevel level, int rx, int rz, int sx, int sz) {
        if (level.getDifficulty() == Difficulty.PEACEFUL) {
            return null;
        }

        BlockPos borderPoint = PatrolNavigationHelper.pickRandomBorderPoint(level, rx, rz, sx, sz);
        int spawnX = borderPoint != null ? borderPoint.getX() : (rx * 128 + sx * 64 + 32);
        int spawnZ = borderPoint != null ? borderPoint.getZ() : (rz * 128 + sz * 64 + 32);
        int spawnY = EnemyEncounterSpawner.findDryLandSurfaceY(level, spawnX, spawnZ);
        if (spawnY == Integer.MIN_VALUE) {
            return null;
        }

        Entity entity = ModEntities.PILLAGER_SCOUT.get().create(level);
        if (!(entity instanceof PillagerScoutEntity scout)) {
            return null;
        }

        scout.moveTo(spawnX + 0.5D, spawnY, spawnZ + 0.5D, level.getRandom().nextFloat() * 360.0F, 0.0F);
        EventHooks.finalizeMobSpawn(
                scout, level, level.getCurrentDifficultyAt(new BlockPos(spawnX, spawnY, spawnZ)), MobSpawnType.EVENT, null);

        long regionKey = SubregionPatrolManager.makeRegionKey(rx, rz);
        ScoutEntry scoutEntry = new ScoutEntry(scout.getUUID(), rx, rz, sx, sz);
        ACTIVE_SCOUTS.put(regionKey, scoutEntry);
        SCOUT_UUID_TO_REGION_KEY.put(scout.getUUID(), regionKey);

        scout.addTag("warfront_scout");
        CompoundTag scoutData = scout.getPersistentData();
        scoutData.putBoolean("warfront_roaming", true);
        scoutData.putBoolean("isMissionMob", false);
        scoutData.putBoolean("isScoutMob", true);
        scoutData.putUUID("warfrontSession", SubregionPatrolManager.getSessionId());
        scoutData.putInt("faction", Faction.PILLAGER_CONQUERORS.id());
        scoutData.putInt("originRegionX", rx);
        scoutData.putInt("originRegionZ", rz);
        scoutData.putInt("originSubX", sx);
        scoutData.putInt("originSubZ", sz);

        if (level.addFreshEntity(scout)) {
            RoamingEntityTracker.registerWandering(scout, rx, rz, sx, sz, Faction.PILLAGER_CONQUERORS);
            return scout;
        }
        scoutEntry.retired = true;
        ACTIVE_SCOUTS.remove(regionKey, scoutEntry);
        SCOUT_UUID_TO_REGION_KEY.remove(scout.getUUID(), regionKey);
        return null;
    }
}
