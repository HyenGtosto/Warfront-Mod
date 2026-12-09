package com.warfront.client.map;

import com.warfront.map.MapViewType;
import com.warfront.mission.MissionProfile;
import com.warfront.mission.SubRegionMission;
import com.warfront.network.RegionDetailsPayload;
import com.warfront.network.RegionMapPayload;
import com.warfront.region.BaseTier;
import com.warfront.region.Faction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;

public final class RegionMapState {

    public enum ActiveTab {
        MAP_VIEW,
        INTELLIGENCE_LOGS,
        FACTION
    }

    public enum TickAction {
        NONE,
        REFRESH_ALL,
        SYNC_DETAILS
    }

    private ActiveTab activeTab = ActiveTab.MAP_VIEW;
    private int logScrollOffset = 0;
    private final List<Component> logMessages = new ArrayList<>();

    private final int playerChunkX;
    private final int playerChunkZ;
    private final float playerYawOnOpen;
    private int originChunkX;
    private int originChunkZ;
    private int diameter;
    private final MapViewType viewType;
    private boolean hasIntel = true;

    private final Map<Long, RegionMapPayload.RegionTileData> regionTiles = new HashMap<>();
    private final Set<Long> visitedRegions = new HashSet<>();
    private final Map<Long, BaseTier> regionBases = new HashMap<>();
    private final Map<Long, Faction> regionOwners = new HashMap<>();
    private final Set<Long> regionArmies = new HashSet<>();
    private final List<RegionMapPayload.RegionMarkerData> markers = new ArrayList<>();
    private final List<RegionMapPayload.SiegeArrowData> siegeArrows = new ArrayList<>();
    private final List<RegionMapPayload.ActiveWarData> activeWars = new ArrayList<>();

    private SelectedRegion selectedRegion;
    private final boolean[] subRegionMissionToggled = new boolean[4];
    private Long stagedRegionKey = null;
    private boolean visualStateChangedOnSelect = false;

    /**
     * Client-side mission cache: regionKey → 4 SubRegionMissions.
     * Populated only when the player clicks LAUNCH ATTACK on a region.
     * Generation is deterministic so caching avoids redundant recalculation.
     */
    private final Map<Long, SubRegionMission[]> missionCache = new HashMap<>();
    private final Map<Long, MissionCacheKey> missionCacheKeys = new HashMap<>();

    private record MissionCacheKey(
            long seed,
            Long explicitBaseSeed,
            net.minecraft.core.BlockPos baseAnchor,
            boolean isDefense,
            com.warfront.region.Faction faction,
            com.warfront.region.BaseTier baseTier,
            long subMissionProfilesPacked
    ) {}

    /**
     * True after the player clicks CONFIRM CAMPAIGN successfully.
     * Used by the renderer to show green borders on subregion buttons.
     * Reset when a different region is selected.
     */
    private boolean campaignConfirmed = false;

    private long lastTickTimeMs = 0L;
    private int syncTimerTicks = 0;

    public RegionMapState(RegionMapPayload payload) {
        this.playerChunkX = payload.centerChunkX();
        this.playerChunkZ = payload.centerChunkZ();
        net.minecraft.client.player.LocalPlayer localPlayer = net.minecraft.client.Minecraft.getInstance().player;
        this.playerYawOnOpen = localPlayer != null ? localPlayer.getYRot() : 0.0F;
        this.viewType = payload.viewType();
        this.originChunkX = payload.originChunkX();
        this.originChunkZ = payload.originChunkZ();
        this.diameter = payload.diameter() > 0 ? payload.diameter() : viewType.chunkDiameter();

        updateMapData(payload);
    }

    public MapViewType getViewType() {
        return viewType;
    }

    public boolean isCommandTerminalMap() {
        return viewType == MapViewType.COMMAND;
    }

    public boolean isDebugMap() {
        return viewType == MapViewType.DEBUG;
    }

    public boolean hasIntel() {
        return hasIntel && (net.minecraft.client.Minecraft.getInstance().level == null
                || net.minecraft.client.Minecraft.getInstance().level.dimension() == net.minecraft.world.level.Level.OVERWORLD);
    }

