package com.warfront.mission.biome;

import com.warfront.ai.goal.TrenchGarrisonLeashGoal;
import com.warfront.entity.ModEntities;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.TundraSnowMinefieldBuilder;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import com.warfront.spawn.TerrainSpawnDoctrine;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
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
 * Objective handler for TUNDRA_SNOW_MINEFIELD (Hard):
 * Eliminates all 11 garrison defenders across two facing fortified stone/ice blockhouses
 * and a script-placed surface & buried minefield.
 */
public final class TundraSnowMinefieldMissionHandler implements MissionObjectiveHandler {

    private static final TundraSnowMinefieldMissionHandler INSTANCE = new TundraSnowMinefieldMissionHandler();

    private final ConcurrentHashMap<UUID, MinefieldSiteData> siteMap = new ConcurrentHashMap<>();

    private static final class MinefieldSiteData {
        final TundraSnowMinefieldBuilder.MinefieldSiteLayout layout;
        final List<BlockPos> rewardChestPositions;
        final List<BlockPos> allStructureBlocks;
        final Map<BlockPos, List<ItemStack>> cachedRewardLoot = new LinkedHashMap<>();
        final Set<BlockPos> droppedChestPositions = new LinkedHashSet<>();
        boolean victorious;

        MinefieldSiteData(
                TundraSnowMinefieldBuilder.MinefieldSiteLayout layout,
                List<BlockPos> rewardChestPositions,
                List<BlockPos> allStructureBlocks
        ) {
            this.layout = layout;
            this.rewardChestPositions = new ArrayList<>(rewardChestPositions);
            this.allStructureBlocks = new ArrayList<>(allStructureBlocks);
        }
    }

    private TundraSnowMinefieldMissionHandler() {
    }

    public static TundraSnowMinefieldMissionHandler getInstance() {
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
        MinefieldSiteData data = siteMap.get(instanceId);
        long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);

        if (!progress.temporaryStructuresBuilt()) {
            TundraSnowMinefieldBuilder.MinefieldSiteLayout layout = TundraSnowMinefieldBuilder.resolveLayout(
                    level, regionX, regionZ, subX, subZ, siteSeed,
                    TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
            buildAndPopulateSite(level, regionX, regionZ, subX, subZ, layout, siteSeed, progress, false, player);
            return;
        }

        if (data == null) {
            TundraSnowMinefieldBuilder.MinefieldSiteLayout layout =
                    TundraSnowMinefieldBuilder.MinefieldSiteLayout.fromCompoundTag(progress.siteLayoutData());
            if (layout == null) {
                layout = TundraSnowMinefieldBuilder.resolveLayout(
                        level, regionX, regionZ, subX, subZ, siteSeed,
                        TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
            }
            if (progress.phaseIndex() == 0) {
                buildAndPopulateSite(level, regionX, regionZ, subX, subZ, layout, siteSeed, progress, true, player);
            } else {
                data = rehydrateSiteData(level, layout, progress);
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
            TundraSnowMinefieldBuilder.MinefieldSiteLayout layout,
            long siteSeed,
            ActiveSubRegionProgress progress,
            boolean isRetryRepair,
            ServerPlayer player
    ) {
        UUID instanceId = progress.missionInstanceId();
        if (isRetryRepair) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        }

        MissionSiteSnapshot snapshot = isRetryRepair
                ? MissionSiteSnapshotManager.get(instanceId)
                : MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);

        TundraSnowMinefieldBuilder.MinefieldBuildResult res =
                TundraSnowMinefieldBuilder.buildMinefieldSite(level, regionX, regionZ, subX, subZ, layout, siteSeed, snapshot);

        progress.setMissionSiteAnchor(res.anchor());
        progress.setSiteLayoutData(layout.toCompoundTag());
        progress.trackedBlockPositions().clear();
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);
        progress.trackedEntityUuids().clear();

        MinefieldSiteData data = new MinefieldSiteData(
                layout,
                res.rewardChestPositions(),
                res.allStructureBlocks()
        );

        spawnGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, layout, res);

        for (BlockPos chestPos : res.rewardChestPositions()) {
            data.cachedRewardLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }
        siteMap.put(instanceId, data);

        int garrisonCount = Math.max(1, progress.trackedEntityUuids().size());
        progress.setTargetProgress(garrisonCount);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.minefield_repaired"), true);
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
            TundraSnowMinefieldBuilder.MinefieldSiteLayout layout,
            TundraSnowMinefieldBuilder.MinefieldBuildResult res
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 60.0F;
        SquadUpgradeTracker fighterUpgrades = new SquadUpgradeTracker(Math.max(1, res.bh2WarriorSpawns().size()));
        SquadUpgradeTracker rangedUpgrades = new SquadUpgradeTracker(
                Math.max(1, res.roof1MarksmanSpawns().size() + res.roof2MarksmanSpawns().size()));

        BoundingBox roof1Box = layout.roof1Box();
        BoundingBox roof2Box = layout.roof2Box();
        BoundingBox yardBox = layout.yardLeashBox();

        // Blockhouse #1 Interior: 1 Commander + 1 Armored Elite
        spawnScopedMob(level, ModEntities.PILLAGER_COMMANDER.get().create(level),
                instanceId, rx, rz, sx, sz, progress, res.bh1CommanderSpawn(), "yard", yardBox, 18.0D, 1.10D);
        spawnScopedMob(level, ModEntities.PILLAGER_ELITE.get().create(level),
                instanceId, rx, rz, sx, sz, progress, res.bh1EliteSpawn(), "yard", yardBox, 18.0D, 1.10D);

