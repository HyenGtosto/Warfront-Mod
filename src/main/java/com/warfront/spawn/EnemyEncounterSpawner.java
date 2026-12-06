package com.warfront.spawn;

import com.warfront.region.SubRegionPos;

import com.warfront.ai.goal.AdvanceToLocationGoal;
import com.warfront.ai.goal.PatrolNavigationHelper;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Central spawn service for enemy encounters.
 *
 * Provides two explicit, decoupled spawn pathways:
 *   1. spawnWanderingEncounter: Out-of-war exploration roaming mobs (SubregionPatrolManager).
 *   2. spawnMissionEncounter: Active campaign mission wave mobs (EliminateHostilesMissionHandler).
 *
 * Stability has no effect on this system. Resistance drives role selection and tiering.
 */
public final class EnemyEncounterSpawner {

    private EnemyEncounterSpawner() {
    }

    /**
     * Checks whether a surface position at (x, y, z) is a valid, dry-land ground spawn location
     * (strictly non-water, non-liquid, with solid footing and clear headroom).
     */
    public static boolean isValidDryLandSpawn(ServerLevel level, int x, int z, int y) {
        if (y <= level.getMinBuildHeight() || y >= level.getMaxBuildHeight() - 1) {
            return false;
        }
        if (com.warfront.mission.ActiveCampaignMissionManager.isInsideAnyMissionStructureFootprint(x, z)) {
            return false;
        }

        BlockPos spawnPos = new BlockPos(x, y, z);
        BlockPos groundPos = spawnPos.below();
        BlockPos headPos = spawnPos.above();

        // Check ground block (must have solid non-liquid, non-powder-snow footing)
        FluidState groundFluid = level.getFluidState(groundPos);
        if (!groundFluid.isEmpty()) return false;
        BlockState groundState = level.getBlockState(groundPos);
        if (groundState.isAir() || groundState.liquid() || groundState.is(Blocks.POWDER_SNOW)
                || PatrolNavigationHelper.isFoliageOrWood(groundState)) return false;

        // Check feet position (must not be in liquid, powder snow, or suffocating solid block)
        FluidState spawnFluid = level.getFluidState(spawnPos);
        if (!spawnFluid.isEmpty()) return false;
        BlockState spawnState = level.getBlockState(spawnPos);
        if (spawnState.liquid() || spawnState.blocksMotion() || spawnState.is(Blocks.POWDER_SNOW)) return false;

        // Check head position (clear headroom)
        FluidState headFluid = level.getFluidState(headPos);
        if (!headFluid.isEmpty()) return false;
        BlockState headState = level.getBlockState(headPos);
        if (headState.liquid() || headState.blocksMotion() || headState.is(Blocks.POWDER_SNOW)) return false;

        return true;
    }

    /**
     * Attempts to find a valid dry-land surface spawn Y coordinate at (x, z).
     * Returns the valid spawn Y, or Integer.MIN_VALUE if the column is water, liquid, or obstructed.
     */
    public static int findDryLandSurfaceY(ServerLevel level, int x, int z) {
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        if (isValidDryLandSpawn(level, x, z, y)) {
            return y;
        }
        // If heightmap landed on tree logs/branches, probe downward to real dry forest floor beneath canopy
        BlockState hitBelow = level.getBlockState(new BlockPos(x, y - 1, z));
        if (PatrolNavigationHelper.isFoliageOrWood(hitBelow)) {
            for (int dy = 1; dy <= 14; dy++) {
                int candidateY = y - dy;
                if (isValidDryLandSpawn(level, x, z, candidateY)) {
                    return candidateY;
                }
            }
        }
        int worldSurfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
        if (worldSurfaceY != y && isValidDryLandSpawn(level, x, z, worldSurfaceY)) {
            return worldSurfaceY;
        }
        return Integer.MIN_VALUE;
    }

