package com.warfront.mission.biome;

import com.warfront.ai.goal.AlchemistCompoundSupportGoal;
import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.ai.goal.PaddockScoutLeashGoal;
import com.warfront.ai.goal.ScoutReconGoal;
import com.warfront.ai.goal.StationaryAmbushScoutGoal;
import com.warfront.entity.ModEntities;
import com.warfront.entity.PillagerAlchemistEntity;
import com.warfront.entity.PillagerScoutEntity;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.MissionTemplatePlacer;
import com.warfront.mission.site.PlainsMissionStructures;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import com.warfront.spawn.SubregionPatrolManager;
import com.warfront.spawn.TerrainSpawnDoctrine;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.EventHooks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objective handler for PLAINS_SCOUT_PADDOCK (Forward Scout Paddock - Easy).
 * - Victory Trigger: Burn or demolish 50% of the cross-slotted Horse Stable + 1-story Wild West Tavern blocks.
 * - Garrison (10 defenders):
 *   - 5 Pillager Scouts roaming freely around the paddock & center plaza on a distance leash.
 *   - 2 stationary Pillager Scouts hidden in the tavern attic barrel gaps, ambushing players who pass them.
 *   - 2 upgradeable Pillager Warriors guarding the tavern boardwalk porch.
 *   - 1 Pillager Alchemist inside the Wild West tavern supporting engaged roaming defenders.
 * - Ambient: 4 Horses (2 saddled inside the stable stalls, 2 grazing in the feeding grounds).
 * - Ambient Patrol Occupation Loop: Subregion patrol squads alternate center-plaza <-> border.
 */
public final class PlainsScoutPaddockMissionHandler implements MissionObjectiveHandler {

    private static final PlainsScoutPaddockMissionHandler INSTANCE = new PlainsScoutPaddockMissionHandler();
    private static final double DESTRUCTION_THRESHOLD_RATIO = 0.50D;
    private static final String TAG_AMBIENT_HORSE = "warfront_mission_ambient";
    private static final String TAG_PADDOCK_SCOUT = "warfront_paddock_scout";
    private static final String TAG_ATTIC_AMBUSH_SCOUT = "warfront_paddock_attic_ambush";
    private static final String TAG_PADDOCK_ALCHEMIST = "warfront_paddock_alchemist";

    private final ConcurrentHashMap<UUID, PaddockSiteData> siteMap = new ConcurrentHashMap<>();

    private static final class PaddockSiteData {
        final BlockPos anchor;
        final BlockPos patrolHubPos;
        final BlockPos tavernIndoorMin;
        final BlockPos tavernIndoorMax;
        final BlockPos alchemistHomePos;
        final BlockPos tavernDoorOutsidePos;
        final List<BlockPos> rewardChestPositions;
        final List<BlockPos> allStructureBlocks;
        final List<UUID> ambientHorseUuids;
        final Map<BlockPos, List<ItemStack>> cachedRewardLoot;
        final Set<BlockPos> droppedChestPositions = new LinkedHashSet<>();
        UUID alchemistUuid;
        boolean alchemistBoundsRelaxed = false;
        boolean victorious = false;

        PaddockSiteData(
                BlockPos anchor,
                BlockPos patrolHubPos,
                BlockPos tavernIndoorMin,
                BlockPos tavernIndoorMax,
                BlockPos alchemistHomePos,
                BlockPos tavernDoorOutsidePos,
                List<BlockPos> rewardChestPositions,
                List<BlockPos> allStructureBlocks,
                List<UUID> ambientHorseUuids,
                Map<BlockPos, List<ItemStack>> cachedRewardLoot,
                UUID alchemistUuid
        ) {
            this.anchor = anchor;
            this.patrolHubPos = patrolHubPos;
            this.tavernIndoorMin = tavernIndoorMin;
            this.tavernIndoorMax = tavernIndoorMax;
            this.alchemistHomePos = alchemistHomePos;
            this.tavernDoorOutsidePos = tavernDoorOutsidePos;
            this.rewardChestPositions = rewardChestPositions;
            this.allStructureBlocks = allStructureBlocks;
            this.ambientHorseUuids = ambientHorseUuids;
            this.cachedRewardLoot = cachedRewardLoot;
            this.alchemistUuid = alchemistUuid;
        }
    }

