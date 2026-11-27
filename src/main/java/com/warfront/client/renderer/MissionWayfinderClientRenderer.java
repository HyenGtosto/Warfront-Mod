package com.warfront.client.renderer;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.warfront.client.hud.ActiveMissionHudOverlay;
import com.warfront.item.MapTerminalItem;
import com.warfront.item.TestingMapTerminalItem;
import com.warfront.network.ActiveMissionHudPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BeaconRenderer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;

/**
 * Renders in-world mission wayfinding indicators while the player holds a Map Terminal:
 * translucent perimeter walls along the active mission subregion (64x64 or 128x128 Field Battle)
 * and a vertical center direction beam when the player is outside the mission bounds.
 */
public final class MissionWayfinderClientRenderer {

    private static final int ATTACK_COLOR = 0xFF00DD88;
    private static final int DEFENSE_COLOR = 0xFFFF5533;
    private static final float WALL_MID_ALPHA = 0.18F;
    private static final float CORNER_MID_ALPHA = 0.45F;
    private static final float CORNER_HALF_WIDTH = 0.25F;

    private MissionWayfinderClientRenderer() {
    }

    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        Level level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null || level.dimension() != Level.OVERWORLD) {
            return;
        }

        if (!isHoldingMapTerminal(player)) {
            return;
        }

        ActiveMissionHudPayload payload = ActiveMissionHudOverlay.getCurrentPayload();
        if (!payload.hasActiveMission()) {
            return;
        }

        boolean fullRegion = payload.isFieldBattle() || payload.subX() < 0 || payload.subZ() < 0;
        double size = fullRegion ? 128.0D : 64.0D;
        double minX = payload.regionX() * 128.0D + (fullRegion ? 0.0D : payload.subX() * 64.0D);
        double minZ = payload.regionZ() * 128.0D + (fullRegion ? 0.0D : payload.subZ() * 64.0D);
        double maxX = minX + size;
        double maxZ = minZ + size;

        int colorRgb = payload.isDefense() ? DEFENSE_COLOR : ATTACK_COLOR;
        Vec3 camPos = event.getCamera().getPosition();
        PoseStack poseStack = event.getPoseStack();

        boolean playerInsideMission = player.getX() >= minX && player.getX() < maxX
                && player.getZ() >= minZ && player.getZ() < maxZ;

        if (!playerInsideMission) {
            renderCenterBeam(mc, level, player, event, poseStack, camPos, minX, maxX, minZ, maxZ, colorRgb);
        }

        renderPerimeterWalls(level, player, poseStack, camPos, minX, maxX, minZ, maxZ, colorRgb);
    }

    private static boolean isHoldingMapTerminal(LocalPlayer player) {
        return isMapTerminalStack(player.getMainHandItem()) || isMapTerminalStack(player.getOffhandItem());
    }

    private static boolean isMapTerminalStack(ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        Item item = stack.getItem();
        return item instanceof MapTerminalItem || item instanceof TestingMapTerminalItem;
    }

    private static void renderCenterBeam(Minecraft mc, Level level, LocalPlayer player,
                                         RenderLevelStageEvent event, PoseStack poseStack, Vec3 camPos,
                                         double minX, double maxX, double minZ, double maxZ, int colorRgb) {
        double centerX = (minX + maxX) * 0.5D;
        double centerZ = (minZ + maxZ) * 0.5D;
        double bottomY = Math.max(level.getMinBuildHeight(), Math.floor(player.getY()) - 32.0D);
        int beamHeight = Math.max(128, (int) (level.getMaxBuildHeight() + 64.0D - bottomY));

        long gameTime = level.getGameTime();
        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(true);
        MultiBufferSource.BufferSource bufferSource = mc.renderBuffers().bufferSource();

        poseStack.pushPose();
        // Counteract BeaconRenderer's internal (+0.5, 0, +0.5) block-center translation
        poseStack.translate(centerX - camPos.x - 0.5D, bottomY - camPos.y, centerZ - camPos.z - 0.5D);
        BeaconRenderer.renderBeaconBeam(
                poseStack,
                bufferSource,
                BeaconRenderer.BEAM_LOCATION,
                partialTick,
                1.0F,
                gameTime,
                0,
                beamHeight,
                colorRgb,
                0.25F,
                0.35F
        );
        poseStack.popPose();
        bufferSource.endBatch();
    }

    private static void renderPerimeterWalls(Level level, LocalPlayer player, PoseStack poseStack, Vec3 camPos,
                                             double minX, double maxX, double minZ, double maxZ, int colorRgb) {
        float yBottom = (float) Math.max(level.getMinBuildHeight(), player.getY() - 24.0D);
        float yTop = (float) Math.min(level.getMaxBuildHeight(), player.getY() + 48.0D);
        float yMid = (float) Math.max(yBottom + 1.0F, Math.min(yTop - 1.0F, player.getY() + 2.0D));
        if (yTop <= yBottom + 2.0F) {
            return;
        }

        float r = ((colorRgb >> 16) & 0xFF) / 255.0F;
        float g = ((colorRgb >> 8) & 0xFF) / 255.0F;
        float b = (colorRgb & 0xFF) / 255.0F;

        float x0 = (float) minX;
        float x1 = (float) maxX;
        float z0 = (float) minZ;
        float z1 = (float) maxZ;

        poseStack.pushPose();
        poseStack.translate(-camPos.x, -camPos.y, -camPos.z);
        Matrix4f pose = poseStack.last().pose();

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableCull();
        RenderSystem.depthMask(false);
        RenderSystem.enableDepthTest();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);

        try {
            BufferBuilder buffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);

            // Four vertical perimeter curtains
            emitFadedWall(buffer, pose, x0, z0, x1, z0, yBottom, yMid, yTop, r, g, b, WALL_MID_ALPHA);
            emitFadedWall(buffer, pose, x1, z0, x1, z1, yBottom, yMid, yTop, r, g, b, WALL_MID_ALPHA);
            emitFadedWall(buffer, pose, x1, z1, x0, z1, yBottom, yMid, yTop, r, g, b, WALL_MID_ALPHA);
            emitFadedWall(buffer, pose, x0, z1, x0, z0, yBottom, yMid, yTop, r, g, b, WALL_MID_ALPHA);

            // Four corner highlight pillars
            emitCornerPillar(buffer, pose, x0, z0, yBottom, yMid, yTop, r, g, b);
            emitCornerPillar(buffer, pose, x1, z0, yBottom, yMid, yTop, r, g, b);
            emitCornerPillar(buffer, pose, x1, z1, yBottom, yMid, yTop, r, g, b);
            emitCornerPillar(buffer, pose, x0, z1, yBottom, yMid, yTop, r, g, b);

            MeshData mesh = buffer.build();
            if (mesh != null) {
                BufferUploader.drawWithShader(mesh);
            }
        } finally {
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();
            RenderSystem.disableBlend();
            poseStack.popPose();
        }
    }

    private static void emitCornerPillar(BufferBuilder buf, Matrix4f pose, float cx, float cz,
                                         float yBottom, float yMid, float yTop,
                                         float r, float g, float b) {
        emitFadedWall(buf, pose, cx - CORNER_HALF_WIDTH, cz, cx + CORNER_HALF_WIDTH, cz,
                yBottom, yMid, yTop, r, g, b, CORNER_MID_ALPHA);
        emitFadedWall(buf, pose, cx, cz - CORNER_HALF_WIDTH, cx, cz + CORNER_HALF_WIDTH,
                yBottom, yMid, yTop, r, g, b, CORNER_MID_ALPHA);
    }

    private static void emitFadedWall(BufferBuilder buf, Matrix4f pose,
                                      float x0, float z0, float x1, float z1,
                                      float yBottom, float yMid, float yTop,
                                      float r, float g, float b, float midAlpha) {
        // Lower band: yBottom (alpha 0) -> yMid (alpha midAlpha)
        buf.addVertex(pose, x0, yBottom, z0).setColor(r, g, b, 0.0F);
        buf.addVertex(pose, x1, yBottom, z1).setColor(r, g, b, 0.0F);
        buf.addVertex(pose, x1, yMid, z1).setColor(r, g, b, midAlpha);
        buf.addVertex(pose, x0, yMid, z0).setColor(r, g, b, midAlpha);

        // Upper band: yMid (alpha midAlpha) -> yTop (alpha 0)
        buf.addVertex(pose, x0, yMid, z0).setColor(r, g, b, midAlpha);
        buf.addVertex(pose, x1, yMid, z1).setColor(r, g, b, midAlpha);
        buf.addVertex(pose, x1, yTop, z1).setColor(r, g, b, 0.0F);
        buf.addVertex(pose, x0, yTop, z0).setColor(r, g, b, 0.0F);
    }
}