    /**
     * Spawns a wandering roaming encounter in enemy territory outside an active war.
     * Managed exclusively by SubregionPatrolManager and RoamingEntityTracker.
     */
    public static int spawnWanderingEncounter(
            ServerLevel level,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            Faction faction,
            float resistance,
            int originBlockX,
            int originBlockZ) {

        EnemyResistanceTier tier = EnemyResistanceTier.fromResistance(resistance);
        int encounterSize = determineEncounterSize(level, tier, level.getRandom());

        List<Object> rolePool = buildRolePool(faction, tier);
        if (rolePool.isEmpty()) {
            return 0;
        }

        int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMaxX = subMinX + SubRegionPos.SUBREGION_SIZE_BLOCKS - 1;
        int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMaxZ = subMinZ + SubRegionPos.SUBREGION_SIZE_BLOCKS - 1;
        final int SCATTER = 12;

        SquadUpgradeTracker upgradeTracker = SquadUpgradeTracker.forSquadSize(encounterSize);
        boolean hasCommander = false;
        int eliteCount = 0;
        int rangedCount = 0;
        final int maxElites = 2;
        final int maxRanged = Math.max(1, (int) Math.ceil(encounterSize * 0.55));

        int spawned = 0;
        for (int i = 0; i < encounterSize; i++) {
            Object role = selectWeightedRole(rolePool, level.getRandom());
            if (role == null) continue;

            if (role == PillagerEnemyRole.COMMANDER) {
                if (hasCommander) {
                    role = PillagerEnemyRole.FIGHTER;
                } else {
                    hasCommander = true;
                }
            } else if (role == PillagerEnemyRole.ARMORED_ELITE) {
                if (eliteCount >= maxElites) {
                    role = PillagerEnemyRole.FIGHTER;
                } else {
                    eliteCount++;
                }
            } else if (role == PillagerEnemyRole.RANGED) {
                if (rangedCount >= maxRanged) {
                    role = PillagerEnemyRole.FIGHTER;
                } else {
                    rangedCount++;
                }
            }

            int spawnX = originBlockX;
            int spawnZ = originBlockZ;
            int spawnY = Integer.MIN_VALUE;

            // Attempt to scatter onto valid dry ground within SCATTER radius
            for (int attempt = 0; attempt < 8; attempt++) {
                int testX = Math.clamp(originBlockX + level.getRandom().nextInt(2 * SCATTER + 1) - SCATTER, subMinX, subMaxX);
                int testZ = Math.clamp(originBlockZ + level.getRandom().nextInt(2 * SCATTER + 1) - SCATTER, subMinZ, subMaxZ);
                int testY = findDryLandSurfaceY(level, testX, testZ);
                if (testY != Integer.MIN_VALUE) {
                    spawnX = testX;
                    spawnZ = testZ;
                    spawnY = testY;
                    break;
                }
            }

            // Fallback: check origin if scatter attempts landed in water
            if (spawnY == Integer.MIN_VALUE) {
                spawnY = findDryLandSurfaceY(level, originBlockX, originBlockZ);
                spawnX = originBlockX;
                spawnZ = originBlockZ;
            }

            // If still in water or invalid, skip this mob to prevent spawning in water
            if (spawnY == Integer.MIN_VALUE) {
                continue;
            }

            Entity entity = resolveEntity(faction, role, level, resistance, upgradeTracker);
            if (entity == null) continue;

            entity.moveTo(spawnX + 0.5D, spawnY, spawnZ + 0.5D, level.getRandom().nextFloat() * 360.0F, 0.0F);

            if (entity instanceof Mob mob) {
                net.neoforged.neoforge.event.EventHooks.finalizeMobSpawn(mob, level, level.getCurrentDifficultyAt(new BlockPos(spawnX, spawnY, spawnZ)), MobSpawnType.EVENT, null);
                mob.addTag("warfront_roaming");
                mob.getPersistentData().putBoolean("warfront_roaming", true);
                mob.getPersistentData().putBoolean("isMissionMob", false);
                mob.getPersistentData().putUUID("warfrontSession", SubregionPatrolManager.getSessionId());
                mob.getPersistentData().putInt("originRegionX", regionX);
                mob.getPersistentData().putInt("originRegionZ", regionZ);
                mob.getPersistentData().putInt("originSubX", subX);
                mob.getPersistentData().putInt("originSubZ", subZ);
                mob.getPersistentData().putInt("faction", faction.id());
                mob.getPersistentData().putString("targetRoleName", role.toString());
            }

            if (level.addFreshEntity(entity)) {
                spawned++;
                if (entity instanceof Mob mob) {
                    RoamingEntityTracker.registerWandering(mob, regionX, regionZ, subX, subZ, faction);
                }
            }
        }

        return spawned;
    }

