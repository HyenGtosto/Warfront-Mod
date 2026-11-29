package com.warfront.mission.biome;

import com.warfront.ai.goal.AdvanceToLocationGoal;
import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.entity.ModEntities;
import com.warfront.entity.SupplyWagonCartEntity;
import com.warfront.entity.SupplyWagonExtensionEntity;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.AridMissionStructures;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import com.warfront.spawn.EnemyEncounterSpawner;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import com.warfront.spawn.TerrainSpawnDoctrine;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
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
 * Objective handler for ARID_EXCAVATION_SITE (Desert / Badlands Excavation Dig Site - Hard).
 * 3-stage multi-phase flow:
 * - Phase 1 (phaseIndex == 1): Eliminate all 19 initial garrison defenders (Commander, 2 Elites,
 *   4 courtyard Fighters, 8 wall Ranged, 2 Gate Cannoneers, 2 Gate Rapidbows).
 * - Phase 2 (phaseIndex == 2): 30-second fortification grace period to barricade & trap.
 * - Phase 3 (phaseIndex == 3): 120-second all-around Hold Ground using HoldTheChokepoint abstract integrity mechanics.
 */
public final class AridExcavationSiteMissionHandler implements MissionObjectiveHandler {

    private static final AridExcavationSiteMissionHandler INSTANCE = new AridExcavationSiteMissionHandler();
    private static final int TOTAL_PHASE1_GARRISON = 19;
    private static final int GRACE_SECONDS = 30;
    private static final int HOLDOUT_SECONDS = 90;
    private static final double PERIMETER_HALF_X = 13.5D;
    private static final double PERIMETER_HALF_Z = 12.5D;
    private static final double PLAYER_CONTEST_RADIUS_SQ = 24.0D * 24.0D;

    private final ConcurrentHashMap<UUID, ExcavationSiteData> siteMap = new ConcurrentHashMap<>();

    private static final class ExcavationSiteData {
        final BlockPos anchor;
        final BlockPos westGateInsidePos;
        final BlockPos westGateOutsidePos;
        final List<BlockPos> rewardChestPositions;
        final List<BlockPos> allStructureBlocks;
        final Map<BlockPos, List<ItemStack>> cachedRewardLoot;
        final Set<BlockPos> droppedChestPositions = new LinkedHashSet<>();
        final List<UUID> activeAssaultMobs = new ArrayList<>();
        UUID convoyCartUuid;
        UUID convoyExtensionUuid;
        UUID convoyLeftHorseUuid;
        UUID convoyRightHorseUuid;
        boolean convoyEscaped = false;
        int graceRemainingSeconds = GRACE_SECONDS;
        int holdoutRemainingSeconds = HOLDOUT_SECONDS;
        int defenseIntegrity = 100;
        int assaultWaveCount = 0;
        long lastWaveSpawnTick = 0L;
        boolean victorious;

        ExcavationSiteData(
                BlockPos anchor,
                BlockPos westGateInsidePos,
                BlockPos westGateOutsidePos,
                List<BlockPos> rewardChestPositions,
                List<BlockPos> allStructureBlocks,
                Map<BlockPos, List<ItemStack>> cachedRewardLoot
        ) {
            this.anchor = anchor;
            this.westGateInsidePos = westGateInsidePos;
            this.westGateOutsidePos = westGateOutsidePos;
            this.rewardChestPositions = rewardChestPositions;
            this.allStructureBlocks = allStructureBlocks;
            this.cachedRewardLoot = cachedRewardLoot;
        }
    }

    private AridExcavationSiteMissionHandler() {
    }

    public static AridExcavationSiteMissionHandler getInstance() {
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
        ExcavationSiteData data = siteMap.get(instanceId);

        if (!progress.temporaryStructuresBuilt()) {
            long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);
            BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(
                    level, regionX, regionZ, subX, subZ, siteSeed, 29, 27,
                    TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType())
            );
            if (anchor == null) {
                return;
            }
            buildAndPopulateSite(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
            return;
        }

