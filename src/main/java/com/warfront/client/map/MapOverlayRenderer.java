package com.warfront.client.map;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.warfront.mission.MissionType;
import com.warfront.mission.SubRegionMission;
import com.warfront.network.RegionMapPayload;
import com.warfront.region.BaseTier;
import com.warfront.region.Faction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.maps.MapDecoration;
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes;
import org.joml.Matrix4f;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Renders map overlays: frontline borders, siege arrows, base/army markers,
 * war status icons, selection highlights, mission icons, and player marker.
 */
public final class MapOverlayRenderer {
    private static ResourceLocation nobaseLoc;
    private static ResourceLocation base1Loc;
    private static ResourceLocation base2Loc;
    private static ResourceLocation base3Loc;
    private static ResourceLocation pillagerArmyLoc;
    private static ResourceLocation zombieNobaseLoc;
    private static ResourceLocation zombieBase1Loc;
    private static ResourceLocation zombieBase2Loc;
    private static ResourceLocation zombieBase3Loc;
    private static ResourceLocation zombieArmyLoc;
    private static ResourceLocation missionLogoLoc;
    private static ResourceLocation warAttackLoc;
    private static ResourceLocation warDefenseLoc;

    private static final Map<MissionType, ResourceLocation> MISSION_TYPE_TEXTURES = new EnumMap<>(MissionType.class);
    private static final MapDecoration PLAYER_MAP_DECORATION =
            new MapDecoration(MapDecorationTypes.PLAYER, (byte) 0, (byte) 0, (byte) 0, Optional.empty());
    private static final float PLAYER_MARKER_SCALE = 1.5F;

    public void renderOverlays(
            GuiGraphics graphics,
            MapViewport viewport,
            RegionMapState state,
            RegionMapCamera camera,
            int mouseX, int mouseY
    ) {
        renderFrontlineBorders(graphics, viewport, state, camera);
        renderSiegeArrows(graphics, viewport, state, camera);
        renderRegionMarkers(graphics, viewport, state, camera);
        renderWarStatusIcons(graphics, viewport, state, camera);
        renderHoveredRegion(graphics, viewport, camera, mouseX, mouseY);
        renderSelectedRegionHighlight(graphics, viewport, state, camera);
        renderSelectedSubRegionFilter(graphics, viewport, state, camera);
        renderMissionIcons(graphics, viewport, state, camera);
        renderPlayerMarker(graphics, viewport, state, camera);
    }

    private static ResourceLocation getBaseTexture(Faction owner, BaseTier baseTier, boolean hasArmy) {
        if (owner == null || !owner.isAI()) {
            return null;
        }
        ensureBaseTexturesLoaded();
        boolean isZombie = (owner == Faction.UNDEAD_HORDE);
        if (hasArmy && baseTier == BaseTier.BASE_TIER_0) {
            return isZombie ? zombieArmyLoc : pillagerArmyLoc;
        }
        if (isZombie) {
            return switch (baseTier) {
                case BASE_TIER_1 -> zombieBase1Loc;
                case BASE_TIER_2 -> zombieBase2Loc;
                case BASE_TIER_3 -> zombieBase3Loc;
                default -> zombieNobaseLoc;
            };
        }
        return switch (baseTier) {
            case BASE_TIER_1 -> base1Loc;
            case BASE_TIER_2 -> base2Loc;
            case BASE_TIER_3 -> base3Loc;
            default -> nobaseLoc;
        };
    }

    public static void clearTextureCache() {
        MISSION_TYPE_TEXTURES.clear();
        nobaseLoc = null;
    }

    private static void ensureBaseTexturesLoaded() {
        if (nobaseLoc != null) return;
        nobaseLoc = loadTexture("pillager_nobase");
        base1Loc = loadTexture("pillager_base1");
        base2Loc = loadTexture("pillager_base2");
        base3Loc = loadTexture("pillager_base3");
        pillagerArmyLoc = loadTexture("pillager_army");
        zombieNobaseLoc = loadTexture("zombie_nobase");
        zombieBase1Loc = loadTexture("zombie_base1");
        zombieBase2Loc = loadTexture("zombie_base2");
        zombieBase3Loc = loadTexture("zombie_base3");
        zombieArmyLoc = loadTexture("zombie_army");
        missionLogoLoc = loadTexture("mission_kill_count");
        warAttackLoc = loadTexture("war_attack");
        warDefenseLoc = loadTexture("war_defense");
        MISSION_TYPE_TEXTURES.put(MissionType.WARHORN_TOWER, loadTexture("mission_warhorn_tower"));
    }

