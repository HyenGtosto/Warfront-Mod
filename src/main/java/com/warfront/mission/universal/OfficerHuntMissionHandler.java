package com.warfront.mission.universal;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.block.SalvageMachineryBlock;
import com.warfront.block.WarfrontBlocks;
import com.warfront.entity.ModEntities;
import com.warfront.entity.PillagerCommanderEntity;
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
import com.warfront.spawn.MissionEntityTracker;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hard-tier mission handler for {@link com.warfront.mission.MissionType#OFFICER_HUNT}.
 *
 * Spawns a 27x31 military encampment featuring outer tents, weapon racks,
 * and a central Command Pavilion housing the Pillager Commander and his War Desk.
 *
 * Multi-phase gameplay:
 * - Phase 1 (phaseIndex=1): Assassinate the Pillager Commander inside the Command Pavilion.
 * - Phase 2 (phaseIndex=2): Camp alarm sounds. Survive the 45-second counter-assault OR eliminate all 12 responders.
 *
 * On victory, the Commander's War Desk disarms to yield the Commander's Battle Standard.
 */
public final class OfficerHuntMissionHandler implements MissionObjectiveHandler {

    private static final OfficerHuntMissionHandler INSTANCE = new OfficerHuntMissionHandler();
    private static final int TARGET_RESPONSE_KILLS = 12;

    private final ConcurrentHashMap<UUID, OfficerHuntData> huntDataMap = new ConcurrentHashMap<>();

    public static class OfficerHuntData {
        final BlockPos anchor;
        final BlockPos warDeskPos;
        final List<BlockPos> warDeskPositions;
        final List<BlockPos> chestPositions;
        UUID commanderUuid;
        final List<UUID> responseSquadUuids = new ArrayList<>();
        int survivalTicks = 0;
        int responseKills = 0;
        final int targetResponseKills = TARGET_RESPONSE_KILLS;
        long lastTickTime = 0;
        boolean victorious = false;

        OfficerHuntData(
                BlockPos anchor,
                BlockPos warDeskPos,
                List<BlockPos> warDeskPositions,
                List<BlockPos> chestPositions
        ) {
            this.anchor = anchor;
            this.warDeskPos = warDeskPos;
            this.warDeskPositions = new ArrayList<>(warDeskPositions);
            this.chestPositions = new ArrayList<>(chestPositions);
        }
    }

    private OfficerHuntMissionHandler() {
    }

    public static OfficerHuntMissionHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void clearAll() {
        huntDataMap.clear();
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
        OfficerHuntData data = huntDataMap.get(instanceId);

        // 1. Initial Site Construction, Retry Repair, or Server-Restart Rehydration
        if (data == null) {
            if (!progress.temporaryStructuresBuilt()) {
                RegionData regions = RegionData.get(level);
                long missionSeed = (regions != null) ? regions.calculateMissionSeed(regionX, regionZ) : level.getSeed();
                BlockPos anchor = MissionSiteAnchorResolver.resolveDryLandAnchor(
                        level, regionX, regionZ, subX, subZ, missionSeed, 27, 31);
                if (anchor == null) {
                    return;
                }
                buildAndPopulateCamp(level, regionX, regionZ, subX, subZ, progress, anchor, false, player);
                return;
            }

            BlockPos anc = progress.missionSiteAnchor();
            if (anc == null) {
                RegionData regions = RegionData.get(level);
                long missionSeed = (regions != null) ? regions.calculateMissionSeed(regionX, regionZ) : level.getSeed();
                anc = MissionSiteAnchorResolver.resolveDryLandAnchor(
                        level, regionX, regionZ, subX, subZ, missionSeed, 27, 31);
                if (anc == null) {
                    return;
                }
                progress.setMissionSiteAnchor(anc);
            }

            if (progress.phaseIndex() == 0) {
                buildAndPopulateCamp(level, regionX, regionZ, subX, subZ, progress, anc, true, player);
            } else {
                data = rehydrateOfficerHuntData(level, anc, progress);
                huntDataMap.put(instanceId, data);
            }
            return;
        }

        // 2. Phase 2 Timer Evaluation (Survival countdown: 45s = 900 ticks) & response death sweep
        if (progress.phaseIndex() == 2) {
            long now = level.getGameTime();
            if (data.lastTickTime == 0) {
                data.lastTickTime = now;
            }
            long elapsed = now - data.lastTickTime;
            data.lastTickTime = now;
            if (elapsed > 0 && elapsed < 40) {
                data.survivalTicks += (int) elapsed;
            } else {
                data.survivalTicks += 1;
            }

            if (now % 20L == 0L && !data.responseSquadUuids.isEmpty()) {
                boolean swept = false;
                Iterator<UUID> it = data.responseSquadUuids.iterator();
                while (it.hasNext()) {
                    UUID uuid = it.next();
                    Entity ent = level.getEntity(uuid);
                    if (ent != null && !ent.isAlive()) {
                        it.remove();
                        progress.trackedEntityUuids().remove(uuid);
                        data.responseKills++;
                        swept = true;
                    }
                }
                if (swept && data.responseKills >= data.targetResponseKills) {
                    triggerVictory(level, regionX, regionZ, subX, subZ, progress, data, player);
                    return;
                }
            }

            int remainingSeconds = Math.max(0, 45 - (data.survivalTicks / 20));
            progress.setCurrentProgress(45 - remainingSeconds);

            if (data.survivalTicks % 20 == 0 && remainingSeconds > 0) {
                if (player != null) {
                    player.displayClientMessage(
                            Component.translatable("chat.warfront.mission.officer_alarm_countdown",
                                    remainingSeconds, data.responseKills, data.targetResponseKills),
                            true
                    );
                }
            }

            if (data.survivalTicks >= 45 * 20 || data.responseKills >= data.targetResponseKills) {
                triggerVictory(level, regionX, regionZ, subX, subZ, progress, data, player);
            }
        }
    }

    private void buildAndPopulateCamp(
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
        MissionSiteSnapshot snapshot = MissionSiteSnapshotManager.getOrCreate(
                level, instanceId, regionX, regionZ, subX, subZ);
        HardMissionStructures.OfficerCampResult result = HardMissionStructures.buildOfficerCamp(level, anchor, snapshot);
        MissionSiteSnapshotManager.persist(level, snapshot);

        if (result.warDeskPos() != null) {
            SalvageMachineryBlock.rearm(level, result.warDeskPos());
        }
        for (BlockPos dp : result.warDeskPositions()) {
            SalvageMachineryBlock.rearm(level, dp);
        }

        OfficerHuntData data = new OfficerHuntData(
                anchor, result.warDeskPos(), result.warDeskPositions(), result.chestPositions());
        huntDataMap.put(instanceId, data);

        progress.trackedBlockPositions().clear();
        progress.trackedBlockPositions().addAll(result.structureBlocks());
        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(result.structureBlocks());
        progress.setTemporaryStructuresBuilt(true);
        progress.setPhaseIndex(1); // Phase 1: Assassination
        progress.setTargetProgress(1);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);

        progress.trackedEntityUuids().clear();
        spawnCampEntities(level, result, instanceId, regionX, regionZ, subX, subZ, progress, data);

        if (isRetryRepair && player != null) {
            player.displayClientMessage(Component.translatable("chat.warfront.mission.officer_camp_repaired"), true);
        }

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private OfficerHuntData rehydrateOfficerHuntData(
            ServerLevel level,
            BlockPos anchor,
            ActiveSubRegionProgress progress
    ) {
        int bx = anchor.getX();
        int groundY = anchor.getY() - 1;
        int bz = anchor.getZ();

        List<BlockPos> warDeskPositions = new ArrayList<>();
        List<BlockPos> chestPositions = new ArrayList<>();
        Set<BlockPos> mergedBlocks = new LinkedHashSet<>(progress.structureBlockPositions());

        for (int dx = -14; dx <= 14; dx++) {
            for (int dz = -16; dz <= 16; dz++) {
                for (int dy = -2; dy <= 12; dy++) {
                    BlockPos p = new BlockPos(bx + dx, groundY + dy, bz + dz);
                    if (!level.hasChunkAt(p)) continue;
                    BlockState bs = level.getBlockState(p);
                    if (!bs.isAir()) {
                        BlockPos imm = p.immutable();
                        mergedBlocks.add(imm);
                        if (bs.is(WarfrontBlocks.COMMANDER_WAR_DESK.get())) {
                            warDeskPositions.add(imm);
                        } else if (bs.is(Blocks.CHEST)) {
                            chestPositions.add(imm);
                        }
                    }
                }
            }
        }

        progress.structureBlockPositions().clear();
        progress.structureBlockPositions().addAll(mergedBlocks);
        if (progress.trackedBlockPositions().isEmpty()) {
            progress.trackedBlockPositions().addAll(mergedBlocks);
        }

        BlockPos warDeskMid = warDeskPositions.isEmpty()
                ? anchor.offset(0, 0, 9)
                : new BlockPos(
                        warDeskPositions.stream().mapToInt(BlockPos::getX).sum() / warDeskPositions.size(),
                        warDeskPositions.stream().mapToInt(BlockPos::getY).sum() / warDeskPositions.size(),
                        warDeskPositions.stream().mapToInt(BlockPos::getZ).sum() / warDeskPositions.size());

        OfficerHuntData data = new OfficerHuntData(anchor, warDeskMid, warDeskPositions, chestPositions);
        if (progress.phaseIndex() == 2) {
            data.survivalTicks = Math.max(0, progress.currentProgress()) * 20;
            data.lastTickTime = level.getGameTime();
        }

        for (UUID uuid : progress.trackedEntityUuids()) {
            if (!(level.getEntity(uuid) instanceof Mob mob) || !mob.isAlive()) {
                continue;
            }
            BiomeMissionSiteHelper.stripWanderGoals(mob);
            if (mob instanceof PillagerCommanderEntity || mob.getPersistentData().getBoolean("isOfficerCommander")) {
                data.commanderUuid = uuid;
            }
            if (mob.getPersistentData().getBoolean("isOfficerResponse")) {
                data.responseSquadUuids.add(uuid);
            }
            boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
            if (!hasGoal) {
                BlockPos guardPost = mob.getPersistentData().getBoolean("isOfficerResponse") ? anchor : mob.blockPosition();
                double radius = mob.getPersistentData().getBoolean("isOfficerResponse") ? 20.0D : 18.0D;
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, guardPost, radius, 1.15D));
            }
        }

        if (progress.phaseIndex() == 2) {
            data.responseKills = Math.max(0, TARGET_RESPONSE_KILLS - data.responseSquadUuids.size());
        }
        return data;
    }

    private void setupMob(Mob mob, UUID instanceId, int rx, int rz, int sx, int sz, ActiveSubRegionProgress progress) {
        mob.addTag("warfront_mission");
        mob.getPersistentData().putBoolean("isMissionMob", true);
        mob.getPersistentData().putUUID("missionInstanceId", instanceId);
        mob.getPersistentData().putInt("originRegionX", rx);
        mob.getPersistentData().putInt("originRegionZ", rz);
        mob.getPersistentData().putInt("originSubX", sx);
        mob.getPersistentData().putInt("originSubZ", sz);
        mob.getPersistentData().putInt("faction", progress.targetFaction().id());

        MissionEntityTracker.registerMissionMob(mob, instanceId, rx, rz, sx, sz, progress.targetFaction());
        progress.trackedEntityUuids().add(mob.getUUID());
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

        OfficerHuntData data = huntDataMap.get(progress.missionInstanceId());
        if (data == null) {
            if (progress.missionSiteAnchor() == null) {
                return false;
            }
            data = rehydrateOfficerHuntData(level, progress.missionSiteAnchor(), progress);
            huntDataMap.put(progress.missionInstanceId(), data);
        }

        if (mob != null) {
            progress.trackedEntityUuids().remove(mob.getUUID());
        }

        // Phase 1: Commander Assassination
        if (progress.phaseIndex() <= 1) {
            if (mob != null && (mob.getUUID().equals(data.commanderUuid)
                    || mob instanceof PillagerCommanderEntity
                    || mob.getPersistentData().getBoolean("isOfficerCommander")
                    || "COMMANDER".equalsIgnoreCase(mobRoleName))) {
                progress.setPhaseIndex(2);
                progress.setTargetProgress(45); // 45 seconds survival
                progress.setCurrentProgress(0);
                data.survivalTicks = 0;
                data.responseKills = 0;
                data.lastTickTime = level.getGameTime();

                level.playSound(null, data.anchor, SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 3.0F, 1.0F);
                spawnOppositeApproachReinforcements(level, regionX, regionZ, subX, subZ, progress, data);

                RegionData regions = RegionData.get(level);
                if (regions != null) {
                    regions.setDirty();
                }

                ActiveCampaignMissionManager.notifyAttackingPlayersActionbar(level, regionX, regionZ,
                        Component.translatable("chat.warfront.mission.officer_alarm_started"));
                ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
                return true;
            }
        } else if (progress.phaseIndex() == 2) {
            // Phase 2: Killing response squad members accelerates survival
            if (mob != null && data.responseSquadUuids.remove(mob.getUUID())) {
                data.responseKills++;
                if (data.responseKills >= data.targetResponseKills) {
                    triggerVictory(level, regionX, regionZ, subX, subZ, progress, data, null);
                } else {
                    ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
                }
                return true;
            }
        }

        return false;
    }

    private void spawnOppositeApproachReinforcements(
            ServerLevel level,
            int rx, int rz,
            int sx, int sz,
            ActiveSubRegionProgress progress,
            OfficerHuntData data
    ) {
        BlockPos anchor = data.anchor;
        BlockPos westCenter = resolveDryApproachPoint(level, anchor, Direction.WEST);
        BlockPos eastCenter = resolveDryApproachPoint(level, anchor, Direction.EAST);
        BlockPos northCenter = resolveDryApproachPoint(level, anchor, Direction.NORTH);
        BlockPos southCenter = resolveDryApproachPoint(level, anchor, Direction.SOUTH);

        int ewDryScore = (westCenter != null ? 1 : 0) + (eastCenter != null ? 1 : 0);
        int nsDryScore = (northCenter != null ? 1 : 0) + (southCenter != null ? 1 : 0);

        boolean useEastWest = ewDryScore >= nsDryScore;
        Direction dirA = useEastWest ? Direction.WEST : Direction.NORTH;
        Direction dirB = useEastWest ? Direction.EAST : Direction.SOUTH;
        BlockPos groupACenter = useEastWest
                ? (westCenter != null ? westCenter : fallbackApproachPoint(level, anchor, dirA))
                : (northCenter != null ? northCenter : fallbackApproachPoint(level, anchor, dirA));
        BlockPos groupBCenter = useEastWest
                ? (eastCenter != null ? eastCenter : fallbackApproachPoint(level, anchor, dirB))
                : (southCenter != null ? southCenter : fallbackApproachPoint(level, anchor, dirB));

        RegionData regions = RegionData.get(level);
        float resistance = (regions != null) ? regions.regionAt(rx, rz).resistance() : 20.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(TARGET_RESPONSE_KILLS);

        PillagerEnemyRole[] roles = new PillagerEnemyRole[] {
                PillagerEnemyRole.FIGHTER,
                PillagerEnemyRole.FIGHTER,
                PillagerEnemyRole.FIGHTER,
                PillagerEnemyRole.FIGHTER,
                PillagerEnemyRole.RANGED,
                PillagerEnemyRole.RANGED
        };

        spawnApproachGroup(level, progress, data, rx, rz, sx, sz, groupACenter, dirA, resistance, upgradeTracker, roles);
        spawnApproachGroup(level, progress, data, rx, rz, sx, sz, groupBCenter, dirB, resistance, upgradeTracker, roles);
    }

    private BlockPos resolveDryApproachPoint(ServerLevel level, BlockPos anchor, Direction dir) {
        int[] radii = { 22, 19, 17 };
        for (int r : radii) {
            int wx = anchor.getX() + dir.getStepX() * r;
            int wz = anchor.getZ() + dir.getStepZ() * r;
            if (!level.hasChunk(wx >> 4, wz >> 4)) {
                continue;
            }
            int surfY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz);
            if (surfY != Integer.MIN_VALUE) {
                return new BlockPos(wx, surfY, wz);
            }
        }
        return null;
    }

    private BlockPos fallbackApproachPoint(ServerLevel level, BlockPos anchor, Direction dir) {
        int wx = anchor.getX() + dir.getStepX() * 19;
        int wz = anchor.getZ() + dir.getStepZ() * 19;
        int ry = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, wx, wz);
        return new BlockPos(wx, Math.max(level.getMinBuildHeight() + 5, ry), wz);
    }

    private void spawnApproachGroup(
            ServerLevel level,
            ActiveSubRegionProgress progress,
            OfficerHuntData data,
            int rx, int rz,
            int sx, int sz,
            BlockPos approachCenter,
            Direction outwardDir,
            float resistance,
            SquadUpgradeTracker upgradeTracker,
            PillagerEnemyRole[] roles
    ) {
        // 6 distinct non-overlapping offsets around approachCenter
        int ox = outwardDir.getStepX();
        int oz = outwardDir.getStepZ();
        int px = -oz;
        int pz = ox;
        int[][] localSlots = {
                { -2, 0 }, { 0, 0 }, { 2, 0 },
                { -1, 2 }, { 1, 2 }, { 0, 3 }
        };

        BlockPos anchor = data.anchor;
        float yawToCamp = (float) Math.toDegrees(Math.atan2(
                anchor.getX() - approachCenter.getX(),
                anchor.getZ() - approachCenter.getZ()));
        Player nearestPlayer = level.getNearestPlayer(
                anchor.getX() + 0.5D, anchor.getY(), anchor.getZ() + 0.5D, 56.0D, false);

        UUID instanceId = progress.missionInstanceId();
        for (int i = 0; i < roles.length; i++) {
            int lateral = localSlots[i][0];
            int outward = localSlots[i][1];
            int wx = approachCenter.getX() + px * lateral + ox * outward;
            int wz = approachCenter.getZ() + pz * lateral + oz * outward;
            int surfaceY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz);
            int ry = (surfaceY != Integer.MIN_VALUE)
                    ? surfaceY
                    : level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, wx, wz);

            Entity created = EnemyEntityResolver.resolvePillagerRole(roles[i], level, resistance, upgradeTracker);
            if (!(created instanceof Mob responder)) {
                continue;
            }
            responder.moveTo(wx + 0.5D, ry, wz + 0.5D, yawToCamp, 0.0F);
            net.neoforged.neoforge.event.EventHooks.finalizeMobSpawn(
                    responder, level, level.getCurrentDifficultyAt(new BlockPos(wx, ry, wz)), MobSpawnType.EVENT, null);
            if (level.addFreshEntity(responder)) {
                setupMob(responder, instanceId, rx, rz, sx, sz, progress);
                BiomeMissionSiteHelper.stripWanderGoals(responder);
                responder.setPersistenceRequired();
                responder.getPersistentData().putBoolean("preventActiveDespawn", true);
                responder.getPersistentData().putBoolean("isOfficerResponse", true);
                responder.goalSelector.addGoal(1, new MissionPostGuardGoal(responder, anchor, 20.0D, 1.15D));
                if (nearestPlayer != null && !nearestPlayer.isCreative() && !nearestPlayer.isSpectator()) {
                    responder.setTarget(nearestPlayer);
                }
                data.responseSquadUuids.add(responder.getUUID());
            }
        }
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
        return false;
    }

    private void triggerVictory(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            OfficerHuntData data,
            ServerPlayer player
    ) {
        if (data != null) {
            data.victorious = true;
            if (data.warDeskPositions != null && !data.warDeskPositions.isEmpty()) {
                for (BlockPos dp : data.warDeskPositions) {
                    SalvageMachineryBlock.disarm(level, dp);
                }
            } else if (data.warDeskPos != null) {
                SalvageMachineryBlock.disarm(level, data.warDeskPos);
            }
        }

        if (player != null) {
            player.sendSystemMessage(Component.translatable("chat.warfront.mission.officer_neutralized"));
        } else {
            ActiveCampaignMissionManager.notifyAttackingPlayers(level, regionX, regionZ,
                    Component.translatable("chat.warfront.mission.officer_neutralized"));
        }

        ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
    }

    private void spawnCampEntities(
            ServerLevel level,
            HardMissionStructures.OfficerCampResult result,
            UUID instanceId,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            OfficerHuntData data
    ) {
        // Spawn Commander inside Big Tent in front of War Desk with boosted armor & stats
        Mob commander = ModEntities.PILLAGER_COMMANDER.get().create(level);
        if (commander != null) {
            commander.moveTo(result.commanderSpawnPos().getX() + 0.5D, result.commanderSpawnPos().getY(), result.commanderSpawnPos().getZ() + 0.5D, 0.0F, 0.0F);

            var armorAttr = commander.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR);
            if (armorAttr != null) armorAttr.setBaseValue(16.0D);

            var toughnessAttr = commander.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS);
            if (toughnessAttr != null) toughnessAttr.setBaseValue(8.0D);

            var healthAttr = commander.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
            if (healthAttr != null) {
                healthAttr.setBaseValue(65.0D);
                commander.setHealth(65.0F);
            }

            var kbAttr = commander.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.KNOCKBACK_RESISTANCE);
            if (kbAttr != null) kbAttr.setBaseValue(0.60D);

            commander.setCustomName(Component.translatable("entity.warfront.field_commander_target"));
            commander.setCustomNameVisible(true);

            net.neoforged.neoforge.event.EventHooks.finalizeMobSpawn(commander, level, level.getCurrentDifficultyAt(result.commanderSpawnPos()), MobSpawnType.EVENT, null);
            if (level.addFreshEntity(commander)) {
                setupMob(commander, instanceId, regionX, regionZ, subX, subZ, progress);
                commander.setPersistenceRequired();
                commander.getPersistentData().putBoolean("preventActiveDespawn", true);
                commander.getPersistentData().putBoolean("isOfficerCommander", true);
                commander.goalSelector.addGoal(1, new MissionPostGuardGoal(commander, result.warDeskPos() != null ? result.warDeskPos() : result.commanderSpawnPos(), 20.0D, 1.15D));
                data.commanderUuid = commander.getUUID();
            }
        }

        // Spawn 2 Armored Elite bodyguards inside the tent
        for (BlockPos bgPos : result.bodyguardSpawnPositions()) {
            Mob bodyguard = ModEntities.PILLAGER_ELITE.get().create(level);
            if (bodyguard != null) {
                bodyguard.moveTo(bgPos.getX() + 0.5D, bgPos.getY(), bgPos.getZ() + 0.5D, 0.0F, 0.0F);
                net.neoforged.neoforge.event.EventHooks.finalizeMobSpawn(bodyguard, level, level.getCurrentDifficultyAt(bgPos), MobSpawnType.EVENT, null);
                if (level.addFreshEntity(bodyguard)) {
                    setupMob(bodyguard, instanceId, regionX, regionZ, subX, subZ, progress);
                    bodyguard.setPersistenceRequired();
                    bodyguard.getPersistentData().putBoolean("preventActiveDespawn", true);
                    bodyguard.goalSelector.addGoal(1, new MissionPostGuardGoal(bodyguard, bgPos, 20.0D, 1.15D));
                }
            }
        }

        // Spawn outer tent / campfire sentries
        for (BlockPos pPos : result.outerPatrolSpawnPositions()) {
            Mob guard = ModEntities.PILLAGER_WARRIOR.get().create(level);
            if (guard != null) {
                guard.moveTo(pPos.getX() + 0.5D, pPos.getY(), pPos.getZ() + 0.5D, level.getRandom().nextFloat() * 360.0F, 0.0F);
                net.neoforged.neoforge.event.EventHooks.finalizeMobSpawn(guard, level, level.getCurrentDifficultyAt(pPos), MobSpawnType.EVENT, null);
                if (level.addFreshEntity(guard)) {
                    setupMob(guard, instanceId, regionX, regionZ, subX, subZ, progress);
                    guard.setPersistenceRequired();
                    guard.getPersistentData().putBoolean("preventActiveDespawn", true);
                    guard.goalSelector.addGoal(1, new MissionPostGuardGoal(guard, pPos, 16.0D, 1.10D));
                }
            }
        }
    }

    @Override
    public void onCleanup(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        OfficerHuntData data = huntDataMap.remove(progress.missionInstanceId());
        if (data != null && !data.victorious) {
            for (BlockPos cp : data.chestPositions) {
                if (level.hasChunkAt(cp) && level.getBlockEntity(cp) instanceof ChestBlockEntity chest) {
                    chest.setLootTable(null, 0L);
                    chest.clearContent();
                }
            }
        }

        ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        if (!progress.isCompleted()) {
            progress.setPhaseIndex(0);
        }
    }
}
