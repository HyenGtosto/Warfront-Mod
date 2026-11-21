package com.warfront.network;

import com.warfront.Warfront;
import com.warfront.faction.PlayerFaction;
import com.warfront.faction.PlayerFactionData;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * Client-to-server request to manually collapse an AI region after its domino quota
 * and mandatory base missions have been fulfilled.
 */
public record CollapseRegionPayload(int regionX, int regionZ) implements CustomPacketPayload {

    public static final Type<CollapseRegionPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "collapse_region"));

    public static final StreamCodec<RegistryFriendlyByteBuf, CollapseRegionPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, CollapseRegionPayload::regionX,
            ByteBufCodecs.VAR_INT, CollapseRegionPayload::regionZ,
            CollapseRegionPayload::new);

    public static void handle(CollapseRegionPayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) {
            return;
        }
        ServerLevel level = player.serverLevel();
        if (level.dimension() != Level.OVERWORLD) {
            return;
        }
        PlayerFaction playerFaction = PlayerFactionData.get(level).getFactionByPlayer(player.getUUID());
        if (playerFaction == null) {
            return;
        }
        RegionData regions = RegionData.get(level);
        RegionData.SiegeCampaign siege = regions.getSiege(payload.regionX(), payload.regionZ());
        if (siege == null || siege.attacker() != Faction.HUMANITY || siege.isFieldBattle()) {
            return;
        }
        if (siege.attackerPlayerFactionId() != null && !siege.attackerPlayerFactionId().equals(playerFaction.getId())) {
            return;
        }
        if (!regions.canCollapseRegion(payload.regionX(), payload.regionZ())) {
            return;
        }

        regions.collapseRegionForHumanity(level, payload.regionX(), payload.regionZ(), playerFaction.getId(), false);
    }

    @Override
    public Type<CollapseRegionPayload> type() {
        return TYPE;
    }
}
