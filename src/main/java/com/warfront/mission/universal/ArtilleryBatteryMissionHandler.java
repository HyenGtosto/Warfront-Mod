package com.warfront.mission.universal;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.block.WarfrontBlocks;
import com.warfront.entity.ModEntities;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.biome.BiomeMissionSiteHelper;
import com.warfront.mission.site.HardMissionStructures;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.mission.site.MissionSiteSnapshot;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hard-tier mission handler for {@link com.warfront.mission.MissionType#ARTILLERY_BATTERY}.
 *
 * Places the enclosed 21x9x21 Pillager 4-Mortar Fortress (`universal/pillager_mortar_emplacement`):
 * - 4 automated corner mortars firing artillery across surrounding subregions
 * - Walkable battlements with 6 wall defenders (4 Ranged + 2 Cannoneers)
 * - Open courtyard with central ammo dump, 2 reward chests, and 4 courtyard defenders
 *   (2 Gate Fighters + 1 Armored Elite + 1 Alchemist)
 * - Dual victory condition: eliminate the 10-mob garrison AND destroy all 4 mortars.
 */
public final class ArtilleryBatteryMissionHandler implements MissionObjectiveHandler {

    private static final ArtilleryBatteryMissionHandler INSTANCE = new ArtilleryBatteryMissionHandler();
    private static final int GARRISON_SIZE = 10;

    private final ConcurrentHashMap<UUID, BatteryMissionData> batteryDataMap = new ConcurrentHashMap<>();

    private static final class BatteryMissionData {
        final BlockPos anchor;
        final Rotation rotation;
        final List<BlockPos> remainingMortars;
        final int totalMortars;

        BatteryMissionData(BlockPos anchor, Rotation rotation, List<BlockPos> mortarPositions, int totalMortars) {
            this.anchor = anchor;
            this.rotation = rotation;
            this.remainingMortars = new ArrayList<>(mortarPositions);
            this.totalMortars = Math.max(1, totalMortars);
        }
    }

    private ArtilleryBatteryMissionHandler() {
    }

    public static ArtilleryBatteryMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void clearAll() {
        batteryDataMap.clear();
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
        BatteryMissionData data = batteryDataMap.get(instanceId);

        if (data == null) {
            if (progress.temporaryStructuresBuilt() && progress.missionSiteAnchor() != null) {
                if (MissionSiteSnapshotManager.get(instanceId) == null) {
                    data = rehydrateBatteryData(level, progress.missionSiteAnchor(), progress);
                    batteryDataMap.put(instanceId, data);
                    checkMortarIntegrity(level, regionX, regionZ, subX, subZ, progress, data, player);
                    return;
                }
                Rotation rot = readRotation(progress.siteLayoutData(), regionX, regionZ, subX, subZ, level);
                RegionData regions = RegionData.get(level);
                long missionSeed = (regions != null) ? regions.calculateMissionSeed(regionX, regionZ) : 0L;
                long siteSeed = missionSeed ^ (subX * 104729L) ^ (subZ * 224737L);
                buildAndPopulateBattery(level, regionX, regionZ, subX, subZ, progress, progress.missionSiteAnchor(), rot, siteSeed, true);
                if (player != null) {
                    player.displayClientMessage(Component.translatable("chat.warfront.mission.battery_repaired"), true);
                }
                return;
            }

            RegionData regions = RegionData.get(level);
            long missionSeed = (regions != null) ? regions.calculateMissionSeed(regionX, regionZ) : 0L;
            long siteSeed = missionSeed ^ (subX * 104729L) ^ (subZ * 224737L);
            BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, missionSeed, 23, 23);
            Rotation rotation = Rotation.values()[(int) Math.floorMod(siteSeed ^ 0xA47111L, 4)];
            saveSiteLayout(progress, anchor, rotation);
            buildAndPopulateBattery(level, regionX, regionZ, subX, subZ, progress, anchor, rotation, siteSeed, false);
            return;
        }

        // Periodic integrity scan catches TNT/explosion-triggered mortar destruction
        if (level.getGameTime() % 20L == 0L) {
            checkMortarIntegrity(level, regionX, regionZ, subX, subZ, progress, data, player);
        }
    }

    private void buildAndPopulateBattery(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            BlockPos anchor,
            Rotation rotation,
            long siteSeed,
            boolean isRetryRebuild
    ) {
        UUID instanceId = progress.missionInstanceId();
        progress.setMissionSiteAnchor(anchor);

        MissionSiteSnapshot snapshot = isRetryRebuild
                ? MissionSiteSnapshotManager.get(instanceId)
                : MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);

        HardMissionStructures.ArtilleryBatteryResult res =
                HardMissionStructures.buildArtilleryBattery(level, anchor, rotation, siteSeed, snapshot);

        int mortarCount = Math.max(1, res.mortarPositions().size());
        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.mortarPositions());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.structureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1);

        progress.trackedEntityUuids().clear();
        spawnBatteryGarrison(level, instanceId, regionX, regionZ, subX, subZ, progress, res);
        int garrisonCount = Math.max(1, progress.trackedEntityUuids().size());
        progress.setTargetProgress(garrisonCount);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(mortarCount);
        progress.setSecondaryCurrentProgress(0);

        batteryDataMap.put(instanceId, new BatteryMissionData(anchor, rotation, res.mortarPositions(), mortarCount));

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnBatteryGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz,
            int sx, int sz,
            ActiveSubRegionProgress progress,
            HardMissionStructures.ArtilleryBatteryResult res
    ) {
        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.calculateEffectiveResistance(rx, rz) : 50.0F;
        SquadUpgradeTracker upgradeTracker = SquadUpgradeTracker.forSquadSize(GARRISON_SIZE);

        // 1. 4 Wall Ranged defenders on the N/S/W/E battlements
        for (BlockPos pos : res.wallRangedSpawns()) {
            if (EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker) instanceof Mob ranged) {
                spawnPostMob(level, ranged, instanceId, rx, rz, sx, sz, progress, pos, 6.0D, 1.0D);
            }
        }

        // 2. 2 Cannoneers holding opposite battlement corners
        for (BlockPos pos : res.wallCannoneerSpawns()) {
            spawnPostMob(level, ModEntities.PILLAGER_CANNONEER.get().create(level), instanceId, rx, rz, sx, sz, progress, pos, 4.0D, 1.0D);
        }

        // 3. 2 Courtyard Gate Fighters behind N/S entrances
        for (BlockPos pos : res.gateFighterSpawns()) {
            if (EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker) instanceof Mob fighter) {
                spawnPostMob(level, fighter, instanceId, rx, rz, sx, sz, progress, pos, 10.0D, 1.05D);
            }
        }

        // 4. 1 Armored Elite + 1 Alchemist holding the central ammo yard
        spawnPostMob(level, ModEntities.PILLAGER_ELITE.get().create(level), instanceId, rx, rz, sx, sz, progress, res.eliteSpawn(), 12.0D, 1.05D);
        spawnPostMob(level, ModEntities.PILLAGER_ALCHEMIST.get().create(level), instanceId, rx, rz, sx, sz, progress, res.alchemistSpawn(), 10.0D, 1.05D);
    }

    private void spawnPostMob(
            ServerLevel level,
            Mob mob,
            UUID instanceId,
            int rx, int rz,
            int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos pos,
            double guardRadius,
            double speedModifier
    ) {
        if (mob == null || pos == null) {
            return;
        }
        if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, pos)) {
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, pos, guardRadius, speedModifier));
        }
    }

    private BatteryMissionData rehydrateBatteryData(
            ServerLevel level,
            BlockPos anchor,
            ActiveSubRegionProgress progress
    ) {
        Rotation rot = Rotation.NONE;
        CompoundTag layout = progress.siteLayoutData();
        if (layout != null && layout.contains("rot")) {
            rot = Rotation.values()[Math.floorMod(layout.getInt("rot"), Rotation.values().length)];
        }

        List<BlockPos> remaining = new ArrayList<>();
        for (BlockPos mp : progress.trackedBlockPositions()) {
            if (!level.hasChunkAt(mp) || level.getBlockState(mp).is(WarfrontBlocks.MORTAR.get())) {
                remaining.add(mp.immutable());
            }
        }

        for (UUID uuid : progress.trackedEntityUuids()) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
            if (!hasGoal) {
                double radius = (mob.getType() == ModEntities.PILLAGER_CANNONEER.get()) ? 4.0D : 10.0D;
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, mob.blockPosition(), radius, 1.05D));
            }
        }

        int totalMortars = Math.max(1, progress.secondaryTargetProgress() > 0
                ? progress.secondaryTargetProgress()
                : remaining.size());
        return new BatteryMissionData(anchor, rot, remaining, totalMortars);
    }

    private static void saveSiteLayout(ActiveSubRegionProgress progress, BlockPos anchor, Rotation rotation) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("ax", anchor.getX());
        tag.putInt("ay", anchor.getY());
        tag.putInt("az", anchor.getZ());
        tag.putInt("rot", rotation.ordinal());
        progress.setSiteLayoutData(tag);
    }

    private static Rotation readRotation(
            CompoundTag layout,
            int rx, int rz,
            int sx, int sz,
            ServerLevel level
    ) {
        if (layout != null && layout.contains("rot")) {
            return Rotation.values()[Math.floorMod(layout.getInt("rot"), Rotation.values().length)];
        }
        RegionData regions = RegionData.get(level);
        long missionSeed = (regions != null) ? regions.calculateMissionSeed(rx, rz) : 0L;
        long siteSeed = missionSeed ^ (sx * 104729L) ^ (sz * 224737L);
        return Rotation.values()[(int) Math.floorMod(siteSeed ^ 0xA47111L, 4)];
    }

    private void checkMortarIntegrity(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            BatteryMissionData data,
            ServerPlayer player
    ) {
        boolean changed = false;
        Iterator<BlockPos> it = data.remainingMortars.iterator();
        while (it.hasNext()) {
            BlockPos mPos = it.next();
            if (level.hasChunkAt(mPos) && !level.getBlockState(mPos).is(WarfrontBlocks.MORTAR.get())) {
                it.remove();
                progress.trackedBlockPositions().remove(mPos);
                changed = true;
            }
        }

        if (changed) {
            int total = Math.max(1, progress.secondaryTargetProgress());
            progress.setSecondaryCurrentProgress(Math.min(total, total - data.remainingMortars.size()));
            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }
            if (!checkBatteryCompletion(level, regionX, regionZ, subX, subZ, progress, player)) {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
        }
    }

    private boolean checkBatteryCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        BatteryMissionData data = batteryDataMap.get(progress.missionInstanceId());
        boolean garrisonDone = progress.currentProgress() >= progress.targetProgress()
                || progress.trackedEntityUuids().isEmpty();
        boolean mortarsDone = progress.secondaryCurrentProgress() >= progress.secondaryTargetProgress()
                || (data != null && data.remainingMortars.isEmpty());

        if (!garrisonDone || !mortarsDone) {
            return false;
        }

        if (player != null) {
            player.sendSystemMessage(Component.translatable("chat.warfront.mission.battery_neutralized"));
        } else {
            ActiveCampaignMissionManager.notifyAttackingPlayers(
                    level, regionX, regionZ,
                    Component.translatable("chat.warfront.mission.battery_neutralized")
            );
        }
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

        if (!progress.trackedEntityUuids().remove(mob.getUUID())) {
            return false;
        }

        if (progress.currentProgress() < progress.targetProgress()) {
            progress.incrementProgress();
        }
        level.playSound(null, mob.blockPosition(), SoundEvents.CROSSBOW_HIT, SoundSource.HOSTILE, 0.9F, 0.95F);
        level.sendParticles(ParticleTypes.CRIT, mob.getX(), mob.getY() + 1.0D, mob.getZ(), 10, 0.25D, 0.25D, 0.25D, 0.05D);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }

        if (!checkBatteryCompletion(level, regionX, regionZ, subX, subZ, progress, null)) {
            ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
        }
        return true;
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

        BatteryMissionData data = batteryDataMap.get(progress.missionInstanceId());
        boolean removedFromData = data != null && data.remainingMortars.remove(pos);
        boolean removedFromTracked = progress.trackedBlockPositions().remove(pos);

        if (removedFromData || removedFromTracked) {
            int total = Math.max(1, progress.secondaryTargetProgress());
            if (data != null) {
                progress.setSecondaryCurrentProgress(Math.min(total, total - data.remainingMortars.size()));
            } else if (progress.secondaryCurrentProgress() < progress.secondaryTargetProgress()) {
                progress.incrementSecondaryProgress();
            }

            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }

            if (!checkBatteryCompletion(level, regionX, regionZ, subX, subZ, progress, player)) {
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
        batteryDataMap.remove(progress.missionInstanceId());
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