    public boolean updateMapData(RegionMapPayload payload) {
        boolean dimensionIsOverworld = net.minecraft.client.Minecraft.getInstance().level == null
                || net.minecraft.client.Minecraft.getInstance().level.dimension() == net.minecraft.world.level.Level.OVERWORLD;
        this.hasIntel = payload.hasIntel() && dimensionIsOverworld;
        this.originChunkX = payload.originChunkX();
        this.originChunkZ = payload.originChunkZ();
        this.diameter = payload.diameter() > 0 ? payload.diameter() : viewType.chunkDiameter();
        this.regionTiles.clear();
        this.visitedRegions.clear();
        this.regionBases.clear();
        this.regionOwners.clear();
        this.regionArmies.clear();

        if (!this.hasIntel) {
            this.markers.clear();
            this.siegeArrows.clear();
            this.activeWars.clear();
            this.logMessages.clear();
            if (payload.logMessages() != null) {
                this.logMessages.addAll(payload.logMessages());
            }
            this.selectedRegion = null;
            return false;
        }

        if (payload.regions() != null) {
            for (RegionMapPayload.RegionTileData tile : payload.regions()) {
                long regKey = ChunkPos.asLong(tile.regionX(), tile.regionZ());
                regionTiles.put(regKey, tile);
                if (tile.visited()) {
                    visitedRegions.add(regKey);
                    for (int i = 0; i < 4; i++) {
                        int fId = tile.subFactionId(i & 1, (i >> 1) & 1);
                        if (fId != Faction.UNCLAIMED.id()) {
                            regionBases.putIfAbsent(regKey, BaseTier.BASE_TIER_0);
                            regionOwners.putIfAbsent(regKey, Faction.byId(fId));
                        }
                    }
                }
            }
        }
        if (payload.markers() != null) {
            markers.clear();
            markers.addAll(payload.markers());
            for (RegionMapPayload.RegionMarkerData marker : payload.markers()) {
                long regKey = ChunkPos.asLong(marker.regionX(), marker.regionZ());
                regionBases.put(regKey, BaseTier.byId(marker.baseTierId()));
                regionOwners.put(regKey, Faction.byId(marker.factionId()));
                if (marker.hasArmy()) {
                    regionArmies.add(regKey);
                }
            }
        }
        if (payload.siegeArrows() != null) {
            siegeArrows.clear();
            siegeArrows.addAll(payload.siegeArrows());
        }
        if (payload.activeWars() != null) {
            activeWars.clear();
            activeWars.addAll(payload.activeWars());
        }
        if (payload.logMessages() != null) {
            logMessages.clear();
            logMessages.addAll(payload.logMessages());
        }

        boolean shouldRefreshDetails = false;
        if (selectedRegion != null) {
            if (selectedRegion.underSiege() || isRegionAtWar(selectedRegion.regionX(), selectedRegion.regionZ())) {
                shouldRefreshDetails = true;
            }
        }

        return shouldRefreshDetails;
    }

    public void selectRegion(RegionDetailsPayload payload) {
        SelectedRegion previous = this.selectedRegion;
        SelectedRegion updated = SelectedRegion.fromPayload(payload);
        boolean isSameRegion = previous != null
                && previous.regionX() == updated.regionX()
                && previous.regionZ() == updated.regionZ();

        if (!isSameRegion) {
            // Reset toggles and staging immediately when switching to a different region
            resetSubRegionToggles();
            stagedRegionKey = null;
            campaignConfirmed = false;
        }

        this.visualStateChangedOnSelect = (previous == null)
                || !isSameRegion
                || previous.owner() != updated.owner()
                || previous.underSiege() != updated.underSiege()
                || previous.conqueredMask() != updated.conqueredMask()
                || previous.lostMask() != updated.lostMask()
                || previous.existingSiegeMask() != updated.existingSiegeMask()
                || previous.readyToCollapse() != updated.readyToCollapse();

        this.selectedRegion = updated;

        if (updated.underSiege()) {
            // Active war confirmed on server: sync authoritative active masks and clear unconfirmed local staging
            stagedRegionKey = null;
            setAuthoritativeSubMask(updated.regionX(), updated.regionZ(), updated.existingSiegeMask());
        } else {
            // War no longer active (peacetime, collapsed, conquered, or expired): always purge confirmed overlays
            clearConfirmedSubMask(updated.regionX(), updated.regionZ());
            campaignConfirmed = false;
            if (!isSameRegion
                    || updated.owner() == Faction.HUMANITY
                    || (previous != null && previous.underSiege())) {
                stagedRegionKey = null;
                resetSubRegionToggles();
                campaignConfirmed = false;
            }
        }
    }

