package com.warfront.region;

import com.warfront.Warfront;
import com.warfront.mission.MissionProfile;
import com.warfront.region.RegionData.Region;
import com.warfront.region.RegionData.RegionState;
import com.warfront.region.RegionData.SiegeCampaign;
import com.warfront.region.RegionData.SubRegionState;
import com.warfront.region.army.ClusterArmyManager;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

/**
 * Pure topology, adjacency, reachability, cluster lookup, and subregion bitmask queries over {@link RegionData}.
 */
final class RegionTopologyService {
    private RegionTopologyService() {}

    static int computeSecuredMask(RegionData data, int regionX, int regionZ, UUID playerFactionId) {
        int mask = 0;
        Region region = data.regionAt(regionX, regionZ);
        SiegeCampaign siege = data.activeSiegeMap().get(ChunkPos.asLong(regionX, regionZ));
        boolean isDefenseSiege = (siege != null && siege.attacker() != Faction.HUMANITY);

        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                int bit = sz * 2 + sx;
                SubRegionState subState = data.subRegionAt(regionX, regionZ, sx, sz);
                if (region.owner() == Faction.HUMANITY) {
                    if (!isDefenseSiege) {
                        mask |= (1 << bit);
                    }
                } else {
                    if (subState.owner() == Faction.HUMANITY && (playerFactionId == null || playerFactionId.equals(subState.playerFactionId()))) {
                        mask |= (1 << bit);
                    }
                }
            }
        }
        return mask;
    }

    static boolean isRegionReachable(RegionData data, int regionX, int regionZ, UUID playerFactionId) {
        if (playerFactionId == null) {
            return false;
        }
        Region region = data.regionAt(regionX, regionZ);
        if (region.owner() == Faction.HUMANITY && playerFactionId.equals(region.playerFactionId())) {
            return true;
        }
        SiegeCampaign activeSiege = data.activeSiegeMap().get(ChunkPos.asLong(regionX, regionZ));
        if (activeSiege != null && playerFactionId.equals(activeSiege.attackerPlayerFactionId())) {
            return true;
        }
        if (activeSiege != null && playerFactionId.equals(activeSiege.defenderPlayerFactionId())) {
            return true;
        }
        int[] dx = {0, 0, -1, 1};
        int[] dz = {-1, 1, 0, 0};
        for (int i = 0; i < 4; i++) {
            Region neighbor = data.regionAt(regionX + dx[i], regionZ + dz[i]);
            if (neighbor.owner() == Faction.HUMANITY && playerFactionId.equals(neighbor.playerFactionId())) {
                return true;
            }
        }
        return false;
    }

    static int computeReachableMask(RegionData data, int regionX, int regionZ, UUID playerFactionId) {
        Region region = data.regionAt(regionX, regionZ);
        int securedMask = computeSecuredMask(data, regionX, regionZ, playerFactionId);

        if (region.owner() == Faction.HUMANITY && (playerFactionId == null || playerFactionId.equals(region.playerFactionId()))) {
            // Defense mission: all sub-regions under siege (not yet secured) are reachable at all times
            return 0xF & ~securedMask;
        }

        SiegeCampaign activeSiege = data.activeSiegeMap().get(ChunkPos.asLong(regionX, regionZ));
        if (region.owner() == Faction.UNCLAIMED && activeSiege != null && activeSiege.attacker() != Faction.HUMANITY) {
            if (activeSiege.defenderPlayerFactionId() == null || (playerFactionId != null && playerFactionId.equals(activeSiege.defenderPlayerFactionId()))) {
                // Wilderness Incursion Defense: defenders can contest any sector under siege
                return 0xF & ~securedMask;
            }
        }

        boolean westFriendly  = isNeighborFriendly(data, regionX - 1, regionZ, playerFactionId);
        boolean eastFriendly  = isNeighborFriendly(data, regionX + 1, regionZ, playerFactionId);
        boolean northFriendly = isNeighborFriendly(data, regionX, regionZ - 1, playerFactionId);
        boolean southFriendly = isNeighborFriendly(data, regionX, regionZ + 1, playerFactionId);

        boolean s00Friendly = isSubFriendly(data, regionX, regionZ, 0, 0, playerFactionId);
        boolean s10Friendly = isSubFriendly(data, regionX, regionZ, 1, 0, playerFactionId);
        boolean s01Friendly = isSubFriendly(data, regionX, regionZ, 0, 1, playerFactionId);
        boolean s11Friendly = isSubFriendly(data, regionX, regionZ, 1, 1, playerFactionId);

        int mask = 0;

        // Sub(0,0) bit 0: external=west,north  internal=Sub(1,0),Sub(0,1)
        if ((securedMask & (1 << 0)) == 0 && (westFriendly || northFriendly || s10Friendly || s01Friendly)) mask |= (1 << 0);
        // Sub(1,0) bit 1: external=east,north  internal=Sub(0,0),Sub(1,1)
        if ((securedMask & (1 << 1)) == 0 && (eastFriendly || northFriendly || s00Friendly || s11Friendly)) mask |= (1 << 1);
        // Sub(0,1) bit 2: external=west,south  internal=Sub(0,0),Sub(1,1)
        if ((securedMask & (1 << 2)) == 0 && (westFriendly || southFriendly || s00Friendly || s11Friendly)) mask |= (1 << 2);
        // Sub(1,1) bit 3: external=east,south  internal=Sub(1,0),Sub(0,1)
        if ((securedMask & (1 << 3)) == 0 && (eastFriendly || southFriendly || s10Friendly || s01Friendly)) mask |= (1 << 3);

        return mask;
    }

    private static boolean isNeighborFriendly(RegionData data, int rx, int rz, UUID playerFactionId) {
        if (playerFactionId == null) return false;
        Region r = data.regionAt(rx, rz);
        return r.owner() == Faction.HUMANITY && playerFactionId.equals(r.playerFactionId());
    }

    private static boolean isSubFriendly(RegionData data, int rx, int rz, int sx, int sz, UUID playerFactionId) {
        if (playerFactionId == null) return false;
        SubRegionState s = data.subRegionAt(rx, rz, sx, sz);
        return s.owner() == Faction.HUMANITY && playerFactionId.equals(s.playerFactionId());
    }

    static Optional<BlockPos> getPhysicalBaseAnchor(RegionData data, int regionX, int regionZ) {
        Region region = data.regionAt(regionX, regionZ);
        if (region == null || region.baseTier() == BaseTier.BASE_TIER_0) {
            return Optional.empty();
        }
        BlockPos anchor = region.baseAnchor();
        if (anchor != null) {
            return Optional.of(anchor);
        }

        Warfront.LOGGER.error("[BASE ANCHOR INVARIANT FAILURE] Region ({}, {}) has base type {} but no valid physical base anchor is stored in RegionState!",
                regionX, regionZ, region.baseTier());
        return Optional.empty();
    }

    static int getBaseAnchorSubRegionIndex(RegionData data, int regionX, int regionZ) {
        Optional<BlockPos> anchorOpt = getPhysicalBaseAnchor(data, regionX, regionZ);
        if (anchorOpt.isEmpty()) {
            return -1;
        }
        BlockPos anchor = anchorOpt.get();
        int minX = regionX * RegionData.REGION_SIZE_BLOCKS;
        int minZ = regionZ * RegionData.REGION_SIZE_BLOCKS;
        int sx = (anchor.getX() - minX >= 64) ? 1 : 0;
        int sz = (anchor.getZ() - minZ >= 64) ? 1 : 0;
        return (sz << 1) | sx;
    }

    static int getMandatoryBaseSubRegionsMask(int regionX, int regionZ, BaseTier baseTier, BlockPos baseAnchor) {
        return MissionProfile.getOccupiedBaseSubRegionsMask(regionX, regionZ, baseTier, baseAnchor);
    }

    static boolean areAllMandatoryBaseMissionsCompleted(RegionData data, int regionX, int regionZ, Faction faction) {
        Region targetRegion = data.regionAt(regionX, regionZ);
        if (targetRegion.baseTier() == BaseTier.BASE_TIER_0) {
            return true;
        }
        BlockPos anchor = targetRegion.baseAnchor();
        if (anchor == null) {
            return true;
        }
        int mandatoryMask = getMandatoryBaseSubRegionsMask(regionX, regionZ, targetRegion.baseTier(), anchor);
        if (mandatoryMask == 0) {
            return true;
        }
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                int bit = sz * 2 + sx;
                if ((mandatoryMask & (1 << bit)) != 0) {
                    if (data.subRegionAt(regionX, regionZ, sx, sz).owner() != faction) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    static boolean areAllMandatoryBaseMissionsSecured(RegionData data, int regionX, int regionZ, Region targetRegion) {
        if (targetRegion.baseTier() == BaseTier.BASE_TIER_0) {
            return true;
        }
        BlockPos anchor = targetRegion.baseAnchor();
        if (anchor == null) {
            return true;
        }
        int mandatoryMask = getMandatoryBaseSubRegionsMask(regionX, regionZ, targetRegion.baseTier(), anchor);
        if (mandatoryMask == 0) {
            return true;
        }
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                int bit = sz * 2 + sx;
                if ((mandatoryMask & (1 << bit)) != 0) {
                    if (data.subRegionAt(regionX, regionZ, sx, sz).underSiege()) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    static int countBorderingAllies(RegionData data, int regionX, int regionZ, Faction faction) {
        if (faction == Faction.UNCLAIMED) {
            return 0;
        }
        int allies = 0;
        int[][] cardinalOffsets = new int[][] { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
        for (int[] offset : cardinalOffsets) {
            int nx = regionX + offset[0];
            int nz = regionZ + offset[1];
            RegionState neighbor = data.getRawOrSavedRegionState(nx, nz);
            if (neighbor.owner() == faction) {
                allies++;
            }
        }
        return allies;
    }

    static boolean isEncircled(RegionData data, int regionX, int regionZ, Faction faction) {
        return countBorderingAllies(data, regionX, regionZ, faction) == 0;
    }

    static long findAdjacentClusterId(RegionData data, int regionX, int regionZ, Faction faction) {
        int[][] offsets = new int[][] {
            { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 },
            { -1, -1 }, { -1, 1 }, { 1, -1 }, { 1, 1 }
        };
        for (int[] off : offsets) {
            RegionState reg = data.getRawOrSavedRegionState(regionX + off[0], regionZ + off[1]);
            if (reg.owner() == faction && reg.clusterId() != 0L) {
                return reg.clusterId();
            }
        }
        return 0L;
    }

    static Set<Long> getAllClusterIds(RegionData data, ServerLevel level, Faction faction) {
        Set<Long> set = new HashSet<>();
        ServerLevel targetLevel = (level != null) ? level : data.boundLevel();
        // 1. Scan stored regions in HashMap
        for (Map.Entry<Long, RegionState> entry : new ArrayList<>(data.regionMap().entrySet())) {
            RegionState state = entry.getValue();
            if (state.owner() == faction && state.clusterId() != 0L) {
                set.add(state.clusterId());
                if (state.baseTier() == BaseTier.BASE_TIER_2) {
                    int rx = ChunkPos.getX(entry.getKey());
                    int rz = ChunkPos.getZ(entry.getKey());
                    ClusterArmyManager.ensureBaseTier2ArmyInitialized(targetLevel, data, rx, rz, state);
                }
            }
        }

        // 2. Scan procedural regions around active players & perimeter Humanity regions
        List<Region> humanityRegions = data.getRegionsOwnedBy(Faction.HUMANITY);
        Set<Long> humanityKeys = new HashSet<>();
        for (Region hr : humanityRegions) {
            humanityKeys.add(ChunkPos.asLong(hr.x(), hr.z()));
        }

        List<ChunkPos> scanOrigins = new ArrayList<>();
        Set<Long> originKeys = new HashSet<>();

        if (level != null && level.getServer() != null) {
            for (ServerPlayer player : level.getServer().getPlayerList().getPlayers()) {
                if (player.level() == level) {
                    int prx = Math.floorDiv(player.chunkPosition().x, 8);
                    int prz = Math.floorDiv(player.chunkPosition().z, 8);
                    if (originKeys.add(ChunkPos.asLong(prx, prz))) {
                        scanOrigins.add(new ChunkPos(prx, prz));
                    }
                }
            }
        }
        int[][] cardinalOffsets = new int[][] { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
        for (Region hr : humanityRegions) {
            boolean isPerimeter = false;
            for (int[] off : cardinalOffsets) {
                if (!humanityKeys.contains(ChunkPos.asLong(hr.x() + off[0], hr.z() + off[1]))) {
                    isPerimeter = true;
                    break;
                }
            }
            if (isPerimeter && originKeys.add(ChunkPos.asLong(hr.x(), hr.z()))) {
                scanOrigins.add(new ChunkPos(hr.x(), hr.z()));
            }
        }

        int scanRadius = 15;
        Set<Long> scannedCoords = new HashSet<>();
        for (ChunkPos origin : scanOrigins) {
            for (int rx = origin.x - scanRadius; rx <= origin.x + scanRadius; rx++) {
                for (int rz = origin.z - scanRadius; rz <= origin.z + scanRadius; rz++) {
                    if (scannedCoords.add(ChunkPos.asLong(rx, rz))) {
                        RegionState reg = data.rawOrSavedRegionStateForBaseDet(targetLevel, rx, rz);
                        if (reg.owner() == faction && reg.clusterId() != 0L) {
                            set.add(reg.clusterId());
                            if (reg.baseTier() == BaseTier.BASE_TIER_2) {
                                ClusterArmyManager.ensureBaseTier2ArmyInitialized(targetLevel, data, rx, rz, reg);
                            }
                        }
                    }
                }
            }
        }

        return set;
    }
}
