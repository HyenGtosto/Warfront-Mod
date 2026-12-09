package com.warfront.region;

import com.warfront.faction.PlayerFaction;
import com.warfront.faction.PlayerFactionData;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

/**
 * Handles region fog-of-war discovery and per-player / per-faction visibility checks.
 */
final class RegionVisibilityService {
    private RegionVisibilityService() {}

    static boolean isRegionVisited(RegionData data, int regionX, int regionZ) {
        return data.visitedRegionSet().contains(ChunkPos.asLong(regionX, regionZ));
    }

    static void unlock3x3Around(RegionData data, int centerRegionX, int centerRegionZ) {
        boolean changed = false;
        Set<Long> visited = data.visitedRegionSet();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                long key = ChunkPos.asLong(centerRegionX + dx, centerRegionZ + dz);
                if (visited.add(key)) {
                    changed = true;
                }
            }
        }
        if (changed) {
            data.setDirty();
        }
    }

    static void unlock3x3AroundForPlayer(RegionData data, UUID playerUUID, int centerRegionX, int centerRegionZ) {
        if (playerUUID == null) {
            unlock3x3Around(data, centerRegionX, centerRegionZ);
            return;
        }
        boolean changed = false;
        Set<Long> set = data.playerVisitedRegionMap().computeIfAbsent(playerUUID, k -> new HashSet<>());
        Set<Long> visited = data.visitedRegionSet();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                long key = ChunkPos.asLong(centerRegionX + dx, centerRegionZ + dz);
                if (set.add(key)) {
                    changed = true;
                }
                visited.add(key);
            }
        }
        if (changed) {
            data.setDirty();
        }
    }

    static boolean isRegionVisitedForPlayer(RegionData data, ServerLevel level, UUID playerUUID, int regionX, int regionZ) {
        long key = ChunkPos.asLong(regionX, regionZ);
        if (playerUUID == null) {
            return data.visitedRegionSet().contains(key);
        }
        Set<Long> playerSet = data.playerVisitedRegionMap().get(playerUUID);
        if (playerSet != null && playerSet.contains(key)) {
            return true;
        }
        if (level != null) {
            PlayerFaction pf = PlayerFactionData.get(level).getFactionByPlayer(playerUUID);
            if (pf != null) {
                return isRegionVisitedForFaction(data, pf, regionX, regionZ);
            }
        }
        return false;
    }

    static boolean isRegionVisitedForFaction(RegionData data, PlayerFaction pf, int regionX, int regionZ) {
        if (pf == null) {
            return false;
        }
        long key = ChunkPos.asLong(regionX, regionZ);
        for (UUID memberUUID : pf.getMembers().keySet()) {
            Set<Long> memberSet = data.playerVisitedRegionMap().get(memberUUID);
            if (memberSet != null && memberSet.contains(key)) {
                return true;
            }
        }
        return false;
    }
}
