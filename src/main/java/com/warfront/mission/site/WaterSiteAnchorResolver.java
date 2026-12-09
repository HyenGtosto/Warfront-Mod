package com.warfront.mission.site;

import com.warfront.mission.WeightedMissionSelector;
import com.warfront.region.SubRegionPos;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Pure deterministic hydrographic & mixed land-water anchor solver for River missions.
 * Reads only immutable {@link SubregionWaterMap} grids (never touches live world / chunk loaders),
 * locks uniform water elevation components, ignores UNKNOWN unloaded apron cells in BFS/perimeter,
 * and scores bordered vs open-lake candidates cleanly.
 */
public final class WaterSiteAnchorResolver {

    private static final int SUB = SubRegionPos.SUBREGION_SIZE_BLOCKS;

    public record HullFootprintSpec(
            int length,
            int width,
            int height,
            int draftDepth,
            boolean[][] hullMask
    ) {
        public static HullFootprintSpec compactSkiff() {
            int len = 5, wid = 3;
            boolean[][] mask = new boolean[len][wid];
            for (int x = 0; x < len; x++) {
                for (int z = 0; z < wid; z++) {
                    mask[x][z] = true;
                }
            }
            return new HullFootprintSpec(len, wid, 4, 2, mask);
        }

        public static HullFootprintSpec fishingVessel() {
            int len = 15, wid = 7;
            int[] hw = { 0, 1, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 1, 1 };
            return new HullFootprintSpec(len, wid, 11, 2, buildTaperedMask(len, wid, 3, hw));
        }

        public static HullFootprintSpec cargoBarge() {
            int len = 25, wid = 11;
            int[] hw = new int[len];
            int[] bowHw = { 0, 0, 0, 1, 2, 3, 3, 4, 4 };
            int[] sternHw = { 4, 4, 4, 4, 4, 3, 3, 2, 0 };
            for (int x = 0; x < 9; x++) hw[x] = bowHw[x];
            for (int x = 9; x < 16; x++) hw[x] = 4;
            for (int x = 0; x < 9; x++) hw[16 + x] = sternHw[x];
            return new HullFootprintSpec(len, wid, 13, 2, buildTaperedMask(len, wid, 5, hw));
        }

        public static HullFootprintSpec prisonBarge() {
            int len = 32, wid = 11;
            int[] hw = new int[len];
            int[] bowHw = { 0, 0, 0, 1, 2, 3, 3, 4, 4 };
            int[] sternHw = { 4, 4, 4, 4, 4, 3, 3, 2, 0 };
            for (int x = 0; x < 9; x++) hw[x] = bowHw[x];
            for (int x = 9; x < 23; x++) hw[x] = 4;
            for (int x = 0; x < 9; x++) hw[23 + x] = sternHw[x];
            return new HullFootprintSpec(len, wid, 15, 2, buildTaperedMask(len, wid, 5, hw));
        }

        private static boolean[][] buildTaperedMask(int len, int wid, int centerZ, int[] hw) {
            boolean[][] mask = new boolean[len][wid];
            for (int x = 0; x < len; x++) {
                int z0 = Math.max(0, centerZ - hw[x]);
                int z1 = Math.min(wid - 1, centerZ + hw[x]);
                for (int z = z0; z <= z1; z++) {
                    mask[x][z] = true;
                }
            }
            return mask;
        }
    }

    public record BargePlacement(
            BlockPos minCorner,
            Rotation rotation,
            int waterY,
            int tier,
            int score,
            boolean portAuxFree,
            boolean starboardAuxFree
    ) {}

    public record ShipyardPlacement(
            BlockPos minCorner,
            Rotation rotation,
            int waterY,
            boolean shoreMode,
            int bargeSlot, // 0=south flank, 1=east bow, 2=west port flank
            BoundingBox dryLandBox,
            int score
    ) {}

    private record RotatedOffset(int lx, int lz, boolean edgeCell, byte endZone) {}

    private record EvalResult(int tier, int score, int compId, int waterY) {}

    private WaterSiteAnchorResolver() {
    }

