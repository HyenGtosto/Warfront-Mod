package com.warfront.mission;

import com.warfront.faction.PlayerFaction;
import com.warfront.faction.PlayerFactionData;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks campaign player presence, 3x3 subregion engagement ranges,
 * abandon grace countdowns, and campaign participant notifications.
 */
public final class CampaignPresenceTracker {

    /**
     * Ticks remaining before active launched missions in a region are failed due to player absence.
     * RegionKey -> countdown ticks (initially 20 * 20 = 400 ticks, i.e. 20 seconds).
     */
    private static final Map<Long, Integer> REGION_ABANDON_COUNTDOWN = new ConcurrentHashMap<>();

    /**
     * Whether active missions in a region have been engaged by a player entering the region.
     * RegionKey -> Boolean
     */
    private static final Map<Long, Boolean> REGION_MISSIONS_ENGAGED = new ConcurrentHashMap<>();

    private CampaignPresenceTracker() {
    }

    public static void clearAll() {
        REGION_ABANDON_COUNTDOWN.clear();
        REGION_MISSIONS_ENGAGED.clear();
    }

    public static void onCampaignStarted(long regionKey) {
        REGION_ABANDON_COUNTDOWN.remove(regionKey);
        REGION_MISSIONS_ENGAGED.remove(regionKey);
    }

    public static void onCampaignEnded(long regionKey) {
        REGION_ABANDON_COUNTDOWN.remove(regionKey);
        REGION_MISSIONS_ENGAGED.remove(regionKey);
    }

    /**
     * Checks if at least one player belonging to the attacking faction is physically inside the region.
     */
    public static boolean isAttackingPlayerPresentInRegion(ServerLevel level, int regionX, int regionZ) {
        return getAttackingPlayerInRegion(level, regionX, regionZ) != null;
    }

