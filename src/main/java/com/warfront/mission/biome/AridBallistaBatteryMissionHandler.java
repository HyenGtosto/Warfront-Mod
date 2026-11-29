package com.warfront.mission.biome;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.block.WarfrontBlocks;
import com.warfront.entity.ModEntities;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.AridMissionStructures;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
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
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objective handler for ARID_BALLISTA_BATTERY (Desert / Badlands Ballista Battery - Hard).
 * Dual concurrent objectives (both required for victory):
 * 1. Eliminate all 17 garrison defenders (2 Armored Elites, 1 Commander, 4 Courtyard Fighters,
 *    4 Wall Ranged, 1 Gate Cannoneer, 2 Tower Base Fighters, and 3 Tower Upper Ranged).
 * 2. Destroy both Pillager Giant Ballistas mounted on top of the twin asymmetric towers.
 */
public final class AridBallistaBatteryMissionHandler implements MissionObjectiveHandler {

    private static final AridBallistaBatteryMissionHandler INSTANCE = new AridBallistaBatteryMissionHandler();
    private static final int TOTAL_GARRISON = 17;
    private static final int TOTAL_BALLISTAS = 2;

    private final ConcurrentHashMap<UUID, BallistaBatterySiteData> siteMap = new ConcurrentHashMap<>();

    private static final class BallistaBatterySiteData {
        final BlockPos anchor;
        final List<BlockPos> remainingBallistas;
        final int totalBallistas;
        final List<BlockPos> rewardChestPositions;
        final List<BlockPos> allStructureBlocks;
        final Map<BlockPos, List<ItemStack>> cachedRewardLoot;
        final Set<BlockPos> droppedChestPositions = new LinkedHashSet<>();
        boolean victorious;

        BallistaBatterySiteData(
                BlockPos anchor,
                List<BlockPos> ballistaPositions,
                List<BlockPos> rewardChestPositions,
                List<BlockPos> allStructureBlocks,
                Map<BlockPos, List<ItemStack>> cachedRewardLoot
        ) {
            this.anchor = anchor;
            this.remainingBallistas = new ArrayList<>(ballistaPositions);
            this.totalBallistas = ballistaPositions.size();
            this.rewardChestPositions = rewardChestPositions;
            this.allStructureBlocks = allStructureBlocks;
            this.cachedRewardLoot = cachedRewardLoot;
        }
    }

    private AridBallistaBatteryMissionHandler() {
    }

    public static AridBallistaBatteryMissionHandler getInstance() {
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
        BallistaBatterySiteData siteData = siteMap.get(instanceId);

        if (!progress.temporaryStructuresBuilt()) {
            long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);
            BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(
                    level, regionX, regionZ, subX, subZ, siteSeed, 31, 29,
                    TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType())
            );
            if (anchor == null) {
                return;
            }
            buildAndPopulateSite(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
            return;
        }

        if (siteData == null) {
            BlockPos anchor = progress.missionSiteAnchor();
            if (anchor == null) {
                long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);
                anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(
                        level, regionX, regionZ, subX, subZ, siteSeed, 31, 29,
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
                siteData = rehydrateSiteData(level, anchor, progress);
                siteMap.put(instanceId, siteData);
            }
            return;
        }

        if (level.getGameTime() % 10L != 0L) {
            return;
        }

        syncOrProtectRewardChests(level, siteData);