    public boolean consumeVisualStateChanged() {
        boolean changed = this.visualStateChangedOnSelect;
        this.visualStateChangedOnSelect = false;
        return changed;
    }

    public TickAction tickTimer() {
        long currentTimeMs = System.currentTimeMillis();
        if (lastTickTimeMs == 0L) {
            lastTickTimeMs = currentTimeMs;
        }

        if (currentTimeMs - lastTickTimeMs >= 1000L) {
            long secondsElapsed = (currentTimeMs - lastTickTimeMs) / 1000L;
            lastTickTimeMs = currentTimeMs;

            if (selectedRegion != null && selectedRegion.remainingSiegeTicks() > 0) {
                long newTicks = Math.max(0L, selectedRegion.remainingSiegeTicks() - (secondsElapsed * 20L));
                selectedRegion = selectedRegion.withRemainingSiegeTicks(newTicks);
                if (newTicks == 0L) {
                    return TickAction.REFRESH_ALL;
                }
            }

            if (selectedRegion != null && selectedRegion.isAwaitingReinforcements() && !selectedRegion.isEncircled() && selectedRegion.reinforcementRemainingTicks() > 0) {
                long newReinfTicks = Math.max(0L, selectedRegion.reinforcementRemainingTicks() - (secondsElapsed * 20L));
                selectedRegion = selectedRegion.withReinforcementRemainingTicks(newReinfTicks);
                if (newReinfTicks == 0L) {
                    return TickAction.REFRESH_ALL;
                }
            }

            syncTimerTicks++;
            if (syncTimerTicks >= 4 && selectedRegion != null && (!viewType.hasFogOfWar() || selectedRegion.isVisited())) {
                syncTimerTicks = 0;
                return TickAction.SYNC_DETAILS;
            }
        }

        return TickAction.NONE;
    }

    public int mapChunkDiameter() {
        return diameter > 0 ? diameter : viewType.chunkDiameter();
    }

    public ActiveTab getActiveTab() {
        return activeTab;
    }

    public void setActiveTab(ActiveTab activeTab) {
        this.activeTab = activeTab;
    }

    public int getLogScrollOffset() {
        return logScrollOffset;
    }

    public void setLogScrollOffset(int logScrollOffset) {
        this.logScrollOffset = logScrollOffset;
    }

    public List<Component> getLogMessages() {
        return Collections.unmodifiableList(logMessages);
    }

    public int getPlayerChunkX() {
        return playerChunkX;
    }

    public int getPlayerChunkZ() {
        return playerChunkZ;
    }

    public float getPlayerYawOnOpen() {
        return playerYawOnOpen;
    }

    public int getOriginChunkX() {
        return originChunkX;
    }

    public int getOriginChunkZ() {
        return originChunkZ;
    }

    public boolean hasChunkAt(int chunkX, int chunkZ) {
        if (!hasIntel || diameter <= 0) {
            return false;
        }
        int dx = chunkX - originChunkX;
        int dz = chunkZ - originChunkZ;
        return dx >= 0 && dx < diameter && dz >= 0 && dz < diameter;
    }

    private RegionMapPayload.RegionTileData getTileForChunk(int chunkX, int chunkZ) {
        int rx = Math.floorDiv(chunkX, 8);
        int rz = Math.floorDiv(chunkZ, 8);
        return regionTiles.get(ChunkPos.asLong(rx, rz));
    }

    public boolean isChunkVisited(int chunkX, int chunkZ) {
        if (!hasChunkAt(chunkX, chunkZ)) {
            return false;
        }
        RegionMapPayload.RegionTileData tile = getTileForChunk(chunkX, chunkZ);
        return tile != null && tile.visited();
    }

    public RegionMapPayload.RegionTerrainPacketData getRegionTerrainTile(int rx, int rz) {
        return ClientRegionTerrainCache.getTile(rx, rz);
    }

