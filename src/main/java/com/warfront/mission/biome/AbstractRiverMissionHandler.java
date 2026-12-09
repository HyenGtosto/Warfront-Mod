package com.warfront.mission.biome;

import com.warfront.Warfront;
import com.warfront.entity.ModEntities;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionObjectiveHandler;
import com.warfront.mission.MissionType;
import com.warfront.mission.ObjectiveType;
import com.warfront.mission.site.RiverMissionStructures.GarrisonSpawn;
import com.warfront.mission.site.SubregionWaterMap;
import com.warfront.mission.site.WaterSiteAnchorResolver;
import com.warfront.mission.site.WaterSiteAnchorResolver.BargePlacement;
import com.warfront.mission.site.WaterSiteAnchorResolver.HullFootprintSpec;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEntityResolver;
import com.warfront.spawn.PillagerEnemyRole;
import com.warfront.spawn.SquadUpgradeTracker;
import com.warfront.spawn.TerrainSpawnDoctrine;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Shared base handler for River missions (Fishing Vessel, Cargo Barge, Prison Barge, Shipyard).
 * Handles chunk readiness, water-safe siteLayoutData persistence, two-stage non-softlock placement
 * fallback (large vessel -> compact Fishing Vessel -> Eliminate Hostiles), chest loot protection,
 * and above-water deck containment AI.
 */
public abstract class AbstractRiverMissionHandler implements MissionObjectiveHandler {

    protected long computeSiteSeed(long worldSeed, int rx, int rz, int sx, int sz) {
        return worldSeed ^ ((long) rx * 71928317L) ^ ((long) rz * 491827361L) ^ ((long) sx * 6917L) ^ ((long) sz * 419281L);
    }

    protected static void saveBaseLayoutData(
            ActiveSubRegionProgress progress,
            BlockPos origin,
            Rotation rotation,
            int waterY,
            BoundingBox dryLandBox,
            List<BoundingBox> walkableBoxes,
            List<BlockPos> chestPositions
    ) {
        CompoundTag tag = (progress.siteLayoutData() != null) ? progress.siteLayoutData().copy() : new CompoundTag();
        tag.putInt("origin_x", origin.getX());
        tag.putInt("origin_y", origin.getY());
        tag.putInt("origin_z", origin.getZ());
        tag.putInt("rotation", rotation.ordinal());
        tag.putInt("water_restore_y", waterY);
        if (dryLandBox != null) {
            CompoundTag dry = new CompoundTag();
            dry.putInt("minX", dryLandBox.minX());
            dry.putInt("minY", dryLandBox.minY());
            dry.putInt("minZ", dryLandBox.minZ());
            dry.putInt("maxX", dryLandBox.maxX());
            dry.putInt("maxY", dryLandBox.maxY());
            dry.putInt("maxZ", dryLandBox.maxZ());
            tag.put("dry_land_box", dry);
        }
        ListTag boxList = new ListTag();
        for (BoundingBox box : walkableBoxes) {
            CompoundTag bTag = new CompoundTag();
            bTag.putInt("minX", box.minX());
            bTag.putInt("minY", box.minY());
            bTag.putInt("minZ", box.minZ());
            bTag.putInt("maxX", box.maxX());
            bTag.putInt("maxY", box.maxY());
            bTag.putInt("maxZ", box.maxZ());
            boxList.add(bTag);
        }
        tag.put("walkable_boxes", boxList);

        ListTag cList = new ListTag();
        for (BlockPos cp : chestPositions) {
            CompoundTag cTag = new CompoundTag();
            cTag.putInt("x", cp.getX());
            cTag.putInt("y", cp.getY());
            cTag.putInt("z", cp.getZ());
            cList.add(cTag);
        }
        tag.put("reward_chests", cList);
        progress.setSiteLayoutData(tag);
    }

    protected static List<BoundingBox> readWalkableBoxes(ActiveSubRegionProgress progress) {
        List<BoundingBox> list = new ArrayList<>();
        CompoundTag tag = progress != null ? progress.siteLayoutData() : null;
        if (tag != null && tag.contains("walkable_boxes", Tag.TAG_LIST)) {
            ListTag bList = tag.getList("walkable_boxes", Tag.TAG_COMPOUND);
            for (int i = 0; i < bList.size(); i++) {
                CompoundTag b = bList.getCompound(i);
                list.add(new BoundingBox(b.getInt("minX"), b.getInt("minY"), b.getInt("minZ"),
                        b.getInt("maxX"), b.getInt("maxY"), b.getInt("maxZ")));
            }
        }
        return list;
    }

    protected static List<BlockPos> readRewardChests(ActiveSubRegionProgress progress) {
        List<BlockPos> list = new ArrayList<>();
        CompoundTag tag = progress != null ? progress.siteLayoutData() : null;
        if (tag != null && tag.contains("reward_chests", Tag.TAG_LIST)) {
            ListTag cList = tag.getList("reward_chests", Tag.TAG_COMPOUND);
            for (int i = 0; i < cList.size(); i++) {
                CompoundTag c = cList.getCompound(i);
                list.add(new BlockPos(c.getInt("x"), c.getInt("y"), c.getInt("z")));
            }
        }
        return list;
    }