    /**
     * Spawns a mission wave encounter tied to a specific active mission instance.
     * Managed exclusively by EliminateHostilesMissionHandler and MissionEntityTracker.
     */
    public static int spawnMissionEncounter(
            ServerLevel level,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            Faction faction,
            float resistance,
            int originBlockX,
            int originBlockZ,
            UUID missionInstanceId,
            String targetRoleName) {
        return spawnMissionEncounter(level, regionX, regionZ, subX, subZ, faction, resistance, originBlockX, originBlockZ, missionInstanceId, targetRoleName, -1);
    }

    /**
     * Spawns a mission wave encounter tied to a specific active mission instance, clamped by maxEncounterSize.
     * Managed exclusively by EliminateHostilesMissionHandler and MissionEntityTracker.
     */
    public static int spawnMissionEncounter(
            ServerLevel level,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            Faction faction,
            float resistance,
            int originBlockX,
            int originBlockZ,
            UUID missionInstanceId,
            String targetRoleName,
            int maxEncounterSize) {

        if (missionInstanceId == null) {
            return 0;
        }

        EnemyResistanceTier tier = EnemyResistanceTier.fromResistance(resistance);
        int rawSize = determineEncounterSize(level, tier, level.getRandom());
        int encounterSize = maxEncounterSize > 0 ? Math.min(rawSize, maxEncounterSize) : rawSize;

        List<Object> rolePool = buildRolePool(faction, tier);
        if (rolePool.isEmpty()) {
            return 0;
        }

        int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMaxX = subMinX + SubRegionPos.SUBREGION_SIZE_BLOCKS - 1;
        int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMaxZ = subMinZ + SubRegionPos.SUBREGION_SIZE_BLOCKS - 1;
        final int SCATTER = 12;

        SquadUpgradeTracker upgradeTracker = SquadUpgradeTracker.forSquadSize(encounterSize);
        boolean hasCommander = false;
        int eliteCount = 0;
        int rangedCount = 0;
        final int maxElites = 2;
        final int maxRanged = Math.max(1, (int) Math.ceil(encounterSize * 0.55));

        int spawned = 0;
        for (int i = 0; i < encounterSize; i++) {
            Object role = selectWeightedRole(rolePool, level.getRandom());
            if (role == null) continue;

            if (role == PillagerEnemyRole.COMMANDER) {
                if (hasCommander) {
                    role = PillagerEnemyRole.FIGHTER;
                } else {
                    hasCommander = true;
                }
            } else if (role == PillagerEnemyRole.ARMORED_ELITE) {
                if (eliteCount >= maxElites) {
                    role = PillagerEnemyRole.FIGHTER;
                } else {
                    eliteCount++;
                }
            } else if (role == PillagerEnemyRole.RANGED) {
                if (rangedCount >= maxRanged) {
                    role = PillagerEnemyRole.FIGHTER;
                } else {
                    rangedCount++;
                }
            }

            int spawnX = originBlockX;
            int spawnZ = originBlockZ;
            int spawnY = Integer.MIN_VALUE;

            // Attempt to scatter onto valid dry ground within SCATTER radius
            for (int attempt = 0; attempt < 8; attempt++) {
                int testX = Math.clamp(originBlockX + level.getRandom().nextInt(2 * SCATTER + 1) - SCATTER, subMinX, subMaxX);
                int testZ = Math.clamp(originBlockZ + level.getRandom().nextInt(2 * SCATTER + 1) - SCATTER, subMinZ, subMaxZ);
                int testY = findDryLandSurfaceY(level, testX, testZ);
                if (testY != Integer.MIN_VALUE) {
                    spawnX = testX;
                    spawnZ = testZ;
                    spawnY = testY;
                    break;
                }
            }

            // Fallback: check origin if scatter attempts landed in water
            if (spawnY == Integer.MIN_VALUE) {
                spawnY = findDryLandSurfaceY(level, originBlockX, originBlockZ);
                spawnX = originBlockX;
                spawnZ = originBlockZ;
            }

            // If still in water or invalid, skip this mob to prevent spawning in water
            if (spawnY == Integer.MIN_VALUE) {
                continue;
            }

            Entity entity = resolveEntity(faction, role, level, resistance, upgradeTracker);
            if (entity == null) continue;

            entity.moveTo(spawnX + 0.5D, spawnY, spawnZ + 0.5D, level.getRandom().nextFloat() * 360.0F, 0.0F);

            if (entity instanceof Mob mob) {
                net.neoforged.neoforge.event.EventHooks.finalizeMobSpawn(mob, level, level.getCurrentDifficultyAt(new BlockPos(spawnX, spawnY, spawnZ)), MobSpawnType.EVENT, null);
            }

            if (level.addFreshEntity(entity)) {
                spawned++;
                if (entity instanceof Mob mob) {
                    mob.addTag("warfront_mission");
                    mob.addTag("warfront_sub_" + regionX + "_" + regionZ + "_" + subX + "_" + subZ);
                    mob.getPersistentData().putBoolean("warfront_roaming", true);
                    mob.getPersistentData().putBoolean("isMissionMob", true);
                    mob.getPersistentData().putUUID("missionInstanceId", missionInstanceId);
                    mob.getPersistentData().putInt("originRegionX", regionX);
                    mob.getPersistentData().putInt("originRegionZ", regionZ);
                    mob.getPersistentData().putInt("originSubX", subX);
                    mob.getPersistentData().putInt("originSubZ", subZ);
                    mob.getPersistentData().putInt("faction", faction.id());
                    mob.getPersistentData().putString("targetRoleName", targetRoleName != null ? targetRoleName : role.toString());
                    mob.getPersistentData().putLong("spawnGameTime", level.getGameTime());

                    MissionEntityTracker.registerMissionMob(mob, missionInstanceId, regionX, regionZ, subX, subZ, faction);
                }
            }
        }

        return spawned;
    }