    public int getQuartPaletteEntry(RegionMapPayload.RegionTerrainPacketData tile, int localQX, int localQZ) {
        if (tile == null || tile.quartBiomes() == null || tile.quartBiomes().length < 1024) {
            return 0x666666;
        }
        int pIdx = tile.quartBiomes()[(localQZ << 5) | localQX] & 0xFF;
        return ClientRegionTerrainCache.getPaletteEntry(pIdx);
    }

    public int getQuartPaletteEntryWorld(int quartX, int quartZ) {
        int rx = Math.floorDiv(quartX, 32);
        int rz = Math.floorDiv(quartZ, 32);
        RegionMapPayload.RegionTileData regTile = regionTiles.get(ChunkPos.asLong(rx, rz));
        if (regTile == null || !regTile.visited()) {
            return -1;
        }
        RegionMapPayload.RegionTerrainPacketData tile = ClientRegionTerrainCache.getTile(rx, rz);
        if (tile == null || tile.quartBiomes() == null || tile.quartBiomes().length < 1024) {
            return -1;
        }
        int localQX = Math.floorMod(quartX, 32);
        int localQZ = Math.floorMod(quartZ, 32);
        int pIdx = tile.quartBiomes()[(localQZ << 5) | localQX] & 0xFF;
        return ClientRegionTerrainCache.getPaletteEntry(pIdx);
    }

    public int getChunkElevation(int chunkX, int chunkZ) {
        if (!hasChunkAt(chunkX, chunkZ) || !isChunkVisited(chunkX, chunkZ)) {
            return 0;
        }
        int rx = Math.floorDiv(chunkX, 8);
        int rz = Math.floorDiv(chunkZ, 8);
        RegionMapPayload.RegionTerrainPacketData tile = ClientRegionTerrainCache.getTile(rx, rz);
        if (tile == null || tile.chunkElevations() == null || tile.chunkElevations().length < 64) {
            return 68;
        }
        int localCX = Math.floorMod(chunkX, 8);
        int localCZ = Math.floorMod(chunkZ, 8);
        return tile.chunkElevations()[(localCZ << 3) | localCX] & 0xFF;
    }

    public int getChunkFactionId(int chunkX, int chunkZ) {
        RegionMapPayload.RegionTileData tile = getTileForChunk(chunkX, chunkZ);
        if (tile == null || !tile.visited()) {
            return Faction.UNCLAIMED.id();
        }
        int subX = Math.floorMod(chunkX, 8) >= 4 ? 1 : 0;
        int subZ = Math.floorMod(chunkZ, 8) >= 4 ? 1 : 0;
        return tile.subFactionId(subX, subZ);
    }

    public boolean isChunkUnderSiege(int chunkX, int chunkZ) {
        RegionMapPayload.RegionTileData tile = getTileForChunk(chunkX, chunkZ);
        if (tile == null || !tile.visited()) {
            return false;
        }
        int subX = Math.floorMod(chunkX, 8) >= 4 ? 1 : 0;
        int subZ = Math.floorMod(chunkZ, 8) >= 4 ? 1 : 0;
        return tile.isSubUnderSiege(subX, subZ);
    }

    public long getChunkClusterId(int chunkX, int chunkZ) {
        RegionMapPayload.RegionTileData tile = getTileForChunk(chunkX, chunkZ);
        if (tile == null || !tile.visited()) {
            return 0L;
        }
        int fId = getChunkFactionId(chunkX, chunkZ);
        if (fId == Faction.UNCLAIMED.id() || fId == Faction.HUMANITY.id()) {
            return 0L;
        }
        return tile.clusterId();
    }

    public List<RegionMapPayload.RegionMarkerData> getMarkers() {
        return markers;
    }

    public List<RegionMapPayload.SiegeArrowData> getSiegeArrows() {
        return siegeArrows;
    }

    public List<RegionMapPayload.ActiveWarData> getActiveWars() {
        return Collections.unmodifiableList(activeWars);
    }

    public boolean isRegionVisible(int regionX, int regionZ) {
        if (isDebugMap() || !viewType.hasFogOfWar()) {
            return true;
        }
        return visitedRegions.contains(ChunkPos.asLong(regionX, regionZ));
    }

    public BaseTier getRegionBaseTier(int regionX, int regionZ) {
        return regionBases.get(ChunkPos.asLong(regionX, regionZ));
    }

