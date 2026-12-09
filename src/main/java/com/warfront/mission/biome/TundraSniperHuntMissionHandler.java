package com.warfront.mission.biome;

import com.warfront.ai.goal.ArcticSniperHuntGoal;
import com.warfront.entity.EntityTerrainVariant;
import com.warfront.entity.ModEntities;
import com.warfront.entity.PillagerRiflemanEntity;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.MissionType;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import com.warfront.spawn.TerrainSpawnDoctrine;
import com.warfront.spawn.WinterHazardHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Objective handler for TUNDRA_SNIPER_HUNT (Arctic Sniper Hunt - Easy).
 * Zero structures: deploys 4 Arctic-camouflaged Pillager Riflemen across separated
 * glacial snow/ice vantage spots with mission-exclusive crouched ambush & escape AI.
 * Primary objective: Eliminate all 4 Arctic Snipers (0/4).
 */
public final class TundraSniperHuntMissionHandler implements MissionObjectiveHandler {

    private static final TundraSniperHuntMissionHandler INSTANCE = new TundraSniperHuntMissionHandler();
    private static final int TOTAL_ARCTIC_SNIPERS = 4;
    private static final double SNIPER_FOLLOW_RANGE = 48.0D;
    private static final int MISSING_UUID_GRACE_TICKS = 40;

    private final Map<UUID, Long> lastRehydrateTick = new HashMap<>();
    private final Map<UUID, Integer> missingUuidGrace = new HashMap<>();

    private TundraSniperHuntMissionHandler() {
    }

    public static TundraSniperHuntMissionHandler getInstance() {
        return INSTANCE;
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
        boolean isFirstInit = !progress.temporaryStructuresBuilt();
        boolean needsRetryReset = progress.temporaryStructuresBuilt() && progress.phaseIndex() == 0;

        if (!isFirstInit && !needsRetryReset) {
            long gameTime = level.getGameTime();
            Long lastTick = this.lastRehydrateTick.get(instanceId);
            if (lastTick == null || (gameTime - lastTick) >= 20L) {
                this.lastRehydrateTick.put(instanceId, gameTime);
                rehydrateAndReconcileSnipers(level, regionX, regionZ, subX, subZ, progress);
            }
            return;
        }

        // Wait until all 4x4 subregion chunks are loaded so separated sniper spawns never cluster on one edge
        if (!areAllSubregionChunksLoaded(level, regionX, regionZ, subX, subZ)) {
            return;
        }

        if (needsRetryReset) {
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
        }

        List<BlockPos> spawnSpots = resolveSniperSpawnPositions(level, regionX, regionZ, subX, subZ);
        if (spawnSpots.isEmpty()) {
            return;
        }

        progress.structureBlockPositions().clear();
        progress.trackedBlockPositions().clear();
        progress.setTemporaryStructuresBuilt(true);
        progress.setMissionSiteAnchor(spawnSpots.get(0));

        spawnArcticSnipers(level, instanceId, regionX, regionZ, subX, subZ, progress, spawnSpots);

        int targetCount = progress.trackedEntityUuids().isEmpty()
                ? TOTAL_ARCTIC_SNIPERS
                : progress.trackedEntityUuids().size();
        progress.setTargetProgress(targetCount);
        progress.setCurrentProgress(0);
        progress.setSecondaryTargetProgress(0);
        progress.setSecondaryCurrentProgress(0);
        progress.setPhaseIndex(1);
        this.missingUuidGrace.keySet().removeIf(progress.trackedEntityUuids()::contains);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
        ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    private static boolean areAllSubregionChunksLoaded(ServerLevel level, int rx, int rz, int sx, int sz) {
        int baseChunkX = rx * 8 + sx * 4;
        int baseChunkZ = rz * 8 + sz * 4;
        for (int dx = 0; dx < 4; dx++) {
            for (int dz = 0; dz < 4; dz++) {
                if (!level.hasChunk(baseChunkX + dx, baseChunkZ + dz)) {
                    return false;
                }
            }
        }
        return true;
    }

    private List<BlockPos> resolveSniperSpawnPositions(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ
    ) {
        long siteSeed = level.getSeed()
                ^ ((long) regionX * 73856093L)
                ^ ((long) regionZ * 19349663L)
                ^ ((long) subX * 83492791L)
                ^ ((long) subZ * 2971215073L);

        // Tier 1: resolveMultipleDryLandAnchors with ignoreIceBlocks=false (rejects frozen rivers while standing atop solid ice peaks)
        List<BlockPos> anchors = new ArrayList<>(MissionSiteAnchorResolver.resolveMultipleDryLandAnchors(
                level, regionX, regionZ, subX, subZ, siteSeed, TOTAL_ARCTIC_SNIPERS, 3, 3, 20, 48,
                TerrainSpawnDoctrine.getPreferredTerrainsForMission(MissionType.TUNDRA_SNIPER_HUNT)
        ));

        int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SubRegionPos.SUBREGION_SIZE_BLOCKS;

        // Tier 2: 4-block grid scan over dry bare terrain at descending separation (12m -> 6m -> 2m)
        if (anchors.size() < TOTAL_ARCTIC_SNIPERS) {
            for (double minSep : new double[] { 12.0D, 6.0D, 2.0D }) {
                double minSepSq = minSep * minSep;
                for (int lx = 6; lx <= SubRegionPos.SUBREGION_SIZE_BLOCKS - 6 && anchors.size() < TOTAL_ARCTIC_SNIPERS; lx += 4) {
                    for (int lz = 6; lz <= SubRegionPos.SUBREGION_SIZE_BLOCKS - 6 && anchors.size() < TOTAL_ARCTIC_SNIPERS; lz += 4) {
                        int wx = subMinX + lx;
                        int wz = subMinZ + lz;
                        int y = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, wx, wz, false);
                        if (y == Integer.MIN_VALUE) continue;
                        BlockPos cand = new BlockPos(wx, y, wz);
                        if (!isSafeSniperStandSpot(level, cand, false)) continue;
                        if (isSeparatedFromAll(anchors, cand, minSepSq)) {
                            anchors.add(cand);
                        }
                    }
                }
            }
        }

        // Tier 3 emergency fallback: solid frozen-river surface with 2-block headroom (never underwater, never stacked)
        if (anchors.size() < TOTAL_ARCTIC_SNIPERS) {
            double iceSepSq = 8.0D * 8.0D;
            for (int lx = 6; lx <= SubRegionPos.SUBREGION_SIZE_BLOCKS - 6 && anchors.size() < TOTAL_ARCTIC_SNIPERS; lx += 4) {
                for (int lz = 6; lz <= SubRegionPos.SUBREGION_SIZE_BLOCKS - 6 && anchors.size() < TOTAL_ARCTIC_SNIPERS; lz += 4) {
                    int wx = subMinX + lx;
                    int wz = subMinZ + lz;
                    int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, wx, wz);
                    BlockPos cand = new BlockPos(wx, y, wz);
                    if (!isSafeSniperStandSpot(level, cand, true)) continue;
                    if (isSeparatedFromAll(anchors, cand, iceSepSq)) {
                        anchors.add(cand);
                    }
                }
            }
        }