        // Blockhouse #2 Interior: 3 Warriors (upgradeable)
        for (BlockPos pos : res.bh2WarriorSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, fighterUpgrades);
            Mob mob = (created instanceof Mob m) ? m : ModEntities.PILLAGER_WARRIOR.get().create(level);
            spawnScopedMob(level, mob, instanceId, rx, rz, sx, sz, progress, pos, "yard", yardBox, 18.0D, 1.10D);
        }

        // Blockhouse #1 Roof: 2 Marksmen (upgradeable) + 1 Cannoneer
        for (BlockPos pos : res.roof1MarksmanSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, rangedUpgrades);
            Mob mob = (created instanceof Mob m) ? m : ModEntities.PILLAGER_MARKSMAN.get().create(level);
            spawnScopedMob(level, mob, instanceId, rx, rz, sx, sz, progress, pos, "roof1", roof1Box, 6.0D, 1.05D);
        }
        spawnScopedMob(level, ModEntities.PILLAGER_CANNONEER.get().create(level),
                instanceId, rx, rz, sx, sz, progress, res.roof1CannoneerSpawn(), "roof1", roof1Box, 6.0D, 1.05D);

        // Blockhouse #2 Roof: 2 Marksmen (upgradeable) + 1 Cannoneer
        for (BlockPos pos : res.roof2MarksmanSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, rangedUpgrades);
            Mob mob = (created instanceof Mob m) ? m : ModEntities.PILLAGER_MARKSMAN.get().create(level);
            spawnScopedMob(level, mob, instanceId, rx, rz, sx, sz, progress, pos, "roof2", roof2Box, 6.0D, 1.05D);
        }
        spawnScopedMob(level, ModEntities.PILLAGER_CANNONEER.get().create(level),
                instanceId, rx, rz, sx, sz, progress, res.roof2CannoneerSpawn(), "roof2", roof2Box, 6.0D, 1.05D);
    }

    private void spawnScopedMob(
            ServerLevel level,
            Mob mob,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos spawnPos,
            String scope,
            BoundingBox leashBox,
            double maxLeashDist,
            double returnSpeed
    ) {
        if (mob == null || spawnPos == null) {
            return;
        }
        if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spawnPos)) {
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            var tag = mob.getPersistentData();
            tag.putString("minefieldScope", scope);
            tag.putInt("minefieldPostX", spawnPos.getX());
            tag.putInt("minefieldPostY", spawnPos.getY());
            tag.putInt("minefieldPostZ", spawnPos.getZ());
            TrenchGarrisonLeashGoal.attach(mob, spawnPos, maxLeashDist, List.of(leashBox), returnSpeed);
        }
    }

    private MinefieldSiteData rehydrateSiteData(
            ServerLevel level,
            TundraSnowMinefieldBuilder.MinefieldSiteLayout layout,
            ActiveSubRegionProgress progress
    ) {
        List<BlockPos> rewardChests = new ArrayList<>();
        BlockPos c = layout.centerAnchor();
        for (int x = c.getX() - 15; x <= c.getX() + 15; x++) {
            for (int y = c.getY() - 3; y <= c.getY() + 6; y++) {
                for (int z = c.getZ() - 15; z <= c.getZ() + 15; z++) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (level.hasChunkAt(p) && level.getBlockState(p).is(Blocks.CHEST)) {
                        rewardChests.add(p.immutable());
                    }
                }
            }
        }

        MinefieldSiteData data = new MinefieldSiteData(layout, rewardChests, progress.structureBlockPositions());
        for (BlockPos chestPos : rewardChests) {
            data.cachedRewardLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }

        BoundingBox roof1Box = layout.roof1Box();
        BoundingBox roof2Box = layout.roof2Box();
        BoundingBox yardBox = layout.yardLeashBox();

        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity entity = level.getEntity(uuid);
            if (!(entity instanceof Mob mob) || !mob.isAlive()) continue;
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            var tag = mob.getPersistentData();
            String scope = tag.getString("minefieldScope");
            BlockPos postPos = tag.contains("minefieldPostX")
                    ? new BlockPos(tag.getInt("minefieldPostX"), tag.getInt("minefieldPostY"), tag.getInt("minefieldPostZ"))
                    : mob.blockPosition();
            if ("roof1".equals(scope)) {
                TrenchGarrisonLeashGoal.attach(mob, postPos, 6.0D, List.of(roof1Box), 1.05D);
            } else if ("roof2".equals(scope)) {
                TrenchGarrisonLeashGoal.attach(mob, postPos, 6.0D, List.of(roof2Box), 1.05D);
            } else {
                TrenchGarrisonLeashGoal.attach(mob, postPos, 18.0D, List.of(yardBox), 1.10D);
            }
        }
        return data;
    }

    private static void syncOrProtectRewardChests(ServerLevel level, MinefieldSiteData data) {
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
        boolean garrisonDone = progress.currentProgress() >= progress.targetProgress()
                || progress.trackedEntityUuids().isEmpty();
        if (!garrisonDone) {
            return false;
        }

        MinefieldSiteData data = siteMap.get(progress.missionInstanceId());
        if (data != null) {
            data.victorious = true;
            Set<BlockPos> merged = new LinkedHashSet<>(data.allStructureBlocks);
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

        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.minefield_cleared")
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
        MinefieldSiteData data = siteMap.get(progress.missionInstanceId());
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
        MinefieldSiteData data = siteMap.remove(progress.missionInstanceId());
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
