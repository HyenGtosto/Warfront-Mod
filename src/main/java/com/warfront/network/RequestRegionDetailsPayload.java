package com.warfront.network;

import com.warfront.Warfront;
import com.warfront.map.MapViewType;
import com.warfront.region.RegionData;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record RequestRegionDetailsPayload(int regionX, int regionZ, int subX, int subZ, MapViewType viewType) implements CustomPacketPayload {
    public RequestRegionDetailsPayload(int regionX, int regionZ, int subX, int subZ) {
        this(regionX, regionZ, subX, subZ, MapViewType.COMMAND);
    }

    public boolean isCommandTerminalMap() {
        return viewType == MapViewType.COMMAND;
    }

    public boolean isDebugMap() {
        return viewType == MapViewType.DEBUG;
    }

    public static final Type<RequestRegionDetailsPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "request_region_details"));

    public static final StreamCodec<RegistryFriendlyByteBuf, RequestRegionDetailsPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RequestRegionDetailsPayload::regionX,
            ByteBufCodecs.VAR_INT, RequestRegionDetailsPayload::regionZ,
            ByteBufCodecs.VAR_INT, RequestRegionDetailsPayload::subX,
            ByteBufCodecs.VAR_INT, RequestRegionDetailsPayload::subZ,
            ByteBufCodecs.VAR_INT, p -> p.viewType().id(),
            (rx, rz, sx, sz, id) -> new RequestRegionDetailsPayload(rx, rz, sx, sz, MapViewType.byId(id)));

    public static void handle(RequestRegionDetailsPayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) {
            return;
        }
        if (player.serverLevel().dimension() != net.minecraft.world.level.Level.OVERWORLD) {
            return;
        }
        MapViewType viewType = payload.viewType();
        if (viewType.isDebug() && !RequestRegionMapPayload.canUseDebugMap(player)) {
            Warfront.LOGGER.warn("Rejected unauthorized DEBUG region detail request from {}", player.getName().getString());
            return;
        }
        if (payload.subX() < 0 || payload.subX() > 1 || payload.subZ() < 0 || payload.subZ() > 1) {
            return;
        }

        if (!viewType.isDebug() && !isInsideMapSnapshot(player, payload.regionX(), payload.regionZ(), viewType.chunkDiameter())) {
            Warfront.LOGGER.warn("Rejected region detail request outside the map snapshot: {}, {}", payload.regionX(), payload.regionZ());
            return;
        }

        PacketDistributor.sendToPlayer(player,
                RegionDetailsFactory.build(player, payload.regionX(), payload.regionZ(), payload.subX(), payload.subZ(), viewType));
    }

    private static boolean isInsideMapSnapshot(ServerPlayer player, int regionX, int regionZ, int diameter) {
        int chunksPerRegion = RegionData.REGION_SIZE_BLOCKS / 16;
        int mapOriginX = player.chunkPosition().x - diameter / 2;
        int mapOriginZ = player.chunkPosition().z - diameter / 2;
        int regionStartX = regionX * chunksPerRegion;
        int regionStartZ = regionZ * chunksPerRegion;
        return regionStartX < mapOriginX + diameter
                && regionStartX + chunksPerRegion > mapOriginX
                && regionStartZ < mapOriginZ + diameter
                && regionStartZ + chunksPerRegion > mapOriginZ;
    }

    @Override
    public Type<RequestRegionDetailsPayload> type() {
        return TYPE;
    }
}