    private static ResourceLocation loadTexture(String name) {
        return ResourceLocation.fromNamespaceAndPath("warfront", "textures/gui/map/" + name + ".png");
    }

    private static ResourceLocation getMissionTexture(MissionType type) {
        ensureBaseTexturesLoaded();
        if (type == null) return missionLogoLoc;
        return MISSION_TYPE_TEXTURES.computeIfAbsent(type, t -> {
            ResourceLocation candidate = loadTexture("mission_" + t.name().toLowerCase(Locale.ROOT));
            if (Minecraft.getInstance().getResourceManager().getResource(candidate).isPresent()) {
                return candidate;
            }
            return switch (t.defaultObjectiveType()) {
                case ELIMINATE_TARGETS, ELIMINATE_LEADER -> loadTexture("mission_kill_count");
                default -> loadTexture("mission_strongpoint_assault");
            };
        });
    }

    private void renderFrontlineBorders(GuiGraphics graphics, MapViewport viewport, RegionMapState state, RegionMapCamera camera) {
        Set<Long> warRegions = new HashSet<>();
        for (RegionMapPayload.ActiveWarData war : state.getActiveWars()) {
            warRegions.add(ChunkPos.asLong(war.regionX(), war.regionZ()));
        }
        if (state.getSelectedRegion() != null && state.getSelectedRegion().underSiege()) {
            warRegions.add(ChunkPos.asLong(state.getSelectedRegion().regionX(), state.getSelectedRegion().regionZ()));
        }

        if (warRegions.isEmpty()) return;

        long timeMs = System.currentTimeMillis();
        float pulse = (float) (Math.sin(timeMs / 200.0D) * 0.5D + 0.5D);
        int alpha = (int) (120 + pulse * 135);
        int borderColor = (alpha << 24) | 0xFF2222;
        int glowColor = ((alpha / 3) << 24) | 0xFF3333;

        for (long regKey : warRegions) {
            int rx = ChunkPos.getX(regKey);
            int rz = ChunkPos.getZ(regKey);

            int minCX = rx * 8;
            int minCZ = rz * 8;

            int x0 = (int) Math.round(viewport.mapLeft() + (minCX - camera.leftChunk(viewport)) * camera.getChunkTileSize());
            int y0 = (int) Math.round(viewport.mapTop() + (minCZ - camera.topChunk(viewport)) * camera.getChunkTileSize());
            int x1 = (int) Math.round(viewport.mapLeft() + (minCX + 8 - camera.leftChunk(viewport)) * camera.getChunkTileSize());
            int y1 = (int) Math.round(viewport.mapTop() + (minCZ + 8 - camera.topChunk(viewport)) * camera.getChunkTileSize());

            // 1. Strict frustum culling FIRST before any lookups
            if (x1 < viewport.mapLeft() || x0 > viewport.mapLeft() + viewport.mapSize()
                    || y1 < viewport.mapTop() || y0 > viewport.mapTop() + viewport.mapSize()) {
                continue;
            }

            // 2. Fast O(1) fog-of-war check
            if (!state.isRegionVisible(rx, rz)) {
                continue;
            }

            // 1px subtle glow
            graphics.fill(x0 - 1, y0 - 1, x1 + 1, y0, glowColor);
            graphics.fill(x0 - 1, y1, x1 + 1, y1 + 1, glowColor);
            graphics.fill(x0 - 1, y0, x0, y1, glowColor);
            graphics.fill(x1, y0, x1 + 1, y1, glowColor);

            // 2px pulsating combat border
            graphics.fill(x0, y0, x1, y0 + 2, borderColor);
            graphics.fill(x0, y1 - 2, x1, y1, borderColor);
            graphics.fill(x0, y0, x0 + 2, y1, borderColor);
            graphics.fill(x1 - 2, y0, x1, y1, borderColor);
        }
    }