    /**
     * Returns an alive, non-spectator player from the attacking faction present within the region, or null.
     */
    public static ServerPlayer getAttackingPlayerInRegion(ServerLevel level, int regionX, int regionZ) {
        if (level == null) return null;
        RegionData regions = RegionData.get(level);
        if (regions == null) return null;

        RegionData.SiegeCampaign siege = regions.getSiege(regionX, regionZ);
        if (siege == null) return null;

        UUID targetFactionId = resolveCampaignPlayerFactionId(regions, regionX, regionZ, siege);

        int minX = regionX * RegionData.REGION_SIZE_BLOCKS;
        int maxX = minX + RegionData.REGION_SIZE_BLOCKS;
        int minZ = regionZ * RegionData.REGION_SIZE_BLOCKS;
        int maxZ = minZ + RegionData.REGION_SIZE_BLOCKS;

        PlayerFactionData factionData = PlayerFactionData.get(level);

        for (ServerPlayer player : level.players()) {
            if (!player.isAlive() || player.isSpectator()) continue;
            double px = player.getX();
            double pz = player.getZ();
            if (px >= minX && px < maxX && pz >= minZ && pz < maxZ) {
                if (targetFactionId == null) {
                    return player;
                }
                if (factionData != null) {
                    PlayerFaction pf = factionData.getFactionByPlayer(player.getUUID());
                    if (pf != null && targetFactionId.equals(pf.getId())) {
                        return player;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Checks if a player is physically located within the 3x3 subregions centered on (regionX, regionZ, subX, subZ).
     * Subregion grid: 64x64 blocks. Range extends 1 subregion in all directions (-64 to +128 blocks from origin).
     */
    public static boolean isPlayerIn3x3SubRegionRange(ServerPlayer player, int regionX, int regionZ, int subX, int subZ) {
        if (player == null) return false;
        if (subX < 0 || subZ < 0) {
            int playerRX = Math.floorDiv(player.getBlockX(), RegionData.REGION_SIZE_BLOCKS);
            int playerRZ = Math.floorDiv(player.getBlockZ(), RegionData.REGION_SIZE_BLOCKS);
            return Math.abs(playerRX - regionX) <= 1 && Math.abs(playerRZ - regionZ) <= 1;
        }
        int playerGlobalSubX = Math.floorDiv(player.getBlockX(), 64);
        int playerGlobalSubZ = Math.floorDiv(player.getBlockZ(), 64);
        int missionGlobalSubX = regionX * 2 + subX;
        int missionGlobalSubZ = regionZ * 2 + subZ;
        return Math.abs(playerGlobalSubX - missionGlobalSubX) <= 1 && Math.abs(playerGlobalSubZ - missionGlobalSubZ) <= 1;
    }

    /**
     * Returns an alive, non-spectator player from the attacking faction present within the 3x3 subregions
     * around the specified subregion mission, or null.
     */
    public static ServerPlayer getAttackingPlayerIn3x3Range(ServerLevel level, int regionX, int regionZ, int subX, int subZ) {
        if (level == null) return null;
        RegionData regions = RegionData.get(level);
        if (regions == null) return null;

        RegionData.SiegeCampaign siege = regions.getSiege(regionX, regionZ);
        if (siege == null) return null;

        UUID targetFactionId = resolveCampaignPlayerFactionId(regions, regionX, regionZ, siege);
        PlayerFactionData factionData = PlayerFactionData.get(level);

        for (ServerPlayer player : level.players()) {
            if (!player.isAlive() || player.isSpectator()) continue;
            if (isPlayerIn3x3SubRegionRange(player, regionX, regionZ, subX, subZ)) {
                if (targetFactionId == null) {
                    return player;
                }
                if (factionData != null) {
                    PlayerFaction pf = factionData.getFactionByPlayer(player.getUUID());
                    if (pf != null && targetFactionId.equals(pf.getId())) {
                        return player;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Returns the closest alive, non-spectator player belonging to the attacking faction who is
     * inside the region or within the 3x3 subregion range of the specified subregion, or null.
     */
    public static ServerPlayer getClosestAttackingPlayerForSubregion(
            ServerLevel level,
            int regionX, int regionZ,
            int subX, int subZ,
            double fromX, double fromZ) {
        if (level == null) return null;
        RegionData regions = RegionData.get(level);
        if (regions == null) return null;

        RegionData.SiegeCampaign siege = regions.getSiege(regionX, regionZ);
        if (siege == null || siege.attacker() != Faction.HUMANITY) {
            return null;
        }

        UUID targetFactionId = siege.attackerPlayerFactionId();
        PlayerFactionData factionData = PlayerFactionData.get(level);

        ServerPlayer closest = null;
        double closestDistSq = Double.MAX_VALUE;

        for (ServerPlayer player : level.players()) {
            if (!player.isAlive() || player.isSpectator()) continue;
            int playerRegX = Math.floorDiv(player.getBlockX(), RegionData.REGION_SIZE_BLOCKS);
            int playerRegZ = Math.floorDiv(player.getBlockZ(), RegionData.REGION_SIZE_BLOCKS);
            boolean inRegion = (playerRegX == regionX && playerRegZ == regionZ);
            if (!inRegion && !isPlayerIn3x3SubRegionRange(player, regionX, regionZ, subX, subZ)) {
                continue;
            }
            if (targetFactionId != null) {
                if (factionData == null) continue;
                PlayerFaction pf = factionData.getFactionByPlayer(player.getUUID());
                if (pf == null || !targetFactionId.equals(pf.getId())) {
                    continue;
                }
            }
            double dx = player.getX() - fromX;
            double dz = player.getZ() - fromZ;
            double distSq = dx * dx + dz * dz;
            if (distSq < closestDistSq) {
                closestDistSq = distSq;
                closest = player;
            }
        }
        return closest;
    }

    /**
     * Checks if at least one attacking player is actively engaged in the battle:
     * physically present in the region OR within 3x3 subregion range of any active uncompleted mission.
     */
    public static boolean isAttackingPlayerEngagedInRegion(
            ServerLevel level,
            int regionX, int regionZ,
            Map<Integer, ActiveSubRegionProgress> subMissions) {
        if (isAttackingPlayerPresentInRegion(level, regionX, regionZ)) {
            return true;
        }
        if (subMissions != null) {
            for (ActiveSubRegionProgress p : subMissions.values()) {
                if (p != null && !p.isCompleted()) {
                    if (getAttackingPlayerIn3x3Range(level, regionX, regionZ, p.subX(), p.subZ()) != null) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Checks if a region mission is active and running: player is present in region OR abandon grace countdown is active.
     */
    public static boolean isRegionMissionActiveAndRunning(
            ServerLevel level,
            int regionX, int regionZ,
            Map<Integer, ActiveSubRegionProgress> subMissions) {
        if (isAttackingPlayerEngagedInRegion(level, regionX, regionZ, subMissions)) {
            return true;
        }
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Integer countdown = REGION_ABANDON_COUNTDOWN.get(regionKey);
        return countdown != null && countdown > 0;
    }

    /**
     * Sends action bar countdown notification to attacking faction players.
     */
    public static void notifyAttackingPlayersActionbar(ServerLevel level, int regionX, int regionZ, Component message) {
        sendNotificationToCampaignPlayers(level, regionX, regionZ, message, true);
    }

    /**
     * Sends system chat message to attacking faction players.
     */
    public static void notifyAttackingPlayers(ServerLevel level, int regionX, int regionZ, Component message) {
        sendNotificationToCampaignPlayers(level, regionX, regionZ, message, false);
    }

    private static void sendNotificationToCampaignPlayers(
            ServerLevel level, int regionX, int regionZ, Component message, boolean actionBar) {
        RegionData regions = RegionData.get(level);
        if (regions == null || message == null) return;
        RegionData.SiegeCampaign siege = regions.getSiege(regionX, regionZ);
        if (siege == null) return;

        UUID targetFactionId = resolveCampaignPlayerFactionId(regions, regionX, regionZ, siege);
        PlayerFactionData factionData = PlayerFactionData.get(level);

        for (ServerPlayer player : level.players()) {
            if (targetFactionId == null) {
                player.sendSystemMessage(message, actionBar);
            } else if (factionData != null) {
                PlayerFaction pf = factionData.getFactionByPlayer(player.getUUID());
                if (pf != null && targetFactionId.equals(pf.getId())) {
                    player.sendSystemMessage(message, actionBar);
                }
            }
        }
    }

    public static UUID resolveCampaignPlayerFactionId(
            RegionData regions,
            int regionX, int regionZ,
            RegionData.SiegeCampaign siege) {
        if (siege.attacker() == Faction.HUMANITY) {
            return siege.attackerPlayerFactionId();
        }
        UUID targetFactionId = siege.defenderPlayerFactionId();
        if (targetFactionId == null) {
            RegionData.Region reg = regions.regionAt(regionX, regionZ);
            targetFactionId = (reg != null) ? reg.playerFactionId() : null;
        }
        return targetFactionId;
    }

    /**
     * Evaluates engagement, triggers subregion handlers when players are in 3x3 range,
     * and ticks the 20-second abandon countdown when all attacking players leave.
     */
    public static void tickPresence(
            ServerLevel level,
            Map<Long, Map<Integer, ActiveSubRegionProgress>> activeCampaignMissions) {
        for (Map.Entry<Long, Map<Integer, ActiveSubRegionProgress>> entry : activeCampaignMissions.entrySet()) {
            long regionKey = entry.getKey();
            Map<Integer, ActiveSubRegionProgress> subMissions = entry.getValue();
            if (subMissions == null || subMissions.isEmpty()) {
                continue;
            }

            boolean hasUncompleted = false;
            for (ActiveSubRegionProgress p : subMissions.values()) {
                if (p != null && !p.isCompleted()) {
                    hasUncompleted = true;
                    break;
                }
            }
            if (!hasUncompleted) {
                REGION_ABANDON_COUNTDOWN.remove(regionKey);
                REGION_MISSIONS_ENGAGED.remove(regionKey);
                continue;
            }

            int rx = ChunkPos.getX(regionKey);
            int rz = ChunkPos.getZ(regionKey);

            boolean playerEngaged = isAttackingPlayerEngagedInRegion(level, rx, rz, subMissions);

            if (playerEngaged) {
                REGION_MISSIONS_ENGAGED.put(regionKey, true);
                Integer prevCountdown = REGION_ABANDON_COUNTDOWN.remove(regionKey);
                if (prevCountdown != null && prevCountdown < 400) {
                    ServerPlayer pNotice = getAttackingPlayerInRegion(level, rx, rz);
                    if (pNotice == null) {
                        for (ActiveSubRegionProgress p : subMissions.values()) {
                            if (p != null && !p.isCompleted()) {
                                pNotice = getAttackingPlayerIn3x3Range(level, rx, rz, p.subX(), p.subZ());
                                if (pNotice != null) break;
                            }
                        }
                    }
                    if (pNotice != null) {
                        pNotice.sendSystemMessage(Component.translatable("chat.warfront.mission.reentered", rx, rz), true);
                    }
                }

                // 3x3 subregion footprint trigger:
                // Spawns/builds temporary structures and manages mission execution within 3x3 subregion footprint
                Set<ActiveSubRegionProgress> uniqueMissions = Collections.newSetFromMap(new IdentityHashMap<>());
                uniqueMissions.addAll(subMissions.values());
                for (ActiveSubRegionProgress p : uniqueMissions) {
                    if (p != null && !p.isCompleted()) {
                        ServerPlayer nearbyPlayer = getAttackingPlayerIn3x3Range(level, rx, rz, p.subX(), p.subZ());
                        if (nearbyPlayer != null) {
                            MissionHandlerRegistry.getHandler(p.missionType())
                                    .onPlayerInSubregion(level, rx, rz, p.subX(), p.subZ(), p, nearbyPlayer);
                        }
                    }
                }
            } else {
                // All players have left the region area and 3x3 subregion footprints
                if (REGION_MISSIONS_ENGAGED.getOrDefault(regionKey, false)) {
                    int countdown = REGION_ABANDON_COUNTDOWN.computeIfAbsent(regionKey, k -> 20 * 20); // 400 ticks = 20s
                    countdown--;
                    if (countdown <= 0) {
                        REGION_ABANDON_COUNTDOWN.remove(regionKey);
                        REGION_MISSIONS_ENGAGED.remove(regionKey);

                        Set<ActiveSubRegionProgress> uniqueMissions = Collections.newSetFromMap(new IdentityHashMap<>());
                        uniqueMissions.addAll(subMissions.values());
                        List<ActiveSubRegionProgress> toFail = new ArrayList<>();
                        for (ActiveSubRegionProgress p : uniqueMissions) {
                            if (p != null && !p.isCompleted()) {
                                toFail.add(p);
                            }
                        }
                        for (ActiveSubRegionProgress p : toFail) {
                            if (p != null && !p.isCompleted()) {
                                ActiveCampaignMissionManager.failMission(level, rx, rz, p.subX(), p.subZ(), p,
                                        Component.translatable("log.warfront.mission.abandon_reason"));
                            }
                        }

                        notifyAttackingPlayers(level, rx, rz,
                                Component.translatable("chat.warfront.mission.abandoned", rx, rz));
                    } else {
                        REGION_ABANDON_COUNTDOWN.put(regionKey, countdown);
                        if (countdown % 20 == 0) {
                            int secs = countdown / 20;
                            notifyAttackingPlayersActionbar(level, rx, rz,
                                    Component.translatable("chat.warfront.mission.abandon_warning", rx, rz, secs));
                        }
                    }
                }
            }
        }
    }
}
