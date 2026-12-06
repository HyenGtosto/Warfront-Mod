package com.warfront;

import com.warfront.ai.AIAttackManager;
import com.warfront.ai.MeleeEngagementManager;
import com.warfront.ai.WallBreakerDistressManager;
import com.warfront.entity.AlliedFactionHelper;
import com.warfront.entity.SmokeScreenEntity;
import com.warfront.event.RegionTriggerEvents;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.FieldBattleManager;
import com.warfront.mission.QuickRespawnManager;
import com.warfront.mission.site.MissionSiteSnapshotManager;
import com.warfront.mission.site.PendingSalvageManager;
import com.warfront.network.RequestRegionMapPayload;
import com.warfront.region.RegionData;
import com.warfront.region.WarfrontWorldLogger;
import com.warfront.region.base.PersistentBaseProtectionManager;
import com.warfront.region.base.hq.HQGatePortcullisController;
import com.warfront.region.base.hq.HQSquadPatrolManager;
import com.warfront.region.generator.ProceduralRegionGenerator;
import com.warfront.region.terrain.BiomeElevation;
import com.warfront.region.terrain.RegionBiomeCache;
import com.warfront.region.terrain.TerrainClassifier;
import com.warfront.spawn.AttackRoamerManager;
import com.warfront.spawn.MissionEntityTracker;
import com.warfront.spawn.RoamingEntityTracker;
import com.warfront.spawn.SubregionPatrolManager;
import net.minecraft.server.level.ServerPlayer;

/**
 * Central lifecycle reset coordinator preventing stale world-scoped caches,
 * timers, and per-player tracking maps from leaking across singleplayer worlds
 * or player disconnects.
 */
public final class WarfrontSessionLifecycle {

    private WarfrontSessionLifecycle() {
    }

    /**
     * Clears purely transient session caches and runtime entity/map trackers.
     * Preserves NBT-persisted campaign and salvage collections loaded with RegionData.
     */
    public static void resetTransientSessionCaches() {
        RequestRegionMapPayload.clearSessionsAndRateLimits();
        ProceduralRegionGenerator.getInstance().clearAllCaches();
        RegionBiomeCache.clearAll();
        BiomeElevation.clearCache();
        TerrainClassifier.clearCaches();
        RegionData.clearSessionCaches();
        PersistentBaseProtectionManager.clearCache();
        AIAttackManager.resetSessionState();
        HQGatePortcullisController.cleanup();
        HQSquadPatrolManager.cleanup();
        AttackRoamerManager.resetSessionState();
        SubregionPatrolManager.resetSessionState();
        RoamingEntityTracker.clearAll();
        MissionEntityTracker.clearAll();
        MeleeEngagementManager.clearAll();
        SmokeScreenEntity.clearAll();
        AlliedFactionHelper.clearPendingKnockback();
        RegionTriggerEvents.clearAll();
        FieldBattleManager.clearAll();
        QuickRespawnManager.clearSessionState();
        WallBreakerDistressManager.clearSessionState();
    }

    public static void onOverworldLoad() {
        resetTransientSessionCaches();
    }

    public static void onServerStarted() {
        resetTransientSessionCaches();
    }

    public static void onServerStoppingOrUnload() {
        MissionSiteSnapshotManager.clearAll();
        ActiveCampaignMissionManager.clearAll();
        PendingSalvageManager.clearAll();
        WarfrontWorldLogger.flushAndShutdown();
        resetTransientSessionCaches();
    }

    public static void onPlayerLoggedOut(ServerPlayer player) {
        if (player == null) {
            return;
        }
        RequestRegionMapPayload.clearActiveSession(player);
        RequestRegionMapPayload.clearPlayerTerrainCache(player.getUUID());
        RegionTriggerEvents.removePlayer(player.getUUID());
        FieldBattleManager.removePlayer(player.getUUID());
        QuickRespawnManager.removePlayer(player.getUUID());
    }
}
