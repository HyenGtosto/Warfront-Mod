package com.warfront.mission.biome;

import com.warfront.ai.goal.CircularCourtyardLeashGoal;
import com.warfront.ai.goal.TrenchGarrisonLeashGoal;
import com.warfront.block.WarfrontBlocks;
import com.warfront.entity.ModEntities;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.PlainsBallistaLineBuilder;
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
 * Objective handler for PLAINS_BALLISTA_LINE (Hard):
 * Dual concurrent objectives (both required for victory):
 * 1. Eliminate all 12 garrison defenders (6 ground-floor Bunker Rapidbows, 2 upgradeable Courtyard
 *    Warriors, 2 Courtyard Cannoneers, 2 Courtyard Ironclads).
 * 2. Destroy all 3 upper-deck Pillager Giant Ballistas.
 */
public final class PlainsBallistaLineMissionHandler implements MissionObjectiveHandler {

    private static final PlainsBallistaLineMissionHandler INSTANCE = new PlainsBallistaLineMissionHandler();
    private static final int TOTAL_GARRISON = 12;
    private static final int TOTAL_BALLISTAS = 3;

    private final ConcurrentHashMap<UUID, BallistaCircleSiteData> siteMap = new ConcurrentHashMap<>();

    private static final class BallistaCircleSiteData {
        final BlockPos anchor;
        final List<BlockPos> remainingBallistas;
        final int totalBallistas;
        final List<BlockPos> rewardChestPositions;
        final List<BlockPos> allStructureBlocks;
        final Map<BlockPos, List<ItemStack>> cachedRewardLoot = new LinkedHashMap<>();
        final Set<BlockPos> droppedChestPositions = new LinkedHashSet<>();
        boolean victorious;

        BallistaCircleSiteData(
                BlockPos anchor,
                List<BlockPos> ballistaPositions,
                List<BlockPos> rewardChestPositions,
                List<BlockPos> allStructureBlocks
        ) {
            this.anchor = anchor;
            this.remainingBallistas = new ArrayList<>(ballistaPositions);
            this.totalBallistas = ballistaPositions.size();
            this.rewardChestPositions = rewardChestPositions;
            this.allStructureBlocks = allStructureBlocks;
        }
    }

    private PlainsBallistaLineMissionHandler() {
    }