    private void renderWarStatusIcons(GuiGraphics graphics, MapViewport viewport, RegionMapState state, RegionMapCamera camera) {
        ensureBaseTexturesLoaded();
        if (warAttackLoc == null || warDefenseLoc == null) return;

        Set<Long> warRegions = new HashSet<>();
        for (RegionMapPayload.ActiveWarData war : state.getActiveWars()) {
            warRegions.add(ChunkPos.asLong(war.regionX(), war.regionZ()));
        }
        if (state.getSelectedRegion() != null && state.getSelectedRegion().underSiege()) {
            warRegions.add(ChunkPos.asLong(state.getSelectedRegion().regionX(), state.getSelectedRegion().regionZ()));
        }

        if (warRegions.isEmpty()) return;

        SelectedRegion sel = state.getSelectedRegion();

        for (long regKey : warRegions) {
            int rx = ChunkPos.getX(regKey);
            int rz = ChunkPos.getZ(regKey);

            double centerCX = rx * 8 + 4.0D;
            double centerCZ = rz * 8 + 4.0D;
            double iconChunks = 7.0D;
            double startCX = centerCX - (iconChunks / 2.0D);
            double startCZ = centerCZ - (iconChunks / 2.0D);

            int drawX = (int) Math.round(viewport.mapLeft() + (startCX - camera.leftChunk(viewport)) * camera.getChunkTileSize());
            int drawY = (int) Math.round(viewport.mapTop() + (startCZ - camera.topChunk(viewport)) * camera.getChunkTileSize());
            int drawW = (int) Math.round(iconChunks * camera.getChunkTileSize());
            int drawH = (int) Math.round(iconChunks * camera.getChunkTileSize());

            // 1. Strict frustum culling FIRST
            if (drawX + drawW < viewport.mapLeft() || drawX > viewport.mapLeft() + viewport.mapSize()
                    || drawY + drawH < viewport.mapTop() || drawY > viewport.mapTop() + viewport.mapSize()) {
                continue;
            }

            // 2. Fast O(1) fog-of-war check
            if (!state.isRegionVisible(rx, rz)) {
                continue;
            }

            // Disappear when inspecting and selecting missions on this region; appear when no longer selected
            boolean isSelected = (sel != null && sel.regionX() == rx && sel.regionZ() == rz);
            if (isSelected) {
                boolean isDefense = sel.underSiege() && sel.attacker() != Faction.HUMANITY && sel.attacker() != Faction.UNCLAIMED
                        && (sel.owner() == Faction.HUMANITY || sel.owner() == Faction.UNCLAIMED);
                boolean isActivated = isDefense || state.isRegionLocallyStaged(rx, rz) || sel.underSiege();
                if (isActivated) {
                    continue;
                }
            }

            RegionMapPayload.ActiveWarData activeWar = state.getActiveWar(rx, rz);
            boolean isDefense = false;
            if (activeWar != null) {
                isDefense = activeWar.isDefense();
            } else if (isSelected) {
                isDefense = sel.underSiege() && sel.attacker() != Faction.HUMANITY && sel.attacker() != Faction.UNCLAIMED
                        && (sel.owner() == Faction.HUMANITY || sel.owner() == Faction.UNCLAIMED);
            }

            ResourceLocation texture = isDefense ? warDefenseLoc : warAttackLoc;
            graphics.blit(texture, drawX, drawY, drawW, drawH, 0.0F, 0.0F, 1, 1, 1, 1);
        }
    }

    private void renderRegionMarkers(GuiGraphics graphics, MapViewport viewport, RegionMapState state, RegionMapCamera camera) {
        double tileSize = camera.getChunkTileSize();
        double visibleChunks = viewport.mapSize() / tileSize;
        double leftChunk = camera.leftChunk(viewport);
        double topChunk = camera.topChunk(viewport);

        int minRX = (int) Math.floor(leftChunk / 8.0D);
        int maxRX = (int) Math.ceil((leftChunk + visibleChunks) / 8.0D);
        int minRZ = (int) Math.floor(topChunk / 8.0D);
        int maxRZ = (int) Math.ceil((topChunk + visibleChunks) / 8.0D);

        for (int rx = minRX; rx <= maxRX; rx++) {
            for (int rz = minRZ; rz <= maxRZ; rz++) {
                if (!state.isRegionVisible(rx, rz)) {
                    continue;
                }
                BaseTier baseTier = state.getRegionBaseTier(rx, rz);
                if (baseTier != null) {
                    Faction owner = state.getRegionOwner(rx, rz);
                    if (owner != null && owner.isAI()) {
                        boolean hasArmy = state.hasRegionArmy(rx, rz);
                        renderBaseIcon(graphics, viewport, camera, rx, rz, owner, baseTier, hasArmy);
                    }
                }
            }
        }
    }