    /** 8x8 area spread offsets for squad members to hold ground in formation without overcrowding. */
    private static final int[][] SQUAD_SPREAD_OFFSETS = new int[][] {
            {  0,  0 }, // Center (Squad leader)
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

    /**
     * Spawns an Attack Roamer squad of Pillagers at a border location, configured to march toward
     * target destination coordinates (destX, destZ) on the frontline.
     *
     * @return List of spawned Mob entities in this squad.
     */
    public static List<Mob> spawnPillagerAttackRoamerSquad(
            ServerLevel level,
            int regionX,
            int regionZ,
            float resistance,
            int borderX,
            int borderZ,
            int destX,
            int destZ,
            UUID squadId) {

        if (squadId == null) {
            return List.of();
        }

        EnemyResistanceTier tier = EnemyResistanceTier.fromResistance(resistance);
        int squadSize = determineEncounterSize(level, tier, level.getRandom());
        List<Object> roles = rollPillagerSquadRoles(level, tier, squadSize);
        if (roles.isEmpty()) {
            return List.of();
        }

        List<Mob> spawnedMobs = new ArrayList<>();
        final int SCATTER = 4; // Tight squad formation at border
        SquadUpgradeTracker upgradeTracker = SquadUpgradeTracker.forSquadSize(roles.size());

        for (int i = 0; i < roles.size(); i++) {
            Object role = roles.get(i);
            BlockPos spawnPos = findDryLandNear(level, borderX, borderZ, SCATTER, 8);
            if (spawnPos == null) {
                continue;
            }

            Entity entity = resolveEntity(Faction.PILLAGER_CONQUERORS, role, level, resistance, upgradeTracker);
            if (!(entity instanceof Mob mob)) {
                continue;
            }

            mob.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D, level.getRandom().nextFloat() * 360.0F, 0.0F);
            net.neoforged.neoforge.event.EventHooks.finalizeMobSpawn(mob, level, level.getCurrentDifficultyAt(spawnPos), MobSpawnType.EVENT, null);

            int[] offset = SQUAD_SPREAD_OFFSETS[i % SQUAD_SPREAD_OFFSETS.length];
            int mobDestX = destX + offset[0];
            int mobDestZ = destZ + offset[1];
            int mobDestY = findDryLandSurfaceY(level, mobDestX, mobDestZ);
            if (mobDestY == Integer.MIN_VALUE) {
                mobDestX = destX;
                mobDestZ = destZ;
            }

            // Configure Attack Roamer goals via shared rehydration helper
            AttackRoamerManager.attachOrRehydrateGoals(mob, mobDestX, mobDestZ);

            // Populate identity tags and NBT BEFORE addFreshEntity fires EntityJoinLevelEvent
            mob.addTag("warfront_attack_roamer");
            mob.addTag("warfront_squad_" + squadId);
            mob.getPersistentData().putBoolean("warfront_roaming", true);
            mob.getPersistentData().putBoolean("isMissionMob", false);
            mob.getPersistentData().putBoolean("isAttackRoamer", true);
            mob.getPersistentData().putUUID("squadId", squadId);
            mob.getPersistentData().putUUID("warfrontSession", AttackRoamerManager.getSessionId());
            mob.getPersistentData().putInt("destPosX", mobDestX);
            mob.getPersistentData().putInt("destPosZ", mobDestZ);
            mob.getPersistentData().putInt("originRegionX", regionX);
            mob.getPersistentData().putInt("originRegionZ", regionZ);
            mob.getPersistentData().putInt("faction", Faction.PILLAGER_CONQUERORS.id());
            mob.getPersistentData().putString("targetRoleName", role.toString());
            mob.getPersistentData().putLong("spawnGameTime", level.getGameTime());

            if (level.addFreshEntity(mob)) {
                spawnedMobs.add(mob);
            }
        }

        return spawnedMobs;
    }

