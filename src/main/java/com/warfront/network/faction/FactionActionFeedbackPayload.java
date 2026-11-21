package com.warfront.network.faction;

import com.warfront.Warfront;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record FactionActionFeedbackPayload(boolean success, Component message) implements CustomPacketPayload {

    public static final Type<FactionActionFeedbackPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "faction_action_feedback"));

    public static final StreamCodec<RegistryFriendlyByteBuf, FactionActionFeedbackPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.BOOL, FactionActionFeedbackPayload::success,
            ComponentSerialization.TRUSTED_STREAM_CODEC, FactionActionFeedbackPayload::message,
            FactionActionFeedbackPayload::new
    );

    @Override
    public Type<FactionActionFeedbackPayload> type() {
        return TYPE;
    }
}
