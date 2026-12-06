package com.warfront.network;

import com.warfront.Warfront;
import com.warfront.mission.QuickRespawnManager;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * C2S request fired when the player clicks "Quick Nearby Respawn" on the DeathScreen.
 */
public record RequestQuickRespawnPayload() implements CustomPacketPayload {

    public static final Type<RequestQuickRespawnPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "request_quick_respawn"));

    public static final StreamCodec<RegistryFriendlyByteBuf, RequestQuickRespawnPayload> STREAM_CODEC =
            new StreamCodec<>() {
                @Override
                public RequestQuickRespawnPayload decode(RegistryFriendlyByteBuf buf) {
                    return new RequestQuickRespawnPayload();
                }

                @Override
                public void encode(RegistryFriendlyByteBuf buf, RequestQuickRespawnPayload payload) {
                }
            };

    public static void handle(RequestQuickRespawnPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                QuickRespawnManager.markPendingQuickRespawn(player);
            }
        });
    }

    @Override
    public Type<RequestQuickRespawnPayload> type() {
        return TYPE;
    }
}
