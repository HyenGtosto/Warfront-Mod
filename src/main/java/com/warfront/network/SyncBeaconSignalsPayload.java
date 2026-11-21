package com.warfront.network;

import com.warfront.Warfront;
import com.warfront.client.renderer.BeaconSignalClientRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.List;

/**
 * Syncs nearby active Summit Signal Beacon positions and schedule start ticks
 * so clients render synchronized sideways rotating SOS Morse beams.
 */
public record SyncBeaconSignalsPayload(List<BeaconEntry> beacons) implements CustomPacketPayload {

    public record BeaconEntry(BlockPos centerPos, long startGameTime) {
        public static final StreamCodec<RegistryFriendlyByteBuf, BeaconEntry> STREAM_CODEC = StreamCodec.composite(
                BlockPos.STREAM_CODEC, BeaconEntry::centerPos,
                ByteBufCodecs.VAR_LONG, BeaconEntry::startGameTime,
                BeaconEntry::new
        );
    }

    public static final Type<SyncBeaconSignalsPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "sync_beacon_signals"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncBeaconSignalsPayload> STREAM_CODEC = StreamCodec.composite(
            BeaconEntry.STREAM_CODEC.apply(ByteBufCodecs.list()), SyncBeaconSignalsPayload::beacons,
            SyncBeaconSignalsPayload::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(SyncBeaconSignalsPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> BeaconSignalClientRenderer.updateActiveBeacons(payload.beacons()));
    }
}