    /**
     * Resolves an optimal floating placement inside [1..62]x[1..62] across all 4 rotations
     * and 3 progressive relaxation tiers on any contiguous uniform-elevation water component.
     */
    public static Optional<BargePlacement> resolveBargePlacement(
            SubregionWaterMap map,
            long siteSeed,
            HullFootprintSpec spec,
            int auxLen,
            int auxWid,
            int auxGap
    ) {
        if (map == null || spec == null) return Optional.empty();

        Rotation[] rotations = Rotation.values();
        int bestTier = Integer.MAX_VALUE;
        int bestScore = Integer.MIN_VALUE;
        long bestTieHash = Long.MIN_VALUE;
        BargePlacement best = null;

        for (Rotation rot : rotations) {
            int rotW = (rot == Rotation.CLOCKWISE_90 || rot == Rotation.COUNTERCLOCKWISE_90) ? spec.width() : spec.length();
            int rotD = (rot == Rotation.CLOCKWISE_90 || rot == Rotation.COUNTERCLOCKWISE_90) ? spec.length() : spec.width();

            int maxMinX = (SUB - 1) - rotW;
            int maxMinZ = (SUB - 1) - rotD;
            if (maxMinX < 1 || maxMinZ < 1) {
                continue;
            }

            List<RotatedOffset> hullOffsets = buildRotatedHullOffsets(spec, rot);
            List<RotatedOffset> perimOffsets = buildRotatedPerimeterOffsets(spec, rot);
            List<int[]> refinedSeeds = new ArrayList<>();

            // Coarse pass (step 2)
            for (int minLX = 1; minLX <= maxMinX; minLX += 2) {
                for (int minLZ = 1; minLZ <= maxMinZ; minLZ += 2) {
                    EvalResult eval = evaluateHullCandidate(map, spec, minLX, minLZ, rotW, rotD, hullOffsets, perimOffsets);
                    if (eval == null) continue;
                    if (eval.tier < bestTier || (eval.tier == bestTier && eval.score >= bestScore - 150)) {
                        refinedSeeds.add(new int[] { minLX, minLZ });
                    }
                    long tie = WeightedMissionSelector.mix64(siteSeed ^ (minLX * 7919L) ^ (minLZ * 104729L) ^ (rot.ordinal() * 31L));
                    if (isBetter(eval.tier, eval.score, tie, bestTier, bestScore, bestTieHash)) {
                        bestTier = eval.tier;
                        bestScore = eval.score;
                        bestTieHash = tie;
                        best = buildBargeResult(map, spec, rot, eval, minLX, minLZ, auxLen, auxWid, auxGap);
                    }
                }
            }

            // Local step-1 refinement around promising seeds
            for (int[] seedPos : refinedSeeds) {
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        int minLX = seedPos[0] + dx;
                        int minLZ = seedPos[1] + dz;
                        if (minLX < 1 || minLX > maxMinX || minLZ < 1 || minLZ > maxMinZ) continue;
                        EvalResult eval = evaluateHullCandidate(map, spec, minLX, minLZ, rotW, rotD, hullOffsets, perimOffsets);
                        if (eval == null) continue;
                        long tie = WeightedMissionSelector.mix64(siteSeed ^ (minLX * 7919L) ^ (minLZ * 104729L) ^ (rot.ordinal() * 31L));
                        if (isBetter(eval.tier, eval.score, tie, bestTier, bestScore, bestTieHash)) {
                            bestTier = eval.tier;
                            bestScore = eval.score;
                            bestTieHash = tie;
                            best = buildBargeResult(map, spec, rot, eval, minLX, minLZ, auxLen, auxWid, auxGap);
                        }
                    }
                }
            }
        }

        return Optional.ofNullable(best);
    }

    private static boolean isBetter(int tier, int score, long tie, int bestTier, int bestScore, long bestTie) {
        if (tier != bestTier) return tier < bestTier;
        if (score != bestScore) return score > bestScore;
        return tie > bestTie;
    }

    private static EvalResult evaluateHullCandidate(
            SubregionWaterMap map,
            HullFootprintSpec spec,
            int minLX,
            int minLZ,
            int rotW,
            int rotD,
            List<RotatedOffset> hullOffsets,
            List<RotatedOffset> perimOffsets
    ) {
        int totalHull = hullOffsets.size();
        int targetCompId = -1;
        int targetWaterY = 0;
        int waterCells = 0;
        int shallowCells = 0;
        int depthSum = 0;
        int minShore = Integer.MAX_VALUE;
        int shoreSum = 0;
        int dryClipCount = 0;
        int maxDrySurfaceY = Integer.MIN_VALUE;
        int minSkyClear = Integer.MAX_VALUE;
        int bowSum = 0, sternSum = 0;
        int bowCount = 0, sternCount = 0;

        for (RotatedOffset off : hullOffsets) {
            int lx = minLX + off.lx;
            int lz = minLZ + off.lz;
            if (!map.inCore(lx, lz)) return null;

            SubregionWaterMap.CellType ct = map.cellType(lx, lz);
            if (ct == SubregionWaterMap.CellType.BLOCKED || ct == SubregionWaterMap.CellType.UNKNOWN) {
                return null;
            }
            int sky = map.skyClearHeight(lx, lz);
            if (sky < spec.height()) {
                return null;
            }
            if (sky < minSkyClear) minSkyClear = sky;

            if (ct == SubregionWaterMap.CellType.WATER) {
                int cid = map.compId(lx, lz);
                if (cid < 0) return null;
                if (targetCompId == -1) {
                    targetCompId = cid;
                    targetWaterY = map.compWaterY(cid);
                } else if (cid != targetCompId) {
                    return null;
                }
                waterCells++;
                int d = map.waterDepth(lx, lz);
                depthSum += d;
                if (d < 2) shallowCells++;
                int sd = map.shoreDist(lx, lz);
                if (sd < minShore) minShore = sd;
                shoreSum += sd;
                if (off.endZone < 0) { bowSum += sd; bowCount++; }
                else if (off.endZone > 0) { sternSum += sd; sternCount++; }
            } else {
                if (!off.edgeCell) {
                    return null;
                }
                int sy = map.surfaceY(lx, lz);
                if (sy > maxDrySurfaceY) maxDrySurfaceY = sy;
                dryClipCount++;
                minShore = 0;
            }
        }

        if (waterCells == 0 || targetCompId < 0) return null;
        if (dryClipCount > 0 && maxDrySurfaceY > targetWaterY + 1) {
            return null;
        }

        int applicablePerim = 0;
        int perimWater = 0;
        for (RotatedOffset pOff : perimOffsets) {
            int px = minLX + pOff.lx;
            int pz = minLZ + pOff.lz;
            SubregionWaterMap.CellType pt = map.cellType(px, pz);
            if (pt == SubregionWaterMap.CellType.UNKNOWN) {
                continue;
            }
            applicablePerim++;
            if (pt == SubregionWaterMap.CellType.WATER && map.compId(px, pz) == targetCompId) {
                perimWater++;
            }
        }
        int perimPct = (applicablePerim == 0) ? 100 : (perimWater * 100) / applicablePerim;
        int hullWaterPct = (waterCells * 100) / totalHull;

        int tier;
        if (dryClipCount == 0 && shallowCells == 0 && perimPct >= 85) {
            tier = 1;
        } else if (dryClipCount == 0 && perimPct >= 65) {
            tier = 2;
        } else if (hullWaterPct >= 92) {
            tier = 3;
        } else {
            return null;
        }

        int depthNorm = Math.clamp((depthSum * 100L) / Math.max(1, waterCells * 4), 0, 100);
        int centerX = minLX + rotW / 2;
        int centerZ = minLZ + rotD / 2;
        int distCenter = Math.abs(centerX - 32) + Math.abs(centerZ - 32);
        int centerNorm = Math.clamp(100 - (distCenter * 100) / 48, 0, 100);
        int skyNorm = Math.clamp(((minSkyClear - spec.height()) * 100) / 8, 0, 100);

        int score;
        if (!map.compHasShore(targetCompId)) {
            score = (45 * depthNorm + 25 * perimPct + 20 * centerNorm + 10 * skyNorm) / 10
                    - dryClipCount * 200;
        } else {
            int meanShore = shoreSum / Math.max(1, waterCells);
            int minShoreNorm = Math.clamp((minShore * 100) / 16, 0, 100);
            int meanShoreNorm = Math.clamp((meanShore * 100) / 16, 0, 100);
            int bowBias = (bowCount > 0 && sternCount > 0) ? ((bowSum / bowCount) - (sternSum / sternCount)) : 0;
            int bowBiasNorm = Math.clamp(50 + bowBias * 6, 0, 100);
            score = (35 * minShoreNorm + 20 * meanShoreNorm + 20 * perimPct
                    + 10 * depthNorm + 10 * centerNorm + 5 * bowBiasNorm) / 10
                    - dryClipCount * 200;
        }

        return new EvalResult(tier, score, targetCompId, targetWaterY);
    }

    private static BargePlacement buildBargeResult(
            SubregionWaterMap map,
            HullFootprintSpec spec,
            Rotation rot,
            EvalResult eval,
            int minLX,
            int minLZ,
            int auxLen,
            int auxWid,
            int auxGap
    ) {
        boolean portOk = false;
        boolean starOk = false;
        if (auxLen > 0 && auxWid > 0) {
            int xStart = (spec.length() - auxLen) / 2;
            portOk = isAuxRegionWaterFree(map, minLX, minLZ, spec, rot, xStart, -(auxGap + auxWid), auxLen, auxWid, eval.compId);
            starOk = isAuxRegionWaterFree(map, minLX, minLZ, spec, rot, xStart, spec.width() + auxGap, auxLen, auxWid, eval.compId);
        }
        BlockPos corner = new BlockPos(map.subMinX() + minLX, eval.waterY - (spec.draftDepth() - 1), map.subMinZ() + minLZ);
        return new BargePlacement(corner, rot, eval.waterY, eval.tier, eval.score, portOk, starOk);
    }

    private static boolean isAuxRegionWaterFree(
            SubregionWaterMap map,
            int baseMinLX,
            int baseMinLZ,
            HullFootprintSpec spec,
            Rotation rot,
            int localX0,
            int localZ0,
            int auxLen,
            int auxWid,
            int targetCompId
    ) {
        for (int ax = 0; ax < auxLen; ax++) {
            for (int az = 0; az < auxWid; az++) {
                int[] rotCoord = rotateLocal(spec.length(), spec.width(), localX0 + ax, localZ0 + az, rot);
                int lx = baseMinLX + rotCoord[0];
                int lz = baseMinLZ + rotCoord[1];
                if (lx < 1 || lx > SUB - 2 || lz < 1 || lz > SUB - 2) return false;
                if (map.cellType(lx, lz) != SubregionWaterMap.CellType.WATER) return false;
                if (map.compId(lx, lz) != targetCompId) return false;
                if (map.skyClearHeight(lx, lz) < 4) return false;
            }
        }
        return true;
    }

    /**
     * Resolves composite Shipyard placement on a single uniform-elevation water component:
     * - Mode A (Preferred): Workshop + Watchtower on low natural shore facing seaward into Slipway + Crane + Storage Barge.
     * - Mode B (Open-Lake Fallback): Full floating pontoon Shipyard in open water when no dry bank qualifies.
     */
    public static Optional<ShipyardPlacement> resolveShipyardPlacement(SubregionWaterMap map, long siteSeed) {
        if (map == null) return Optional.empty();

        // Composite canonical spans (Rotation.NONE, 29x23 core):
        //   Workshop (0..10, z=6..14)       Crane (12..20, z=0..8)
        //   Slipway  (12..28, z=10..22)     Walkways: (10..12, 10..12) & (13..15, 8..10)
        //   Storage Barge slots: 0=(15..25, 24..30), 1=(30..40, 13..19), 2=(1..11, 16..22)
        final int coreLen = 29;
        final int coreWid = 23;

        ShipyardPlacement bestShore = null;
        int bestShoreScore = Integer.MIN_VALUE;
        long bestShoreTie = Long.MIN_VALUE;

        // Mode A: Shore Workshop + Seaward Slipway
        for (Rotation rot : Rotation.values()) {
            int rotW = (rot == Rotation.CLOCKWISE_90 || rot == Rotation.COUNTERCLOCKWISE_90) ? coreWid : coreLen;
            int rotD = (rot == Rotation.CLOCKWISE_90 || rot == Rotation.COUNTERCLOCKWISE_90) ? coreLen : coreWid;
            int maxMinX = (SUB - 1) - rotW;
            int maxMinZ = (SUB - 1) - rotD;
            if (maxMinX < 1 || maxMinZ < 1) continue;

            for (int minLX = 1; minLX <= maxMinX; minLX += 2) {
                for (int minLZ = 1; minLZ <= maxMinZ; minLZ += 2) {
                    WaterCheck slipCheck = checkWaterBox(map, -1, coreLen, coreWid, minLX, minLZ, rot, 12, 28, 10, 22, 14);
                    if (slipCheck == null || slipCheck.waterPct < 94 || slipCheck.compId < 0) continue;
                    int compId = slipCheck.compId;
                    int waterY = map.compWaterY(compId);

                    WaterCheck craneCheck = checkWaterBox(map, compId, coreLen, coreWid, minLX, minLZ, rot, 12, 20, 0, 8, 15);
                    if (craneCheck == null || craneCheck.waterPct < 50) continue;

                    // Step-1 verification of Workshop (0..10, z=6..14): >=60% dry natural bank (<= waterY+2, var<=3, sky>=12)
                    int landCount = 0;
                    int minLandY = Integer.MAX_VALUE;
                    int maxLandY = Integer.MIN_VALUE;
                    boolean wsInvalid = false;

                    for (int lx = 0; lx <= 10 && !wsInvalid; lx++) {
                        for (int lz = 6; lz <= 14; lz++) {
                            int[] rc = rotateLocal(coreLen, coreWid, lx, lz, rot);
                            int cx = minLX + rc[0];
                            int cz = minLZ + rc[1];
                            if (cx < 1 || cx > SUB - 2 || cz < 1 || cz > SUB - 2) { wsInvalid = true; break; }
                            SubregionWaterMap.CellType ct = map.cellType(cx, cz);
                            if (ct == SubregionWaterMap.CellType.BLOCKED || ct == SubregionWaterMap.CellType.UNKNOWN) {
                                wsInvalid = true;
                                break;
                            }
                            if (map.skyClearHeight(cx, cz) < 12) { wsInvalid = true; break; }
                            if (ct == SubregionWaterMap.CellType.DRY_LAND) {
                                int sy = map.surfaceY(cx, cz);
                                if (sy > waterY + 2) { wsInvalid = true; break; }
                                landCount++;
                                if (sy < minLandY) minLandY = sy;
                                if (sy > maxLandY) maxLandY = sy;
                            } else if (map.compId(cx, cz) != compId) {
                                wsInvalid = true;
                                break;
                            }
                        }
                    }
                    if (wsInvalid || landCount < 60 || (maxLandY - minLandY) > 3) {
                        continue;
                    }

                    // Validate both internal walkways
                    if (!checkWalkwayBox(map, compId, waterY + 2, coreLen, coreWid, minLX, minLZ, rot, 10, 12, 10, 12)
                            || !checkWalkwayBox(map, compId, waterY + 2, coreLen, coreWid, minLX, minLZ, rot, 13, 15, 8, 10)) {
                        continue;
                    }

                    int bestSlot = findBestStorageBargeSlot(map, compId, waterY + 2, coreLen, coreWid, minLX, minLZ, rot);
                    if (bestSlot < 0) continue;

                    int variance = Math.max(0, maxLandY - minLandY);
                    int meanSdNorm = Math.clamp((slipCheck.meanShoreDist * 100) / 16, 0, 100);
                    int landNorm = Math.clamp((landCount * 100) / 99, 0, 100);
                    int distC = Math.abs((minLX + rotW / 2) - 32) + Math.abs((minLZ + rotD / 2) - 32);
                    int centerNorm = Math.clamp(100 - (distC * 100) / 48, 0, 100);
                    int score = (40 * meanSdNorm + 35 * landNorm + 25 * centerNorm) / 10 - variance * 40;
                    long tie = WeightedMissionSelector.mix64(siteSeed ^ (minLX * 7919L) ^ (minLZ * 104729L) ^ (rot.ordinal() * 97L));

                    if (score > bestShoreScore || (score == bestShoreScore && tie > bestShoreTie)) {
                        bestShoreScore = score;
                        bestShoreTie = tie;
                        BoundingBox dryBox = computeWorldDryBox(map, coreLen, coreWid, minLX, minLZ, rot, 0, 10, 6, 14, waterY);
                        bestShore = new ShipyardPlacement(
                                new BlockPos(map.subMinX() + minLX, waterY - 1, map.subMinZ() + minLZ),
                                rot, waterY, true, bestSlot, dryBox, score);
                    }
                }
            }
        }

        if (bestShore != null) {
            return Optional.of(bestShore);
        }

        // Mode B Fallback: Floating Pontoon Shipyard in Open Water / Steep Gorge
        ShipyardPlacement bestFloat = null;
        int bestFloatScore = Integer.MIN_VALUE;
        long bestFloatTie = Long.MIN_VALUE;

        for (Rotation rot : Rotation.values()) {
            int rotW = (rot == Rotation.CLOCKWISE_90 || rot == Rotation.COUNTERCLOCKWISE_90) ? coreWid : coreLen;
            int rotD = (rot == Rotation.CLOCKWISE_90 || rot == Rotation.COUNTERCLOCKWISE_90) ? coreLen : coreWid;
            int maxMinX = (SUB - 1) - rotW;
            int maxMinZ = (SUB - 1) - rotD;
            if (maxMinX < 1 || maxMinZ < 1) continue;

            for (int minLX = 1; minLX <= maxMinX; minLX += 2) {
                for (int minLZ = 1; minLZ <= maxMinZ; minLZ += 2) {
                    WaterCheck slip = checkWaterBox(map, -1, coreLen, coreWid, minLX, minLZ, rot, 12, 28, 10, 22, 13);
                    if (slip == null || slip.waterPct < 95 || slip.compId < 0) continue;
                    int compId = slip.compId;
                    int waterY = map.compWaterY(compId);

                    WaterCheck ws = checkWaterBox(map, compId, coreLen, coreWid, minLX, minLZ, rot, 0, 10, 6, 14, 13);
                    WaterCheck crn = checkWaterBox(map, compId, coreLen, coreWid, minLX, minLZ, rot, 12, 20, 0, 8, 15);
                    if (ws == null || crn == null || ws.waterPct < 92 || crn.waterPct < 92) continue;

                    if (!checkWalkwayBox(map, compId, waterY + 1, coreLen, coreWid, minLX, minLZ, rot, 10, 12, 10, 12)
                            || !checkWalkwayBox(map, compId, waterY + 1, coreLen, coreWid, minLX, minLZ, rot, 13, 15, 8, 10)) {
                        continue;
                    }

                    int bestSlot = findBestStorageBargeSlot(map, compId, waterY + 1, coreLen, coreWid, minLX, minLZ, rot);
                    if (bestSlot < 0) continue;

                    int distC = Math.abs((minLX + rotW / 2) - 32) + Math.abs((minLZ + rotD / 2) - 32);
                    int centerNorm = Math.clamp(100 - (distC * 100) / 48, 0, 100);
                    int depthNorm = Math.clamp((slip.meanDepth * 100) / 4, 0, 100);
                    int score;
                    if (!map.compHasShore(compId)) {
                        score = (55 * depthNorm + 45 * centerNorm) / 10;
                    } else {
                        int minSd = Math.min(ws.minShoreDist, Math.min(slip.minShoreDist, crn.minShoreDist));
                        int meanSd = (ws.meanShoreDist + slip.meanShoreDist + crn.meanShoreDist) / 3;
                        int minNorm = Math.clamp((minSd * 100) / 16, 0, 100);
                        int meanNorm = Math.clamp((meanSd * 100) / 16, 0, 100);
                        score = (45 * minNorm + 25 * meanNorm + 15 * depthNorm + 15 * centerNorm) / 10;
                    }

                    long tie = WeightedMissionSelector.mix64(siteSeed ^ (minLX * 7919L) ^ (minLZ * 104729L) ^ (rot.ordinal() * 131L));
                    if (score > bestFloatScore || (score == bestFloatScore && tie > bestFloatTie)) {
                        bestFloatScore = score;
                        bestFloatTie = tie;
                        bestFloat = new ShipyardPlacement(
                                new BlockPos(map.subMinX() + minLX, waterY - 1, map.subMinZ() + minLZ),
                                rot, waterY, false, bestSlot, null, score);
                    }
                }
            }
        }

        return Optional.ofNullable(bestFloat);
    }

    private record WaterCheck(int waterPct, int minShoreDist, int meanShoreDist, int meanDepth, int compId) {}

    private static WaterCheck checkWaterBox(
            SubregionWaterMap map,
            int expectedCompId,
            int coreLen,
            int coreWid,
            int minLX,
            int minLZ,
            Rotation rot,
            int x0, int x1, int z0, int z1,
            int reqHeight
    ) {
        int total = 0, water = 0, minSd = Integer.MAX_VALUE, sumSd = 0, sumDepth = 0;
        int lockedCompId = expectedCompId;
        int lockedWaterY = (lockedCompId >= 0) ? map.compWaterY(lockedCompId) : 0;

        for (int lx = x0; lx <= x1; lx++) {
            for (int lz = z0; lz <= z1; lz++) {
                int[] rc = rotateLocal(coreLen, coreWid, lx, lz, rot);
                int cx = minLX + rc[0];
                int cz = minLZ + rc[1];
                if (cx < 1 || cx > SUB - 2 || cz < 1 || cz > SUB - 2) return null;
                total++;
                SubregionWaterMap.CellType ct = map.cellType(cx, cz);
                if (ct == SubregionWaterMap.CellType.BLOCKED || ct == SubregionWaterMap.CellType.UNKNOWN) return null;
                if (map.skyClearHeight(cx, cz) < reqHeight) return null;
                if (ct == SubregionWaterMap.CellType.WATER) {
                    int cid = map.compId(cx, cz);
                    if (cid < 0) return null;
                    if (lockedCompId == -1) {
                        lockedCompId = cid;
                        lockedWaterY = map.compWaterY(cid);
                    } else if (cid != lockedCompId) {
                        return null;
                    }
                    water++;
                    sumDepth += map.waterDepth(cx, cz);
                    int sd = map.shoreDist(cx, cz);
                    if (sd < minSd) minSd = sd;
                    sumSd += sd;
                } else if (lockedCompId >= 0 && map.surfaceY(cx, cz) > lockedWaterY + 1) {
                    return null;
                }
            }
        }
        int pct = total == 0 ? 0 : (water * 100) / total;
        int meanSd = water == 0 ? 0 : sumSd / water;
        int meanD = water == 0 ? 0 : sumDepth / water;
        return new WaterCheck(pct, minSd == Integer.MAX_VALUE ? 0 : minSd, meanSd, meanD, lockedCompId);
    }

    private static boolean checkWalkwayBox(
            SubregionWaterMap map,
            int compId,
            int maxDryY,
            int coreLen,
            int coreWid,
            int minLX,
            int minLZ,
            Rotation rot,
            int x0, int x1, int z0, int z1
    ) {
        for (int lx = x0; lx <= x1; lx++) {
            for (int lz = z0; lz <= z1; lz++) {
                int[] rc = rotateLocal(coreLen, coreWid, lx, lz, rot);
                int cx = minLX + rc[0];
                int cz = minLZ + rc[1];
                if (cx < 1 || cx > SUB - 2 || cz < 1 || cz > SUB - 2) return false;
                SubregionWaterMap.CellType ct = map.cellType(cx, cz);
                if (ct == SubregionWaterMap.CellType.BLOCKED || ct == SubregionWaterMap.CellType.UNKNOWN) return false;
                if (map.skyClearHeight(cx, cz) < 5) return false;
                if (ct == SubregionWaterMap.CellType.WATER && map.compId(cx, cz) != compId) return false;
                if (ct == SubregionWaterMap.CellType.DRY_LAND && map.surfaceY(cx, cz) > maxDryY) return false;
            }
        }
        return true;
    }

    private static int findBestStorageBargeSlot(
            SubregionWaterMap map, int compId, int maxGangplankDryY,
            int coreLen, int coreWid, int minLX, int minLZ, Rotation rot
    ) {
        int[][] slots = {
                { 15, 25, 24, 30, 18, 20, 22, 24 },
                { 30, 40, 13, 19, 28, 30, 15, 17 },
                {  1, 11, 16, 22,  4,  6, 14, 16 }
        };
        int bestSlot = -1;
        int bestPct = -1;
        for (int i = 0; i < slots.length; i++) {
            WaterCheck wc = checkWaterBox(map, compId, coreLen, coreWid, minLX, minLZ, rot,
                    slots[i][0], slots[i][1], slots[i][2], slots[i][3], 7);
            if (wc == null || wc.waterPct < 95) continue;
            if (!checkWalkwayBox(map, compId, maxGangplankDryY, coreLen, coreWid, minLX, minLZ, rot,
                    slots[i][4], slots[i][5], slots[i][6], slots[i][7])) {
                continue;
            }
            if (wc.waterPct > bestPct) {
                bestPct = wc.waterPct;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    private static BoundingBox computeWorldDryBox(
            SubregionWaterMap map, int coreLen, int coreWid, int minLX, int minLZ, Rotation rot,
            int x0, int x1, int z0, int z1, int waterY
    ) {
        int[] a = rotateLocal(coreLen, coreWid, x0, z0, rot);
        int[] b = rotateLocal(coreLen, coreWid, x1, z1, rot);
        int wx0 = map.subMinX() + minLX + Math.min(a[0], b[0]);
        int wx1 = map.subMinX() + minLX + Math.max(a[0], b[0]);
        int wz0 = map.subMinZ() + minLZ + Math.min(a[1], b[1]);
        int wz1 = map.subMinZ() + minLZ + Math.max(a[1], b[1]);
        return new BoundingBox(wx0, waterY - 12, wz0, wx1, waterY + 20, wz1);
    }

    public static int[] rotateLocal(int sizeX, int sizeZ, int lx, int lz, Rotation rot) {
        return switch (rot) {
            case NONE -> new int[] { lx, lz };
            case CLOCKWISE_90 -> new int[] { (sizeZ - 1) - lz, lx };
            case CLOCKWISE_180 -> new int[] { (sizeX - 1) - lx, (sizeZ - 1) - lz };
            case COUNTERCLOCKWISE_90 -> new int[] { lz, (sizeX - 1) - lx };
        };
    }

    private static List<RotatedOffset> buildRotatedHullOffsets(HullFootprintSpec spec, Rotation rot) {
        boolean[][] mask = spec.hullMask();
        int len = spec.length();
        int wid = spec.width();
        int bowLimit = len / 3;
        int sternLimit = (2 * len) / 3;
        List<RotatedOffset> list = new ArrayList<>();
        for (int x = 0; x < len; x++) {
            byte zone = (x < bowLimit) ? (byte) -1 : (x > sternLimit ? (byte) 1 : (byte) 0);
            for (int z = 0; z < wid; z++) {
                if (!mask[x][z]) continue;
                boolean edge = (x == 0 || x == len - 1 || z == 0 || z == wid - 1
                        || !mask[x - 1][z] || !mask[x + 1][z] || !mask[x][z - 1] || !mask[x][z + 1]);
                int[] rc = rotateLocal(len, wid, x, z, rot);
                list.add(new RotatedOffset(rc[0], rc[1], edge, zone));
            }
        }
        return list;
    }

    private static List<RotatedOffset> buildRotatedPerimeterOffsets(HullFootprintSpec spec, Rotation rot) {
        boolean[][] mask = spec.hullMask();
        int len = spec.length();
        int wid = spec.width();
        List<RotatedOffset> perim = new ArrayList<>();
        for (int x = -1; x <= len; x++) {
            for (int z = -1; z <= wid; z++) {
                boolean inside = (x >= 0 && x < len && z >= 0 && z < wid && mask[x][z]);
                if (inside) continue;
                boolean adjHull = false;
                for (int dx = -1; dx <= 1 && !adjHull; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        int nx = x + dx, nz = z + dz;
                        if (nx >= 0 && nx < len && nz >= 0 && nz < wid && mask[nx][nz]) {
                            adjHull = true;
                            break;
                        }
                    }
                }
                if (adjHull) {
                    int[] rc = rotateLocal(len, wid, x, z, rot);
                    perim.add(new RotatedOffset(rc[0], rc[1], true, (byte) 0));
                }
            }
        }
        return perim;
    }
}