        if (data == null) {
            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);
                anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(
                        level, regionX, regionZ, subX, subZ, siteSeed, 29, 27,
                        TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType())
                );
                if (anchor == null) {
                    return;
                }
                progress.setMissionSiteAnchor(anchor);
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateSite(level, regionX, regionZ, subX, subZ, progress, anchor, true, player);
            } else {
                data = rehydrateSiteData(level, regionX, regionZ, anchor, progress);
                siteMap.put(instanceId, data);
            }
            return;
        }

        long now = level.getGameTime();
        if (now % 10L == 0L) {
            syncOrProtectRewardChests(level, data);
        }

        if (progress.phaseIndex() <= 1) {
            if (now % 20L == 0L) {
                boolean hasLivingPhase1 = false;
                var it = progress.trackedEntityUuids().iterator();
                while (it.hasNext()) {
                    UUID uuid = it.next();
                    Entity ent = level.getEntity(uuid);
                    if (ent != null && ent.isAlive()) {
                        hasLivingPhase1 = true;
                    } else if (level.hasChunkAt(data.anchor)) {
                        it.remove();
                    }
                }
                if (!hasLivingPhase1 && (progress.trackedEntityUuids().isEmpty()
                        || progress.currentProgress() >= progress.targetProgress())) {
                    beginGracePhase(level, regionX, regionZ, subX, subZ, progress, data);
                }
            }
            return;
        }

        if (now % 20L != 0L) {
            return;
        }

        if (progress.phaseIndex() == 2) {
            data.graceRemainingSeconds = Math.max(0, data.graceRemainingSeconds - 1);
            progress.setCurrentProgress(data.graceRemainingSeconds);
            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }
            if (data.graceRemainingSeconds <= 0) {
                beginHoldoutPhase(level, regionX, regionZ, subX, subZ, progress, data, now);
            } else {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
            return;
        }

        // Phase 3: 120s Hold Ground with abstract defense integrity + all-around counter-assault
        data.activeAssaultMobs.removeIf(uuid -> {
            Entity e = level.getEntity(uuid);
            return e == null || !e.isAlive();
        });

        long waveInterval = data.convoyEscaped ? 350L : 500L;
        long minRefillGap = data.convoyEscaped ? 84L : 120L;
        boolean shouldSpawnWave = (now - data.lastWaveSpawnTick >= waveInterval)
                || (data.activeAssaultMobs.size() <= 1 && (now - data.lastWaveSpawnTick >= minRefillGap));
        if (shouldSpawnWave) {
            spawnAllAroundAssaultWave(level, regionX, regionZ, subX, subZ, progress, data, now);
        }

        double centerX = data.anchor.getX() + 0.5D;
        double centerZ = data.anchor.getZ() + 0.5D;
        int invadersInsidePerimeter = 0;
        for (UUID mobUuid : data.activeAssaultMobs) {
            Entity e = level.getEntity(mobUuid);
            if (e != null && e.isAlive()) {
                if (Math.abs(e.getX() - centerX) <= PERIMETER_HALF_X
                        && Math.abs(e.getZ() - centerZ) <= PERIMETER_HALF_Z) {
                    invadersInsidePerimeter++;
                }
            }
        }

        boolean playerContesting = false;
        for (ServerPlayer sp : level.players()) {
            if (sp.isAlive() && !sp.isSpectator()
                    && sp.distanceToSqr(data.anchor.getX(), data.anchor.getY(), data.anchor.getZ()) <= PLAYER_CONTEST_RADIUS_SQ) {
                playerContesting = true;
                break;
            }
        }

        if (invadersInsidePerimeter > 0) {
            data.defenseIntegrity = Math.max(0, data.defenseIntegrity - invadersInsidePerimeter);
        } else if (playerContesting && data.defenseIntegrity < 100) {
            data.defenseIntegrity = Math.min(100, data.defenseIntegrity + 1);
        }

        progress.setCurrentProgress(data.defenseIntegrity);

        if (data.defenseIntegrity <= 0) {
            ActiveCampaignMissionManager.failMission(level, regionX, regionZ, subX, subZ, progress,
                    Component.translatable("log.warfront.mission.excavation_overrun_reason"));
            siteMap.remove(instanceId);
            return;
        }

        if (data.defenseIntegrity <= 35 && player != null) {
            player.displayClientMessage(
                    Component.translatable("chat.warfront.mission.defense_integrity_critical", data.defenseIntegrity),
                    true
            );
        }

        data.holdoutRemainingSeconds = Math.max(0, data.holdoutRemainingSeconds - 1);
        progress.setSecondaryCurrentProgress(data.holdoutRemainingSeconds);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }

        if (data.holdoutRemainingSeconds <= 0 && data.defenseIntegrity > 0) {
            completeExcavationVictory(level, regionX, regionZ, subX, subZ, progress, data);
        } else {
            ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
        }
    }

    private long computeSiteSeed(long worldSeed, int rx, int rz, int sx, int sz) {
        return worldSeed ^ ((long) rx * 38271821L) ^ ((long) rz * 192837465L) ^ ((long) sx * 5281L) ^ ((long) sz * 619283L);
    }

    private void buildAndPopulateSite(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            BlockPos anchor,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        if (isRetryRepair) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        }

        progress.setMissionSiteAnchor(anchor);
        MissionSiteSnapshot snapshot = isRetryRepair
                ? MissionSiteSnapshotManager.get(instanceId)
                : MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);

        AridMissionStructures.ExcavationSiteResult res = AridMissionStructures.buildAridExcavationSiteDetailed(
                level, regionX, regionZ, subX, subZ, anchor, snapshot);

        progress.trackedBlockPositions().clear();
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        progress.trackedEntityUuids().clear();
        spawnPhase1Garrison(level, instanceId, regionX, regionZ, subX, subZ, progress, res);
        int garrisonTarget = progress.trackedEntityUuids().isEmpty()
                ? TOTAL_PHASE1_GARRISON
                : progress.trackedEntityUuids().size();

        progress.setTargetProgress(garrisonTarget);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);

        Map<BlockPos, List<ItemStack>> initialLoot = new LinkedHashMap<>();
        for (BlockPos chestPos : res.rewardChestPositions()) {
            initialLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }

        ExcavationSiteData data = new ExcavationSiteData(
                anchor,
                res.westGateInsidePos(),
                res.westGateOutsidePos(),
                res.rewardChestPositions(),
                res.allStructureBlocks(),
                initialLoot
        );
        spawnStationaryOreConvoy(level, instanceId, regionX, regionZ, subX, subZ, res, data);
        siteMap.put(instanceId, data);

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.excavation_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnPhase1Garrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            AridMissionStructures.ExcavationSiteResult res
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 50.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(12);

        // 1. Short Commander House: 1 Commander
        spawnPostMob(level, ModEntities.PILLAGER_COMMANDER.get().create(level),
                instanceId, rx, rz, sx, sz, progress, res.commanderSpawn(), 5.0D, 0.0F);

        // 2. Courtyard: 2 Armored Elites
        for (BlockPos spot : res.eliteSpawns()) {
            spawnPostMob(level, ModEntities.PILLAGER_ELITE.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, spot, 12.0D, level.random.nextFloat() * 360.0F);
        }

        // 3. Courtyard: 4 Fighters (upgradeable)
        for (BlockPos spot : res.warriorSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress,
                        spot, 12.0D, level.random.nextFloat() * 360.0F);
            }
        }

        // 4. Perimeter Walls (8 Marksmen - 2 per wall, upgradeable, tight 1.5D leash)
        float[] wallYaws = new float[] { 180.0F, 180.0F, 0.0F, 0.0F, 90.0F, 90.0F, -90.0F, -90.0F };
        List<BlockPos> wallSpots = res.wallMarksmanSpawns();
        for (int i = 0; i < wallSpots.size(); i++) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress,
                        wallSpots.get(i), 1.5D, wallYaws[i % wallYaws.length]);
            }
        }

        // 5. Twin Gatehouses: 1 Cannoneer + 1 Rapidbow atop West Gatehouse and East Gatehouse
        float[] gateYaws = new float[] { 90.0F, -90.0F };
        List<BlockPos> canSpots = res.gateCannoneerSpawns();
        for (int i = 0; i < canSpots.size(); i++) {
            spawnPostMob(level, ModEntities.PILLAGER_CANNONEER.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, canSpots.get(i), 1.5D, gateYaws[i % gateYaws.length]);
        }
        List<BlockPos> rapSpots = res.gateRapidbowSpawns();
        for (int i = 0; i < rapSpots.size(); i++) {
            spawnPostMob(level, ModEntities.PILLAGER_RAPIDBOW.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, rapSpots.get(i), 1.5D, gateYaws[i % gateYaws.length]);
        }
    }

    private void spawnPostMob(
            ServerLevel level,
            Mob mob,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos spot,
            double leashRadius,
            float yaw
    ) {
        if (mob == null || spot == null) {
            return;
        }
        if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spot)) {
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            mob.setYRot(yaw);
            mob.setYHeadRot(yaw);
            mob.yBodyRot = yaw;
            mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, spot, leashRadius, 1.0D));
        }
    }

    private void spawnStationaryOreConvoy(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            AridMissionStructures.ExcavationSiteResult res,
            ExcavationSiteData data
    ) {
        BlockPos cartPos = res.convoyCartPos();
        if (cartPos == null) {
            return;
        }
        String convoyTag = convoyTag(instanceId);
        float yaw = 180.0F; // Facing North toward West gate entrance corridor (Z=13)
        double cartX = cartPos.getX() + 0.5D;
        double cartY = cartPos.getY();
        double cartZ = cartPos.getZ() - 0.4D;

        SupplyWagonCartEntity cart = ModEntities.SUPPLY_WAGON_CART.get().create(level);
        if (cart == null) {
            return;
        }
        cart.moveTo(cartX, cartY, cartZ, yaw, 0.0F);
        cart.setYRot(yaw);
        cart.setYHeadRot(yaw);
        cart.yBodyRot = yaw;
        cart.setConvoySubregion(rx, rz, sx, sz);
        cart.setStationaryMode(true);
        cart.setCustomEscapeMission(true);
        cart.setSkipWaypointWait(true);
        cart.setPersistenceRequired();
        cart.addTag(convoyTag);
        if (!level.addFreshEntity(cart)) {
            return;
        }
        data.convoyCartUuid = cart.getUUID();

        // 2 harnessed horses directly ahead of cart (Z = cartZ - 3.6)
        Horse leftHorse = spawnConvoyHorse(level, cartX + 0.95D, cartY, cartZ - 3.6D, yaw, convoyTag);
        Horse rightHorse = spawnConvoyHorse(level, cartX - 0.95D, cartY, cartZ - 3.6D, yaw, convoyTag);
        data.convoyLeftHorseUuid = (leftHorse != null) ? leftHorse.getUUID() : null;
        data.convoyRightHorseUuid = (rightHorse != null) ? rightHorse.getUUID() : null;
        cart.setHorses(data.convoyLeftHorseUuid, data.convoyRightHorseUuid);

        // Hitched rear extension trailer (Z = cartZ + 4.4) stocked with excavation ore loot
        SupplyWagonExtensionEntity extension = ModEntities.SUPPLY_WAGON_EXTENSION.get().create(level);
        if (extension != null) {
            extension.moveTo(cartX, cartY + 0.05D, cartZ + 4.4D, yaw, 0.0F);
            extension.setYRot(yaw);
            extension.setYHeadRot(yaw);
            extension.yBodyRot = yaw;
            extension.setCartWagonUuid(cart.getUUID());
            extension.setLootTableKey(AridMissionStructures.LOOT_ARID_EXCAVATION_ORES);
            extension.initRandomLoot();
            extension.setPersistenceRequired();
            extension.addTag(convoyTag);
            if (level.addFreshEntity(extension)) {
                cart.setExtensionWagon(extension.getUUID());
                data.convoyExtensionUuid = extension.getUUID();
            }
        }
    }

    private Horse spawnConvoyHorse(ServerLevel level, double x, double y, double z, float yaw, String convoyTag) {
        Horse horse = EntityType.HORSE.create(level);
        if (horse == null) {
            return null;
        }
        horse.moveTo(x, y, z, yaw, 0.0F);
        horse.setYRot(yaw);
        horse.setYHeadRot(yaw);
        horse.yBodyRot = yaw;
        horse.setTamed(true);
        horse.equipSaddle(new ItemStack(Items.SADDLE), null);
        horse.goalSelector.getAvailableGoals().clear();
        horse.targetSelector.getAvailableGoals().clear();
        horse.setPersistenceRequired();
        horse.addTag("warfront_convoy_horse");
        horse.addTag(convoyTag);
        return level.addFreshEntity(horse) ? horse : null;
    }

    private static String convoyTag(UUID instanceId) {
        return "warfront_excavation_convoy_" + instanceId;
    }

    private void beginGracePhase(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ExcavationSiteData data
    ) {
        data.graceRemainingSeconds = GRACE_SECONDS;
        progress.setPhaseIndex(2);
        progress.setTargetProgress(GRACE_SECONDS);
        progress.setCurrentProgress(GRACE_SECONDS);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);

        level.playSound(null, data.anchor.getX(), data.anchor.getY(), data.anchor.getZ(),
                SoundEvents.BELL_RESONATE, SoundSource.HOSTILE, 2.0F, 0.9F);
        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.excavation_grace_start", GRACE_SECONDS)
        );

        launchEscapingConvoy(level, regionX, regionZ, subX, subZ, progress, data);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void launchEscapingConvoy(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ExcavationSiteData data
    ) {
        if (data.convoyCartUuid == null) {
            return;
        }
        Entity cartEnt = level.getEntity(data.convoyCartUuid);
        if (!(cartEnt instanceof SupplyWagonCartEntity cart) || !cart.isAlive() || !cart.hasHorses()) {
            return;
        }

        int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subCenterZ = subMinZ + SubRegionPos.SUBREGION_SIZE_BLOCKS / 2;

        int targetX = subMinX + 3;
        int targetZ = (data.anchor.getZ() >= subCenterZ)
                ? (subMinZ + 4)
                : (subMinZ + SubRegionPos.SUBREGION_SIZE_BLOCKS - 4);
        int targetY = EnemyEncounterSpawner.findDryLandSurfaceY(level, targetX, targetZ);
        if (targetY == Integer.MIN_VALUE) {
            targetY = data.anchor.getY();
        }
        BlockPos westBorderGoal = new BlockPos(targetX, targetY, targetZ);

        cart.setCustomEscapeMission(true);
        cart.setSkipWaypointWait(true);
        cart.setCustomWaypoints(List.of(data.westGateInsidePos, data.westGateOutsidePos, westBorderGoal));
        cart.setOnEscapedCallback(() -> onConvoyEscaped(level, regionX, regionZ, progress, data));
        cart.setStationaryMode(false);

        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.excavation_convoy_fleeing")
        );
    }

    private void onConvoyEscaped(
            ServerLevel level,
            int regionX, int regionZ,
            ActiveSubRegionProgress progress,
            ExcavationSiteData data
    ) {
        if (data.convoyEscaped || progress.isCompleted()) {
            return;
        }
        data.convoyEscaped = true;
        discardConvoyEntities(level, data);

        level.playSound(null, data.anchor.getX(), data.anchor.getY(), data.anchor.getZ(),
                SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 2.5F, 0.85F);
        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.excavation_convoy_escaped")
        );
    }

    private void discardConvoyEntities(ServerLevel level, ExcavationSiteData data) {
        if (data.convoyExtensionUuid != null) {
            Entity ext = level.getEntity(data.convoyExtensionUuid);
            if (ext instanceof SupplyWagonExtensionEntity extWagon) {
                extWagon.getInventory().clearContent();
            }
            if (ext != null) {
                ext.discard();
            }
        }
        if (data.convoyLeftHorseUuid != null) {
            Entity lh = level.getEntity(data.convoyLeftHorseUuid);
            if (lh != null) lh.discard();
        }
        if (data.convoyRightHorseUuid != null) {
            Entity rh = level.getEntity(data.convoyRightHorseUuid);
            if (rh != null) rh.discard();
        }
        if (data.convoyCartUuid != null) {
            Entity cart = level.getEntity(data.convoyCartUuid);
            if (cart != null) cart.discard();
        }
    }

    private void beginHoldoutPhase(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ExcavationSiteData data,
            long now
    ) {
        data.defenseIntegrity = 100;
        data.holdoutRemainingSeconds = HOLDOUT_SECONDS;
        progress.setPhaseIndex(3);
        progress.setTargetProgress(100);
        progress.setCurrentProgress(100);
        progress.setSecondaryTargetProgress(HOLDOUT_SECONDS);
        progress.setSecondaryCurrentProgress(HOLDOUT_SECONDS);

        level.playSound(null, data.anchor.getX(), data.anchor.getY(), data.anchor.getZ(),
                SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 2.5F, 1.0F);
        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.excavation_assault_start", HOLDOUT_SECONDS)
        );

        spawnAllAroundAssaultWave(level, regionX, regionZ, subX, subZ, progress, data, now);
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnAllAroundAssaultWave(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ExcavationSiteData data,
            long now
    ) {
        data.assaultWaveCount++;
        data.lastWaveSpawnTick = now;

        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(regionX, regionZ).resistance() : 50.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(6);

        // Converge from all 4 sides around the perimeter
        int[][] dirs = new int[][] { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
        int waveSize = 5 + (data.assaultWaveCount % 2); // 5 or 6 attackers per wave

        for (int i = 0; i < waveSize; i++) {
            int[] d = dirs[(i + data.assaultWaveCount) % dirs.length];
            int dist = 23 + level.random.nextInt(6);
            int spread = level.random.nextInt(13) - 6;
            int spawnX = data.anchor.getX() + d[0] * dist + (d[0] == 0 ? spread : 0);
            int spawnZ = data.anchor.getZ() + d[1] * dist + (d[1] == 0 ? spread : 0);

            int spawnY = EnemyEncounterSpawner.findDryLandSurfaceY(level, spawnX, spawnZ);
            if (spawnY == Integer.MIN_VALUE) {
                spawnY = data.anchor.getY();
            }

            Mob mob;
            if (i == waveSize - 1) {
                mob = ModEntities.PILLAGER_ELITE.get().create(level);
            } else if (i % 2 == 1) {
                Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
                mob = (created instanceof Mob m) ? m : ModEntities.PILLAGER_MARKSMAN.get().create(level);
            } else {
                Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker);
                mob = (created instanceof Mob m) ? m : ModEntities.PILLAGER_WARRIOR.get().create(level);
            }

            if (mob == null) {
                continue;
            }

            BlockPos spawnPos = new BlockPos(spawnX, spawnY, spawnZ);
            mob.moveTo(spawnX + 0.5D, spawnY, spawnZ + 0.5D, level.random.nextFloat() * 360.0F, 0.0F);
            EventHooks.finalizeMobSpawn(mob, level, level.getCurrentDifficultyAt(spawnPos), MobSpawnType.EVENT, null);
            mob.setPersistenceRequired();
            mob.getPersistentData().putBoolean("preventActiveDespawn", true);

            if (level.addFreshEntity(mob)) {
                mob.addTag("warfront_mission");
                mob.addTag("warfront_defense_invader");
                mob.getPersistentData().putBoolean("isMissionMob", true);
                mob.getPersistentData().putUUID("missionInstanceId", progress.missionInstanceId());
                mob.getPersistentData().putInt("originRegionX", regionX);
                mob.getPersistentData().putInt("originRegionZ", regionZ);
                mob.getPersistentData().putInt("originSubX", subX);
                mob.getPersistentData().putInt("originSubZ", subZ);
                mob.getPersistentData().putInt("faction", progress.targetFaction().id());
                mob.goalSelector.addGoal(1, new AdvanceToLocationGoal(mob, data.anchor.getX(), data.anchor.getZ(), 1.15D));

                progress.trackedEntityUuids().add(mob.getUUID());
                data.activeAssaultMobs.add(mob.getUUID());
            }
        }
    }

    private void completeExcavationVictory(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ExcavationSiteData data
    ) {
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

        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.excavation_secured")
        );
        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
    }

    private ExcavationSiteData rehydrateSiteData(
            ServerLevel level,
            int regionX, int regionZ,
            BlockPos anchor,
            ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int groundY = anchor.getY() - 1;
        int bz = anchor.getZ();

        BlockPos surfaceOrigin = new BlockPos(bx - 14, groundY, bz - 13);
        BlockPos westGateInsidePos = surfaceOrigin.offset(5, 1, 13).immutable();
        BlockPos westGateOutsidePos = surfaceOrigin.offset(-5, 1, 13).immutable();
        Set<BlockPos> chestSet = new LinkedHashSet<>();

        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());
        for (int dx = -15; dx <= 15; dx++) {
            for (int dz = -14; dz <= 14; dz++) {
                int localX = dx + 14;
                int localZ = dz + 13;
                boolean inFortFloor = (localX >= 0 && localX <= 28 && localZ >= 0 && localZ <= 26);
                for (int dy = 0; dy <= 9; dy++) {
                    if (dy == 0 && !inFortFloor) {
                        continue;
                    }
                    BlockPos p = new BlockPos(bx + dx, groundY + dy, bz + dz);
                    if (level.hasChunkAt(p)) {
                        BlockState bs = level.getBlockState(p);
                        if (!bs.isAir()) {
                            BlockPos imm = p.immutable();
                            mergedBlocks.add(imm);
                            if (bs.is(Blocks.CHEST)) {
                                chestSet.add(imm);
                            }
                        }
                    }
                }
            }
        }
        // Also sweep underground pit shell (dy = -11..-1, radius <= 5)
        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                int r2 = dx * dx + dz * dz;
                for (int dy = -11; dy <= -1; dy++) {
                    int py = dy + 11;
                    int d3sq = r2 + (int) Math.pow(Math.max(0, 5 - py), 2);
                    if ((py >= 5 && r2 > 26) || (py < 5 && d3sq > 26)) {
                        continue;
                    }
                    BlockPos p = new BlockPos(bx + dx, groundY + dy, bz + dz);
                    if (level.hasChunkAt(p)) {
                        mergedBlocks.add(p.immutable());
                    }
                }
            }
        }
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(mergedBlocks);

        List<BlockPos> rewardChestPositions = new ArrayList<>(chestSet);
        Map<BlockPos, List<ItemStack>> chestLoot = new LinkedHashMap<>();
        for (BlockPos chestPos : rewardChestPositions) {
            chestLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }

        ExcavationSiteData data = new ExcavationSiteData(
                anchor,
                westGateInsidePos,
                westGateOutsidePos,
                rewardChestPositions,
                new ArrayList<>(mergedBlocks),
                chestLoot
        );

        String tag = convoyTag(progress.missionInstanceId());
        AABB searchBox = new AABB(anchor).inflate(72.0D, 32.0D, 72.0D);
        for (SupplyWagonCartEntity cart : level.getEntitiesOfClass(SupplyWagonCartEntity.class, searchBox,
                c -> c.getTags().contains(tag))) {
            data.convoyCartUuid = cart.getUUID();
            data.convoyExtensionUuid = cart.getExtensionWagonUuid();
            data.convoyLeftHorseUuid = cart.getLeftHorseUuid();
            data.convoyRightHorseUuid = cart.getRightHorseUuid();
            cart.setOnEscapedCallback(() -> onConvoyEscaped(level, regionX, regionZ, progress, data));
            break;
        }

        if (progress.phaseIndex() == 2) {
            data.graceRemainingSeconds = Math.max(1, progress.currentProgress());
        } else if (progress.phaseIndex() >= 3) {
            data.defenseIntegrity = progress.currentProgress() > 0 ? progress.currentProgress() : 100;
            data.holdoutRemainingSeconds = progress.secondaryCurrentProgress() > 0
                    ? progress.secondaryCurrentProgress()
                    : HOLDOUT_SECONDS;
        }

        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity entity = level.getEntity(uuid);
            if (!(entity instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            if (progress.phaseIndex() >= 3) {
                data.activeAssaultMobs.add(uuid);
                boolean hasAdvance = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof AdvanceToLocationGoal);
                if (!hasAdvance) {
                    mob.goalSelector.addGoal(1, new AdvanceToLocationGoal(mob, anchor.getX(), anchor.getZ(), 1.15D));
                }
            } else {
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                boolean hasGuardGoal = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
                if (!hasGuardGoal) {
                    double leash = (mob.getY() >= groundY + 4) ? 1.5D
                            : (mob.getType() == ModEntities.PILLAGER_COMMANDER.get() ? 5.0D : 12.0D);
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, mob.blockPosition(), leash, 1.0D));
                }
            }
        }

        return data;
    }

    private static void syncOrProtectRewardChests(ServerLevel level, ExcavationSiteData data) {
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

        ExcavationSiteData data = siteMap.get(progress.missionInstanceId());
        if (progress.phaseIndex() >= 3 && data != null) {
            boolean removed = data.activeAssaultMobs.remove(mob.getUUID());
            progress.trackedEntityUuids().remove(mob.getUUID());
            if (removed) {
                data.defenseIntegrity = Math.min(100, data.defenseIntegrity + 3);
                progress.setCurrentProgress(data.defenseIntegrity);
                RegionData regions = RegionData.get(level);
                if (regions != null) {
                    regions.setDirty();
                }
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
                return true;
            }
            return false;
        }

        if (progress.trackedEntityUuids().remove(mob.getUUID())) {
            if (progress.phaseIndex() <= 1 && progress.currentProgress() < progress.targetProgress()) {
                progress.incrementProgress();
            }
            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }
            if (progress.phaseIndex() <= 1 && data != null
                    && (progress.trackedEntityUuids().isEmpty() || progress.currentProgress() >= progress.targetProgress())) {
                beginGracePhase(level, regionX, regionZ, subX, subZ, progress, data);
            } else {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
            return true;
        }
        return false;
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

        ExcavationSiteData data = siteMap.get(progress.missionInstanceId());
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
        return false;
    }

    @Override
    public void onCleanup(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        ExcavationSiteData data = siteMap.remove(progress.missionInstanceId());
        if (data != null && !data.victorious) {
            for (BlockPos chestPos : data.rewardChestPositions) {
                if (chestPos != null && level.hasChunkAt(chestPos)
                        && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                    chest.setLootTable(null, 0L);
                    chest.clearContent();
                }
            }
            discardConvoyEntities(level, data);
        }
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