    public BaseTier getRegionBaseTier(long regionKey) {
        return regionBases.get(regionKey);
    }

    public Faction getRegionOwner(int regionX, int regionZ) {
        return regionOwners.getOrDefault(ChunkPos.asLong(regionX, regionZ), Faction.UNCLAIMED);
    }

    public boolean hasRegionArmy(int regionX, int regionZ) {
        return regionArmies.contains(ChunkPos.asLong(regionX, regionZ));
    }

    public boolean isRegionAtWar(int regionX, int regionZ) {
        for (RegionMapPayload.ActiveWarData war : activeWars) {
            if (war.regionX() == regionX && war.regionZ() == regionZ) {
                return true;
            }
        }
        if (selectedRegion != null && selectedRegion.regionX() == regionX && selectedRegion.regionZ() == regionZ) {
            return selectedRegion.underSiege();
        }
        return false;
    }

    public RegionMapPayload.ActiveWarData getActiveWar(int regionX, int regionZ) {
        for (RegionMapPayload.ActiveWarData war : activeWars) {
            if (war.regionX() == regionX && war.regionZ() == regionZ) {
                return war;
            }
        }
        return null;
    }

    public SelectedRegion getSelectedRegion() {
        return selectedRegion;
    }

    public void setSelectedRegion(SelectedRegion selectedRegion) {
        this.selectedRegion = selectedRegion;
    }

    public boolean[] getSubRegionMissionToggled() {
        return subRegionMissionToggled;
    }

    public boolean isSubRegionMissionToggled(int index) {
        return subRegionMissionToggled[index];
    }

    public void setSubRegionMissionToggled(int index, boolean value) {
        subRegionMissionToggled[index] = value;
    }

    public void toggleSubRegionMission(int index) {
        subRegionMissionToggled[index] = !subRegionMissionToggled[index];
    }

    public void resetSubRegionToggles() {
        java.util.Arrays.fill(subRegionMissionToggled, false);
    }

    public boolean isRegionLocallyStaged(int regionX, int regionZ) {
        return stagedRegionKey != null && stagedRegionKey.longValue() == ChunkPos.asLong(regionX, regionZ);
    }

    public void stageRegionForAttack(int regionX, int regionZ) {
        this.stagedRegionKey = ChunkPos.asLong(regionX, regionZ);
    }

    public void clearStagedRegion() {
        this.stagedRegionKey = null;
    }

    // -----------------------------------------------------------------------
    // Mission cache
    // -----------------------------------------------------------------------

    /**
     * Returns the cached missions for the region, generating and caching them
     * on first call. Must only be called after the player has clicked LAUNCH
     * ATTACK (i.e. when selectedRegion is non-null).
     */
    public SubRegionMission[] getOrGenerateMissions(
            int regionX, int regionZ,
            com.warfront.region.Faction faction,
            com.warfront.region.BaseTier baseTier,
            float resistance, float stability) {
        return getOrGenerateMissions(regionX, regionZ, faction, baseTier, resistance, stability, 0L, null);
    }

    /**
     * Returns the cached missions for the region, generating and caching them
     * on first call. Automatically invalidates the cache if the region's authoritative
     * seed has changed (e.g. following a post-war reinforcement state salt roll).
     */
    public SubRegionMission[] getOrGenerateMissions(
            int regionX, int regionZ,
            com.warfront.region.Faction faction,
            com.warfront.region.BaseTier baseTier,
            float resistance, float stability,
            long seed, net.minecraft.core.BlockPos baseAnchor) {
        return getOrGenerateMissions(regionX, regionZ, faction, baseTier, resistance, stability, seed, baseAnchor, false);
    }

    public SubRegionMission[] getOrGenerateMissions(
            int regionX, int regionZ,
            com.warfront.region.Faction faction,
            com.warfront.region.BaseTier baseTier,
            float resistance, float stability,
            long seed, net.minecraft.core.BlockPos baseAnchor,
            boolean isDefense) {
        return getOrGenerateMissionsInternal(regionX, regionZ, faction, baseTier, resistance, stability, seed, null, baseAnchor, isDefense);
    }

