package com.warfront.network;

import com.warfront.Warfront;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * S2C notification telling the client whether "Quick Nearby Respawn" is unlocked for the current death screen.
 */
public record SyncQuickRespawnPayload(boolean available) implements CustomPacketPayload {

    public static final Type<SyncQuickRespawnPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "sync_quick_respawn"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncQuickRespawnPayload> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.BOOL,
                    SyncQuickRespawnPayload::available,
                    SyncQuickRespawnPayload::new
            );

    @Override
    public Type<SyncQuickRespawnPayload> type() {
        return TYPE;
    }
}