    private void renderBaseIcon(GuiGraphics graphics, MapViewport viewport, RegionMapCamera camera, int regionX, int regionZ, Faction owner, BaseTier baseTier, boolean hasArmy) {
        ResourceLocation texture = getBaseTexture(owner, baseTier, hasArmy);
        if (texture == null) {
            return;
        }
        double chunkSize;
        int minPixels;
        int maxPixels;

        if (hasArmy && baseTier == BaseTier.BASE_TIER_0) {
            chunkSize = 4.0D; // Army emblem fills 50% of region width
            minPixels = 9;
            maxPixels = 54;
        } else {
            switch (baseTier) {
                case BASE_TIER_1 -> {
                    chunkSize = 3.6D; // ~45% of region width
                    minPixels = 8;
                    maxPixels = 48;
                }
                case BASE_TIER_2 -> {
                    chunkSize = 4.4D; // ~55% of region width
                    minPixels = 10;
                    maxPixels = 58;
                }
                case BASE_TIER_3 -> {
                    chunkSize = 5.2D; // ~65% of region width
                    minPixels = 12;
                    maxPixels = 68;
                }
                default -> {
                    chunkSize = 2.8D; // Wilderness banner (~35% region width)
                    minPixels = 7;
                    maxPixels = 40;
                }
            }
        }

        double centerCX = regionX * 8 + 4.0D;
        double centerCZ = regionZ * 8 + 4.0D;

        double centerScreenX = viewport.mapLeft() + (centerCX - camera.leftChunk(viewport)) * camera.getChunkTileSize();
        double centerScreenY = viewport.mapTop() + (centerCZ - camera.topChunk(viewport)) * camera.getChunkTileSize();

        double regionPixels = 8.0D * camera.getChunkTileSize();
        int baseDrawW = (int) Math.round(chunkSize * camera.getChunkTileSize());
        int clampedW = Math.clamp(baseDrawW, minPixels, maxPixels);
        int drawW = (int) Math.round(Math.min(clampedW, Math.max(minPixels, regionPixels * 0.85D)));
        int drawH = drawW;

        int drawX = (int) Math.round(centerScreenX - (drawW / 2.0D));
        int drawY = (int) Math.round(centerScreenY - (drawH / 2.0D));

        if (drawX + drawW < viewport.mapLeft() || drawX > viewport.mapLeft() + viewport.mapSize()
                || drawY + drawH < viewport.mapTop() || drawY > viewport.mapTop() + viewport.mapSize()) {
            return;
        }

        graphics.blit(texture, drawX, drawY, drawW, drawH, 0.0F, 0.0F, 1, 1, 1, 1);
    }

    private static void drawQuad(VertexConsumer vc, Matrix4f mat,
            float x1, float y1, float x2, float y2, float x3, float y3, float x4, float y4, int color) {
        vc.addVertex(mat, x1, y1, 0.0f).setColor(color);
        vc.addVertex(mat, x2, y2, 0.0f).setColor(color);
        vc.addVertex(mat, x3, y3, 0.0f).setColor(color);
        vc.addVertex(mat, x4, y4, 0.0f).setColor(color);
    }

