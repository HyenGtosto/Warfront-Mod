package com.warfront.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.warfront.mission.site.BeaconMorseSignalHelper;
import com.warfront.network.SyncBeaconSignalsPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BeaconRenderer;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Renders sideways cardinal SOS Morse code searchlight beams using Minecraft's native
 * {@link BeaconRenderer#renderBeaconBeam} rotated 90 degrees horizontally from the floodlight lens.
 */
public final class BeaconSignalClientRenderer {

    private static final double BEAM_MAX_LENGTH = 160.0D;
    private static final double GLASS_EXIT_OFFSET = 1.50D;
    private static final int BEAM_WHITE_COLOR = 0xFFFFFFFF;

    private static final List<SyncBeaconSignalsPayload.BeaconEntry> ACTIVE_BEACONS = new CopyOnWriteArrayList<>();

    private BeaconSignalClientRenderer() {}

    public static void updateActiveBeacons(List<SyncBeaconSignalsPayload.BeaconEntry> entries) {
        ACTIVE_BEACONS.clear();
        if (entries != null && !entries.isEmpty()) {
            ACTIVE_BEACONS.addAll(entries);
        }
    }

    public static void clear() {
        ACTIVE_BEACONS.clear();
    }

    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS || ACTIVE_BEACONS.isEmpty()) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        Level level = mc.level;
        if (level == null || mc.player == null) {
            return;
        }

        long gameTime = level.getGameTime();
        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(true);
        Vec3 camPos = event.getCamera().getPosition();
        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource.BufferSource bufferSource = mc.renderBuffers().bufferSource();
        boolean renderedAny = false;

        for (SyncBeaconSignalsPayload.BeaconEntry entry : ACTIVE_BEACONS) {
            BeaconMorseSignalHelper.SignalState state = BeaconMorseSignalHelper.evaluate(gameTime - entry.startGameTime());
            if (!state.beamOn()) {
                continue;
            }

            double centerX = entry.centerPos().getX() + 0.5D;
            double centerY = entry.centerPos().getY() + 1.0D;
            double centerZ = entry.centerPos().getZ() + 0.5D;
            if (camPos.distanceToSqr(centerX, centerY, centerZ) > 256.0D * 256.0D) {
                continue;
            }

            Direction dir = state.direction();
            double dx = dir.getStepX();
            double dz = dir.getStepZ();

            Vec3 start = new Vec3(centerX + dx * GLASS_EXIT_OFFSET, centerY, centerZ + dz * GLASS_EXIT_OFFSET);
            Vec3 maxEnd = new Vec3(centerX + dx * BEAM_MAX_LENGTH, centerY, centerZ + dz * BEAM_MAX_LENGTH);

            BlockHitResult hit = level.clip(new ClipContext(start, maxEnd, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, mc.player));
            Vec3 end = (hit.getType() != HitResult.Type.MISS) ? hit.getLocation() : maxEnd;
            int beamLength = (int) Math.ceil(start.distanceTo(end));
            if (beamLength < 1) {
                continue;
            }

            poseStack.pushPose();
            poseStack.translate(start.x - camPos.x, start.y - camPos.y, start.z - camPos.z);

            switch (dir) {
                case NORTH -> poseStack.mulPose(Axis.XN.rotationDegrees(90.0F));
                case SOUTH -> poseStack.mulPose(Axis.XP.rotationDegrees(90.0F));
                case EAST -> poseStack.mulPose(Axis.ZN.rotationDegrees(90.0F));
                case WEST -> poseStack.mulPose(Axis.ZP.rotationDegrees(90.0F));
                default -> {}
            }

            // Counteract BeaconRenderer's internal (+0.5, 0, +0.5) block-center translation
            poseStack.translate(-0.5D, 0.0D, -0.5D);

            BeaconRenderer.renderBeaconBeam(
                    poseStack,
                    bufferSource,
                    BeaconRenderer.BEAM_LOCATION,
                    partialTick,
                    1.0F,
                    gameTime,
                    0,
                    beamLength,
                    BEAM_WHITE_COLOR,
                    0.2F,
                    0.25F
            );

            poseStack.popPose();
            renderedAny = true;
        }

        if (renderedAny) {
            bufferSource.endBatch();
        }
    }
}
