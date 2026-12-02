package com.warfront.mission.biome;

import com.warfront.ai.goal.TrenchGarrisonLeashGoal;
import com.warfront.entity.ModEntities;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.TundraHeatingFurnaceBuilder;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import com.warfront.spawn.SubregionPatrolManager;
import com.warfront.spawn.TerrainSpawnDoctrine;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objective handler for TUNDRA_HEATING_FURNACE (Hard):
 * Dual concurrent objectives (both required for victory):
 * 1. Eliminate all 12 garrison defenders leashed inside the walled compound.
 * 2. Sabotage 35% of the central heating furnace blocks.
 * Breaking any furnace block sounds an alarm and routes subregion patrol squads inside the walls.
 */
public final class TundraHeatingFurnaceMissionHandler implements MissionObjectiveHandler {

    private static final TundraHeatingFurnaceMissionHandler INSTANCE = new TundraHeatingFurnaceMissionHandler();
    private static final double FURNACE_DESTRUCTION_RATIO = 0.35D;
    private static final long PATROL_REFRESH_TICKS = 40L;

    private final ConcurrentHashMap<UUID, FurnaceSiteData> siteMap = new ConcurrentHashMap<>();

    private static final class FurnaceSiteData {
        final TundraHeatingFurnaceBuilder.FurnaceSiteLayout layout;
        final Set<BlockPos> remainingFurnaceBlocks;
        final int totalFurnaceBlocks;
        final int requiredFurnaceDestroyed;
        final List<BlockPos> rewardChestPositions;
        final List<BlockPos> allStructureBlocks;
        final Map<BlockPos, List<ItemStack>> cachedRewardLoot = new LinkedHashMap<>();
        final Set<BlockPos> droppedChestPositions = new LinkedHashSet<>();
        boolean alarmTriggered;
        boolean victorious;

        FurnaceSiteData(
                TundraHeatingFurnaceBuilder.FurnaceSiteLayout layout,
                List<BlockPos> remainingFurnaceBlocks,
                int totalFurnaceBlocks,
                int requiredFurnaceDestroyed,
                List<BlockPos> rewardChestPositions,
                List<BlockPos> allStructureBlocks,
                boolean alarmTriggered
        ) {
            this.layout = layout;
            this.remainingFurnaceBlocks = new LinkedHashSet<>(remainingFurnaceBlocks);
            this.totalFurnaceBlocks = totalFurnaceBlocks;
            this.requiredFurnaceDestroyed = requiredFurnaceDestroyed;
            this.rewardChestPositions = new ArrayList<>(rewardChestPositions);
            this.allStructureBlocks = new ArrayList<>(allStructureBlocks);
            this.alarmTriggered = alarmTriggered;
        }
    }

    private TundraHeatingFurnaceMissionHandler() {
    }

    public static TundraHeatingFurnaceMissionHandler getInstance() {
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
        FurnaceSiteData data = siteMap.get(instanceId);
        long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);

