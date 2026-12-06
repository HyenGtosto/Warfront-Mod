package com.warfront.client.network;

import com.warfront.Warfront;
import com.warfront.client.QuickRespawnClientState;
import com.warfront.client.faction.FactionClientState;
import com.warfront.client.hud.ActiveMissionHudOverlay;
import com.warfront.client.map.ClientRegionTerrainCache;
import com.warfront.client.map.RegionMapScreen;
import com.warfront.client.renderer.BeaconSignalClientRenderer;
import com.warfront.network.ActiveMissionHudPayload;
import com.warfront.network.RegionDetailsPayload;
import com.warfront.network.RegionMapPayload;
import com.warfront.network.SyncBeaconSignalsPayload;
import com.warfront.network.SyncQuickRespawnPayload;
import com.warfront.network.faction.FactionActionFeedbackPayload;
import com.warfront.network.faction.SyncFactionDataPayload;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * Client-only payload handlers and S2C registration bridge.
 * Never loaded or referenced by dedicated server codepaths.
 */
public final class WarfrontClientPayloadHandlers {

    private WarfrontClientPayloadHandlers() {
    }

    public static void registerClientS2CPayloads(PayloadRegistrar registrar) {
        registrar.playToClient(RegionMapPayload.TYPE, RegionMapPayload.STREAM_CODEC,
                WarfrontClientPayloadHandlers::handleRegionMap);
        registrar.playToClient(RegionDetailsPayload.TYPE, RegionDetailsPayload.STREAM_CODEC,
                WarfrontClientPayloadHandlers::handleRegionDetails);
        registrar.playToClient(ActiveMissionHudPayload.TYPE, ActiveMissionHudPayload.STREAM_CODEC,
                WarfrontClientPayloadHandlers::handleActiveMissionHud);
        registrar.playToClient(SyncQuickRespawnPayload.TYPE, SyncQuickRespawnPayload.STREAM_CODEC,
                WarfrontClientPayloadHandlers::handleSyncQuickRespawn);
        registrar.playToClient(SyncBeaconSignalsPayload.TYPE, SyncBeaconSignalsPayload.STREAM_CODEC,
                WarfrontClientPayloadHandlers::handleSyncBeaconSignals);
        registrar.playToClient(SyncFactionDataPayload.TYPE, SyncFactionDataPayload.STREAM_CODEC,
                WarfrontClientPayloadHandlers::handleSyncFactionData);
        registrar.playToClient(FactionActionFeedbackPayload.TYPE, FactionActionFeedbackPayload.STREAM_CODEC,
                WarfrontClientPayloadHandlers::handleFactionActionFeedback);
    }

    public static void handleRegionMap(RegionMapPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            ClientRegionTerrainCache.ingest(payload);
            if (Minecraft.getInstance().screen instanceof RegionMapScreen screen) {
                if (screen.getViewType() != payload.viewType()) {
                    return;
                }
                screen.updateMapData(payload);
            } else if (payload.isExplicitRequest()) {
                Minecraft.getInstance().setScreen(new RegionMapScreen(payload));
            }
        });
    }

    public static void handleRegionDetails(RegionDetailsPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (Minecraft.getInstance().screen instanceof RegionMapScreen screen) {
                Warfront.LOGGER.debug("Received details for region {}, {}", payload.identity().regionX(), payload.identity().regionZ());
                screen.selectRegion(payload);
            }
        });
    }

    public static void handleActiveMissionHud(ActiveMissionHudPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> ActiveMissionHudOverlay.updateHud(payload));
    }

    public static void handleSyncQuickRespawn(SyncQuickRespawnPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> QuickRespawnClientState.setAvailable(payload.available()));
    }

    public static void handleSyncBeaconSignals(SyncBeaconSignalsPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> BeaconSignalClientRenderer.updateActiveBeacons(payload.beacons()));
    }

    public static void handleSyncFactionData(SyncFactionDataPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> FactionClientState.get().updateFromPayload(payload));
    }

    public static void handleFactionActionFeedback(FactionActionFeedbackPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> FactionClientState.get().setFeedback(payload.success(), payload.message()));
    }
}