    /**
     * Three-stage non-softlock fallback when a River mission cannot fit its primary template:
     * 1) Compact Fishing Vessel (15x7)
     * 2) Compact Skiff Skirmish (5x3 fishing boat)
     * 3) Eliminate Hostiles (with dry-land diagnostic logging)
     */
    protected static boolean handlePlacementFailureFallback(
            ServerLevel level,
            SubregionWaterMap map,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            ServerPlayer player,
            long siteSeed
    ) {
        if (progress.missionType() != MissionType.RIVER_FISHING_VESSEL) {
            Optional<BargePlacement> fishingOpt = WaterSiteAnchorResolver.resolveBargePlacement(
                    map, siteSeed ^ 0xF15419L, HullFootprintSpec.fishingVessel(), 5, 3, 1);
            if (fishingOpt.isPresent()) {
                Warfront.LOGGER.info(
                        "[Warfront] River mission {} could not fit at ({},{}) Sub ({},{}); falling back to RIVER_FISHING_VESSEL.",
                        progress.missionType(), rx, rz, sx, sz);
                ActiveSubRegionProgress replacement = createFishingReplacement(progress, rx, rz, sx, sz, 6, 3);
                ActiveCampaignMissionManager.replaceActiveProgress(level, rx, rz, sx, sz, replacement);
                if (RiverFishingVesselMissionHandler.getInstance().buildWithPlacement(
                        level, rx, rz, sx, sz, replacement, fishingOpt.get(), false, player)) {
                    return true;
                }
            }
        }

        Optional<BargePlacement> skiffOpt = WaterSiteAnchorResolver.resolveBargePlacement(
                map, siteSeed ^ 0x5C1FFL, HullFootprintSpec.compactSkiff(), 5, 3, 1);
        if (skiffOpt.isPresent()) {
            BargePlacement skiffPlacement = skiffOpt.get();
            int skiffCrew = skiffPlacement.portAuxFree() ? 4 : 2;
            Warfront.LOGGER.info(
                    "[Warfront] River mission {} falling back to compact 5x3 skiff skirmish at ({},{}) Sub ({},{}).",
                    progress.missionType(), rx, rz, sx, sz);
            ActiveSubRegionProgress replacement = createFishingReplacement(progress, rx, rz, sx, sz, skiffCrew, 1);
            ActiveCampaignMissionManager.replaceActiveProgress(level, rx, rz, sx, sz, replacement);
            if (RiverFishingVesselMissionHandler.getInstance().buildCompactSkiffWithPlacement(
                    level, rx, rz, sx, sz, replacement, skiffPlacement, false, player)) {
                return true;
            }
        }

        // Stage 3: Eliminate Hostiles with dry-land availability check
        int dryCells = map.countWalkableDryLandCellsInCore();
        boolean hard = progress.missionType().isHard();
        MissionType elimType = hard ? MissionType.ELIMINATE_HOSTILES_HARD : MissionType.ELIMINATE_HOSTILES_EASY;
        int quota = TerrainSpawnDoctrine.calculateTargetCount(
                elimType, com.warfront.region.terrain.TerrainType.RIVER, 64,
                hard ? 50 : 25, hard ? 50 : 25, 0, 0, siteSeed);
        if (dryCells < 16) {
            Warfront.LOGGER.warn(
                    "[Warfront] River mission {} had no water structure fit and only {} dry cells at ({},{}) Sub ({},{}); converting to {} as zero-softlock backstop.",
                    progress.missionType(), dryCells, rx, rz, sx, sz, elimType);
        } else {
            Warfront.LOGGER.warn(
                    "[Warfront] River mission {} falling back to {} ({} dry cells) at ({},{}) Sub ({},{}).",
                    progress.missionType(), elimType, dryCells, rx, rz, sx, sz);
        }
        ActiveSubRegionProgress elim = new ActiveSubRegionProgress(
                progress.missionInstanceId(),
                rx, rz, sx, sz,
                progress.targetFaction(),
                hard ? "ARMORED_ELITE" : "WARRIOR",
                "mission.warfront.eliminate_hostiles.name",
                "mission.warfront.eliminate_hostiles.desc",
                elimType,
                ObjectiveType.ELIMINATE_TARGETS,
                quota, 0,
                null, 0, false, false,
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>()
        );
        ActiveCampaignMissionManager.replaceActiveProgress(level, rx, rz, sx, sz, elim);
        return true;
    }