        if (!progress.temporaryStructuresBuilt()) {
            TundraHeatingFurnaceBuilder.FurnaceSiteLayout layout = TundraHeatingFurnaceBuilder.resolveLayout(
                    level, regionX, regionZ, subX, subZ, siteSeed,
                    TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
            buildAndPopulateSite(level, regionX, regionZ, subX, subZ, layout, progress, false, player);
            return;
        }

        if (data == null) {
            TundraHeatingFurnaceBuilder.FurnaceSiteLayout layout =
                    TundraHeatingFurnaceBuilder.FurnaceSiteLayout.fromCompoundTag(progress.siteLayoutData());
            if (layout == null) {
                layout = TundraHeatingFurnaceBuilder.resolveLayout(
                        level, regionX, regionZ, subX, subZ, siteSeed,
                        TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
            }
            if (progress.phaseIndex() == 0) {
                buildAndPopulateSite(level, regionX, regionZ, subX, subZ, layout, progress, true, player);
            } else {
                data = rehydrateSiteData(level, regionX, regionZ, subX, subZ, layout, progress);
                siteMap.put(instanceId, data);
            }
            return;
        }

        long now = level.getGameTime();
        if (now % 10L != 0L) {
            return;
        }

        syncOrProtectRewardChests(level, data);

        boolean changed = false;
        int brokenNow = 0;
        var it = data.remainingFurnaceBlocks.iterator();
        while (it.hasNext()) {
            BlockPos pos = it.next();
            if (level.hasChunkAt(pos) && level.getBlockState(pos).isAir()) {
                it.remove();
                progress.trackedBlockPositions().remove(pos);
                brokenNow++;
                changed = true;
            }
        }
        if (brokenNow > 0) {
            int totalBroken = Math.max(0, data.totalFurnaceBlocks - data.remainingFurnaceBlocks.size());
            progress.setSecondaryCurrentProgress(totalBroken);
            if (!data.alarmTriggered) {
                triggerFurnaceAlarm(level, regionX, regionZ, subX, subZ, progress, data);
            }
        }

        if (progress.trackedEntityUuids().removeIf(uuid -> {
            Entity e = level.getEntity(uuid);
            return e == null || !e.isAlive();
        })) {
            int killed = Math.clamp(progress.targetProgress() - progress.trackedEntityUuids().size(), 0, progress.targetProgress());
            if (killed > progress.currentProgress()) {
                progress.setCurrentProgress(killed);
                changed = true;
            }
        }

        if (data.alarmTriggered && now % PATROL_REFRESH_TICKS == 0L) {
            SubregionPatrolManager.redirectSubregionSquadsToTarget(
                    level, regionX, regionZ, subX, subZ, data.layout.patrolRallyPos(), false);
        }

        if (changed) {
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();
            if (!checkCompletion(level, regionX, regionZ, subX, subZ, progress)) {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
        }
    }

    private long computeSiteSeed(long worldSeed, int rx, int rz, int sx, int sz) {
        return worldSeed ^ ((long) rx * 73856093L) ^ ((long) rz * 19349663L) ^ ((long) sx * 83492791L) ^ ((long) sz * 2971215073L);
    }

    private void buildAndPopulateSite(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            TundraHeatingFurnaceBuilder.FurnaceSiteLayout layout,
            ActiveSubRegionProgress progress,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        if (isRetryRepair) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
            SubregionPatrolManager.clearSubregionOccupationLoop(level, regionX, regionZ, subX, subZ);
        }

        MissionSiteSnapshot snapshot = isRetryRepair
                ? MissionSiteSnapshotManager.get(instanceId)
                : MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);

        TundraHeatingFurnaceBuilder.FurnaceBuildResult res =
                TundraHeatingFurnaceBuilder.buildFurnaceSite(level, layout, snapshot);

        int totalFurnace = Math.max(1, res.furnaceBlocks().size());
        int requiredFurnace = Math.max(1, (int) Math.ceil(totalFurnace * FURNACE_DESTRUCTION_RATIO));

        progress.setMissionSiteAnchor(res.anchor());
        progress.setSiteLayoutData(layout.toCompoundTag());
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.furnaceBlocks());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);
        progress.trackedEntityUuids().clear();

        FurnaceSiteData data = new FurnaceSiteData(
                layout,
                res.furnaceBlocks(),
                totalFurnace,
                requiredFurnace,
                res.rewardChestPositions(),
                res.allStructureBlocks(),
                false
        );

        spawnGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, layout, res);

        for (BlockPos chestPos : res.rewardChestPositions()) {
            data.cachedRewardLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }
        siteMap.put(instanceId, data);

        int garrisonCount = Math.max(1, progress.trackedEntityUuids().size());
        progress.setTargetProgress(garrisonCount);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(requiredFurnace);
        progress.setSecondaryCurrentProgress(0);

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.furnace_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) regions.setDirty();
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            TundraHeatingFurnaceBuilder.FurnaceSiteLayout layout,
            TundraHeatingFurnaceBuilder.FurnaceBuildResult res
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 60.0F;
        SquadUpgradeTracker fighterUpgrades = new SquadUpgradeTracker(Math.max(1, res.warriorSpawns().size()));
        SquadUpgradeTracker rangedUpgrades = new SquadUpgradeTracker(Math.max(1, res.marksmanSpawns().size()));
        List<BoundingBox> leashBoxes = List.of(layout.interiorLeashBox());

        // 1. Commander
        spawnCourtyardMob(level, ModEntities.PILLAGER_COMMANDER.get().create(level),
                instanceId, rx, rz, sx, sz, progress, res.commanderSpawn(), leashBoxes);

        // 2. Ironclads (2)
        for (BlockPos pos : res.ironcladSpawns()) {
            spawnCourtyardMob(level, ModEntities.PILLAGER_IRONCLAD.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, pos, leashBoxes);
        }

        // 3. Warriors (3, upgradeable to Legionnaires)
        for (BlockPos pos : res.warriorSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, fighterUpgrades);
            Mob mob = (created instanceof Mob m) ? m : ModEntities.PILLAGER_WARRIOR.get().create(level);
            spawnCourtyardMob(level, mob, instanceId, rx, rz, sx, sz, progress, pos, leashBoxes);
        }

        // 4. Marksmen (2, upgradeable to Riflemen)
        for (BlockPos pos : res.marksmanSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, rangedUpgrades);
            Mob mob = (created instanceof Mob m) ? m : ModEntities.PILLAGER_MARKSMAN.get().create(level);
            spawnCourtyardMob(level, mob, instanceId, rx, rz, sx, sz, progress, pos, leashBoxes);
        }

        // 5. Cannoneers (2)
        for (BlockPos pos : res.cannoneerSpawns()) {
            spawnCourtyardMob(level, ModEntities.PILLAGER_CANNONEER.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, pos, leashBoxes);
        }

        // 6. Rapidbows (2)
        for (BlockPos pos : res.rapidbowSpawns()) {
            spawnCourtyardMob(level, ModEntities.PILLAGER_RAPIDBOW.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, pos, leashBoxes);
        }
    }

    private void spawnCourtyardMob(
            ServerLevel level,
            Mob mob,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos spawnPos,
            List<BoundingBox> leashBoxes
    ) {
        if (mob == null || spawnPos == null) {
            return;
        }
        if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spawnPos)) {
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            var tag = mob.getPersistentData();
            tag.putInt("furnacePostX", spawnPos.getX());
            tag.putInt("furnacePostY", spawnPos.getY());
            tag.putInt("furnacePostZ", spawnPos.getZ());
            TrenchGarrisonLeashGoal.attach(mob, spawnPos, 24.0D, leashBoxes, 1.10D);
        }
    }

    private FurnaceSiteData rehydrateSiteData(
            ServerLevel level,
            int rx, int rz, int sx, int sz,
            TundraHeatingFurnaceBuilder.FurnaceSiteLayout layout,
            ActiveSubRegionProgress progress
    ) {
        List<BlockPos> remainingFurnace = new ArrayList<>();
        for (BlockPos p : progress.trackedBlockPositions()) {
            if (!level.hasChunkAt(p) || !level.getBlockState(p).isAir()) {
                remainingFurnace.add(p.immutable());
            }
        }
        int totalFurnace = Math.max(1, remainingFurnace.size() + progress.secondaryCurrentProgress());
        int requiredFurnace = Math.max(1, progress.secondaryTargetProgress() > 0
                ? progress.secondaryTargetProgress()
                : (int) Math.ceil(totalFurnace * FURNACE_DESTRUCTION_RATIO));

        List<BlockPos> rewardChests = List.of(layout.fuelChestPos(), layout.iceChestPos());
        boolean alarm = progress.phaseIndex() >= 2;

        FurnaceSiteData data = new FurnaceSiteData(
                layout,
                remainingFurnace,
                totalFurnace,
                requiredFurnace,
                rewardChests,
                progress.structureBlockPositions(),
                alarm
        );

        for (BlockPos chestPos : rewardChests) {
            data.cachedRewardLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }

        List<BoundingBox> leashBoxes = List.of(layout.interiorLeashBox());
        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity entity = level.getEntity(uuid);
            if (!(entity instanceof Mob mob) || !mob.isAlive()) continue;
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            var tag = mob.getPersistentData();
            BlockPos postPos = tag.contains("furnacePostX")
                    ? new BlockPos(tag.getInt("furnacePostX"), tag.getInt("furnacePostY"), tag.getInt("furnacePostZ"))
                    : layout.patrolRallyPos();
            TrenchGarrisonLeashGoal.attach(mob, postPos, 24.0D, leashBoxes, 1.10D);
        }

        if (alarm) {
            SubregionPatrolManager.configureSubregionOccupationLoop(
                    level, rx, rz, sx, sz, layout.patrolRallyPos(), true);
        }
        return data;
    }

    private void triggerFurnaceAlarm(
            ServerLevel level,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            FurnaceSiteData data
    ) {
        data.alarmTriggered = true;
        progress.setPhaseIndex(2);
        BlockPos hornPos = data.layout.toWorld(14, 8, 14);
        level.playSound(null, hornPos, SoundEvents.GOAT_HORN_SOUND_VARIANTS.get(2).value(), SoundSource.HOSTILE, 3.0F, 0.9F);
        level.playSound(null, hornPos, SoundEvents.ANVIL_LAND, SoundSource.BLOCKS, 1.2F, 0.8F);
        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, rx, rz, Component.translatable("chat.warfront.mission.furnace_alarm_triggered"));
        SubregionPatrolManager.configureSubregionOccupationLoop(
                level, rx, rz, sx, sz, data.layout.patrolRallyPos(), true);
        SubregionPatrolManager.redirectSubregionSquadsToTarget(
                level, rx, rz, sx, sz, data.layout.patrolRallyPos(), true);
    }

    private static void syncOrProtectRewardChests(ServerLevel level, FurnaceSiteData data) {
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
        FurnaceSiteData data = siteMap.get(progress.missionInstanceId());
        boolean garrisonDone = progress.currentProgress() >= progress.targetProgress()
                || progress.trackedEntityUuids().isEmpty();
        boolean furnaceDone = progress.secondaryCurrentProgress() >= progress.secondaryTargetProgress()
                || (data != null && data.remainingFurnaceBlocks.isEmpty());

        if (!garrisonDone || !furnaceDone) {
            return false;
        }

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
                Component.translatable("chat.warfront.mission.furnace_secured")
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
        if (progress.trackedEntityUuids().remove(mob.getUUID())) {
            if (progress.currentProgress() < progress.targetProgress()) {
                progress.incrementProgress();
            }
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();
            if (!checkCompletion(level, regionX, regionZ, subX, subZ, progress)) {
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

        FurnaceSiteData data = siteMap.get(progress.missionInstanceId());
        if (data == null) {
            return false;
        }

        if (data.rewardChestPositions.contains(pos)) {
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

        if (data.remainingFurnaceBlocks.remove(pos)) {
            progress.trackedBlockPositions().remove(pos);
            progress.incrementSecondaryProgress();
            if (!data.alarmTriggered) {
                triggerFurnaceAlarm(level, regionX, regionZ, subX, subZ, progress, data);
            }
            RegionData regions = RegionData.get(level);
            if (regions != null) regions.setDirty();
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
        FurnaceSiteData data = siteMap.remove(progress.missionInstanceId());
        SubregionPatrolManager.clearSubregionOccupationLoop(level, regionX, regionZ, subX, subZ);
        if (data != null && !data.victorious) {
            for (BlockPos chestPos : data.rewardChestPositions) {
                if (chestPos != null && level.hasChunkAt(chestPos)
                        && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                    chest.setLootTable(null, 0L);
                    chest.clearContent();
                }
            }
        }
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