    /**
     * Returns the expected representative Pillager squad size for a region's attacking resistance tier
     * and active Warfront difficulty, used to compute dynamic overrun thresholds.
     */
    public static int getExpectedDefenseSquadSize(ServerLevel level, float resistance) {
        EnemyResistanceTier tier = EnemyResistanceTier.fromResistance(resistance);
        int rawMid = (tier.minSpawn() + tier.maxSpawn() + 1) / 2;
        return Math.max(1, com.warfront.region.WarfrontDifficultyHelper.scaleSquadSize(level, rawMid));
    }

    /**
     * Spawns a resistance-scaled Pillager squad along a contested border for a territory defense mission
     * and orders each invader to advance toward {@code (targetX, targetZ)}.
     */
    public static List<Mob> spawnDefenseMissionSquad(
            ServerLevel level,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            float resistance,
            int borderX,
            int borderZ,
            int targetX,
            int targetZ,
            UUID missionInstanceId,
            double advanceSpeed) {

        if (level == null || missionInstanceId == null) {
            return List.of();
        }

        EnemyResistanceTier tier = EnemyResistanceTier.fromResistance(resistance);
        int squadSize = determineEncounterSize(level, tier, level.getRandom());
        List<Object> roles = rollPillagerSquadRoles(level, tier, squadSize);
        if (roles.isEmpty()) {
            return List.of();
        }

        List<Mob> spawnedMobs = new ArrayList<>();
        SquadUpgradeTracker upgradeTracker = SquadUpgradeTracker.forSquadSize(roles.size());

        for (Object role : roles) {
            BlockPos spawnPos = findDryLandNear(level, borderX, borderZ, 5, 10);
            if (spawnPos == null) {
                spawnPos = findDryLandNear(level, borderX, borderZ, 12, 8);
            }
            if (spawnPos == null) {
                int fallbackY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, borderX, borderZ);
                spawnPos = new BlockPos(borderX, Math.max(level.getMinBuildHeight() + 1, fallbackY), borderZ);
            }

            Entity entity = resolveEntity(Faction.PILLAGER_CONQUERORS, role, level, resistance, upgradeTracker);
            if (!(entity instanceof Mob mob)) {
                continue;
            }

            mob.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D,
                    level.getRandom().nextFloat() * 360.0F, 0.0F);
            net.neoforged.neoforge.event.EventHooks.finalizeMobSpawn(
                    mob, level, level.getCurrentDifficultyAt(spawnPos), MobSpawnType.EVENT, null);