    public SubRegionMission[] getOrGenerateMissions(
            int regionX, int regionZ,
            com.warfront.region.Faction faction,
            com.warfront.region.BaseTier baseTier,
            float resistance, float stability,
            long seed, long baseSeed, net.minecraft.core.BlockPos baseAnchor,
            boolean isDefense) {
        return getOrGenerateMissionsInternal(regionX, regionZ, faction, baseTier, resistance, stability, seed, Long.valueOf(baseSeed), baseAnchor, isDefense);
    }

    private SubRegionMission[] getOrGenerateMissionsInternal(
            int regionX, int regionZ,
            com.warfront.region.Faction faction,
            com.warfront.region.BaseTier baseTier,
            float resistance, float stability,
            long seed, Long explicitBaseSeed, net.minecraft.core.BlockPos baseAnchor,
            boolean isDefense) {
        long key = ChunkPos.asLong(regionX, regionZ);
        boolean hasSelected = selectedRegion != null && selectedRegion.regionX() == regionX && selectedRegion.regionZ() == regionZ;
        long profilesPacked = hasSelected ? selectedRegion.subMissionProfilesPacked() : 0L;
        MissionCacheKey cacheKey = new MissionCacheKey(seed, explicitBaseSeed, baseAnchor, isDefense, faction, baseTier, profilesPacked);
        SubRegionMission[] cached = missionCache.get(key);
        if (cached != null && cacheKey.equals(missionCacheKeys.get(key))) {
            return cached;
        }
        com.warfront.region.terrain.TerrainClassifier.SubRegionMissionProfile[] subProfiles = hasSelected
                ? selectedRegion.getSubRegionMissionProfiles()
                : null;
        int[] subElevations = hasSelected
                ? selectedRegion.getSubRegionElevations()
                : null;
        boolean hasArmy = hasRegionArmy(regionX, regionZ);
        SubRegionMission[] missions = (explicitBaseSeed != null)
                ? MissionProfile.generateForRegion(
                        regionX, regionZ, faction, baseTier, resistance, stability,
                        com.warfront.region.BiomeCategory.STANDARD, subProfiles, subElevations, seed, explicitBaseSeed, baseAnchor, isDefense, hasArmy)
                : MissionProfile.generateForRegion(
                        regionX, regionZ, faction, baseTier, resistance, stability,
                        com.warfront.region.BiomeCategory.STANDARD, subProfiles, subElevations, seed, baseAnchor, isDefense, hasArmy);
        missionCache.put(key, missions);
        missionCacheKeys.put(key, cacheKey);
        return missions;
    }

    /**
     * Returns the cached missions for a region, or {@code null} if not yet generated.
     */
    public SubRegionMission[] getCachedMissions(int regionX, int regionZ) {
        return missionCache.get(ChunkPos.asLong(regionX, regionZ));
    }

    // -----------------------------------------------------------------------
    // Campaign confirmed state & subregion mission tracking
    // -----------------------------------------------------------------------

    private final Map<Long, Integer> confirmedMissionsMap = new HashMap<>();

    public int getConfirmedSubMask(int regionX, int regionZ) {
        return confirmedMissionsMap.getOrDefault(ChunkPos.asLong(regionX, regionZ), 0);
    }

    public void setAuthoritativeSubMask(int regionX, int regionZ, int mask) {
        long key = ChunkPos.asLong(regionX, regionZ);
        if (mask == 0) {
            confirmedMissionsMap.remove(key);
        } else {
            confirmedMissionsMap.put(key, mask);
        }
    }

    public void setConfirmedSubMask(int regionX, int regionZ, int mask) {
        long key = ChunkPos.asLong(regionX, regionZ);
        int existing = confirmedMissionsMap.getOrDefault(key, 0);
        confirmedMissionsMap.put(key, existing | mask);
    }

    public void clearConfirmedSubMask(int regionX, int regionZ) {
        confirmedMissionsMap.remove(ChunkPos.asLong(regionX, regionZ));
    }

    public boolean isSubRegionConfirmed(int regionX, int regionZ, int index) {
        int mask = getConfirmedSubMask(regionX, regionZ);
        int subX = index % 2;
        int subZ = index / 2;
        int bit = subZ * 2 + subX;
        return (mask & (1 << bit)) != 0;
    }

    public boolean isCampaignConfirmed() {
        return campaignConfirmed;
    }

    public void setCampaignConfirmed(boolean confirmed) {
        this.campaignConfirmed = confirmed;
    }
}