    private static void drawThickLineQuad(VertexConsumer vc, Matrix4f mat,
            float x0, float y0, float x1, float y1, float thickness, int color) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float len = (float) Math.hypot(dx, dy);
        if (len < 0.001f) return;
        float nx = -dy / len;
        float ny = dx / len;
        float h = thickness * 0.5f;
        drawQuad(vc, mat,
                x0 + nx * h, y0 + ny * h,
                x1 + nx * h, y1 + ny * h,
                x1 - nx * h, y1 - ny * h,
                x0 - nx * h, y0 - ny * h,
                color);
    }

    private void renderSiegeArrows(GuiGraphics graphics, MapViewport viewport, RegionMapState state, RegionMapCamera camera) {
        List<RegionMapPayload.SiegeArrowData> arrows = state.getSiegeArrows();
        if (arrows.isEmpty()) return;

        double tileSize = camera.getChunkTileSize();
        double leftChunk = camera.leftChunk(viewport);
        double topChunk = camera.topChunk(viewport);
        int mapLeft = viewport.mapLeft();
        int mapTop = viewport.mapTop();
        int mapSize = viewport.mapSize();

        int vMinX = mapLeft;
        int vMaxX = mapLeft + mapSize;
        int vMinY = mapTop;
        int vMaxY = mapTop + mapSize;

        Matrix4f matrix = graphics.pose().last().pose();
        VertexConsumer vc = graphics.bufferSource().getBuffer(RenderType.gui());

        int lineColor = 0xFFFF2222;
        int redFill = 0xFFFF2222;
        int redBorder = 0xFFFF0000;

        for (RegionMapPayload.SiegeArrowData arrow : arrows) {
            double srcCenterCX = arrow.sourceRegionX() * 8 + 4;
            double srcCenterCZ = arrow.sourceRegionZ() * 8 + 4;
            double tgtCenterCX = arrow.targetRegionX() * 8 + 4;
            double tgtCenterCZ = arrow.targetRegionZ() * 8 + 4;

            double dcx = tgtCenterCX - srcCenterCX;
            double dcz = tgtCenterCZ - srcCenterCZ;

            // Half-length arrow taking a quarter length offset inside each region
            double startCX = srcCenterCX + dcx * 0.25D;
            double startCZ = srcCenterCZ + dcz * 0.25D;
            double endCX = srcCenterCX + dcx * 0.75D;
            double endCZ = srcCenterCZ + dcz * 0.75D;

            float x0 = (float) (mapLeft + (startCX - leftChunk) * tileSize);
            float y0 = (float) (mapTop + (startCZ - topChunk) * tileSize);
            float x1 = (float) (mapLeft + (endCX - leftChunk) * tileSize);
            float y1 = (float) (mapTop + (endCZ - topChunk) * tileSize);

            // Strict viewport frustum culling: skip immediately if arrow bounding box is off-screen
            float minX = Math.min(x0, x1) - 32.0f;
            float maxX = Math.max(x0, x1) + 32.0f;
            float minY = Math.min(y0, y1) - 32.0f;
            float maxY = Math.max(y0, y1) + 32.0f;

            if (maxX < vMinX || minX > vMaxX || maxY < vMinY || minY > vMaxY) {
                continue;
            }

            float vx = x1 - x0;
            float vy = y1 - y0;
            float len = (float) Math.hypot(vx, vy);

            if (len > 0.001f) {
                float ux = vx / len;
                float uy = vy / len;
                float nx = -uy;
                float ny = ux;

                // Scale arrowhead size proportionally with zoom, but capped to sleek tactical proportions
                float arrowHeadLen = (float) Math.clamp(1.8D * tileSize, 8.0D, 22.0D);
                float arrowHeadWidth = (float) Math.clamp(1.0D * tileSize, 5.0D, 13.0D);
                float shaftThickness = (float) Math.clamp(0.2D * tileSize, 2.0D, 4.0D);

                // Shaft stops at the base of the arrowhead (overlapping slightly into head to avoid seam)
                float shaftEndLen = Math.max(0.0f, len - arrowHeadLen + shaftThickness * 0.5f);
                float sx1 = x0 + ux * shaftEndLen;
                float sy1 = y0 + uy * shaftEndLen;

                // 1. Draw shaft as single quad
                float hThick = shaftThickness * 0.5f;
                drawQuad(vc, matrix,
                        x0 + nx * hThick, y0 + ny * hThick,
                        sx1 + nx * hThick, sy1 + ny * hThick,
                        sx1 - nx * hThick, sy1 - ny * hThick,
                        x0 - nx * hThick, y0 - ny * hThick,
                        lineColor);

                // 2. Arrowhead geometry
                float tipX = x1;
                float tipY = y1;
                float leftX = x1 - ux * arrowHeadLen + nx * arrowHeadWidth;
                float leftY = y1 - uy * arrowHeadLen + ny * arrowHeadWidth;
                float rightX = x1 - ux * arrowHeadLen - nx * arrowHeadWidth;
                float rightY = y1 - uy * arrowHeadLen - ny * arrowHeadWidth;
                float midX = (leftX + rightX) * 0.5f;
                float midY = (leftY + rightY) * 0.5f;

                // 3. Arrowhead solid fill (non-degenerate quad covering both halves of the triangle, rendered in both winding orders)
                drawQuad(vc, matrix, tipX, tipY, rightX, rightY, midX, midY, leftX, leftY, redFill);
                drawQuad(vc, matrix, tipX, tipY, leftX, leftY, midX, midY, rightX, rightY, redFill);

                // 4. Arrowhead borders (3 crisp quads)
                drawThickLineQuad(vc, matrix, tipX, tipY, leftX, leftY, 1.5f, redBorder);
                drawThickLineQuad(vc, matrix, leftX, leftY, rightX, rightY, 1.5f, redBorder);
                drawThickLineQuad(vc, matrix, rightX, rightY, tipX, tipY, 1.5f, redBorder);
            }
        }
    }

    private void renderHoveredRegion(GuiGraphics graphics, MapViewport viewport, RegionMapCamera camera, int mouseX, int mouseY) {
        if (!viewport.contains(mouseX, mouseY)) {
            return;
        }

        int chunkX = (int) Math.floor(camera.screenToChunkX(mouseX, viewport));
        int chunkZ = (int) Math.floor(camera.screenToChunkZ(mouseY, viewport));
        int regionX = Math.floorDiv(chunkX, 8);
        int regionZ = Math.floorDiv(chunkZ, 8);

        int minChunkX = regionX * 8;
        int minChunkZ = regionZ * 8;
        int x0 = (int) Math.round(viewport.mapLeft() + (minChunkX - camera.leftChunk(viewport)) * camera.getChunkTileSize());
        int y0 = (int) Math.round(viewport.mapTop() + (minChunkZ - camera.topChunk(viewport)) * camera.getChunkTileSize());
        int x1 = (int) Math.round(viewport.mapLeft() + (minChunkX + 8 - camera.leftChunk(viewport)) * camera.getChunkTileSize());
        int y1 = (int) Math.round(viewport.mapTop() + (minChunkZ + 8 - camera.topChunk(viewport)) * camera.getChunkTileSize());

        graphics.fill(x0, y0, x1, y0 + 1, 0x80FFFFFF);
        graphics.fill(x0, y1 - 1, x1, y1, 0x80FFFFFF);
        graphics.fill(x0, y0, x0 + 1, y1, 0x80FFFFFF);
        graphics.fill(x1 - 1, y0, x1, y1, 0x80FFFFFF);
    }

    private void renderSelectedRegionHighlight(GuiGraphics graphics, MapViewport viewport, RegionMapState state, RegionMapCamera camera) {
        SelectedRegion selectedRegion = state.getSelectedRegion();
        if (selectedRegion == null) {
            return;
        }

        int minChunkX = selectedRegion.regionX() * 8;
        int minChunkZ = selectedRegion.regionZ() * 8;
        int x0 = (int) Math.round(viewport.mapLeft() + (minChunkX - camera.leftChunk(viewport)) * camera.getChunkTileSize());
        int y0 = (int) Math.round(viewport.mapTop() + (minChunkZ - camera.topChunk(viewport)) * camera.getChunkTileSize());
        int x1 = (int) Math.round(viewport.mapLeft() + (minChunkX + 8 - camera.leftChunk(viewport)) * camera.getChunkTileSize());
        int y1 = (int) Math.round(viewport.mapTop() + (minChunkZ + 8 - camera.topChunk(viewport)) * camera.getChunkTileSize());

        graphics.fill(x0, y0, x1, y0 + 1, 0xFFFFFFFF);
        graphics.fill(x0, y1 - 1, x1, y1, 0xFFFFFFFF);
        graphics.fill(x0, y0, x0 + 1, y1, 0xFFFFFFFF);
        graphics.fill(x1 - 1, y0, x1, y1, 0xFFFFFFFF);

        int subMinCX = minChunkX + selectedRegion.subX() * 4;
        int subMinCZ = minChunkZ + selectedRegion.subZ() * 4;
        int sx0 = (int) Math.round(viewport.mapLeft() + (subMinCX - camera.leftChunk(viewport)) * camera.getChunkTileSize());
        int sy0 = (int) Math.round(viewport.mapTop() + (subMinCZ - camera.topChunk(viewport)) * camera.getChunkTileSize());
        int sx1 = (int) Math.round(viewport.mapLeft() + (subMinCX + 4 - camera.leftChunk(viewport)) * camera.getChunkTileSize());
        int sy1 = (int) Math.round(viewport.mapTop() + (subMinCZ + 4 - camera.topChunk(viewport)) * camera.getChunkTileSize());

        graphics.fill(sx0, sy0, sx1, sy0 + 2, 0xFFFFD700);
        graphics.fill(sx0, sy1 - 2, sx1, sy1, 0xFFFFD700);
        graphics.fill(sx0, sy0, sx0 + 2, sy1, 0xFFFFD700);
        graphics.fill(sx1 - 2, sy0, sx1, sy1, 0xFFFFD700);
    }

    private void renderPlayerMarker(GuiGraphics graphics, MapViewport viewport, RegionMapState state, RegionMapCamera camera) {
        int drawX = (int) Math.round(viewport.mapLeft() + (state.getPlayerChunkX() + 0.5D - camera.leftChunk(viewport)) * camera.getChunkTileSize());
        int drawY = (int) Math.round(viewport.mapTop() + (state.getPlayerChunkZ() + 0.5D - camera.topChunk(viewport)) * camera.getChunkTileSize());

        int margin = 8;
        if (drawX >= viewport.mapLeft() - margin && drawX <= viewport.mapLeft() + viewport.mapSize() + margin
                && drawY >= viewport.mapTop() - margin && drawY <= viewport.mapTop() + viewport.mapSize() + margin) {
            TextureAtlasSprite sprite = Minecraft.getInstance().getMapDecorationTextures().get(PLAYER_MAP_DECORATION);
            graphics.pose().pushPose();
            graphics.pose().translate(drawX, drawY, 0.0F);
            // Vanilla player.png points UP (-Y), whereas MC yaw 0 faces South (+Y)
            graphics.pose().mulPose(Axis.ZP.rotationDegrees(state.getPlayerYawOnOpen() + 180.0F));
            graphics.pose().scale(PLAYER_MARKER_SCALE, PLAYER_MARKER_SCALE, 1.0F);
            graphics.pose().translate(-4.5F, -3.5F, 0.0F);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            graphics.blit(0, 0, 0, 8, 8, sprite);
            RenderSystem.disableBlend();
            graphics.pose().popPose();
        }
    }

    private void renderSelectedSubRegionFilter(GuiGraphics graphics, MapViewport viewport, RegionMapState state, RegionMapCamera camera) {
        SelectedRegion sel = state.getSelectedRegion();
        if (sel == null) return;

        boolean isActivated = state.isRegionLocallyStaged(sel.regionX(), sel.regionZ()) || sel.underSiege();
        if (!isActivated) return;

        if (sel.hasArmy() && sel.baseTier() == BaseTier.BASE_TIER_0) {
            boolean isSelectedOrActive = state.isSubRegionMissionToggled(0) || state.isSubRegionConfirmed(sel.regionX(), sel.regionZ(), 0) || sel.underSiege();
            if (isSelectedOrActive) {
                int minCX = sel.regionX() * 8;
                int minCZ = sel.regionZ() * 8;
                int sx0 = (int) Math.round(viewport.mapLeft() + (minCX - camera.leftChunk(viewport)) * camera.getChunkTileSize());
                int sy0 = (int) Math.round(viewport.mapTop() + (minCZ - camera.topChunk(viewport)) * camera.getChunkTileSize());
                int sx1 = (int) Math.round(viewport.mapLeft() + (minCX + 8 - camera.leftChunk(viewport)) * camera.getChunkTileSize());
                int sy1 = (int) Math.round(viewport.mapTop() + (minCZ + 8 - camera.topChunk(viewport)) * camera.getChunkTileSize());
                graphics.fill(sx0, sy0, sx1, sy1, 0x50000000);
            }
            return;
        }

        for (int i = 0; i < 4; i++) {
            boolean isSelectedOrActive = state.isSubRegionMissionToggled(i) || state.isSubRegionConfirmed(sel.regionX(), sel.regionZ(), i);
            if (!isSelectedOrActive) continue;

            int subX = i % 2;
            int subZ = i / 2;
            int bit = subZ * 2 + subX;
            if (((sel.conqueredMask() | sel.lostMask()) & (1 << bit)) != 0) continue; // skip settled

            int subMinCX = sel.regionX() * 8 + subX * 4;
            int subMinCZ = sel.regionZ() * 8 + subZ * 4;

            int sx0 = (int) Math.round(viewport.mapLeft() + (subMinCX - camera.leftChunk(viewport)) * camera.getChunkTileSize());
            int sy0 = (int) Math.round(viewport.mapTop() + (subMinCZ - camera.topChunk(viewport)) * camera.getChunkTileSize());
            int sx1 = (int) Math.round(viewport.mapLeft() + (subMinCX + 4 - camera.leftChunk(viewport)) * camera.getChunkTileSize());
            int sy1 = (int) Math.round(viewport.mapTop() + (subMinCZ + 4 - camera.topChunk(viewport)) * camera.getChunkTileSize());

            // Semi-transparent dark overlay (~32% opacity)
            graphics.fill(sx0, sy0, sx1, sy1, 0x50000000);
        }
    }

    private void renderMissionIcons(GuiGraphics graphics, MapViewport viewport, RegionMapState state, RegionMapCamera camera) {
        ensureBaseTexturesLoaded(); // also initialises missionLogoLoc
        if (missionLogoLoc == null) return;

        SelectedRegion sel = state.getSelectedRegion();
        if (sel == null) return;

        boolean isActivated = state.isRegionLocallyStaged(sel.regionX(), sel.regionZ()) || sel.underSiege();
        if (!isActivated) return;

        SubRegionMission[] missions = state.getCachedMissions(sel.regionX(), sel.regionZ());
        if (missions == null) return;

        // If region houses an active Army, render the army icon as a whole centered on the region
        if (sel.hasArmy() && sel.baseTier() == BaseTier.BASE_TIER_0) {
            ResourceLocation armyLoc = getBaseTexture(sel.owner(), BaseTier.BASE_TIER_0, true);
            if (armyLoc == null) return;
            double centerCX = sel.regionX() * 8 + 4.0D;
            double centerCZ = sel.regionZ() * 8 + 4.0D;
            double iconChunks = 4.0D; // 50% of the 8x8 region footprint

            double regionPixels = 8.0D * camera.getChunkTileSize();
            int baseDrawW = (int) Math.round(iconChunks * camera.getChunkTileSize());
            int clampedW = Math.clamp(baseDrawW, 10, 56);
            int drawW = (int) Math.round(Math.min(clampedW, Math.max(10, regionPixels * 0.85D)));
            int drawH = drawW;

            double centerScreenX = viewport.mapLeft() + (centerCX - camera.leftChunk(viewport)) * camera.getChunkTileSize();
            double centerScreenY = viewport.mapTop() + (centerCZ - camera.topChunk(viewport)) * camera.getChunkTileSize();
            int drawX = (int) Math.round(centerScreenX - (drawW / 2.0D));
            int drawY = (int) Math.round(centerScreenY - (drawH / 2.0D));

            if (drawX + drawW >= viewport.mapLeft() && drawX <= viewport.mapLeft() + viewport.mapSize()
                    && drawY + drawH >= viewport.mapTop() && drawY <= viewport.mapTop() + viewport.mapSize()) {
                graphics.blit(armyLoc, drawX, drawY, drawW, drawH, 0.0F, 0.0F, 1, 1, 1, 1);
            }
            return;
        }

        for (int i = 0; i < 4; i++) {
            int subX = i % 2;
            int subZ = i / 2;
            int bit = subZ * 2 + subX;
            if (((sel.conqueredMask() | sel.lostMask()) & (1 << bit)) != 0) continue; // settled — no icon

            // Center of this subregion in chunk coordinates
            double centerCX = sel.regionX() * 8 + subX * 4 + 2.0;
            double centerCZ = sel.regionZ() * 8 + subZ * 4 + 2.0;

            double iconChunks = 2.0; // icon occupies 2x2 chunk space, centered in the 4x4 subregion
            double startCX = centerCX - iconChunks / 2.0;
            double startCZ = centerCZ - iconChunks / 2.0;

            int drawX = (int) Math.round(viewport.mapLeft() + (startCX - camera.leftChunk(viewport)) * camera.getChunkTileSize());
            int drawY = (int) Math.round(viewport.mapTop() + (startCZ - camera.topChunk(viewport)) * camera.getChunkTileSize());
            int drawW = (int) Math.round(iconChunks * camera.getChunkTileSize());
            int drawH = (int) Math.round(iconChunks * camera.getChunkTileSize());

            // Cull icons that are entirely outside the map area
            if (drawX + drawW < viewport.mapLeft() || drawX > viewport.mapLeft() + viewport.mapSize()
                    || drawY + drawH < viewport.mapTop() || drawY > viewport.mapTop() + viewport.mapSize()) {
                continue;
            }

            SubRegionMission mission = (i < missions.length) ? missions[i] : null;
            ResourceLocation iconLoc = (mission != null && mission.type() != null)
                    ? getMissionTexture(mission.type())
                    : missionLogoLoc;

            graphics.blit(iconLoc, drawX, drawY, drawW, drawH, 0.0F, 0.0F, 1, 1, 1, 1);
        }
    }
}