        return anchors;
    }

    private static boolean isSeparatedFromAll(List<BlockPos> existing, BlockPos cand, double minSepSq) {
        for (BlockPos p : existing) {
            double dx = p.getX() - cand.getX();
            double dz = p.getZ() - cand.getZ();
            if (dx * dx + dz * dz < minSepSq) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSafeSniperStandSpot(ServerLevel level, BlockPos standPos, boolean allowFrozenRiverIce) {
        if (!level.hasChunkAt(standPos)) {
            return false;
        }
        if (!level.getFluidState(standPos).isEmpty() || !level.getFluidState(standPos.below()).isEmpty()) {
            return false;
        }
        BlockState below = level.getBlockState(standPos.below());
        if (!below.blocksMotion() || below.is(Blocks.POWDER_SNOW)) {
            return false;
        }
        if (!allowFrozenRiverIce && (below.is(Blocks.ICE) || below.is(Blocks.FROSTED_ICE))) {
            return false;
        }
        return !level.getBlockState(standPos).blocksMotion()
                && !level.getBlockState(standPos.above()).blocksMotion();
    }

    private void spawnArcticSnipers(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz,
            int sx, int sz,
            ActiveSubRegionProgress progress,
            List<BlockPos> spawnSpots
    ) {
        progress.trackedEntityUuids().clear();
        for (int i = 0; i < Math.min(TOTAL_ARCTIC_SNIPERS, spawnSpots.size()); i++) {
            BlockPos pos = spawnSpots.get(i);
            PillagerRiflemanEntity rifleman = ModEntities.PILLAGER_RIFLEMAN.get().create(level);
            if (rifleman != null && BiomeMissionSiteHelper.placeMissionMobAtExactPos(
                    level, rifleman, instanceId, rx, rz, sx, sz, progress, pos)) {
                configureArcticSniper(rifleman, rx, rz, sx, sz);
            }
        }
    }

    public static void configureArcticSniper(PillagerRiflemanEntity rifleman, int rx, int rz, int sx, int sz) {
        rifleman.setTerrainVariant(EntityTerrainVariant.ARCTIC);
        rifleman.addTag("warfront_arctic_sniper");
        rifleman.getPersistentData().putBoolean("warfront_arctic_sniper", true);

        // Mixed-biome border safety: guarantee powder-snow immunity via non-dropping leather boots
        if (rifleman.getItemBySlot(EquipmentSlot.FEET).isEmpty()) {
            rifleman.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.LEATHER_BOOTS));
            rifleman.setDropChance(EquipmentSlot.FEET, 0.0F);
        }
        WinterHazardHelper.configurePowderSnowPathing(rifleman);

        AttributeInstance followAttr = rifleman.getAttribute(Attributes.FOLLOW_RANGE);
        if (followAttr != null && followAttr.getBaseValue() < SNIPER_FOLLOW_RANGE) {
            followAttr.setBaseValue(SNIPER_FOLLOW_RANGE);
        }

        if (!rifleman.hasArcticSniperGoal()) {
            rifleman.installArcticSniperGoal(new ArcticSniperHuntGoal(rifleman, rx, rz, sx, sz));
        }
    }

    private void rehydrateAndReconcileSnipers(
            ServerLevel level,
            int rx, int rz,
            int sx, int sz,
            ActiveSubRegionProgress progress
    ) {
        if (level.getDifficulty() == Difficulty.PEACEFUL || progress.isCompleted()) {
            return;
        }
        boolean chunksLoaded = areAllSubregionChunksLoaded(level, rx, rz, sx, sz);
        List<UUID> vanished = new ArrayList<>();

        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity entity = level.getEntity(uuid);
            if (entity instanceof PillagerRiflemanEntity rifleman && rifleman.isAlive()) {
                this.missingUuidGrace.remove(uuid);
                configureArcticSniper(rifleman, rx, rz, sx, sz);
            } else if (chunksLoaded) {
                int missTicks = this.missingUuidGrace.merge(uuid, 20, Integer::sum);
                if (missTicks >= MISSING_UUID_GRACE_TICKS) {
                    vanished.add(uuid);
                }
            }
        }

        if (!vanished.isEmpty()) {
            boolean changed = false;
            for (UUID deadId : vanished) {
                this.missingUuidGrace.remove(deadId);
                if (progress.trackedEntityUuids().remove(deadId)) {
                    progress.incrementProgress();
                    changed = true;
                }
            }
            if (changed) {
                checkMissionCompletion(level, rx, rz, sx, sz, progress);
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
        if (!(mob instanceof PillagerRiflemanEntity rifleman) || !rifleman.isArcticHuntSniper()) {
            return false;
        }

        if (progress.trackedEntityUuids().remove(mob.getUUID())) {
            this.missingUuidGrace.remove(mob.getUUID());
            progress.incrementProgress();
            level.playSound(null, mob.blockPosition(), SoundEvents.CROSSBOW_HIT, SoundSource.HOSTILE, 1.0F, 1.0F);
            level.sendParticles(ParticleTypes.CRIT, mob.getX(), mob.getY() + 1.0D, mob.getZ(), 10, 0.25D, 0.25D, 0.25D, 0.05D);
            checkMissionCompletion(level, regionX, regionZ, subX, subZ, progress);
            return true;
        }
        return false;
    }

    private void checkMissionCompletion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }

        if (progress.currentProgress() >= progress.targetProgress() || progress.trackedEntityUuids().isEmpty()) {
            this.lastRehydrateTick.remove(progress.missionInstanceId());
            ActiveCampaignMissionManager.notifyAttackingPlayers(
                    level, regionX, regionZ,
                    Component.translatable("chat.warfront.mission.arctic_snipers_cleared")
            );
            ActiveCampaignMissionManager.completeMission(level, regionX, regionZ, subX, subZ, progress);
        } else {
            ActiveCampaignMissionManager.broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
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

    @Override
    public void onCleanup(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress
    ) {
        if (progress != null) {
            this.lastRehydrateTick.remove(progress.missionInstanceId());
            for (UUID uuid : progress.trackedEntityUuids()) {
                this.missingUuidGrace.remove(uuid);
            }
            ActiveCampaignMissionManager.disperseTrackedEntitiesOnCleanup(level, progress);
            progress.setPhaseIndex(0);
        }
    }
}