            ManagedSquadLifecycle.stripRandomStrollGoals(mob);
            mob.goalSelector.addGoal(1, new AdvanceToLocationGoal(mob, targetX, targetZ, advanceSpeed));
            boolean hasTargetGoal = mob.targetSelector.getAvailableGoals().stream()
                    .anyMatch(g -> g.getGoal() instanceof NearestAttackableTargetGoal<?>);
            if (!hasTargetGoal) {
                mob.targetSelector.addGoal(1, new NearestAttackableTargetGoal<>(mob, Player.class, true));
            }

            mob.addTag("warfront_mission");
            mob.addTag("warfront_defense_invader");
            mob.getPersistentData().putBoolean("isMissionMob", true);
            mob.getPersistentData().putBoolean("preventActiveDespawn", true);
            mob.getPersistentData().putUUID("missionInstanceId", missionInstanceId);
            mob.getPersistentData().putInt("originRegionX", regionX);
            mob.getPersistentData().putInt("originRegionZ", regionZ);
            mob.getPersistentData().putInt("originSubX", subX);
            mob.getPersistentData().putInt("originSubZ", subZ);
            mob.getPersistentData().putInt("faction", Faction.PILLAGER_CONQUERORS.id());
            mob.getPersistentData().putString("targetRoleName", role.toString());
            mob.getPersistentData().putLong("spawnGameTime", level.getGameTime());
            mob.setPersistenceRequired();