    private static ActiveSubRegionProgress createFishingReplacement(
            ActiveSubRegionProgress orig, int rx, int rz, int sx, int sz, int targetProgress, int secTarget
    ) {
        return new ActiveSubRegionProgress(
                orig.missionInstanceId(),
                rx, rz, sx, sz,
                orig.targetFaction(),
                "WARRIOR",
                "mission.warfront.river_fishing_vessel.name",
                "mission.warfront.river_fishing_vessel.desc",
                MissionType.RIVER_FISHING_VESSEL,
                ObjectiveType.MULTI_OBJECTIVE,
                targetProgress, secTarget,
                null, 0, false, false,
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>()
        );
    }

    protected static void spawnRiverGarrison(
            ServerLevel level,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            List<GarrisonSpawn> spawns,
            List<BoundingBox> walkableBoxes
    ) {
        RegionData regions = RegionData.get(level);
        RegionData.Region reg = (regions != null) ? regions.regionAt(rx, rz) : null;
        float resistance = (reg != null) ? reg.resistance() : 50.0F;
        SquadUpgradeTracker upgradeTracker = new SquadUpgradeTracker(spawns.size());

        for (GarrisonSpawn gs : spawns) {
            Mob mob = createGarrisonMob(level, rx, rz, sx, sz, resistance, gs.role(), upgradeTracker);
            if (mob == null) continue;
            if (BiomeMissionSiteHelper.placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, gs.pos())) {
                mob.setYRot(gs.yaw());
                mob.setYHeadRot(gs.yaw());
                mob.yBodyRot = gs.yaw();
                RiverDeckContainmentHelper.applyDeckContainment(mob, gs.pos(), gs.leashRadius(), walkableBoxes, 1.05D);
            }
        }
    }

    private static Mob createGarrisonMob(
            ServerLevel level, int rx, int rz, int sx, int sz,
            float resistance, String role, SquadUpgradeTracker upgradeTracker
    ) {
        return switch (role) {
            case "CANNONEER" -> ModEntities.PILLAGER_CANNONEER.get().create(level);
            case "RAPIDBOW" -> ModEntities.PILLAGER_RAPIDBOW.get().create(level);
            case "ARMORED_ELITE" -> ModEntities.PILLAGER_ELITE.get().create(level);
            case "COMMANDER" -> ModEntities.PILLAGER_COMMANDER.get().create(level);
            case "MARKSMAN" -> (EnemyEntityResolver.resolvePillagerRole(
                    PillagerEnemyRole.RANGED, level, resistance, upgradeTracker) instanceof Mob m)
                    ? m : ModEntities.PILLAGER_MARKSMAN.get().create(level);
            default -> (EnemyEntityResolver.resolvePillagerRole(
                    PillagerEnemyRole.FIGHTER, level, resistance, upgradeTracker) instanceof Mob m)
                    ? m : ModEntities.PILLAGER_WARRIOR.get().create(level);
        };
    }

    protected static void rehydrateGarrisonLeashes(ServerLevel level, ActiveSubRegionProgress progress, List<BoundingBox> walkableBoxes) {
        if (walkableBoxes.isEmpty()) return;
        for (UUID uuid : progress.trackedEntityUuids()) {
            Entity e = level.getEntity(uuid);
            if (e instanceof Mob mob && mob.isAlive() && !e.getTags().contains("warfront_prisoner")) {
                BlockPos post = RiverDeckContainmentHelper.readSavedPost(mob, mob.blockPosition());
                double radius = RiverDeckContainmentHelper.readSavedRadius(mob, 8.0D);
                RiverDeckContainmentHelper.applyDeckContainment(mob, post, radius, walkableBoxes, 1.05D);
            }
        }
    }

    protected static void syncGarrisonKills(ServerLevel level, ActiveSubRegionProgress progress) {
        if (progress.trackedEntityUuids().removeIf(uuid -> {
            Entity e = level.getEntity(uuid);
            return e == null || !e.isAlive();
        })) {
            int killed = Math.clamp(progress.targetProgress() - progress.trackedEntityUuids().size(), 0, progress.targetProgress());
            if (killed > progress.currentProgress()) {
                progress.setCurrentProgress(killed);
            }
        }
    }

    protected static void protectRewardChests(
            ServerLevel level,
            List<BlockPos> chestPositions,
            Map<BlockPos, List<ItemStack>> cachedLoot,
            Set<BlockPos> droppedChests
    ) {
        for (BlockPos chestPos : chestPositions) {
            if (!level.hasChunkAt(chestPos) || droppedChests.contains(chestPos)) continue;
            if (level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest && chest.getLootTable() == null) {
                List<ItemStack> items = BiomeMissionSiteHelper.snapshotChestItems(level, chestPos);
                if (!items.isEmpty()) {
                    cachedLoot.put(chestPos, items);
                }
            }
        }
    }

    protected static void clearIncompleteChests(ServerLevel level, List<BlockPos> chestPositions) {
        for (BlockPos pos : chestPositions) {
            if (pos != null && level.hasChunkAt(pos) && level.getBlockEntity(pos) instanceof ChestBlockEntity chest) {
                chest.setLootTable(null, 0L);
                chest.clearContent();
            }
        }
    }
}
