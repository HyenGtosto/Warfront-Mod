package com.warfront.network;

import com.warfront.Warfront;
import com.warfront.map.MapViewType;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record CancelAttackPayload(int regionX, int regionZ, int subX, int subZ, MapViewType viewType) implements CustomPacketPayload {

    public CancelAttackPayload(int regionX, int regionZ, int subX, int subZ) {
        this(regionX, regionZ, subX, subZ, MapViewType.COMMAND);
    }

    public static final Type<CancelAttackPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "cancel_attack"));

    public static final StreamCodec<RegistryFriendlyByteBuf, CancelAttackPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, CancelAttackPayload::regionX,
            ByteBufCodecs.VAR_INT, CancelAttackPayload::regionZ,
            ByteBufCodecs.VAR_INT, CancelAttackPayload::subX,
            ByteBufCodecs.VAR_INT, CancelAttackPayload::subZ,
            ByteBufCodecs.VAR_INT, p -> p.viewType().id(),
            (rx, rz, sx, sz, id) -> new CancelAttackPayload(rx, rz, sx, sz, MapViewType.byId(id)));

    public static void handle(CancelAttackPayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) {
            return;
        }
        ServerLevel level = player.serverLevel();
        if (level.dimension() != net.minecraft.world.level.Level.OVERWORLD) {
            return;
        }
        int safeSubX = Math.clamp(payload.subX(), 0, 1);
        int safeSubZ = Math.clamp(payload.subZ(), 0, 1);

        com.warfront.faction.PlayerFaction playerFaction = com.warfront.faction.PlayerFactionData.get(level).getFactionByPlayer(player.getUUID());
        if (playerFaction == null) {
            player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.cancel.must_be_in_faction"));
            return;
        }

        RegionData regions = RegionData.get(level);

        RegionData.SiegeCampaign existingSiege = regions.getSiege(payload.regionX(), payload.regionZ());

        if (existingSiege != null) {
            if (existingSiege.isFieldBattle()) {
                return;
            }
            boolean isDefense = existingSiege.attacker() != Faction.HUMANITY;
            if (!isDefense) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.cancel.commitment_to_war"));
                return;
            }
            java.util.UUID defenderId = existingSiege.defenderPlayerFactionId();
            if (defenderId == null) {
                RegionData.Region target = regions.regionAt(payload.regionX(), payload.regionZ());
                if (target.owner() == Faction.HUMANITY) {
                    defenderId = target.playerFactionId();
                }
            }
            if (defenderId != null && !defenderId.equals(playerFaction.getId())) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.cancel.defense_owner_only"));
                return;
            }
            // Cancel player defense missions on server (AI siege remains active at region level)
            ActiveCampaignMissionManager.clearCampaign(level, payload.regionX(), payload.regionZ());
            regions.addLog(level, net.minecraft.network.chat.Component.translatable(
                    "log.warfront.defense_cancelled", payload.regionX(), payload.regionZ()));
            Warfront.LOGGER.info("Defense missions cancelled by player {} for Region ({}, {}).",
                    player.getName().getString(), payload.regionX(), payload.regionZ());

            RequestRegionMapPayload.notifyActiveMapTerminals(level);

            // Send updated details payload back to player
            PacketDistributor.sendToPlayer(player,
                    RegionDetailsFactory.build(player, payload.regionX(), payload.regionZ(), safeSubX, safeSubZ, payload.viewType()));
        }
    }

    @Override
    public Type<CancelAttackPayload> type() {
        return TYPE;
    }
}