            if (level.addFreshEntity(mob)) {
                MissionEntityTracker.registerMissionMob(
                        mob, missionInstanceId, regionX, regionZ, subX, subZ, Faction.PILLAGER_CONQUERORS);
                spawnedMobs.add(mob);
            }
        }

        return spawnedMobs;
    }

    private static BlockPos findDryLandNear(ServerLevel level, int centerX, int centerZ, int scatter, int attempts) {
        for (int attempt = 0; attempt < attempts; attempt++) {
            int testX = centerX + level.getRandom().nextInt(2 * scatter + 1) - scatter;
            int testZ = centerZ + level.getRandom().nextInt(2 * scatter + 1) - scatter;
            int testY = findDryLandSurfaceY(level, testX, testZ);
            if (testY != Integer.MIN_VALUE) {
                return new BlockPos(testX, testY, testZ);
            }
        }
        int centerY = findDryLandSurfaceY(level, centerX, centerZ);
        return (centerY != Integer.MIN_VALUE) ? new BlockPos(centerX, centerY, centerZ) : null;
    }

    private static List<Object> rollPillagerSquadRoles(ServerLevel level, EnemyResistanceTier tier, int squadSize) {
        List<Object> rolePool = buildPillagerPool(tier);
        if (rolePool.isEmpty() || squadSize <= 0) {
            return List.of();
        }
        List<Object> rolled = new ArrayList<>(squadSize);
        boolean hasCommander = false;
        int eliteCount = 0;
        int rangedCount = 0;
        final int maxElites = 2;
        final int maxRanged = Math.max(1, (int) Math.ceil(squadSize * 0.55));

        for (int i = 0; i < squadSize; i++) {
            Object role = null;
            if (i == 0 && (tier == EnemyResistanceTier.HIGH || tier == EnemyResistanceTier.EXTREME)) {
                if (level.getRandom().nextFloat() < 0.65F) {
                    role = PillagerEnemyRole.COMMANDER;
                    hasCommander = true;
                }
            }
            if (role == null) {
                role = selectWeightedRole(rolePool, level.getRandom());
                if (role == PillagerEnemyRole.COMMANDER) {
                    if (hasCommander) {
                        Object alt = null;
                        for (int retry = 0; retry < 5; retry++) {
                            alt = selectWeightedRole(rolePool, level.getRandom());
                            if (alt != PillagerEnemyRole.COMMANDER) {
                                break;
                            }
                        }
                        role = (alt != null && alt != PillagerEnemyRole.COMMANDER) ? alt : PillagerEnemyRole.RANGED;
                    } else {
                        hasCommander = true;
                    }
                }
            }
            if (role == PillagerEnemyRole.ARMORED_ELITE) {
                if (eliteCount >= maxElites) {
                    role = PillagerEnemyRole.FIGHTER;
                } else {
                    eliteCount++;
                }
            }
            if (role == PillagerEnemyRole.RANGED) {
                if (rangedCount >= maxRanged) {
                    role = PillagerEnemyRole.FIGHTER;
                } else {
                    rangedCount++;
                }
            }
            if (role != null) {
                rolled.add(role);
            }
        }
        return rolled;
    }

    private static List<Object> buildRolePool(Faction faction, EnemyResistanceTier tier) {
        if (faction == Faction.UNDEAD_HORDE) {
            return buildZombiePool(tier);
        } else if (faction == Faction.PILLAGER_CONQUERORS) {
            return buildPillagerPool(tier);
        }
        return List.of();
    }

    private static int determineEncounterSize(ServerLevel level, EnemyResistanceTier tier, RandomSource random) {
        int min = tier.minSpawn();
        int max = tier.maxSpawn();
        int raw = (min >= max) ? min : (min + random.nextInt(max - min + 1));
        return com.warfront.region.WarfrontDifficultyHelper.scaleSquadSize(level, raw);
    }

    private static List<Object> buildZombiePool(EnemyResistanceTier tier) {
        List<Object> pool = new ArrayList<>();
        for (UndeadEnemyRole role : UndeadEnemyRole.values()) {
            if (role.isAvailableAt(tier)) {
                for (int w = 0; w < role.weight(); w++) {
                    pool.add(role);
                }
            }
        }
        return pool;
    }

    private static List<Object> buildPillagerPool(EnemyResistanceTier tier) {
        List<Object> pool = new ArrayList<>();
        for (PillagerEnemyRole role : PillagerEnemyRole.values()) {
            if (role.isAvailableForRoaming(tier)) {
                for (int w = 0; w < role.weight(); w++) {
                    pool.add(role);
                }
            }
        }
        return pool;
    }

    private static Object selectWeightedRole(List<Object> pool, RandomSource random) {
        if (pool.isEmpty()) return null;
        return pool.get(random.nextInt(pool.size()));
    }

    private static Entity resolveEntity(Faction faction, Object role, ServerLevel level, float resistance) {
        return resolveEntity(faction, role, level, resistance, null);
    }

    private static Entity resolveEntity(Faction faction, Object role, ServerLevel level, float resistance, SquadUpgradeTracker tracker) {
        if (faction == Faction.UNDEAD_HORDE && role instanceof UndeadEnemyRole zr) {
            return EnemyEntityResolver.resolveUndeadRole(zr, level);
        }
        if (faction == Faction.PILLAGER_CONQUERORS && role instanceof PillagerEnemyRole pr) {
            return EnemyEntityResolver.resolvePillagerRole(pr, level, resistance, tracker);
        }
        return null;
    }
}
