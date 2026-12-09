package com.warfront.mission;

import com.warfront.Warfront;
import com.warfront.region.BaseTier;
import com.warfront.region.BiomeCategory;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-authoritative mission execution manager.
 *
 * Tracks active campaign progress, manages polymorphic objective state,
 * and interfaces with RegionData for persistent world storage.
 */
public final class ActiveCampaignMissionManager {

    /**
     * Active campaign missions: RegionKey → (SubRegionBit → ActiveSubRegionProgress)
     */
    private static final Map<Long, Map<Integer, ActiveSubRegionProgress>> ACTIVE_CAMPAIGN_MISSIONS = new ConcurrentHashMap<>();

    private ActiveCampaignMissionManager() {
    }

    /**
     * Checks if a subregion has an active, uncompleted mission in the campaign.
     */
    public static boolean hasActiveMission(int regionX, int regionZ, int subX, int subZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.get(regionKey);
        if (subMissions == null || subMissions.isEmpty()) {
            return false;
        }
        int bit = subZ * 2 + subX;
        ActiveSubRegionProgress progress = subMissions.get(bit);
        return progress != null && !progress.isCompleted();
    }

    /**
     * Checks if there are any active, uncompleted campaign missions anywhere in the region.
     */
    public static boolean hasAnyActiveMissionInRegion(int regionX, int regionZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.get(regionKey);
        if (subMissions == null || subMissions.isEmpty()) {
            return false;
        }
        for (ActiveSubRegionProgress progress : subMissions.values()) {
            if (progress != null && !progress.isCompleted()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Authoritative query: Checks if a specific mission instance is currently active and uncompleted.
     */
    public static boolean isMissionInstanceActive(UUID missionInstanceId, int regionX, int regionZ, int subX, int subZ) {
        if (missionInstanceId == null) {
            return false;
        }
        ActiveSubRegionProgress progress = getActiveProgress(regionX, regionZ, subX, subZ);
        return progress != null && missionInstanceId.equals(progress.missionInstanceId()) && !progress.isCompleted();
    }

    /**
     * Retrieves the active subregion progress if present.
     */
    public static ActiveSubRegionProgress getActiveProgress(int regionX, int regionZ, int subX, int subZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.get(regionKey);
        if (subMissions == null || subMissions.isEmpty()) {
            return null;
        }
        int bit = subZ * 2 + subX;
        return subMissions.get(bit);
    }

    /**
     * Returns true if the horizontal column (blockX, blockZ) lies inside any active mission
     * temporary structure footprint or post-war persisting salvage structure footprint (with 2-block margin).
     */
    public static boolean isInsideAnyMissionStructureFootprint(int blockX, int blockZ) {
        int rx = Math.floorDiv(blockX, RegionData.REGION_SIZE_BLOCKS);
        int rz = Math.floorDiv(blockZ, RegionData.REGION_SIZE_BLOCKS);
        long regionKey = ChunkPos.asLong(rx, rz);
        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.get(regionKey);
        if (subMissions != null && !subMissions.isEmpty()) {
            for (ActiveSubRegionProgress progress : subMissions.values()) {
                if (progress != null && progress.containsHorizontalFootprint(blockX, blockZ)) {
                    return true;
                }
            }
        }
        return com.warfront.mission.site.PendingSalvageManager.isInsideAnyPendingSalvageFootprint(blockX, blockZ);
    }

    /**
     * Returns an unmodifiable view of all active campaigns for persistence.
     */
    public static Map<Long, Map<Integer, ActiveSubRegionProgress>> getAllActiveMissions() {
        return Collections.unmodifiableMap(ACTIVE_CAMPAIGN_MISSIONS);
    }

    /**
     * Returns a snapshot list of all active, uncompleted subregion mission progresses.
     */
    public static List<ActiveSubRegionProgress> getAllActiveUncompletedMissions() {
        List<ActiveSubRegionProgress> result = new ArrayList<>();
        for (Map<Integer, ActiveSubRegionProgress> subMissions : ACTIVE_CAMPAIGN_MISSIONS.values()) {
            if (subMissions == null || subMissions.isEmpty()) {
                continue;
            }
            for (ActiveSubRegionProgress progress : subMissions.values()) {
                if (progress != null && !progress.isCompleted()) {
                    result.add(progress);
                }
            }
        }
        return result;
    }

    /**
     * Returns true if {@code pos} is an active objective/salvage block tracked by any uncompleted mission.
     */
    public static boolean isTrackedObjectiveBlock(BlockPos pos) {
        if (pos == null) {
            return false;
        }
        int rx = Math.floorDiv(pos.getX(), RegionData.REGION_SIZE_BLOCKS);
        int rz = Math.floorDiv(pos.getZ(), RegionData.REGION_SIZE_BLOCKS);
        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.get(ChunkPos.asLong(rx, rz));
        if (subMissions == null || subMissions.isEmpty()) {
            return false;
        }
        for (ActiveSubRegionProgress progress : subMissions.values()) {
            if (progress != null && !progress.isCompleted() && progress.trackedBlockPositions().contains(pos)) {
                return true;
            }
        }
        return false;
    }

    public static void clearAll() {
        ACTIVE_CAMPAIGN_MISSIONS.clear();
        CampaignPresenceTracker.clearAll();
        MissionHandlerRegistry.clearAllCaches();
    }

    /**
     * Rehydrates campaigns from persistent storage on world load.
     */
    public static void loadCampaigns(Map<Long, Map<Integer, ActiveSubRegionProgress>> loaded) {
        ACTIVE_CAMPAIGN_MISSIONS.clear();
        if (loaded != null) {
            ACTIVE_CAMPAIGN_MISSIONS.putAll(loaded);
        }
        Warfront.LOGGER.info("Loaded {} active campaign region(s) from persistent storage.", ACTIVE_CAMPAIGN_MISSIONS.size());
    }

    /**
     * Initializes active server-side campaign missions when an attack is launched.
     */
    public static void startCampaign(
            ServerLevel level,
            int regionX, int regionZ,
            Faction targetFaction,
            BaseTier baseTier,
            float resistance, float stability,
            int activeSubRegionsMask) {

        long regionKey = ChunkPos.asLong(regionX, regionZ);
        RegionData regions = (level != null) ? RegionData.get(level) : null;
        long missionSeed = (regions != null) ? regions.calculateMissionSeed(regionX, regionZ) : 0L;
        RegionData.Region reg = (regions != null) ? regions.regionAt(regionX, regionZ) : null;
        BlockPos baseAnchor = (reg != null) ? reg.baseAnchor() : null;
        boolean isDefense = false;
        if (regions != null) {
            RegionData.SiegeCampaign siege = regions.getSiege(regionX, regionZ);
            if (siege != null && siege.attacker() != Faction.HUMANITY) {
                isDefense = true;
            }
        }

        com.warfront.region.terrain.TerrainClassifier.SubRegionMissionProfile[] subProfiles =
                new com.warfront.region.terrain.TerrainClassifier.SubRegionMissionProfile[4];
        int[] subElevations = new int[4];
        for (int i = 0; i < 4; i++) {
            int sx = i % 2;
            int sz = i / 2;
            subProfiles[i] = com.warfront.region.terrain.TerrainClassifier.getSubRegionMissionProfile(level, regionX, regionZ, sx, sz);
            subElevations[i] = com.warfront.region.terrain.BiomeElevation.getSubRegionElevation(level, regionX, regionZ, sx, sz);
        }

        boolean hasArmy = (regions != null) && regions.hasArmyAt(regionX, regionZ);
        long worldSeed = (regions != null) ? regions.getWorldSeed() : ((level != null) ? level.getSeed() : 0L);
        long baseSeed = MissionProfile.calculateBaseSeed(worldSeed, regionX, regionZ, baseAnchor);
        SubRegionMission[] generatedMissions = MissionProfile.generateForRegion(
                regionX, regionZ, targetFaction, baseTier, resistance, stability,
                BiomeCategory.STANDARD, subProfiles, subElevations, missionSeed, baseSeed, baseAnchor, isDefense, hasArmy);

        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.computeIfAbsent(regionKey, k -> new HashMap<>());

        if (generatedMissions != null && generatedMissions.length > 0 && generatedMissions[0].type() == MissionType.FIELD_BATTLE) {
            SubRegionMission gen = generatedMissions[0];
            ActiveSubRegionProgress existing = subMissions.get(0);
            if (existing != null && existing.isCompleted()) {
                existing.setCompleted(false);
                existing.setCurrentProgress(0);
                existing.setPhaseIndex(0);
                existing.trackedEntityUuids().clear();
                broadcastHudUpdate(level, regionX, regionZ, -1, -1, existing);
            } else if (existing == null) {
                ActiveSubRegionProgress fieldBattleProgress = new ActiveSubRegionProgress(
                        regionX, regionZ,
                        -1, -1,
                        targetFaction,
                        gen.targetRoleName(),
                        gen.nameKey(),
                        gen.descriptionKey(),
                        gen.type(),
                        gen.objectiveType(),
                        gen.targetCount()
                );
                for (int i = 0; i < 4; i++) {
                    subMissions.put(i, fieldBattleProgress);
                }
            }
        } else {
            for (int i = 0; i < 4; i++) {
                int subX = i % 2;
                int subZ = i / 2;
                int bit = subZ * 2 + subX;

                if ((activeSubRegionsMask & (1 << bit)) != 0) {
                    ActiveSubRegionProgress existing = subMissions.get(bit);
                    if (existing != null) {
                        if (existing.isCompleted()) {
                            // Relaunching a previously failed or completed mission during an ongoing campaign:
                            // Reset progress state in-place while keeping existing missionSiteAnchor,
                            // trackedBlockPositions, and temporaryStructuresBuilt flag intact to prevent height shifts and cratering.
                            existing.setCompleted(false);
                            existing.setCurrentProgress(0);
                            existing.setSecondaryCurrentProgress(0);
                            existing.setPhaseIndex(0);
                            existing.trackedEntityUuids().clear();
                            broadcastHudUpdate(level, regionX, regionZ, subX, subZ, existing);
                        }
                        continue;
                    }
                    SubRegionMission gen = generatedMissions[i];
                    subMissions.put(bit, new ActiveSubRegionProgress(
                            regionX, regionZ,
                            subX, subZ,
                            targetFaction,
                            gen.targetRoleName(),
                            gen.nameKey(),
                            gen.descriptionKey(),
                            gen.type(),
                            gen.objectiveType(),
                            gen.targetCount()
                    ));
                }
            }
        }

        if (regions != null) {
            regions.setDirty();
        }

        CampaignPresenceTracker.onCampaignStarted(regionKey);

        Warfront.LOGGER.info("Active server campaign initialized for Region ({}, {}) with {} active subregion missions.",
                regionX, regionZ, subMissions.size());
    }

    /**
     * Replaces an active subregion progress descriptor in-place (used when a river structure
     * falls back to Fishing Vessel or Eliminate Hostiles before any structure has been built).
     */
    public static ActiveSubRegionProgress replaceActiveProgress(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress replacement
    ) {
        if (replacement == null) {
            return null;
        }
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.computeIfAbsent(regionKey, k -> new HashMap<>());
        int bit = subZ * 2 + subX;
        subMissions.put(bit, replacement);
        RegionData regions = (level != null) ? RegionData.get(level) : null;
        if (regions != null) {
            regions.setDirty();
        }
        if (level != null) {
            broadcastHudUpdate(level, regionX, regionZ, subX, subZ, replacement);
        }
        return replacement;
    }

    /**
     * Ends active campaign progress in a region according to the 3 decay scenarios.
     */
    public static void endCampaignWithScenario(
            ServerLevel level,
            int regionX, int regionZ,
            int heldSectors,
            int dominoThreshold,
            boolean allMandatoryCompleted
    ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        CampaignPresenceTracker.onCampaignEnded(regionKey);
        Map<Integer, ActiveSubRegionProgress> removed = ACTIVE_CAMPAIGN_MISSIONS.remove(regionKey);
        if (removed == null || level == null) {
            return;
        }

        long gameTime = level.getGameTime();
        boolean isWarVictory = (heldSectors >= dominoThreshold && allMandatoryCompleted);

        for (ActiveSubRegionProgress progress : removed.values()) {
            boolean wasCompleted = progress.isCompleted();
            progress.setCompleted(true);
            for (UUID uuid : progress.trackedEntityUuids()) {
                net.minecraft.world.entity.Entity e = level.getEntity(uuid);
                if (e != null) {
                    if (e.isAlive()) {
                        com.warfront.spawn.MissionEntityTracker.registerMissionEntity(
                                e, progress.missionInstanceId(), regionX, regionZ, progress.subX(), progress.subZ(), progress.targetFaction());
                    }
                } else {
                    com.warfront.spawn.MissionEntityTracker.registerMissionEntityUuid(
                            uuid, progress.missionInstanceId(), regionX, regionZ, progress.subX(), progress.subZ(), progress.targetFaction(), gameTime);
                }
            }
            MissionHandlerRegistry.getHandler(progress.missionType())
                    .onCleanup(level, regionX, regionZ, progress.subX(), progress.subZ(), progress);

            // Structure decay handling for Scenarios 1, 2, and 3:
            if (progress.temporaryStructuresBuilt()) {
                if (isWarVictory && wasCompleted) {
                    // Scenario 3 (completed subregions): Keep builds until player harvests remaining salvage blocks.
                    com.warfront.mission.site.PendingSalvageManager.registerPostWarStructure(level, progress);
                } else {
                    // Incomplete missions or Scenario 1/2 expiration: Restore and remove immediately.
                    com.warfront.mission.site.MissionSiteSnapshotManager.restoreAndRemove(
                            level, progress.missionInstanceId(), progress.effectiveStructureBlocks(), progress.missionSiteAnchor(),
                            com.warfront.mission.site.PendingSalvageManager.readWaterRestoreY(progress),
                            com.warfront.mission.site.PendingSalvageManager.readDryLandBox(progress));
                }
            }
        }

        // Re-evaluate active mission HUD for players inside/near the ended campaign region
        double regCenterX = (regionX * 128.0D) + 64.0D;
        double regCenterZ = (regionZ * 128.0D) + 64.0D;
        double hudClearDistSq = 256.0D * 256.0D;
        for (ServerPlayer player : level.players()) {
            double dx = player.getX() - regCenterX;
            double dz = player.getZ() - regCenterZ;
            if (dx * dx + dz * dz <= hudClearDistSq) {
                com.warfront.event.RegionTriggerEvents.syncPlayerHud(level, player, false);
            }
        }
        com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            regions.setDirty();
        }
    }

    /**
     * Clears active server-side campaign progress for a region (e.g. on cancellation, completion, or expiration).
     */
    public static void clearCampaign(ServerLevel level, int regionX, int regionZ) {
        RegionData regions = (level != null) ? RegionData.get(level) : null;
        if (regions != null) {
            int heldSectors = Integer.bitCount(regions.computeConqueredMask(regionX, regionZ));
            int dominoThreshold = regions.calculateDominoThreshold(regionX, regionZ);
            boolean allMandatoryCompleted = regions.areAllMandatoryBaseMissionsCompleted(regionX, regionZ, Faction.HUMANITY);
            endCampaignWithScenario(level, regionX, regionZ, heldSectors, dominoThreshold, allMandatoryCompleted);
        } else {
            endCampaignWithScenario(level, regionX, regionZ, 0, 4, false);
        }
    }

    /**
     * Returns a 4-bit mask of subregions that currently have active, uncompleted missions in the campaign.
     */
    public static int getActiveSubRegionsMask(int regionX, int regionZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.get(regionKey);
        if (subMissions == null || subMissions.isEmpty()) {
            return 0;
        }
        int mask = 0;
        for (Map.Entry<Integer, ActiveSubRegionProgress> entry : subMissions.entrySet()) {
            if (!entry.getValue().isCompleted()) {
                mask |= (1 << entry.getKey());
            }
        }
        return mask;
    }

    /**
     * Checks if at least one alive, non-spectator player from the attacking faction is present
     * within the specified subregion (or within 80 blocks of the subregion's anchor).
     * For player attack campaigns, verifies player belongs to siege.attackerPlayerFactionId().
     * For AI attack defense campaigns, verifies player belongs to siege.defenderPlayerFactionId() (or territory owner).
     */
    /**
     * Checks if at least one alive, non-spectator player from the attacking faction is present
     * within the specified region.
     */
    public static boolean isAttackingPlayerPresentInRegion(ServerLevel level, int regionX, int regionZ) {
        return CampaignPresenceTracker.isAttackingPlayerPresentInRegion(level, regionX, regionZ);
    }

    /**
     * Returns an alive, non-spectator player from the attacking faction present within the region, or null.
     */
    public static ServerPlayer getAttackingPlayerInRegion(ServerLevel level, int regionX, int regionZ) {
        return CampaignPresenceTracker.getAttackingPlayerInRegion(level, regionX, regionZ);
    }

    /**
     * Checks if a player is physically located within the 3x3 subregions centered on (regionX, regionZ, subX, subZ).
     * Subregion grid: 64x64 blocks. Range extends 1 subregion in all directions (-64 to +128 blocks from origin).
     */
    public static boolean isPlayerIn3x3SubRegionRange(ServerPlayer player, int regionX, int regionZ, int subX, int subZ) {
        return CampaignPresenceTracker.isPlayerIn3x3SubRegionRange(player, regionX, regionZ, subX, subZ);
    }

    /**
     * Returns an alive, non-spectator player from the attacking faction present within the 3x3 subregions
     * around the specified subregion mission, or null.
     */
    public static ServerPlayer getAttackingPlayerIn3x3Range(ServerLevel level, int regionX, int regionZ, int subX, int subZ) {
        return CampaignPresenceTracker.getAttackingPlayerIn3x3Range(level, regionX, regionZ, subX, subZ);
    }

    /**
     * Checks if at least one attacking player is actively engaged in the battle:
     * physically present in the region OR within 3x3 subregion range of any active uncompleted mission.
     */
    public static boolean isAttackingPlayerEngagedInRegion(ServerLevel level, int regionX, int regionZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        return CampaignPresenceTracker.isAttackingPlayerEngagedInRegion(
                level, regionX, regionZ, ACTIVE_CAMPAIGN_MISSIONS.get(regionKey));
    }

    /**
     * Checks if a region mission is active and running: player is present in region OR abandon grace countdown is active.
     */
    public static boolean isRegionMissionActiveAndRunning(ServerLevel level, int regionX, int regionZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        return CampaignPresenceTracker.isRegionMissionActiveAndRunning(
                level, regionX, regionZ, ACTIVE_CAMPAIGN_MISSIONS.get(regionKey));
    }

    /**
     * Sends action bar countdown notification to attacking faction players.
     */
    public static void notifyAttackingPlayersActionbar(ServerLevel level, int regionX, int regionZ, Component message) {
        CampaignPresenceTracker.notifyAttackingPlayersActionbar(level, regionX, regionZ, message);
    }

    /**
     * Sends system chat message to attacking faction players.
     */
    public static void notifyAttackingPlayers(ServerLevel level, int regionX, int regionZ, Component message) {
        CampaignPresenceTracker.notifyAttackingPlayers(level, regionX, regionZ, message);
    }

    /**
     * Main authoritative tick loop managing mission engagement, spawning, and 20-second abandon countdown.
     */
    public static void onServerTick(net.neoforged.neoforge.event.tick.ServerTickEvent.Post event) {
        ServerLevel level = event.getServer().overworld();
        if (level == null) {
            return;
        }

        // Periodic salvage verification (Scenario 3 — must run even when no regional campaign remains active)
        com.warfront.mission.site.PendingSalvageManager.tick(level);

        if (ACTIVE_CAMPAIGN_MISSIONS.isEmpty()) {
            return;
        }

        CampaignPresenceTracker.tickPresence(level, ACTIVE_CAMPAIGN_MISSIONS);
    }

    /**
     * Triggered when a player is present in an active mission subregion to manage in-world mission execution.
     */
    public static void onPlayerInSubregion(ServerLevel level, int regionX, int regionZ, int subX, int subZ, ServerPlayer player) {
        ActiveSubRegionProgress progress = getActiveProgress(regionX, regionZ, subX, subZ);
        if (progress != null && !progress.isCompleted()) {
            if (!isAttackingPlayerEngagedInRegion(level, regionX, regionZ)) {
                return;
            }
            MissionHandlerRegistry.getHandler(progress.missionType())
                    .onPlayerInSubregion(level, regionX, regionZ, subX, subZ, progress, player);
        }
    }

    /**
     * Processes a Warfront enemy entity kill and advances mission progress if applicable.
     */
    public static void onEntityKilled(
            ServerLevel level,
            int originRegionX, int originRegionZ,
            int originSubX, int originSubZ,
            Faction mobFaction,
            String mobRoleName) {
        onEntityKilled(level, originRegionX, originRegionZ, originSubX, originSubZ, mobFaction, mobRoleName, null);
    }

    /**
     * Authoritative mob kill processor passing the exact Mob entity.
     * Accepts kills even if the player used ranged methods from outside the subregion.
     */
    public static void onEntityKilled(
            ServerLevel level,
            int originRegionX, int originRegionZ,
            int originSubX, int originSubZ,
            Faction mobFaction,
            String mobRoleName,
            Mob mob) {

        ActiveSubRegionProgress progress = getActiveProgress(originRegionX, originRegionZ, originSubX, originSubZ);
        if (progress == null || progress.isCompleted()) {
            // Fallback: check other subregions in the same region (e.g. if mob moved across border)
            long regKey = ChunkPos.asLong(originRegionX, originRegionZ);
            Map<Integer, ActiveSubRegionProgress> map = ACTIVE_CAMPAIGN_MISSIONS.get(regKey);
            if (map != null && mob != null) {
                for (ActiveSubRegionProgress candidate : map.values()) {
                    if (candidate != null && !candidate.isCompleted() && candidate.trackedEntityUuids().contains(mob.getUUID())) {
                        progress = candidate;
                        originSubX = candidate.subX();
                        originSubZ = candidate.subZ();
                        break;
                    }
                }
            }
        }

        if (progress != null && !progress.isCompleted()) {
            if (!isRegionMissionActiveAndRunning(level, originRegionX, originRegionZ)) {
                return;
            }
            MissionHandlerRegistry.getHandler(progress.missionType())
                    .onEntityKilled(
                            level,
                            originRegionX, originRegionZ,
                            originSubX, originSubZ,
                            progress,
                            mobFaction,
                            mobRoleName,
                            mob
                    );
        }
    }

    /**
     * Processes a block break event within an active mission subregion.
     */
    public static void onBlockBroken(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            BlockPos pos,
            BlockState state,
            ServerPlayer player) {

        ActiveSubRegionProgress progress = getActiveProgress(regionX, regionZ, subX, subZ);
        if (progress != null && !progress.isCompleted()) {
            if (!isRegionMissionActiveAndRunning(level, regionX, regionZ)) {
                return;
            }
            boolean handled = MissionHandlerRegistry.getHandler(progress.missionType())
                    .onBlockBroken(level, regionX, regionZ, subX, subZ, progress, pos, state, player);
            if (handled) return;
        }

        // Check if any other active mission in this region is tracking this block position
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Map<Integer, ActiveSubRegionProgress> subMissions = ACTIVE_CAMPAIGN_MISSIONS.get(regionKey);
        if (subMissions != null) {
            for (ActiveSubRegionProgress other : subMissions.values()) {
                if (other != progress && !other.isCompleted() && other.trackedBlockPositions().contains(pos)) {
                    if (!isRegionMissionActiveAndRunning(level, regionX, regionZ)) {
                        return;
                    }
                    MissionHandlerRegistry.getHandler(other.missionType())
                            .onBlockBroken(level, regionX, regionZ, other.subX(), other.subZ(), other, pos, state, player);
                    break;
                }
            }
        }
    }

    /**
     * Unified completion handler: Secures the subregion for Humanity, performs cleanup,
     * logs to RegionData, triggers domino check, and broadcasts HUD/map updates.
     */
    public static void completeMission(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress) {

        if (progress == null || progress.isCompleted()) {
            return;
        }

        progress.setCompleted(true);
        for (UUID uuid : progress.trackedEntityUuids()) {
            net.minecraft.world.entity.Entity e = level.getEntity(uuid);
            if (e != null && e.isAlive()) {
                com.warfront.spawn.MissionEntityTracker.registerMissionEntity(
                        e, progress.missionInstanceId(), regionX, regionZ, subX, subZ, progress.targetFaction());
            }
        }
        MissionHandlerRegistry.getHandler(progress.missionType())
                .onCleanup(level, regionX, regionZ, subX, subZ, progress);

        // Disarm any salvage machinery blocks in the structure for post-capture harvesting (Scenario 2 & 3)
        com.warfront.mission.site.PendingSalvageManager.findRemainingSalvageBlocks(level, progress);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            if (progress.missionType() == MissionType.FIELD_BATTLE) {
                // Unified Field Battle: claim all 4 sub-regions to Humanity, triggering full region capture
                for (int sx = 0; sx <= 1; sx++) {
                    for (int sz = 0; sz <= 1; sz++) {
                        regions.claimSubRegion(level, regionX, regionZ, sx, sz, Faction.HUMANITY, 100.0F);
                    }
                }
                regions.addLog(level, regionX, regionZ, Component.translatable("log.warfront.mission.field_battle_won", regionX, regionZ));
                regions.setDirty();
            } else {
                regions.claimSubRegion(level, regionX, regionZ, subX, subZ, Faction.HUMANITY, 100.0F);

                regions.addLog(level, regionX, regionZ, Component.translatable("log.warfront.mission.completed",
                        subX, subZ, regionX, regionZ));
                regions.setDirty();
            }
        }

        Warfront.LOGGER.info("Subregion mission completed: Region ({}, {}) Sub ({}, {}). Captured to HUMANITY.",
                regionX, regionZ, subX, subZ);

        com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);
        broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    /**
     * Hands off surviving tracked entities from a finished, failed, or ended mission to
     * {@link com.warfront.spawn.MissionEntityTracker} for staggered one-by-one POOF dispersal.
     */
    public static void disperseTrackedEntitiesOnCleanup(ServerLevel level, ActiveSubRegionProgress progress) {
        if (level == null || progress == null) return;
        long gameTime = level.getGameTime();
        for (UUID uuid : progress.trackedEntityUuids()) {
            net.minecraft.world.entity.Entity e = level.getEntity(uuid);
            if (e != null) {
                if (e.isAlive()) {
                    com.warfront.spawn.MissionEntityTracker.markTerminal(
                            e, progress.missionInstanceId(),
                            progress.regionX(), progress.regionZ(),
                            progress.subX(), progress.subZ(),
                            progress.targetFaction());
                } else {
                    com.warfront.spawn.MissionEntityTracker.unregisterMissionMob(uuid);
                }
            } else {
                com.warfront.spawn.MissionEntityTracker.markTerminalUuid(
                        uuid, progress.missionInstanceId(),
                        progress.regionX(), progress.regionZ(),
                        progress.subX(), progress.subZ(),
                        progress.targetFaction(), gameTime);
            }
        }
        progress.trackedEntityUuids().clear();
    }

    /**
     * Unified failure handler: Marks mission as failed, cleans up spawned entities/blocks,
     * logs failure message, clears active subregion bit in the campaign mask, and updates HUD/map.
     */
    public static void failMission(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress,
            Component failureReason) {

        if (progress == null || progress.isCompleted()) {
            return;
        }

        progress.setCompleted(true);
        for (UUID uuid : progress.trackedEntityUuids()) {
            net.minecraft.world.entity.Entity e = level.getEntity(uuid);
            if (e != null && e.isAlive()) {
                com.warfront.spawn.MissionEntityTracker.registerMissionEntity(
                        e, progress.missionInstanceId(), regionX, regionZ, subX, subZ, progress.targetFaction());
            }
        }
        MissionHandlerRegistry.getHandler(progress.missionType())
                .onCleanup(level, regionX, regionZ, subX, subZ, progress);

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            long regionKey = net.minecraft.world.level.ChunkPos.asLong(regionX, regionZ);
            RegionData.SiegeCampaign siege = regions.getActiveSieges().get(regionKey);
            boolean isDefenseLoss = siege != null && !siege.isFieldBattle() && siege.attacker() != Faction.HUMANITY;

            regions.addLog(level, regionX, regionZ, Component.translatable("log.warfront.mission.failed",
                    subX, subZ, regionX, regionZ, failureReason != null ? failureReason : Component.empty()));

            if (isDefenseLoss) {
                regions.failDefenseSubRegion(level, regionX, regionZ, subX, subZ);
            } else if (siege != null) {
                int bit = subZ * 2 + subX;
                int newActiveMask = siege.activeSubRegionsMask() & ~(1 << bit);
                regions.getActiveSieges().put(regionKey, siege.withActiveSubRegionsMask(newActiveMask));
            }
            regions.setDirty();
        }

        Warfront.LOGGER.info("Subregion mission failed: Region ({}, {}) Sub ({}, {}). Reason: {}",
                regionX, regionZ, subX, subZ, failureReason != null ? failureReason.getString() : "");

        com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);
        broadcastHudUpdate(level, regionX, regionZ, subX, subZ, progress);
    }

    /**
     * Broadcasts an authoritative HUD progress update to players within range by resolving
     * each player's current authoritative mission via {@link com.warfront.event.RegionTriggerEvents#syncPlayerHud}.
     */
    public static void broadcastHudUpdate(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            ActiveSubRegionProgress progress) {

        if (level == null || progress == null) {
            return;
        }

        int subCenterBlockX;
        int subCenterBlockZ;
        double maxDistSq;
        if (progress.missionType() == MissionType.FIELD_BATTLE || subX < 0 || subZ < 0) {
            subCenterBlockX = (regionX * 128) + 64;
            subCenterBlockZ = (regionZ * 128) + 64;
            maxDistSq = 256.0D * 256.0D;
        } else {
            subCenterBlockX = (regionX * 128) + (subX * 64) + 32;
            subCenterBlockZ = (regionZ * 128) + (subZ * 64) + 32;
            maxDistSq = 192.0D * 192.0D;
        }

        for (ServerPlayer player : level.players()) {
            double dx = player.getX() - subCenterBlockX;
            double dz = player.getZ() - subCenterBlockZ;
            if (dx * dx + dz * dz <= maxDistSq) {
                com.warfront.event.RegionTriggerEvents.syncPlayerHud(level, player, false);
            }
        }
    }
}