    public static PlainsBallistaLineMissionHandler getInstance() {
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
        BallistaCircleSiteData data = siteMap.get(instanceId);
        long siteSeed = computeSiteSeed(level.getSeed(), regionX, regionZ, subX, subZ);

        if (!progress.temporaryStructuresBuilt()) {
            PlainsBallistaLineBuilder.BallistaCircleLayout layout = PlainsBallistaLineBuilder.resolveCircleLayout(
                    level, regionX, regionZ, subX, subZ, siteSeed,
                    TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
            buildAndPopulateSite(level, regionX, regionZ, subX, subZ, layout, progress, false, player);
            return;
        }

        if (data == null) {
            PlainsBallistaLineBuilder.BallistaCircleLayout layout =
                    PlainsBallistaLineBuilder.BallistaCircleLayout.fromCompoundTag(progress.siteLayoutData());
            if (layout == null) {
                layout = PlainsBallistaLineBuilder.resolveCircleLayout(
                        level, regionX, regionZ, subX, subZ, siteSeed,
                        TerrainSpawnDoctrine.getPreferredTerrainsForMission(progress.missionType()));
            }
            if (progress.phaseIndex() == 0) {
                buildAndPopulateSite(level, regionX, regionZ, subX, subZ, layout, progress, true, player);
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
        var bIt = data.remainingBallistas.iterator();
        while (bIt.hasNext()) {
            BlockPos bPos = bIt.next();
            if (level.hasChunkAt(bPos) && !level.getBlockState(bPos).is(WarfrontBlocks.PILLAGER_BALLISTA.get())) {
                bIt.remove();
                progress.trackedBlockPositions().remove(bPos);
                handleBallistaDestroyed(level, regionX, regionZ, progress, data, bPos);
                changed = true;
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
            PlainsBallistaLineBuilder.BallistaCircleLayout layout,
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

        PlainsBallistaLineBuilder.BallistaLineResult res =
                PlainsBallistaLineBuilder.buildBallistaLineDetailed(level, layout, snapshot);

        progress.setMissionSiteAnchor(res.anchor());
        progress.setSiteLayoutData(layout.toCompoundTag());
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.ballistaPositions());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.allStructureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);
        progress.trackedEntityUuids().clear();

        BallistaCircleSiteData data = new BallistaCircleSiteData(
                res.anchor(),
                res.ballistaPositions(),
                res.rewardChestPositions(),
                res.allStructureBlocks()
        );

        spawnGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, layout, res);

        for (BlockPos chestPos : res.rewardChestPositions()) {
            data.cachedRewardLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }
        siteMap.put(instanceId, data);

        int garrisonCount = Math.max(1, progress.trackedEntityUuids().size());
        int ballistaCount = Math.max(1, res.ballistaPositions().size());
        progress.setTargetProgress(garrisonCount);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(ballistaCount);
        progress.setSecondaryCurrentProgress(0);

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.plains_ballista_repaired"), true);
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
            PlainsBallistaLineBuilder.BallistaCircleLayout layout,
            PlainsBallistaLineBuilder.BallistaLineResult res
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 60.0F;
        SquadUpgradeTracker fighterUpgrades = new SquadUpgradeTracker(Math.max(1, res.warriorSpawns().size()));

        // 1. Bunker Ground Floors: 2 Rapidbows per bunker (6 total), leashed strictly to their bunker ground interior
        for (int i = 0; i < res.bunkerRapidbowSpawns().size(); i++) {
            BlockPos pos = res.bunkerRapidbowSpawns().get(i);
            BoundingBox bunkerBox = res.bunkerRapidbowBoxes().get(i);
            int bunkerIdx = i / 2;
            Mob mob = ModEntities.PILLAGER_RAPIDBOW.get().create(level);
            if (mob == null) continue;
            if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, pos)) {
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                var tag = mob.getPersistentData();
                tag.putString("ballistaScope", "bunker");
                tag.putInt("ballistaBunkerIdx", bunkerIdx);
                tag.putInt("ballistaPostX", pos.getX());
                tag.putInt("ballistaPostY", pos.getY());
                tag.putInt("ballistaPostZ", pos.getZ());
                TrenchGarrisonLeashGoal.attach(mob, pos, 4.5D, List.of(bunkerBox), 1.05D);
            }
        }

        // Compute courtyard center & vertical band for circle distance leash
        BlockPos courtyardCenter = res.anchor();
        int minY = layout.courtyardY() - 2;
        int maxY = layout.courtyardY() + 3;
        for (int by : layout.bunkerYs()) {
            minY = Math.min(minY, by - 2);
            maxY = Math.max(maxY, by + 3);
        }

        // 2. Courtyard Warriors (2 upgradeable Fighters)
        for (BlockPos pos : res.warriorSpawns()) {
            Entity created = EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, fighterUpgrades);
            Mob mob = (created instanceof Mob m) ? m : ModEntities.PILLAGER_WARRIOR.get().create(level);
            spawnCourtyardMob(level, mob, instanceId, rx, rz, sx, sz, progress, pos, courtyardCenter, minY, maxY);
        }

        // 3. Courtyard Cannoneers (2)
        for (BlockPos pos : res.cannoneerSpawns()) {
            spawnCourtyardMob(level, ModEntities.PILLAGER_CANNONEER.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, pos, courtyardCenter, minY, maxY);
        }

