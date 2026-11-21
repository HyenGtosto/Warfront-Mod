package com.warfront.network;

import com.warfront.mission.ActiveSubRegionProgress;

import com.warfront.Warfront;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server-to-client payload synchronizing active subregion mission status and progress
 * to the player's HUD overlay.
 */
public record ActiveMissionHudPayload(
        boolean hasActiveMission,
        int regionX,
        int regionZ,
        int subX,
        int subZ,
        Component missionName,
        Component objectiveDescription,
        int currentProgress,
        int targetProgress,
        Component progressDisplay,
        long remainingTicks,
        int factionId,
        boolean isDefense,
        boolean isFieldBattle,
        float attackerProgress,
        float defenderProgress,
        String attackerFactionName,
        String defenderFactionName,
        int attackerCount,
        int defenderCount,
        boolean hasSecondaryObjective,
        int secondaryCurrentProgress,
        int secondaryTargetProgress,
        Component secondaryProgressDisplay
) implements CustomPacketPayload {

    public static ActiveMissionHudPayload fromProgress(
            com.warfront.mission.ActiveSubRegionProgress progress,
            long remainingTicks,
            boolean isDefense
    ) {
        return new ActiveMissionHudPayload(
                !progress.isCompleted(),
                progress.regionX(),
                progress.regionZ(),
                progress.subX(),
                progress.subZ(),
                progress.localizedName(),
                progress.localizedDescription(),
                progress.currentProgress(),
                progress.targetProgress(),
                progress.formatProgressDisplay(),
                remainingTicks,
                progress.targetFaction().id(),
                isDefense,
                false,
                0.0F,
                0.0F,
                "",
                "",
                0,
                0,
                progress.hasSecondaryObjective(),
                progress.secondaryCurrentProgress(),
                progress.secondaryTargetProgress(),
                progress.formatSecondaryProgressDisplay()
        );
    }

    public static final Type<ActiveMissionHudPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "active_mission_hud"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ActiveMissionHudPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public ActiveMissionHudPayload decode(RegistryFriendlyByteBuf buf) {
            boolean hasActiveMission = ByteBufCodecs.BOOL.decode(buf);
            int rx = ByteBufCodecs.VAR_INT.decode(buf);
            int rz = ByteBufCodecs.VAR_INT.decode(buf);
            int sx = ByteBufCodecs.VAR_INT.decode(buf);
            int sz = ByteBufCodecs.VAR_INT.decode(buf);
            Component mName = ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf);
            Component objDesc = ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf);
            int curProg = ByteBufCodecs.VAR_INT.decode(buf);
            int tgtProg = ByteBufCodecs.VAR_INT.decode(buf);
            Component progDisp = ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf);
            long remTicks = ByteBufCodecs.VAR_LONG.decode(buf);
            int fId = ByteBufCodecs.VAR_INT.decode(buf);
            boolean isDef = ByteBufCodecs.BOOL.decode(buf);
            boolean isField = ByteBufCodecs.BOOL.decode(buf);
            float attProg = ByteBufCodecs.FLOAT.decode(buf);
            float defProg = ByteBufCodecs.FLOAT.decode(buf);
            String attName = ByteBufCodecs.STRING_UTF8.decode(buf);
            String defName = ByteBufCodecs.STRING_UTF8.decode(buf);
            int attCount = ByteBufCodecs.VAR_INT.decode(buf);
            int defCount = ByteBufCodecs.VAR_INT.decode(buf);
            boolean hasSec = ByteBufCodecs.BOOL.decode(buf);
            int secCur = ByteBufCodecs.VAR_INT.decode(buf);
            int secTgt = ByteBufCodecs.VAR_INT.decode(buf);
            Component secDisp = ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf);

            return new ActiveMissionHudPayload(
                    hasActiveMission, rx, rz, sx, sz,
                    mName, objDesc, curProg, tgtProg, progDisp, remTicks, fId, isDef,
                    isField, attProg, defProg, attName, defName, attCount, defCount,
                    hasSec, secCur, secTgt, secDisp
            );
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buf, ActiveMissionHudPayload payload) {
            ByteBufCodecs.BOOL.encode(buf, payload.hasActiveMission());
            ByteBufCodecs.VAR_INT.encode(buf, payload.regionX());
            ByteBufCodecs.VAR_INT.encode(buf, payload.regionZ());
            ByteBufCodecs.VAR_INT.encode(buf, payload.subX());
            ByteBufCodecs.VAR_INT.encode(buf, payload.subZ());
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, payload.missionName() != null ? payload.missionName() : Component.empty());
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, payload.objectiveDescription() != null ? payload.objectiveDescription() : Component.empty());
            ByteBufCodecs.VAR_INT.encode(buf, payload.currentProgress());
            ByteBufCodecs.VAR_INT.encode(buf, payload.targetProgress());
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, payload.progressDisplay() != null ? payload.progressDisplay() : Component.empty());
            ByteBufCodecs.VAR_LONG.encode(buf, payload.remainingTicks());
            ByteBufCodecs.VAR_INT.encode(buf, payload.factionId());
            ByteBufCodecs.BOOL.encode(buf, payload.isDefense());
            ByteBufCodecs.BOOL.encode(buf, payload.isFieldBattle());
            ByteBufCodecs.FLOAT.encode(buf, payload.attackerProgress());
            ByteBufCodecs.FLOAT.encode(buf, payload.defenderProgress());
            ByteBufCodecs.STRING_UTF8.encode(buf, payload.attackerFactionName() != null ? payload.attackerFactionName() : "");
            ByteBufCodecs.STRING_UTF8.encode(buf, payload.defenderFactionName() != null ? payload.defenderFactionName() : "");
            ByteBufCodecs.VAR_INT.encode(buf, payload.attackerCount());
            ByteBufCodecs.VAR_INT.encode(buf, payload.defenderCount());
            ByteBufCodecs.BOOL.encode(buf, payload.hasSecondaryObjective());
            ByteBufCodecs.VAR_INT.encode(buf, payload.secondaryCurrentProgress());
            ByteBufCodecs.VAR_INT.encode(buf, payload.secondaryTargetProgress());
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, payload.secondaryProgressDisplay() != null ? payload.secondaryProgressDisplay() : Component.empty());
        }
    };

    /**
     * Factory for an empty inactive HUD payload.
     */
    public static ActiveMissionHudPayload empty() {
        return new ActiveMissionHudPayload(
                false, 0, 0, 0, 0, Component.empty(), Component.empty(), 0, 0, Component.empty(),
                0L, 0, false, false, 0.0F, 0.0F, "", "", 0, 0,
                false, 0, 0, Component.empty()
        );
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