        if (!siteData.remainingBallistas.isEmpty()) {
            boolean ballistaDestroyed = false;
            var it = siteData.remainingBallistas.iterator();
            while (it.hasNext()) {
                BlockPos bPos = it.next();
                if (level.hasChunkAt(bPos) && !level.getBlockState(bPos).is(WarfrontBlocks.PILLAGER_BALLISTA.get())) {
                    it.remove();
                    progress.trackedBlockPositions().remove(bPos);
                    handleBallistaDestroyed(level, regionX, regionZ, progress, siteData, bPos);
                    ballistaDestroyed = true;
                }
            }
            if (ballistaDestroyed) {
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

        AridMissionStructures.BallistaBatteryResult res = AridMissionStructures.buildAridBallistaBatteryDetailed(
                level, regionX, regionZ, subX, subZ, anchor, snapshot);

        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.ballistaPositions());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        progress.trackedEntityUuids().clear();
        spawnBatteryGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, res);
        int garrisonTarget = progress.trackedEntityUuids().isEmpty()
                ? TOTAL_GARRISON
                : progress.trackedEntityUuids().size();
        int ballistaTarget = res.ballistaPositions().isEmpty()
                ? TOTAL_BALLISTAS
                : res.ballistaPositions().size();

        progress.setTargetProgress(garrisonTarget);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(ballistaTarget);
        progress.setSecondaryCurrentProgress(0);

        Map<BlockPos, List<ItemStack>> initialLoot = new LinkedHashMap<>();
        for (BlockPos chestPos : res.rewardChestPositions()) {
            initialLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }

        siteMap.put(instanceId, new BallistaBatterySiteData(
                anchor,
                res.ballistaPositions(),
                res.rewardChestPositions(),
                res.allStructureBlocks(),
                initialLoot
        ));

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.ballista_battery_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnBatteryGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            AridMissionStructures.BallistaBatteryResult res
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 50.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(13);

        // 1. Courtyard Armored Elites (2)
        for (BlockPos spot : res.eliteSpawns()) {
            spawnPostMob(level, ModEntities.PILLAGER_ELITE.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, spot, 12.0D, level.random.nextFloat() * 360.0F);
        }

        // 2. Courtyard Commander (1)
        spawnPostMob(level, ModEntities.PILLAGER_COMMANDER.get().create(level),
                instanceId, rx, rz, sx, sz, progress, res.commanderSpawn(), 12.0D, 0.0F);