    private PlainsScoutPaddockMissionHandler() {
    }

    public static PlainsScoutPaddockMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void clearAll() {
        siteMap.clear();
    }

    @Override
    public void onPlayerInSubregion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        if (progress == null || progress.isCompleted()) {
            return;
        }

        UUID instanceId = progress.missionInstanceId();
        PaddockSiteData siteData = siteMap.get(instanceId);
        long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);

        if (!progress.temporaryStructuresBuilt()) {
            MissionSiteAnchorResolver.CrossSitePlacement placement =
                    resolvePaddockPlacement(level, regionX, regionZ, subX, subZ, progress, siteSeed);
            if (placement == null) {
                return;
            }
            buildAndPopulateSite(level, regionX, regionZ, subX, subZ, placement, progress, false, player);
            return;
        }

        if (siteData == null) {
            MissionSiteAnchorResolver.CrossSitePlacement placement =
                    MissionSiteAnchorResolver.CrossSitePlacement.fromCompoundTag(progress.siteLayoutData());
            if (placement == null) {
                placement = resolvePaddockPlacement(level, regionX, regionZ, subX, subZ, progress, siteSeed);
                if (placement == null) {
                    return;
                }
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateSite(level, regionX, regionZ, subX, subZ, placement, progress, true, player);
            } else {
                siteData = rehydrateSiteData(level, regionX, regionZ, subX, subZ, placement, progress);
                siteMap.put(instanceId, siteData);
            }
            return;
        }

        long gameTime = level.getGameTime();
        if (gameTime % 20L == 0L) {
            SubregionPatrolManager.configureSubregionOccupationLoop(
                    level, regionX, regionZ, subX, subZ, siteData.patrolHubPos, false);
        }

        if (gameTime % 10L != 0L) {
            return;
        }

        syncOrProtectRewardChests(level, siteData);
        maybeRelaxAlchemistIndoorBounds(level, progress, siteData);

        if (!progress.trackedBlockPositions().isEmpty()) {
            List<BlockPos> destroyed = new ArrayList<>();
            for (BlockPos pos : progress.trackedBlockPositions()) {
                if (!level.hasChunkAt(pos)) {
                    continue;
                }
                BlockState bs = level.getBlockState(pos);
                if (bs.isAir() || bs.is(Blocks.FIRE) || bs.is(Blocks.SOUL_FIRE)) {
                    destroyed.add(pos);
                }
            }
            if (!destroyed.isEmpty()) {
                progress.trackedBlockPositions().removeAll(destroyed);
                progress.addProgress(destroyed.size());

                RegionData regions = RegionData.get(level);
                if (regions != null) {
                    regions.setDirty();
                }

                if (!checkCompletion(level, regionX, regionZ, subX, subZ, progress)) {
                    ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
                }
            }
        }
    }

    private MissionSiteAnchorResolver.CrossSitePlacement resolvePaddockPlacement(
            ServerLevel level,
            int regionX, int regionZ, int subX, int subZ,
            ActiveSubRegionProgress progress,
            long siteSeed
    ) {
        var preferred = TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType());
        return MissionSiteAnchorResolver.resolveCrossSitePlacement(
                level, regionX, regionZ, subX, subZ, siteSeed,
                PlainsMissionStructures.PADDOCK_HUB_HALF,
                PlainsMissionStructures.STABLE_TEMPLATE_SIZE, Direction.EAST, true,
                PlainsMissionStructures.TAVERN_TEMPLATE_SIZE, Direction.SOUTH, true,
                preferred
        );
    }

    private long computeSiteSeed(long worldSeed, int rx, int rz, int sx, int sz) {
        return worldSeed ^ ((long) rx * 48192736L) ^ ((long) rz * 381927361L) ^ ((long) sx * 9187L) ^ ((long) sz * 582711L);
    }

    private void buildAndPopulateSite(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            MissionSiteAnchorResolver.CrossSitePlacement placement,
            ActiveSubRegionProgress progress,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        if (isRetryRepair) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        }

        BlockPos anchor = placement.centerGround().above();
        progress.setMissionSiteAnchor(anchor);
        progress.setSiteLayoutData(placement.toCompoundTag());
        MissionSiteSnapshot snapshot = isRetryRepair
                ? MissionSiteSnapshotManager.get(instanceId)
                : MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);

        PlainsMissionStructures.ScoutPaddockResult res =
                PlainsMissionStructures.buildPlainsScoutPaddockDetailed(level, placement, snapshot);

        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.destructibleBlocks());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        int requiredDestruction = Math.max(1,
                (int) Math.ceil(res.destructibleBlocks().size() * DESTRUCTION_THRESHOLD_RATIO));
        progress.setTargetProgress(requiredDestruction);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);

        progress.trackedEntityUuids().clear();
        List<UUID> ambientHorses = new ArrayList<>();
        UUID alchemistUuid = spawnGarrisonAndHorses(
                level, instanceId, regionX, regionZ, subX, subZ, progress, res, ambientHorses);

        SubregionPatrolManager.configureSubregionOccupationLoop(
                level, regionX, regionZ, subX, subZ, res.patrolHubPos(), true);

        Map<BlockPos, List<ItemStack>> initialLoot = new LinkedHashMap<>();
        for (BlockPos chestPos : res.rewardChestPositions()) {
            initialLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }

        siteMap.put(instanceId, new PaddockSiteData(
                anchor,
                res.patrolHubPos(),
                res.tavernIndoorMin(),
                res.tavernIndoorMax(),
                res.alchemistHomePos(),
                res.tavernDoorOutsidePos(),
                res.rewardChestPositions(),
                res.allStructureBlocks(),
                ambientHorses,
                initialLoot,
                alchemistUuid
        ));

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.scout_paddock_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private UUID spawnGarrisonAndHorses(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            PlainsMissionStructures.ScoutPaddockResult res,
            List<UUID> ambientHorses
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 20.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(2);
        List<UUID> exteriorDefenders = new ArrayList<>();

        // 1. 5 Pillager Scouts roaming freely around the paddock/plaza on a distance leash
        for (BlockPos scoutPos : res.scoutSpawns()) {
            PillagerScoutEntity scout = ModEntities.PILLAGER_SCOUT.get().create(level);
            if (scout != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(
                    level, scout, instanceId, rx, rz, sx, sz, progress, scoutPos)) {
                configurePaddockScout(scout, res.patrolHubPos());
                exteriorDefenders.add(scout.getUUID());
            }
        }

        // 2. 2 Stationary Pillager Scouts hiding in the tavern attic barrel gaps to ambush passers-by
        List<BlockPos> atticSpots = res.atticAmbushSpawns();
        List<Float> atticYaws = res.atticAmbushYaws();
        for (int i = 0; i < atticSpots.size(); i++) {
            PillagerScoutEntity atticScout = ModEntities.PILLAGER_SCOUT.get().create(level);
            if (atticScout != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(
                    level, atticScout, instanceId, rx, rz, sx, sz, progress, atticSpots.get(i))) {
                float hideYaw = atticYaws.get(i);
                configureAtticAmbushScout(
                        atticScout, atticSpots.get(i), res.atticAmbushTriggerPos(), res.tavernCenterPos(), hideYaw);
            }
        }

        // 3. 2 Upgradeable Pillager Warriors guarding the Wild West tavern boardwalk porch
        float warriorYaw = res.warriorFacingYaw();
        for (BlockPos spot : res.warriorSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(
                    PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker);
            if (created instanceof Mob mob && BiomeMissionSiteHelper.placeMissionMobAtExactPos(
                    level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                mob.setYRot(warriorYaw);
                mob.setYHeadRot(warriorYaw);
                mob.yBodyRot = warriorYaw;
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, spot, 14.0D, 1.0D));
                exteriorDefenders.add(mob.getUUID());
            }
        }

        // 4. 1 Pillager Alchemist inside the 1-story Wild West tavern supporting engaged exterior defenders
        UUID alchemistUuid = null;
        PillagerAlchemistEntity alchemist = ModEntities.PILLAGER_ALCHEMIST.get().create(level);
        if (alchemist != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(
                level, alchemist, instanceId, rx, rz, sx, sz, progress, res.alchemistHomePos())) {
            BiomeMissionSiteHelper.stripWanderGoals(alchemist);
            alchemist.addTag(TAG_PADDOCK_ALCHEMIST);
            alchemist.setIndoorBounds(res.tavernIndoorMin(), res.tavernIndoorMax(), res.alchemistHomePos(), true);
            alchemist.goalSelector.addGoal(1, new AlchemistCompoundSupportGoal(
                    alchemist, exteriorDefenders, res.alchemistHomePos(), res.tavernDoorOutsidePos()));
            alchemistUuid = alchemist.getUUID();
        }

        // 5. 4 Ambient Horses (excluded from trackedEntityUuids / combat): 2 saddled in stable, 2 grazing in paddock
        for (BlockPos stallPos : res.saddledHorseSpawns()) {
            Horse horse = spawnAmbientHorse(level, stallPos, res.horseFacingYaw(), true);
            if (horse != null) {
                ambientHorses.add(horse.getUUID());
            }
        }
        for (BlockPos paddockPos : res.grazingHorseSpawns()) {
            Horse horse = spawnAmbientHorse(level, paddockPos, level.random.nextFloat() * 360.0F, false);
            if (horse != null) {
                ambientHorses.add(horse.getUUID());
            }
        }

        return alchemistUuid;
    }

    private Horse spawnAmbientHorse(ServerLevel level, BlockPos pos, float yaw, boolean saddled) {
        Horse horse = EntityType.HORSE.create(level);
        if (horse == null) {
            return null;
        }
        horse.moveTo(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D, yaw, 0.0F);
        EventHooks.finalizeMobSpawn(horse, level, level.getCurrentDifficultyAt(pos), MobSpawnType.EVENT, null);
        horse.setYRot(yaw);
        horse.setYHeadRot(yaw);
        horse.yBodyRot = yaw;
        if (saddled) {
            horse.setTamed(true);
            horse.equipSaddle(new ItemStack(Items.SADDLE), null);
        }
        horse.setPersistenceRequired();
        horse.addTag(TAG_AMBIENT_HORSE);
        if (level.addFreshEntity(horse)) {
            return horse;
        }
        return null;
    }

    private void configurePaddockScout(PillagerScoutEntity scout, BlockPos centerPos) {
        scout.addTag(TAG_PADDOCK_SCOUT);
        scout.goalSelector.getAvailableGoals().removeIf(w ->
                w.getGoal() instanceof ScoutReconGoal || w.getGoal() instanceof PaddockScoutLeashGoal);
        scout.goalSelector.addGoal(1, new PaddockScoutLeashGoal(scout, centerPos, 22.0D, 30.0D, 1.15D));

        // Replace the spyglass-gated Player targeting goal so garrison Scouts engage raiders naturally
        scout.targetSelector.getAvailableGoals().removeIf(w -> w.getGoal() instanceof NearestAttackableTargetGoal<?>);
        scout.targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(scout, Player.class, 10, true, false,
                living -> living instanceof Player p && !p.isCreative() && !p.isSpectator()));
    }

    private void configureAtticAmbushScout(
            PillagerScoutEntity scout,
            BlockPos nookPos,
            BlockPos triggerHallPos,
            BlockPos tavernCenterPos,
            float hideYaw
    ) {
        scout.addTag(TAG_ATTIC_AMBUSH_SCOUT);
        scout.setYRot(hideYaw);
        scout.setYHeadRot(hideYaw);
        scout.yBodyRot = hideYaw;
        scout.setDaggersDrawn(false);
        BiomeMissionSiteHelper.stripWanderGoals(scout);
        scout.goalSelector.getAvailableGoals().removeIf(w ->
                w.getGoal() instanceof ScoutReconGoal
                        || w.getGoal() instanceof StationaryAmbushScoutGoal
                        || w.getGoal() instanceof PaddockScoutLeashGoal);
        // Priority 1 holds stationary ambush until player passes; once sprung, priority 2 leashes around tavern
        scout.goalSelector.addGoal(1, new StationaryAmbushScoutGoal(scout, nookPos, triggerHallPos, hideYaw));
        scout.goalSelector.addGoal(2, new PaddockScoutLeashGoal(scout, tavernCenterPos, 16.0D, 24.0D, 1.15D));

        // Strip player targeting so attic ambushers remain concealed until triggered by proximity/damage/fire
        scout.targetSelector.getAvailableGoals().removeIf(w -> w.getGoal() instanceof NearestAttackableTargetGoal<?>);
    }

    private void maybeRelaxAlchemistIndoorBounds(
            ServerLevel level,
            ActiveSubRegionProgress progress,
            PaddockSiteData siteData
    ) {
        if (siteData.alchemistBoundsRelaxed || siteData.alchemistUuid == null) {
            return;
        }
        int target = Math.max(1, progress.targetProgress());
        if (progress.currentProgress() * 2 >= target) { // >= 25% overall structure burned/demolished
            Entity entity = level.getEntity(siteData.alchemistUuid);
            if (entity instanceof PillagerAlchemistEntity alchemist && alchemist.isAlive()) {
                alchemist.setIndoorBoundsEnforced(false);
                siteData.alchemistBoundsRelaxed = true;
            }
        }
    }

    private PaddockSiteData rehydrateSiteData(
            ServerLevel level,
            int rx, int rz, int sx, int sz,
            MissionSiteAnchorResolver.CrossSitePlacement placement,
            ActiveSubRegionProgress progress
    ) {
        PlainsMissionStructures.PaddockLayout layout = PlainsMissionStructures.computeLayout(placement);
        BlockPos centerGround = layout.centerGround();
        BlockPos anchor = centerGround.above();
        BlockPos tavernOrigin = layout.tavernPlaceOrigin();
        var tavernRot = layout.tavernRotation();

        int centerSurf = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, centerGround.getX(), centerGround.getZ());
        int centerSpawnY = (centerSurf != Integer.MIN_VALUE) ? centerSurf : (centerGround.getY() + 1);
        BlockPos patrolHubPos = new BlockPos(centerGround.getX(), centerSpawnY, centerGround.getZ()).immutable();
        BlockPos[] tavernBounds = MissionTemplatePlacer.transformLocalBounds(
                tavernOrigin, new BlockPos(3, 2, 3), new BlockPos(11, 4, 12), tavernRot);
        BlockPos tavernIndoorMin = tavernBounds[0];
        BlockPos tavernIndoorMax = tavernBounds[1];
        BlockPos alchemistHomePos = MissionTemplatePlacer.transformLocalPos(tavernOrigin, 7, 2, 7, tavernRot);
        BlockPos tavernDoorOutsidePos = MissionTemplatePlacer.transformLocalPos(tavernOrigin, 7, 2, 15, tavernRot);
        BlockPos atticTriggerPos = MissionTemplatePlacer.transformLocalPos(tavernOrigin, 7, 6, 9, tavernRot);

        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());
        Set<BlockPos> chestSet = new LinkedHashSet<>();

        scanFootprintIntoSets(
                level, layout.stableMinCorner(),
                layout.stableRotatedSize(), PlainsMissionStructures.STABLE_TEMPLATE_SIZE.getY(),
                mergedBlocks, chestSet);
        scanFootprintIntoSets(
                level, layout.tavernMinCorner(),
                layout.tavernRotatedSize(), PlainsMissionStructures.TAVERN_TEMPLATE_SIZE.getY(),
                mergedBlocks, chestSet);

        List<BlockPos> rewardChestPositions = new ArrayList<>(chestSet);
        List<BlockPos> allBlocks = new ArrayList<>(mergedBlocks);
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(allBlocks);

        List<UUID> exteriorDefenders = new ArrayList<>();
        PillagerAlchemistEntity foundAlchemist = null;
        int atticIdx = 0;
        List<BlockPos> atticSpots = List.of(
                MissionTemplatePlacer.transformLocalPos(tavernOrigin, 4, 6, 7, tavernRot),
                MissionTemplatePlacer.transformLocalPos(tavernOrigin, 10, 6, 7, tavernRot)
        );
        List<Float> atticYaws = List.of(
                MissionTemplatePlacer.transformYaw(-90.0F, tavernRot),
                MissionTemplatePlacer.transformYaw(90.0F, tavernRot)
        );

        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity entity = level.getEntity(uuid);
            if (!(entity instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            if (mob instanceof PillagerScoutEntity scout) {
                if (scout.getTags().contains(TAG_ATTIC_AMBUSH_SCOUT)) {
                    BlockPos nook = atticSpots.get(atticIdx % atticSpots.size());
                    float yaw = atticYaws.get(atticIdx % atticYaws.size());
                    configureAtticAmbushScout(scout, nook, atticTriggerPos, alchemistHomePos, yaw);
                    atticIdx++;
                } else {
                    configurePaddockScout(scout, patrolHubPos);
                    exteriorDefenders.add(scout.getUUID());
                }
            } else if (mob instanceof PillagerAlchemistEntity alchemist) {
                foundAlchemist = alchemist;
            } else {
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                boolean hasGuardGoal = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
                if (!hasGuardGoal) {
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, mob.blockPosition(), 14.0D, 1.0D));
                }
                exteriorDefenders.add(mob.getUUID());
            }
        }

        UUID alchemistUuid = null;
        if (foundAlchemist != null) {
            alchemistUuid = foundAlchemist.getUUID();
            BiomeMissionSiteHelper.stripWanderGoals(foundAlchemist);
            foundAlchemist.setIndoorBounds(tavernIndoorMin, tavernIndoorMax, alchemistHomePos, true);
            boolean hasSupportGoal = foundAlchemist.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof AlchemistCompoundSupportGoal);
            if (!hasSupportGoal) {
                foundAlchemist.goalSelector.addGoal(1, new AlchemistCompoundSupportGoal(
                        foundAlchemist, exteriorDefenders, alchemistHomePos, tavernDoorOutsidePos));
            }
        }

        SubregionPatrolManager.configureSubregionOccupationLoop(level, rx, rz, sx, sz, patrolHubPos, false);

        Map<BlockPos, List<ItemStack>> chestLoot = new LinkedHashMap<>();
        for (BlockPos chestPos : rewardChestPositions) {
            chestLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }

        return new PaddockSiteData(
                anchor,
                patrolHubPos,
                tavernIndoorMin,
                tavernIndoorMax,
                alchemistHomePos,
                tavernDoorOutsidePos,
                rewardChestPositions,
                allBlocks,
                new ArrayList<>(),
                chestLoot,
                alchemistUuid
        );
    }

    private static void scanFootprintIntoSets(
            ServerLevel level,
            BlockPos minCorner,
            Vec3i rotatedSize,
            int height,
            Set<BlockPos> allBlocks,
            Set<BlockPos> chestPositions
    ) {
        int rotW = rotatedSize.getX();
        int rotD = rotatedSize.getZ();
        for (int lx = 0; lx < rotW; lx++) {
            for (int lz = 0; lz < rotD; lz++) {
                for (int ly = 0; ly < height; ly++) {
                    BlockPos p = minCorner.offset(lx, ly, lz);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState bs = level.getBlockState(p);
                    if (bs.isAir()) continue;
                    BlockPos imm = p.immutable();
                    allBlocks.add(imm);
                    if (bs.is(Blocks.CHEST)) {
                        chestPositions.add(imm);
                    }
                }
            }
        }
    }

    private static void syncOrProtectRewardChests(ServerLevel level, PaddockSiteData data) {
        for (BlockPos chestPos : data.rewardChestPositions) {
            if (chestPos == null || !level.hasChunkAt(chestPos)) {
                continue;
            }
            if (level.getBlockEntity(chestPos) instanceof ChestBlockEntity) {
                data.cachedRewardLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
            } else if (data.droppedChestPositions.add(chestPos)) {
                List<ItemStack> cached = data.cachedRewardLoot.remove(chestPos);
                BiomeMissionSiteHelper.dropProtectedChestLoot(level, chestPos, cached);
            }
        }
    }

    private boolean checkCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        if (progress.currentProgress() < progress.targetProgress()
                && !progress.trackedBlockPositions().isEmpty()) {
            return false;
        }

        PaddockSiteData data = siteMap.get(progress.missionInstanceId());
        if (data != null) {
            data.victorious = true;
            Set<BlockPos> merged = new LinkedHashSet<>(progress.trackedBlockPositions());
            merged.addAll(data.allStructureBlocks);
            for (BlockPos chestPos : data.rewardChestPositions) {
                if (chestPos != null && level.hasChunkAt(chestPos)
                        && level.getBlockState(chestPos).is(Blocks.CHEST)) {
                    merged.add(chestPos.immutable());
                }
            }
            progress.trackedBlockPositions().clear();
            progress.trackedBlockPositions().addAll(merged);

            Set<BlockPos> fullMerged = new LinkedHashSet<>(progress.structureBlockPositions());
            fullMerged.addAll(merged);
            progress.structureBlockPositions().clear();
            progress.structureBlockPositions().addAll(fullMerged);
        }

        SubregionPatrolManager.clearSubregionOccupationLoop(level, regionX, regionZ, subX, subZ);

        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.scout_paddock_destroyed")
        );
        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
        return true;
    }

    @Override
    public boolean onEntityKilled(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            Faction mobFaction,
            String mobRoleName,
            Mob mob
    ) {
        if (progress == null || progress.isCompleted() || mob == null) {
            return false;
        }
        return progress.trackedEntityUuids().remove(mob.getUUID());
    }

    @Override
    public boolean onBlockBroken(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            BlockPos pos,
            BlockState state,
            ServerPlayer player
    ) {
        if (progress == null || progress.isCompleted()) {
            return false;
        }

        PaddockSiteData data = siteMap.get(progress.missionInstanceId());
        if (data != null && data.rewardChestPositions.contains(pos)) {
            if (level.getBlockEntity(pos) instanceof ChestBlockEntity chest && chest.getLootTable() != null) {
                chest.unpackLootTable(player);
            }
            if (data.droppedChestPositions.add(pos)) {
                List<ItemStack> items = BiomeMissionSiteHelper.snapshotChestItems(level, pos);
                BiomeMissionSiteHelper.dropProtectedChestLoot(level, pos, items);
                data.cachedRewardLoot.remove(pos);
            }
            return true;
        }

        if (progress.trackedBlockPositions().remove(pos)) {
            progress.incrementProgress();
            level.playSound(null, pos, SoundEvents.WOOD_BREAK, SoundSource.BLOCKS, 0.9F, 0.9F);
            level.sendParticles(ParticleTypes.CRIT, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 4, 0.2D, 0.2D, 0.2D, 0.03D);

            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }

            if (!checkCompletion(level, regionX, regionZ, subX, subZ, progress)) {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
            return true;
        }
        return false;
    }

    @Override
    public void onCleanup(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        SubregionPatrolManager.clearSubregionOccupationLoop(level, regionX, regionZ, subX, subZ);
        PaddockSiteData data = siteMap.remove(progress.missionInstanceId());
        if (data != null && !data.victorious) {
            for (BlockPos chestPos : data.rewardChestPositions) {
                if (chestPos != null && level.hasChunkAt(chestPos)
                        && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                    chest.setLootTable(null, 0L);
                    chest.clearContent();
                }
            }
            for (UUID horseId : data.ambientHorseUuids) {
                Entity horse = level.getEntity(horseId);
                if (horse != null) {
                    horse.discard();
                }
            }
        }
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
