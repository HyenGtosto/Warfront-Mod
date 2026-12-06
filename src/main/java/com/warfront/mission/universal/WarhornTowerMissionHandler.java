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
import com.warfront.region.SubRegionPos;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.MissionEntityTracker;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hard-tier mission handler for {@link com.warfront.mission.MissionType#WARHORN_TOWER}.
 *
 * Spawns a 50-block tall iron-bars Warhorn Tower inside a 2-block-tall circular iron perimeter,
 * defended at the base by 2 Rapidbows and 2 Ironclads near the tower legs:
 * - Phase 1: Climb the tower and destroy all 4 warhorns within the 120-second countdown.
 * - Phase 2: Defeat the 6-mob warband approaching together from outside the compound.
 */
public final class WarhornTowerMissionHandler implements MissionObjectiveHandler {

    private static final WarhornTowerMissionHandler INSTANCE = new WarhornTowerMissionHandler();
    private static final int WARBAND_SIZE = 6;

    private final ConcurrentHashMap<UUID, WarhornTowerData> towerDataMap = new ConcurrentHashMap<>();

    private static final class WarhornTowerData {
        final BlockPos anchor;
        final List<BlockPos> remainingWarhorns;
        final int totalWarhorns;
        int countdownTicks = 120 * 20;
        final List<UUID> battalionUuids = new ArrayList<>();
        int battalionKills = 0;
        final int targetBattalionKills = WARBAND_SIZE;
        long lastTickTime = 0;
        long lastWaveSpawnTime = 0;

        WarhornTowerData(BlockPos anchor, List<BlockPos> remainingWarhorns, int totalWarhorns) {
            this.anchor = anchor;
            this.remainingWarhorns = new ArrayList<>(remainingWarhorns);
            this.totalWarhorns = Math.max(1, totalWarhorns);
        }
    }

    private WarhornTowerMissionHandler() {
    }

    public static WarhornTowerMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void clearAll() {
        towerDataMap.clear();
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
        WarhornTowerData data = towerDataMap.get(instanceId);

        if (data == null) {
            if (progress.temporaryStructuresBuilt() && progress.missionSiteAnchor() != null) {
                if (MissionSiteSnapshotManager.get(instanceId) == null) {
                    data = rehydrateTowerData(level, progress.missionSiteAnchor(), progress);
                    towerDataMap.put(instanceId, data);
                    if (progress.phaseIndex() == 0) {
                        checkWarhornIntegrity(level, regionX, regionZ, subX, subZ, progress, data, player);
                    }
                    return;
                }
                buildAndPopulateTower(level, regionX, regionZ, subX, subZ, progress, progress.missionSiteAnchor(), true);
                if (player != null) {
                    player.displayClientMessage(Component.translatable("chat.warfront.mission.warhorn_reactivated"), true);
                }
                return;
            }

            RegionData regions = RegionData.get(level);
            long missionSeed = (regions != null) ? regions.calculateMissionSeed(regionX, regionZ) : 0L;
            BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(level, regionX, regionZ, subX, subZ, missionSeed, 19, 19);
            progress.setMissionSiteAnchor(anchor);
            buildAndPopulateTower(level, regionX, regionZ, subX, subZ, progress, anchor, false);
            return;
        }

        // Phase 1: 120s alarm countdown + destroy all 4 warhorns
        if (progress.phaseIndex() == 0) {
            if (level.getGameTime() % 20L == 0L) {
                checkWarhornIntegrity(level, regionX, regionZ, subX, subZ, progress, data, player);
                if (progress.phaseIndex() != 0) {
                    return;
                }
            }

            long now = level.getGameTime();
            if (data.lastTickTime == 0) {
                data.lastTickTime = now;
            }
            long elapsed = now - data.lastTickTime;
            data.lastTickTime = now;

            int step = (elapsed > 0 && elapsed < 40) ? (int) elapsed : 1;
            data.countdownTicks = Math.max(0, data.countdownTicks - step);

            int remainingSeconds = data.countdownTicks / 20;

            if (data.countdownTicks == 30 * 20 || data.countdownTicks == 80 * 20) {
                spawnBorderWaveIfReachable(level, regionX, regionZ, subX, subZ, progress, data);
            }

            if (data.countdownTicks % 20 == 0 && player != null) {
                player.displayClientMessage(
                        Component.translatable("chat.warfront.mission.warhorn_countdown", remainingSeconds),
                        true
                );
            }

            if (data.countdownTicks <= 0) {
                BlockPos hornPos = data.anchor.above(48);
                level.playSound(null, hornPos, SoundEvents.GOAT_HORN_SOUND_VARIANTS.get(2).value(), SoundSource.HOSTILE, 64.0F, 1.0F);
                level.playSound(null, hornPos, SoundEvents.GOAT_HORN_SOUND_VARIANTS.get(2).value(), SoundSource.HOSTILE, 64.0F, 1.06F);
                level.playSound(null, hornPos, SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 48.0F, 0.70F);
                transitionToPhase2(level, regionX, regionZ, subX, subZ, progress, data, false);
            }
        } else if (progress.phaseIndex() == 1) {
            long now = level.getGameTime();
            if (data.lastWaveSpawnTime == 0) {
                data.lastWaveSpawnTime = now;
            }
            if (now - data.lastWaveSpawnTime >= 35L * 20L) {
                data.lastWaveSpawnTime = now;
                if (MissionEntityTracker.getLivingMissionMobCount(progress.missionInstanceId(), level) < 6) {
                    spawnBorderWaveIfReachable(level, regionX, regionZ, subX, subZ, progress, data);
                }
            }
        }
    }

    private void buildAndPopulateTower(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            BlockPos anchor,
            boolean isRetryRebuild
    ) {
        UUID instanceId = progress.missionInstanceId();
        progress.setMissionSiteAnchor(anchor);

        MissionSiteSnapshot snapshot = isRetryRebuild
                ? MissionSiteSnapshotManager.get(instanceId)
                : MissionSiteSnapshotManager.getOrCreate(instanceId, regionX, regionZ, subX, subZ);

        HardMissionStructures.WarHornTowerResult res = HardMissionStructures.buildWarHornTower(level, anchor, snapshot);

        int totalHorns = Math.max(1, res.warhornPositions().size());
        WarhornTowerData data = new WarhornTowerData(anchor, res.warhornPositions(), totalHorns);
        data.countdownTicks = 120 * 20;
        towerDataMap.put(instanceId, data);

        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(res.warhornPositions());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(res.structureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(0);
        progress.setTargetProgress(totalHorns);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);
        progress.trackedEntityUuids().clear();

        spawnBaseTowerDefenders(level, instanceId, regionX, regionZ, subX, subZ, progress, res);
        level.playSound(null, anchor.above(48), SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 3.0F, 0.8F);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnBaseTowerDefenders(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz,
            int sx, int sz,
            ActiveSubRegionProgress progress,
            HardMissionStructures.WarHornTowerResult res
    ) {
        // 2 Rapidbows & 2 Ironclads stationed at the tower base near the legs
        for (BlockPos pos : res.rapidbowSpawns()) {
            Mob rapidbow = ModEntities.PILLAGER_RAPIDBOW.get().create(level);
            if (rapidbow != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, rapidbow, instanceId, rx, rz, sx, sz, progress, pos)) {
                BiomeMissionSiteHelper.stripWanderGoals(rapidbow);
                rapidbow.goalSelector.addGoal(1, new MissionPostGuardGoal(rapidbow, pos, 3.0D, 1.0D));
            }
        }
        for (BlockPos pos : res.ironcladSpawns()) {
            Mob ironclad = ModEntities.PILLAGER_IRONCLAD.get().create(level);
            if (ironclad != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, ironclad, instanceId, rx, rz, sx, sz, progress, pos)) {
                BiomeMissionSiteHelper.stripWanderGoals(ironclad);
                ironclad.goalSelector.addGoal(1, new MissionPostGuardGoal(ironclad, pos, 10.0D, 1.05D));
            }
        }
    }

    private WarhornTowerData rehydrateTowerData(
            ServerLevel level,
            BlockPos anchor,
            ActiveSubRegionProgress progress
    ) {
        List<BlockPos> remaining = new ArrayList<>();
        for (BlockPos wp : progress.trackedBlockPositions()) {
            if (!level.hasChunkAt(wp) || level.getBlockState(wp).is(WarfrontBlocks.WARHORN.get())) {
                remaining.add(wp.immutable());
            }
        }

        int totalHorns = Math.max(4, progress.phaseIndex() == 0 && progress.targetProgress() > 0
                ? progress.targetProgress()
                : Math.max(remaining.size(), 4));
        WarhornTowerData data = new WarhornTowerData(anchor, remaining, totalHorns);

        if (progress.phaseIndex() == 1) {
            data.battalionKills = Math.max(0, progress.currentProgress());
            for (UUID uuid : progress.trackedEntityUuids()) {
                if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) {
                    continue;
                }
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
                if (!hasGoal) {
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, anchor, 24.0D, 1.15D));
                }
                if (mob.getType() != ModEntities.PILLAGER_RAPIDBOW.get()
                        && mob.getType() != ModEntities.PILLAGER_IRONCLAD.get()) {
                    data.battalionUuids.add(uuid);
                }
            }
        } else {
            for (UUID uuid : progress.trackedEntityUuids()) {
                if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) {
                    continue;
                }
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                        .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
                if (!hasGoal) {
                    double radius = mob.getType() == ModEntities.PILLAGER_RAPIDBOW.get() ? 3.0D : 10.0D;
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, mob.blockPosition(), radius, 1.0D));
                }
            }
        }

        return data;
    }

    private void checkWarhornIntegrity(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            WarhornTowerData data,
            ServerPlayer player
    ) {
        if (progress.phaseIndex() != 0) {
            return;
        }
        boolean changed = false;
        Iterator<BlockPos> it = data.remainingWarhorns.iterator();
        while (it.hasNext()) {
            BlockPos wp = it.next();
            if (level.hasChunkAt(wp) && !level.getBlockState(wp).is(WarfrontBlocks.WARHORN.get())) {
                it.remove();
                progress.trackedBlockPositions().remove(wp);
                changed = true;
            }
        }
        if (changed) {
            int destroyed = Math.min(data.totalWarhorns, data.totalWarhorns - data.remainingWarhorns.size());
            progress.setCurrentProgress(destroyed);
            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }
            if (data.remainingWarhorns.isEmpty()) {
                transitionToPhase2(level, regionX, regionZ, subX, subZ, progress, data, true);
            } else {
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
        }
    }

    private void transitionToPhase2(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            WarhornTowerData data,
            boolean hornsSilenced
    ) {
        progress.setPhaseIndex(1);
        progress.setTargetProgress(data.targetBattalionKills);
        progress.setCurrentProgress(0);
        data.battalionKills = 0;

        Component titleMsg = Component.translatable(hornsSilenced
                ? "chat.warfront.mission.warhorn_phase2_sabotaged"
                : "chat.warfront.mission.warhorn_phase2_sounded");
        ActiveCampaignMissionManager.notifyAttackingPlayersActionbar(level, regionX, regionZ, titleMsg);

        spawnOuterApproachingWarband(level, regionX, regionZ, subX, subZ, progress, data);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnOuterApproachingWarband(
            ServerLevel level,
            int rx, int rz,
            int sx, int sz,
            ActiveSubRegionProgress progress,
            WarhornTowerData data
    ) {
        BlockPos musterPoint = resolveOuterMusterPoint(level, rx, rz, sx, sz, data.anchor);
        SubRegionBorder approachDir = directionFromAnchor(data.anchor, musterPoint);
        Component dirName = Component.translatable(switch (approachDir) {
            case NORTH -> "direction.warfront.north";
            case SOUTH -> "direction.warfront.south";
            case WEST -> "direction.warfront.west";
            case EAST -> "direction.warfront.east";
        });
        ActiveCampaignMissionManager.notifyAttackingPlayersActionbar(
                level, rx, rz, Component.translatable("chat.warfront.mission.warhorn_reinforcements", dirName));

        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.calculateEffectiveResistance(rx, rz) : 50.0F;
        SquadUpgradeTracker upgradeTracker = SquadUpgradeTracker.forSquadSize(WARBAND_SIZE);

        int[][] groupOffsets = {{0, 0}, {-2, 0}, {2, 0}, {0, -2}, {0, 2}, {-1, 1}};
        for (int i = 0; i < WARBAND_SIZE; i++) {
            Mob mob;
            if (i == 0) {
                mob = ModEntities.PILLAGER_COMMANDER.get().create(level);
            } else if (i <= 2) {
                mob = ModEntities.PILLAGER_ELITE.get().create(level);
            } else {
                mob = (EnemyEntityResolver.resolvePillagerRole(PillagerEnemyRole.RANGED, level, resistance, upgradeTracker) instanceof Mob r)
                        ? r
                        : ModEntities.PILLAGER_MARKSMAN.get().create(level);
            }
            if (mob == null) continue;

            int mx = musterPoint.getX() + groupOffsets[i][0];
            int mz = musterPoint.getZ() + groupOffsets[i][1];
            int standY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, mx, mz);
            BlockPos spawnPos = new BlockPos(mx, standY != Integer.MIN_VALUE ? standY : musterPoint.getY(), mz);

            if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, progress.missionInstanceId(), rx, rz, sx, sz, progress, spawnPos)) {
                BiomeMissionSiteHelper.stripWanderGoals(mob);
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, data.anchor, 24.0D, 1.15D));
                mob.getNavigation().moveTo(data.anchor.getX() + 0.5D, data.anchor.getY(), data.anchor.getZ() + 0.5D, 1.15D);
                data.battalionUuids.add(mob.getUUID());
            }
        }
    }

    private BlockPos resolveOuterMusterPoint(
            ServerLevel level,
            int rx, int rz,
            int sx, int sz,
            BlockPos anchor
    ) {
        List<SubRegionBorder> borders = getPillagerControlledBorders(level, rx, rz, sx, sz);
        if (!borders.isEmpty()) {
            SubRegionBorder border = borders.get(level.getRandom().nextInt(borders.size()));
            BlockPos borderPoint = pickBorderPointOnEdge(level, border, rx, rz, sx, sz);
            if (borderPoint != null && borderPoint.distSqr(anchor) >= 18.0D * 18.0D) {
                return borderPoint;
            }
        }

        int subMinX = rx * RegionData.REGION_SIZE_BLOCKS + sx * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMinZ = rz * RegionData.REGION_SIZE_BLOCKS + sz * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMaxX = subMinX + SubRegionPos.SUBREGION_SIZE_BLOCKS - 3;
        int subMaxZ = subMinZ + SubRegionPos.SUBREGION_SIZE_BLOCKS - 3;

        int startAngle = level.getRandom().nextInt(16);
        for (int radius : new int[]{24, 21, 27, 18}) {
            for (int step = 0; step < 16; step++) {
                double angle = ((startAngle + step) % 16) * (Math.PI * 2.0D / 16.0D);
                int cx = Math.clamp(anchor.getX() + (int) Math.round(Math.cos(angle) * radius), subMinX + 2, subMaxX);
                int cz = Math.clamp(anchor.getZ() + (int) Math.round(Math.sin(angle) * radius), subMinZ + 2, subMaxZ);
                if (Math.hypot(cx - anchor.getX(), cz - anchor.getZ()) < 16.0D) {
                    continue;
                }
                int standY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, cx, cz);
                if (standY != Integer.MIN_VALUE) {
                    BlockPos p = new BlockPos(cx, standY, cz);
                    if (level.getFluidState(p).isEmpty() && level.getFluidState(p.above()).isEmpty()) {
                        return p;
                    }
                }
            }
        }

        int fallbackX = Math.clamp(anchor.getX() + 20, subMinX + 2, subMaxX);
        int fallbackY = Math.max(level.getMinBuildHeight() + 5,
                level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, fallbackX, anchor.getZ()));
        return new BlockPos(fallbackX, fallbackY, anchor.getZ());
    }

    private static SubRegionBorder directionFromAnchor(BlockPos anchor, BlockPos point) {
        int dx = point.getX() - anchor.getX();
        int dz = point.getZ() - anchor.getZ();
        if (Math.abs(dx) >= Math.abs(dz)) {
            return dx >= 0 ? SubRegionBorder.EAST : SubRegionBorder.WEST;
        }
        return dz >= 0 ? SubRegionBorder.SOUTH : SubRegionBorder.NORTH;
    }

    public enum SubRegionBorder {
        NORTH, SOUTH, WEST, EAST
    }

    private static List<SubRegionBorder> getPillagerControlledBorders(ServerLevel level, int rx, int rz, int sx, int sz) {
        RegionData regions = RegionData.get(level);
        if (regions == null) return Collections.emptyList();

        List<SubRegionBorder> pillagerBorders = new ArrayList<>();

        int northRx = rx, northRz = (sz == 0) ? rz - 1 : rz;
        int northSx = sx, northSz = (sz == 0) ? 1 : 0;
        if (isPillagerTerritory(regions, northRx, northRz, northSx, northSz)) {
            pillagerBorders.add(SubRegionBorder.NORTH);
        }

        int southRx = rx, southRz = (sz == 1) ? rz + 1 : rz;
        int southSx = sx, southSz = (sz == 1) ? 0 : 1;
        if (isPillagerTerritory(regions, southRx, southRz, southSx, southSz)) {
            pillagerBorders.add(SubRegionBorder.SOUTH);
        }

        int westRx = (sx == 0) ? rx - 1 : rx, westRz = rz;
        int westSx = (sx == 0) ? 1 : 0, westSz = sz;
        if (isPillagerTerritory(regions, westRx, westRz, westSx, westSz)) {
            pillagerBorders.add(SubRegionBorder.WEST);
        }

        int eastRx = (sx == 1) ? rx + 1 : rx, eastRz = rz;
        int eastSx = (sx == 1) ? 0 : 1, eastSz = sz;
        if (isPillagerTerritory(regions, eastRx, eastRz, eastSx, eastSz)) {
            pillagerBorders.add(SubRegionBorder.EAST);
        }

        return pillagerBorders;
    }

    private static boolean isPillagerTerritory(RegionData regions, int rx, int rz, int sx, int sz) {
        RegionData.SubRegionState state = regions.subRegionAt(rx, rz, sx, sz);
        if (state != null) {
            return state.owner() == Faction.PILLAGER_CONQUERORS;
        }
        RegionData.Region reg = regions.regionAt(rx, rz);
        return reg != null && reg.owner() == Faction.PILLAGER_CONQUERORS;
    }

    private void spawnBorderWaveIfReachable(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            WarhornTowerData data
    ) {
        List<SubRegionBorder> borders = getPillagerControlledBorders(level, regionX, regionZ, subX, subZ);
        if (borders.isEmpty()) {
            return;
        }

        SubRegionBorder border = borders.get(level.getRandom().nextInt(borders.size()));
        BlockPos borderSpawn = pickBorderPointOnEdge(level, border, regionX, regionZ, subX, subZ);
        if (borderSpawn == null) {
            return;
        }

        Component borderName = Component.translatable(switch (border) {
            case NORTH -> "direction.warfront.north";
            case SOUTH -> "direction.warfront.south";
            case WEST -> "direction.warfront.west";
            case EAST -> "direction.warfront.east";
        });
        ActiveCampaignMissionManager.notifyAttackingPlayersActionbar(level, regionX, regionZ,
                Component.translatable("chat.warfront.mission.warhorn_reinforcements", borderName));

        BlockPos hornPos = data.anchor.above(48);
        level.playSound(null, hornPos, SoundEvents.GOAT_HORN_SOUND_VARIANTS.get(2).value(), SoundSource.HOSTILE, 128.0F, 1.0F);
        level.playSound(null, hornPos, SoundEvents.GOAT_HORN_SOUND_VARIANTS.get(2).value(), SoundSource.HOSTILE, 128.0F, 1.06F);
        level.playSound(null, hornPos, SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 96.0F, 0.70F);

        for (int i = 0; i < 3; i++) {
            Mob mob = (i < 2)
                    ? ModEntities.PILLAGER_WARRIOR.get().create(level)
                    : ModEntities.PILLAGER_MARKSMAN.get().create(level);
            if (mob != null) {
                int ox = level.getRandom().nextInt(5) - 2;
                int oz = level.getRandom().nextInt(5) - 2;
                int mx = borderSpawn.getX() + ox;
                int mz = borderSpawn.getZ() + oz;
                int my = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, mx, mz);
                if (my == Integer.MIN_VALUE) my = borderSpawn.getY();

                BlockPos spawnPos = new BlockPos(mx, my, mz);
                if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, progress.missionInstanceId(), regionX, regionZ, subX, subZ, progress, spawnPos)) {
                    BiomeMissionSiteHelper.stripWanderGoals(mob);
                    mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, data.anchor, 24.0D, 1.15D));
                    mob.getNavigation().moveTo(data.anchor.getX() + 0.5D, data.anchor.getY(), data.anchor.getZ() + 0.5D, 1.15D);
                }
            }
        }
    }

    private BlockPos pickBorderPointOnEdge(ServerLevel level, SubRegionBorder border, int rx, int rz, int sx, int sz) {
        int subMinX = rx * RegionData.REGION_SIZE_BLOCKS + sx * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMinZ = rz * RegionData.REGION_SIZE_BLOCKS + sz * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int size = SubRegionPos.SUBREGION_SIZE_BLOCKS;

        for (int attempt = 0; attempt < 16; attempt++) {
            int x, z;
            switch (border) {
                case NORTH -> { x = subMinX + level.getRandom().nextInt(size); z = subMinZ; }
                case SOUTH -> { x = subMinX + level.getRandom().nextInt(size); z = subMinZ + size - 1; }
                case WEST -> { x = subMinX; z = subMinZ + level.getRandom().nextInt(size); }
                default -> { x = subMinX + size - 1; z = subMinZ + level.getRandom().nextInt(size); }
            }
            int y = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, x, z);
            if (y != Integer.MIN_VALUE) {
                BlockPos p = new BlockPos(x, y, z);
                if (level.getFluidState(p).isEmpty() && level.getFluidState(p.above()).isEmpty()) {
                    return p;
                }
            }
        }
        return null;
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
        if (progress == null || progress.isCompleted()) {
            return false;
        }

        WarhornTowerData data = towerDataMap.get(progress.missionInstanceId());
        if (data == null) {
            return false;
        }

        if (progress.phaseIndex() == 1) {
            if (mob != null && data.battalionUuids.remove(mob.getUUID())) {
                data.battalionKills++;
                progress.setCurrentProgress(Math.min(data.targetBattalionKills, data.battalionKills));

                RegionData regions = RegionData.get(level);
                if (regions != null) {
                    regions.setDirty();
                }

                if (data.battalionKills >= data.targetBattalionKills || data.battalionUuids.isEmpty()) {
                    triggerVictory(level, regionX, regionZ, subX, subZ, progress, null);
                } else {
                    ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
                }
                return true;
            }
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
        if (progress == null || progress.isCompleted() || progress.phaseIndex() != 0) {
            return false;
        }

        WarhornTowerData data = towerDataMap.get(progress.missionInstanceId());
        if (data == null) {
            return false;
        }

        boolean removed = data.remainingWarhorns.remove(pos);
        boolean trackedRemoved = progress.trackedBlockPositions().remove(pos);
        if (removed || trackedRemoved || state.is(WarfrontBlocks.WARHORN.get())) {
            int destroyed = Math.min(data.totalWarhorns, data.totalWarhorns - data.remainingWarhorns.size());
            progress.setCurrentProgress(destroyed);

            level.playSound(null, pos, SoundEvents.ANVIL_BREAK, SoundSource.BLOCKS, 1.2F, 0.85F);
            level.sendParticles(ParticleTypes.SMOKE, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 12, 0.25D, 0.25D, 0.25D, 0.05D);
            level.sendParticles(ParticleTypes.CRIT, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 10, 0.25D, 0.25D, 0.25D, 0.06D);

            RegionData regions = RegionData.get(level);
            if (regions != null) {
                regions.setDirty();
            }

            if (data.remainingWarhorns.isEmpty()) {
                transitionToPhase2(level, regionX, regionZ, subX, subZ, progress, data, true);
            } else {
                if (player != null) {
                    player.displayClientMessage(
                            Component.translatable("chat.warfront.mission.warhorn_broken", destroyed, data.totalWarhorns),
                            true
                    );
                }
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
            }
            return true;
        }

        return false;
    }

    private void triggerVictory(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            ServerPlayer player
    ) {
        if (player != null) {
            player.sendSystemMessage(Component.translatable("chat.warfront.mission.warhorn_neutralized"));
        } else {
            ActiveCampaignMissionManager.notifyAttackingPlayers(level, regionX, regionZ,
                    Component.translatable("chat.warfront.mission.warhorn_neutralized"));
        }

        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
    }

    @Override
    public void onCleanup(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        towerDataMap.remove(progress.missionInstanceId());
        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        progress.setPhaseIndex(0);
    }
}