        // 3. Courtyard Fighters (4) resolved via EnemyEntityResolver
        for (BlockPos spot : res.warriorSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress,
                        spot, 12.0D, level.random.nextFloat() * 360.0F);
            }
        }

        // 4. Perimeter Wall Walkways (4 Marksmen) - tight leash so they stay stationary on wall ramparts
        float[] wallYaws = new float[] { 90.0F, 0.0F, 180.0F, -90.0F };
        List<BlockPos> wallSpots = res.wallMarksmanSpawns();
        for (int i = 0; i < wallSpots.size(); i++) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress,
                        wallSpots.get(i), 1.5D, wallYaws[i % wallYaws.length]);
            }
        }

        // 5. South Gatehouse Top Cannoneer (1) facing outward (South)
        spawnPostMob(level, ModEntities.PILLAGER_CANNONEER.get().create(level),
                instanceId, rx, rz, sx, sz, progress, res.gateCannoneerSpawn(), 1.5D, 0.0F);

        // 6. Tower Base Floors (2 Fighters - 1 per tower, upgradeable)
        for (BlockPos spot : res.towerBaseWarriorSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress,
                        spot, 2.5D, level.random.nextFloat() * 360.0F);
            }
        }

        // 7. Tower Upper Floors (3 Marksmen - 2 in long tower, 1 in short tower, upgradeable)
        for (BlockPos spot : res.towerUpperMarksmanSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker);
            if (created instanceof Mob mob) {
                spawnPostMob(level, mob, instanceId, rx, rz, sx, sz, progress,
                        spot, 2.0D, level.random.nextFloat() * 360.0F);
            }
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

    private void handleBallistaDestroyed(
            ServerLevel level,
            int regionX,
            int regionZ,
            ActiveSubRegionProgress progress,
            BallistaBatterySiteData siteData,
            BlockPos ballistaPos
    ) {
        int destroyedCount = siteData.totalBallistas - siteData.remainingBallistas.size();
        progress.setSecondaryCurrentProgress(Math.max(progress.secondaryCurrentProgress() + 1, destroyedCount));

        // Blast-immune Ballista salvage (1 Heavy Pivot Bearing, 2-4 Iron Ingots)
        List<ItemStack> salvage = new ArrayList<>();
        salvage.add(new ItemStack(WarfrontBlocks.HEAVY_PIVOT_BEARING.get(), 1));
        salvage.add(new ItemStack(Items.IRON_INGOT, 2 + level.random.nextInt(3)));
        BiomeMissionSiteHelper.dropProtectedChestLoot(level, ballistaPos, salvage);

        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.ballista_destroyed",
                        progress.secondaryCurrentProgress(), Math.max(1, progress.secondaryTargetProgress()))
        );
    }

    private BallistaBatterySiteData rehydrateSiteData(
            ServerLevel level,
            BlockPos anchor,
            ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int groundY = anchor.getY() - 1;
        int bz = anchor.getZ();

        BlockPos origin = new BlockPos(bx - 15, groundY, bz - 14);
        List<BlockPos> rewardChestPositions = List.of(
                origin.offset(4, 1, 12).immutable(),
                origin.offset(15, 1, 4).immutable(),
                origin.offset(2, 6, 2).immutable(),
                origin.offset(28, 6, 26).immutable()
        );

        List<BlockPos> remainingBallistas = new ArrayList<>();
        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());
        for (int dx = -16; dx <= 16; dx++) {
            for (int dz = -15; dz <= 15; dz++) {
                int localX = dx + 15;
                int localZ = dz + 14;
                boolean inFortFloor = (localX >= 1 && localX <= 29 && localZ >= 1 && localZ <= 27);
                for (int dy = 0; dy <= 20; dy++) {
                    if (dy == 0 && !inFortFloor) {
                        continue;
                    }
                    BlockPos p = new BlockPos(bx + dx, groundY + dy, bz + dz);
                    if (level.hasChunkAt(p)) {
                        BlockState bs = level.getBlockState(p);
                        if (!bs.isAir()) {
                            BlockPos imm = p.immutable();
                            mergedBlocks.add(imm);
                            if (bs.is(WarfrontBlocks.PILLAGER_BALLISTA.get())) {
                                remainingBallistas.add(imm);
                            }
                        }
                    }
                }
            }
        }
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(mergedBlocks);
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(remainingBallistas);

        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity entity = level.getEntity(uuid);
            if (!(entity instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            boolean hasGuardGoal = mob.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
            if (!hasGuardGoal) {
                double leash = (mob.getY() >= groundY + 4) ? 1.5D : 12.0D;
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, mob.blockPosition(), leash, 1.0D));
            }
        }

        Map<BlockPos, List<ItemStack>> chestLoot = new LinkedHashMap<>();
        for (BlockPos chestPos : rewardChestPositions) {
            chestLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }

        return new BallistaBatterySiteData(
                anchor,
                remainingBallistas,
                rewardChestPositions,
                new ArrayList<>(mergedBlocks),
                chestLoot
        );
    }

    private static void syncOrProtectRewardChests(ServerLevel level, BallistaBatterySiteData data) {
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
        BallistaBatterySiteData data = siteMap.get(progress.missionInstanceId());
        boolean garrisonDone = progress.currentProgress() >= progress.targetProgress()
                || progress.trackedEntityUuids().isEmpty();
        boolean ballistasDone = progress.secondaryCurrentProgress() >= progress.secondaryTargetProgress()
                || (data != null && data.remainingBallistas.isEmpty());

        if (!garrisonDone || !ballistasDone) {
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

        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.ballista_battery_cleared")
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

        BallistaBatterySiteData data = siteMap.get(progress.missionInstanceId());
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

        if (data != null && data.remainingBallistas.remove(pos)) {
            progress.trackedBlockPositions().remove(pos);
            handleBallistaDestroyed(level, regionX, regionZ, progress, data, pos);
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
        BallistaBatterySiteData data = siteMap.remove(progress.missionInstanceId());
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