        // 4. Courtyard Ironclads (2)
        for (BlockPos pos : res.ironcladSpawns()) {
            spawnCourtyardMob(level, ModEntities.PILLAGER_IRONCLAD.get().create(level),
                    instanceId, rx, rz, sx, sz, progress, pos, courtyardCenter, minY, maxY);
        }
    }

    private void spawnCourtyardMob(
            ServerLevel level,
            Mob mob,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos spawnPos,
            BlockPos courtyardCenter,
            int minY,
            int maxY
    ) {
        if (mob == null || spawnPos == null) {
            return;
        }
        if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, spawnPos)) {
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            mob.getPersistentData().putString("ballistaScope", "courtyard");
            CircularCourtyardLeashGoal.attach(
                    mob, courtyardCenter, PlainsBallistaLineBuilder.COURTYARD_LEASH_RADIUS, minY, maxY, 1.10D);
        }
    }

    private BallistaCircleSiteData rehydrateSiteData(
            ServerLevel level,
            PlainsBallistaLineBuilder.BallistaCircleLayout layout,
            ActiveSubRegionProgress progress
    ) {
        BlockPos anchor = progress.missionSiteAnchor();
        if (anchor == null) {
            anchor = new BlockPos(layout.cx(), layout.courtyardY() + 1, layout.cz()).immutable();
        }

        List<BlockPos> remainingBallistas = new ArrayList<>();
        List<BlockPos> rewardChests = new ArrayList<>();
        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());

        int cx = layout.cx();
        int cz = layout.cz();
        BoundingBox[] bunkerFootprints = layout.resolveBunkerFootprints();
        int[] bunkerYs = layout.bunkerYs();
        int minY = layout.courtyardY() - 2;
        int maxY = layout.courtyardY() + 8;
        for (int by : bunkerYs) {
            minY = Math.min(minY, by - 2);
            maxY = Math.max(maxY, by + 9);
        }

        for (int x = cx - 18; x <= cx + 18; x++) {
            for (int z = cz - 18; z <= cz + 18; z++) {
                for (int y = minY; y <= maxY; y++) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState bs = level.getBlockState(p);
                    if (bs.isAir()) continue;
                    BlockPos imm = p.immutable();
                    mergedBlocks.add(imm);
                    if (bs.is(WarfrontBlocks.PILLAGER_BALLISTA.get())) {
                        remainingBallistas.add(imm);
                    } else if (bs.is(Blocks.CHEST)) {
                        rewardChests.add(imm);
                    }
                }
            }
        }

        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(mergedBlocks);
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(remainingBallistas);

        BallistaCircleSiteData data = new BallistaCircleSiteData(
                anchor, remainingBallistas, rewardChests, new ArrayList<>(mergedBlocks));
        for (BlockPos chestPos : rewardChests) {
            data.cachedRewardLoot.put(chestPos, BiomeMissionSiteHelper.snapshotChestItems(level, chestPos));
        }

        int courtyardMinY = layout.courtyardY() - 2;
        int courtyardMaxY = layout.courtyardY() + 3;
        for (int by : bunkerYs) {
            courtyardMinY = Math.min(courtyardMinY, by - 2);
            courtyardMaxY = Math.max(courtyardMaxY, by + 3);
        }

        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity entity = level.getEntity(uuid);
            if (!(entity instanceof Mob mob) || !mob.isAlive()) continue;
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            var tag = mob.getPersistentData();
            String scope = tag.getString("ballistaScope");
            if ("bunker".equals(scope)) {
                int idx = Math.clamp(tag.getInt("ballistaBunkerIdx"), 0, 2);
                BoundingBox box = PlainsBallistaLineBuilder.computeBunkerGroundInteriorBox(bunkerFootprints[idx]);
                BlockPos postPos = tag.contains("ballistaPostX")
                        ? new BlockPos(tag.getInt("ballistaPostX"), tag.getInt("ballistaPostY"), tag.getInt("ballistaPostZ"))
                        : mob.blockPosition();
                TrenchGarrisonLeashGoal.attach(mob, postPos, 4.5D, List.of(box), 1.05D);
            } else {
                CircularCourtyardLeashGoal.attach(
                        mob, anchor, PlainsBallistaLineBuilder.COURTYARD_LEASH_RADIUS, courtyardMinY, courtyardMaxY, 1.10D);
            }
        }
        return data;
    }

    private static void syncOrProtectRewardChests(ServerLevel level, BallistaCircleSiteData data) {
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

    private void handleBallistaDestroyed(
            ServerLevel level,
            int regionX,
            int regionZ,
            ActiveSubRegionProgress progress,
            BallistaCircleSiteData data,
            BlockPos pos
    ) {
        int destroyed = Math.max(0, data.totalBallistas - data.remainingBallistas.size());
        progress.setSecondaryCurrentProgress(destroyed);
        ActiveCampaignMissionManager.notifyAttackingPlayers(
                level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.ballista_destroyed",
                        destroyed, Math.max(1, progress.secondaryTargetProgress()))
        );
    }

    private boolean checkCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        BallistaCircleSiteData data = siteMap.get(progress.missionInstanceId());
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
                Component.translatable("chat.warfront.mission.plains_ballista_cleared")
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

        BallistaCircleSiteData data = siteMap.get(progress.missionInstanceId());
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
        BallistaCircleSiteData data = siteMap.remove(progress.missionInstanceId());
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
