package com.warfront.ai.strategy;

import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEncounterSpawner;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;

import java.util.ArrayList;
import java.util.List;

/**
 * Computes the geometric frontline and border spawn positions for Pillager invasion forces
 * attacking a target region.
 *
 * Frontline Types:
 *   - Type 1 (1 Enemy Border): Isosceles right triangle with 90-degree apex at region center (64, 64).
 *   - Type 2 (2 Adjacent Borders): Diagonal line cutting the region diagonally in half like a sandwich.
 *   - Type 3 (3 Enemy Borders): Inverted triangle wedge around the remaining friendly border.
 *   - Type 4 (4 Enemy Borders): Converges directly onto the center intersection.
 */
public final class FrontlineShape {

    public enum BorderSide {
        NORTH, SOUTH, WEST, EAST
    }

    private enum PatternMode {
        STANDARD,
        DIAG_SW_NE,
        DIAG_NW_SE,
        HALF_WEDGE_N,
        HALF_WEDGE_S,
        HALF_WEDGE_W,
        HALF_WEDGE_E,
        FLANK_WING_BREACH
    }

    private record SpawnSegment(
            boolean horizontal,
            int fixedCoord,
            int spanStart,
            int spanEnd,
            BorderSide marchDir,
            int targetSx,
            int targetSz,
            boolean internal
    ) {}

    private static final int SEGMENT_INSET = 3;

    private final int regionX;
    private final int regionZ;
    private final int minX;
    private final int maxX;
    private final int minZ;
    private final int maxZ;
    private final int centerX;
    private final int centerZ;
    private final int lostMask;
    private final int defendedMask;
    private final List<BorderSide> attackingBorders;
    private final List<SpawnSegment> spawnSegments;
    private final PatternMode patternMode;
    private final int cornerSx;
    private final int cornerSz;
    private SpawnSegment lastPickedSegment;

    public FrontlineShape(int regionX, int regionZ, List<RegionData.SourcePos> sources) {
        this(regionX, regionZ, sources, 0, 0);
    }

    public FrontlineShape(int regionX, int regionZ, List<RegionData.SourcePos> sources, int lostMask, int defendedMask) {
        this.regionX = regionX;
        this.regionZ = regionZ;
        this.minX = regionX * RegionData.REGION_SIZE_BLOCKS;
        this.maxX = minX + RegionData.REGION_SIZE_BLOCKS - 1;
        this.minZ = regionZ * RegionData.REGION_SIZE_BLOCKS;
        this.maxZ = minZ + RegionData.REGION_SIZE_BLOCKS - 1;
        this.centerX = minX + RegionData.REGION_SIZE_BLOCKS / 2;
        this.centerZ = minZ + RegionData.REGION_SIZE_BLOCKS / 2;
        this.lostMask = lostMask & 0xF;
        this.defendedMask = (defendedMask & 0xF) & ~this.lostMask;

        boolean hasNorth = false;
        boolean hasSouth = false;
        boolean hasWest = false;
        boolean hasEast = false;

        if (sources != null && !sources.isEmpty()) {
            for (RegionData.SourcePos src : sources) {
                if (src.z() < regionZ) hasNorth = true;
                if (src.z() > regionZ) hasSouth = true;
                if (src.x() < regionX) hasWest = true;
                if (src.x() > regionX) hasEast = true;
            }
        }

        // Default fallback if no valid sources present: North attack
        if (!hasNorth && !hasSouth && !hasWest && !hasEast) {
            hasNorth = true;
        }

        List<BorderSide> borders = new ArrayList<>();
        if (hasNorth) borders.add(BorderSide.NORTH);
        if (hasSouth) borders.add(BorderSide.SOUTH);
        if (hasWest) borders.add(BorderSide.WEST);
        if (hasEast) borders.add(BorderSide.EAST);
        this.attackingBorders = borders;

        boolean isLFlank = borders.size() == 2 && (hasNorth != hasSouth) && (hasWest != hasEast);
        int tmpCornerSx = isLFlank ? (hasWest ? 0 : 1) : -1;
        int tmpCornerSz = isLFlank ? (hasNorth ? 0 : 1) : -1;
        this.cornerSx = tmpCornerSx;
        this.cornerSz = tmpCornerSz;

        this.patternMode = resolvePatternMode(borders, hasNorth, hasSouth, hasWest, hasEast, isLFlank);
        this.spawnSegments = buildSpawnSegments(hasNorth, hasSouth, hasWest, hasEast, isLFlank);
    }

    private PatternMode resolvePatternMode(
            List<BorderSide> borders,
            boolean hasNorth, boolean hasSouth, boolean hasWest, boolean hasEast,
            boolean isLFlank) {
        if (this.lostMask == 0) {
            return PatternMode.STANDARD;
        }
        // Pattern 2: Full half of region lost (or primary attacked row/column completely lost)
        boolean northLost = (lostMask & 0b0011) == 0b0011;
        boolean southLost = (lostMask & 0b1100) == 0b1100;
        boolean westLost = (lostMask & 0b0101) == 0b0101;
        boolean eastLost = (lostMask & 0b1010) == 0b1010;
        if (northLost && !southLost) return PatternMode.HALF_WEDGE_N;
        if (southLost && !northLost) return PatternMode.HALF_WEDGE_S;
        if (westLost && !eastLost) return PatternMode.HALF_WEDGE_W;
        if (eastLost && !westLost) return PatternMode.HALF_WEDGE_E;

        if (Integer.bitCount(lostMask) == 1) {
            int lostBit = Integer.numberOfTrailingZeros(lostMask);
            int lx = lostBit & 1;
            int lz = (lostBit >> 1) & 1;

            if (borders.size() == 1) {
                boolean touchesBorder = (hasNorth && lz == 0)
                        || (hasSouth && lz == 1)
                        || (hasWest && lx == 0)
                        || (hasEast && lx == 1);
                if (touchesBorder) {
                    // Pattern 1: 1 border + 1 adjacent lost quadrant -> Type 2 full-region diagonal
                    return (lostBit == 0 || lostBit == 3) ? PatternMode.DIAG_SW_NE : PatternMode.DIAG_NW_SE;
                }
            } else if (isLFlank) {
                if (lx == cornerSx && lz == cornerSz) {
                    // Pattern 3: L-flank + shared corner lost -> Type 2 full-region diagonal
                    return (lostBit == 0 || lostBit == 3) ? PatternMode.DIAG_SW_NE : PatternMode.DIAG_NW_SE;
                }
                int oppSx = 1 - cornerSx;
                int oppSz = 1 - cornerSz;
                if (lx != oppSx || lz != oppSz) {
                    // Pattern 4: L-flank + one non-corner flank wing lost
                    return PatternMode.FLANK_WING_BREACH;
                }
            }
        }

        return PatternMode.STANDARD;
    }

    private boolean isQuadrantUnsettled(int sx, int sz) {
        int bitMask = 1 << (sz * 2 + sx);
        return ((lostMask | defendedMask) & bitMask) == 0;
    }

    private List<SpawnSegment> buildSpawnSegments(
            boolean hasNorth, boolean hasSouth, boolean hasWest, boolean hasEast, boolean isLFlank) {
        List<SpawnSegment> list = new ArrayList<>();
        int excludedTargetBit = -1;
        if (patternMode == PatternMode.FLANK_WING_BREACH) {
            int oppSx = 1 - cornerSx;
            int oppSz = 1 - cornerSz;
            excludedTargetBit = oppSz * 2 + oppSx;
        }

        // 1. External attacking border 64-block segments for each unsettled bordering quadrant
        if (hasNorth) {
            for (int sx = 0; sx <= 1; sx++) {
                if (isQuadrantUnsettled(sx, 0)) {
                    int x0 = minX + sx * 64 + SEGMENT_INSET;
                    int x1 = minX + (sx + 1) * 64 - 1 - SEGMENT_INSET;
                    list.add(new SpawnSegment(true, minZ + SEGMENT_INSET, x0, x1, BorderSide.SOUTH, sx, 0, false));
                }
            }
        }
        if (hasSouth) {
            for (int sx = 0; sx <= 1; sx++) {
                if (isQuadrantUnsettled(sx, 1)) {
                    int x0 = minX + sx * 64 + SEGMENT_INSET;
                    int x1 = minX + (sx + 1) * 64 - 1 - SEGMENT_INSET;
                    list.add(new SpawnSegment(true, maxZ - SEGMENT_INSET, x0, x1, BorderSide.NORTH, sx, 1, false));
                }
            }
        }
        if (hasWest) {
            for (int sz = 0; sz <= 1; sz++) {
                if (isQuadrantUnsettled(0, sz)) {
                    int z0 = minZ + sz * 64 + SEGMENT_INSET;
                    int z1 = minZ + (sz + 1) * 64 - 1 - SEGMENT_INSET;
                    list.add(new SpawnSegment(false, minX + SEGMENT_INSET, z0, z1, BorderSide.EAST, 0, sz, false));
                }
            }
        }
        if (hasEast) {
            for (int sz = 0; sz <= 1; sz++) {
                if (isQuadrantUnsettled(1, sz)) {
                    int z0 = minZ + sz * 64 + SEGMENT_INSET;
                    int z1 = minZ + (sz + 1) * 64 - 1 - SEGMENT_INSET;
                    list.add(new SpawnSegment(false, maxX - SEGMENT_INSET, z0, z1, BorderSide.WEST, 1, sz, false));
                }
            }
        }

        // 2. Internal shared 64-block segments out of lost enemy quadrants into orthogonal unsettled quadrants
        for (int lx = 0; lx <= 1; lx++) {
            for (int lz = 0; lz <= 1; lz++) {
                int lostBitMask = 1 << (lz * 2 + lx);
                if ((lostMask & lostBitMask) == 0) {
                    continue;
                }
                int nxHoriz = 1 - lx;
                int horizTargetBit = lz * 2 + nxHoriz;
                if (isQuadrantUnsettled(nxHoriz, lz) && horizTargetBit != excludedTargetBit) {
                    int fixedX = (lx == 0) ? (centerX + SEGMENT_INSET) : (centerX - 1 - SEGMENT_INSET);
                    BorderSide dir = (lx == 0) ? BorderSide.EAST : BorderSide.WEST;
                    int z0 = minZ + lz * 64 + SEGMENT_INSET;
                    int z1 = minZ + (lz + 1) * 64 - 1 - SEGMENT_INSET;
                    list.add(new SpawnSegment(false, fixedX, z0, z1, dir, nxHoriz, lz, true));
                }
                int nzVert = 1 - lz;
                int vertTargetBit = nzVert * 2 + lx;
                if (isQuadrantUnsettled(lx, nzVert) && vertTargetBit != excludedTargetBit) {
                    int fixedZ = (lz == 0) ? (centerZ + SEGMENT_INSET) : (centerZ - 1 - SEGMENT_INSET);
                    BorderSide dir = (lz == 0) ? BorderSide.SOUTH : BorderSide.NORTH;
                    int x0 = minX + lx * 64 + SEGMENT_INSET;
                    int x1 = minX + (lx + 1) * 64 - 1 - SEGMENT_INSET;
                    list.add(new SpawnSegment(true, fixedZ, x0, x1, dir, lx, nzVert, true));
                }
            }
        }

        return list;
    }

    /**
     * Calculates the frontline destination for a squad spawned at (spawnX, spawnZ).
     *
     * Advances the unit forward along its attack axis into the region until reaching the
     * perimeter boundary of the calculated frontline shape (standard Types 1-4 or breach patterns).
     */
    public BlockPos calculateFrontlineDestination(int spawnX, int spawnZ, ServerLevel level) {
        int targetX;
        int targetZ;

        if (patternMode == PatternMode.DIAG_SW_NE) {
            boolean horizontalSweep = isSpawnHorizontalSegment(spawnX, spawnZ);
            if (horizontalSweep) {
                targetX = spawnX;
                targetZ = maxZ - (spawnX - minX);
            } else {
                targetX = maxX - (spawnZ - minZ);
                targetZ = spawnZ;
            }
        } else if (patternMode == PatternMode.DIAG_NW_SE) {
            boolean horizontalSweep = isSpawnHorizontalSegment(spawnX, spawnZ);
            if (horizontalSweep) {
                targetX = spawnX;
                targetZ = minZ + (spawnX - minX);
            } else {
                targetX = minX + (spawnZ - minZ);
                targetZ = spawnZ;
            }
        } else if (patternMode == PatternMode.HALF_WEDGE_N) {
            int dx = (spawnX <= centerX) ? (spawnX - minX) : (maxX - spawnX);
            targetX = spawnX;
            targetZ = centerZ + dx;
        } else if (patternMode == PatternMode.HALF_WEDGE_S) {
            int dx = (spawnX <= centerX) ? (spawnX - minX) : (maxX - spawnX);
            targetX = spawnX;
            targetZ = centerZ - dx;
        } else if (patternMode == PatternMode.HALF_WEDGE_W) {
            int dz = (spawnZ <= centerZ) ? (spawnZ - minZ) : (maxZ - spawnZ);
            targetX = centerX + dz;
            targetZ = spawnZ;
        } else if (patternMode == PatternMode.HALF_WEDGE_E) {
            int dz = (spawnZ <= centerZ) ? (spawnZ - minZ) : (maxZ - spawnZ);
            targetX = centerX - dz;
            targetZ = spawnZ;
        } else if (patternMode == PatternMode.FLANK_WING_BREACH) {
            int[] flankDest = computeFlankWingBreachTarget(spawnX, spawnZ);
            targetX = flankDest[0];
            targetZ = flankDest[1];
        } else {
            int[] std = computeStandardFrontlineTarget(spawnX, spawnZ);
            targetX = std[0];
            targetZ = std[1];
        }

        // Never allow destination to land inside a lost enemy quadrant (clamp into spawning/surviving quadrant)
        targetX = Math.clamp(targetX, minX + 4, maxX - 4);
        targetZ = Math.clamp(targetZ, minZ + 4, maxZ - 4);
        if (lostMask != 0) {
            int destSx = (targetX >= centerX) ? 1 : 0;
            int destSz = (targetZ >= centerZ) ? 1 : 0;
            int destBitMask = 1 << (destSz * 2 + destSx);
            if ((lostMask & destBitMask) != 0) {
                int fallbackSx = (lastPickedSegment != null) ? lastPickedSegment.targetSx() : ((spawnX >= centerX) ? 1 : 0);
                int fallbackSz = (lastPickedSegment != null) ? lastPickedSegment.targetSz() : ((spawnZ >= centerZ) ? 1 : 0);
                if (!isQuadrantUnsettled(fallbackSx, fallbackSz) && (lostMask & (1 << (fallbackSz * 2 + fallbackSx))) != 0) {
                    for (int q = 0; q < 4; q++) {
                        if ((lostMask & (1 << q)) == 0) {
                            fallbackSx = q & 1;
                            fallbackSz = (q >> 1) & 1;
                            break;
                        }
                    }
                }
                int qMinX = minX + fallbackSx * 64 + 8;
                int qMaxX = minX + (fallbackSx + 1) * 64 - 9;
                int qMinZ = minZ + fallbackSz * 64 + 8;
                int qMaxZ = minZ + (fallbackSz + 1) * 64 - 9;
                targetX = Math.clamp(targetX, qMinX, qMaxX);
                targetZ = Math.clamp(targetZ, qMinZ, qMaxZ);
            }
        }

        // Clamp inside region (final safety)
        targetX = Math.clamp(targetX, minX + 4, maxX - 4);
        targetZ = Math.clamp(targetZ, minZ + 4, maxZ - 4);

        int dryY = EnemyEncounterSpawner.findDryLandSurfaceY(level, targetX, targetZ);
        if (dryY != Integer.MIN_VALUE) {
            return new BlockPos(targetX, dryY, targetZ);
        }

        // Search small radius for nearest dry land
        for (int r = 1; r <= 5; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    int tx = Math.clamp(targetX + dx, minX + 4, maxX - 4);
                    int tz = Math.clamp(targetZ + dz, minZ + 4, maxZ - 4);
                    int dy = EnemyEncounterSpawner.findDryLandSurfaceY(level, tx, tz);
                    if (dy != Integer.MIN_VALUE) {
                        return new BlockPos(tx, dy, tz);
                    }
                }
            }
        }

        int dryCenterY = EnemyEncounterSpawner.findDryLandSurfaceY(level, centerX, centerZ);
        return new BlockPos(centerX, dryCenterY != Integer.MIN_VALUE ? dryCenterY : 64, centerZ);
    }

    private boolean isSpawnHorizontalSegment(int spawnX, int spawnZ) {
        if (lastPickedSegment != null) {
            return lastPickedSegment.horizontal();
        }
        int distH = Math.min(Math.min(Math.abs(spawnZ - minZ), Math.abs(maxZ - spawnZ)), Math.abs(spawnZ - centerZ));
        int distV = Math.min(Math.min(Math.abs(spawnX - minX), Math.abs(maxX - spawnX)), Math.abs(spawnX - centerX));
        return distH <= distV;
    }

    private int[] computeFlankWingBreachTarget(int spawnX, int spawnZ) {
        // Surviving wing diagonal matches corner's Type 2 diagonal in the surviving wing quadrant,
        // while spawns marching inside the L-flank corner stay clear of the lost wing and opposite corner.
        int lostBit = Integer.numberOfTrailingZeros(lostMask);
        int lx = lostBit & 1;
        int lz = (lostBit >> 1) & 1;
        int cornerBit = cornerSz * 2 + cornerSx;
        boolean positiveDiag = (cornerBit == 0 || cornerBit == 3);

        boolean spawnInSurvivingWing = ((lx != cornerSx && ((spawnX >= centerX) ? 1 : 0) == cornerSx && ((spawnZ >= centerZ) ? 1 : 0) != cornerSz)
                || (lz != cornerSz && ((spawnZ >= centerZ) ? 1 : 0) == cornerSz && ((spawnX >= centerX) ? 1 : 0) != cornerSx));
        boolean horizontalSweep = isSpawnHorizontalSegment(spawnX, spawnZ);

        // If moving across the corner toward the surviving wing's edge or inside the surviving wing, target the wing diagonal
        boolean sweepsTowardWing = spawnInSurvivingWing
                || (lx == cornerSx && !horizontalSweep)
                || (lz == cornerSz && horizontalSweep);

        if (sweepsTowardWing) {
            int tx = horizontalSweep ? spawnX : (positiveDiag ? (maxX - (spawnZ - minZ)) : (minX + (spawnZ - minZ)));
            int tz = horizontalSweep ? (positiveDiag ? (maxZ - (spawnX - minX)) : (minZ + (spawnX - minX))) : spawnZ;
            int wingSx = (lx == cornerSx) ? (1 - cornerSx) : cornerSx;
            int wingSz = (lz == cornerSz) ? (1 - cornerSz) : cornerSz;
            int wMinX = minX + wingSx * 64 + 4;
            int wMaxX = minX + (wingSx + 1) * 64 - 5;
            int wMinZ = minZ + wingSz * 64 + 4;
            int wMaxZ = minZ + (wingSz + 1) * 64 - 5;
            return new int[]{Math.clamp(tx, wMinX, wMaxX), Math.clamp(tz, wMinZ, wMaxZ)};
        }

        // Squad marching inside the shared L-flank corner sweeps across the corner quadrant spaced along its spawn axis
        int cMinX = minX + cornerSx * 64 + 10;
        int cMaxX = minX + (cornerSx + 1) * 64 - 11;
        int cMinZ = minZ + cornerSz * 64 + 10;
        int cMaxZ = minZ + (cornerSz + 1) * 64 - 11;
        int baseX = (cornerSx == 0) ? (centerX - 10) : (centerX + 9);
        int baseZ = (cornerSz == 0) ? (centerZ - 10) : (centerZ + 9);
        int targetX = horizontalSweep ? spawnX : baseX;
        int targetZ = horizontalSweep ? baseZ : spawnZ;
        return new int[]{Math.clamp(targetX, cMinX, cMaxX), Math.clamp(targetZ, cMinZ, cMaxZ)};
    }

    private int[] computeStandardFrontlineTarget(int spawnX, int spawnZ) {
        boolean n = attackingBorders.contains(BorderSide.NORTH);
        boolean s = attackingBorders.contains(BorderSide.SOUTH);
        boolean w = attackingBorders.contains(BorderSide.WEST);
        boolean e = attackingBorders.contains(BorderSide.EAST);
        int count = attackingBorders.size();

        int targetX = centerX;
        int targetZ = centerZ;

        if (count == 1) {
            if (n) {
                int dx = (spawnX <= centerX) ? (spawnX - minX) : (maxX - spawnX);
                targetX = spawnX;
                targetZ = minZ + dx;
            } else if (s) {
                int dx = (spawnX <= centerX) ? (spawnX - minX) : (maxX - spawnX);
                targetX = spawnX;
                targetZ = maxZ - dx;
            } else if (w) {
                int dz = (spawnZ <= centerZ) ? (spawnZ - minZ) : (maxZ - spawnZ);
                targetX = minX + dz;
                targetZ = spawnZ;
            } else {
                int dz = (spawnZ <= centerZ) ? (spawnZ - minZ) : (maxZ - spawnZ);
                targetX = maxX - dz;
                targetZ = spawnZ;
            }
        } else if (count == 2) {
            if (n && w) {
                if (Math.abs(spawnZ - minZ) < Math.abs(spawnX - minX)) {
                    targetX = spawnX;
                    targetZ = maxZ - (spawnX - minX);
                } else {
                    targetX = maxX - (spawnZ - minZ);
                    targetZ = spawnZ;
                }
            } else if (n && e) {
                if (Math.abs(spawnZ - minZ) < Math.abs(maxX - spawnX)) {
                    targetX = spawnX;
                    targetZ = minZ + (spawnX - minX);
                } else {
                    targetX = minX + (spawnZ - minZ);
                    targetZ = spawnZ;
                }
            } else if (s && w) {
                if (Math.abs(maxZ - spawnZ) < Math.abs(spawnX - minX)) {
                    targetX = spawnX;
                    targetZ = minZ + (spawnX - minX);
                } else {
                    targetX = minX + (spawnZ - minZ);
                    targetZ = spawnZ;
                }
            } else if (s && e) {
                if (Math.abs(maxZ - spawnZ) < Math.abs(maxX - spawnX)) {
                    targetX = spawnX;
                    targetZ = maxZ - (spawnX - minX);
                } else {
                    targetX = maxX - (spawnZ - minZ);
                    targetZ = spawnZ;
                }
            } else {
                if (n && Math.abs(spawnZ - minZ) <= 10) {
                    int dx = (spawnX <= centerX) ? (spawnX - minX) : (maxX - spawnX);
                    targetX = spawnX;
                    targetZ = minZ + dx;
                } else if (s && Math.abs(maxZ - spawnZ) <= 10) {
                    int dx = (spawnX <= centerX) ? (spawnX - minX) : (maxX - spawnX);
                    targetX = spawnX;
                    targetZ = maxZ - dx;
                } else if (w && Math.abs(spawnX - minX) <= 10) {
                    int dz = (spawnZ <= centerZ) ? (spawnZ - minZ) : (maxZ - spawnZ);
                    targetX = minX + dz;
                    targetZ = spawnZ;
                } else {
                    int dz = (spawnZ <= centerZ) ? (spawnZ - minZ) : (maxZ - spawnZ);
                    targetX = maxX - dz;
                    targetZ = spawnZ;
                }
            }
        } else if (count == 3) {
            if (!s) {
                if (Math.abs(spawnZ - minZ) <= 10) {
                    targetX = spawnX;
                    targetZ = (spawnX <= centerX) ? (maxZ - (spawnX - minX)) : (minZ + (spawnX - minX));
                } else if (Math.abs(spawnX - minX) <= 10) {
                    targetX = (spawnZ >= centerZ) ? (minX + (maxZ - spawnZ)) : centerX;
                    targetZ = (spawnZ >= centerZ) ? spawnZ : centerZ;
                } else {
                    targetX = (spawnZ >= centerZ) ? (maxX - (maxZ - spawnZ)) : centerX;
                    targetZ = (spawnZ >= centerZ) ? spawnZ : centerZ;
                }
            } else if (!n) {
                if (Math.abs(maxZ - spawnZ) <= 10) {
                    targetX = spawnX;
                    targetZ = (spawnX <= centerX) ? (minZ + (spawnX - minX)) : (maxZ - (spawnX - minX));
                } else if (Math.abs(spawnX - minX) <= 10) {
                    targetX = (spawnZ <= centerZ) ? (minX + (spawnZ - minZ)) : centerX;
                    targetZ = (spawnZ <= centerZ) ? spawnZ : centerZ;
                } else {
                    targetX = (spawnZ <= centerZ) ? (maxX - (spawnZ - minZ)) : centerX;
                    targetZ = (spawnZ <= centerZ) ? spawnZ : centerZ;
                }
            } else if (!e) {
                if (Math.abs(spawnX - minX) <= 10) {
                    targetX = (spawnZ <= centerZ) ? (minX + (spawnZ - minZ)) : (minX + (maxZ - spawnZ));
                    targetZ = spawnZ;
                } else if (Math.abs(spawnZ - minZ) <= 10) {
                    targetX = (spawnX >= centerX) ? spawnX : centerX;
                    targetZ = (spawnX >= centerX) ? (minZ + (maxX - spawnX)) : centerZ;
                } else {
                    targetX = (spawnX >= centerX) ? spawnX : centerX;
                    targetZ = (spawnX >= centerX) ? (maxZ - (maxX - spawnX)) : centerZ;
                }
            } else {
                if (Math.abs(maxX - spawnX) <= 10) {
                    targetX = (spawnZ <= centerZ) ? (maxX - (spawnZ - minZ)) : (maxX - (maxZ - spawnZ));
                    targetZ = spawnZ;
                } else if (Math.abs(spawnZ - minZ) <= 10) {
                    targetX = (spawnX <= centerX) ? spawnX : centerX;
                    targetZ = (spawnX <= centerX) ? (minZ + (spawnX - minX)) : centerZ;
                } else {
                    targetX = (spawnX <= centerX) ? spawnX : centerX;
                    targetZ = (spawnX <= centerX) ? (maxZ - (spawnX - minX)) : centerZ;
                }
            }
        }
        return new int[]{targetX, targetZ};
    }

    /**
     * Picks a random valid dry-land spawn position on one of the active frontline spawn segments.
     */
    public BlockPos getRandomBorderSpawnPos(ServerLevel level, RandomSource random) {
        if (spawnSegments.isEmpty()) {
            return null;
        }

        for (int attempt = 0; attempt < 24; attempt++) {
            SpawnSegment seg = spawnSegments.get(random.nextInt(spawnSegments.size()));
            int span = Math.max(1, seg.spanEnd() - seg.spanStart() + 1);
            int coordAlong = seg.spanStart() + random.nextInt(span);
            int candX = seg.horizontal() ? coordAlong : seg.fixedCoord();
            int candZ = seg.horizontal() ? seg.fixedCoord() : coordAlong;

            int spawnY = EnemyEncounterSpawner.findDryLandSurfaceY(level, candX, candZ);
            if (spawnY != Integer.MIN_VALUE) {
                this.lastPickedSegment = seg;
                return new BlockPos(candX, spawnY, candZ);
            }
        }

        return null;
    }

    public int regionX() { return regionX; }
    public int regionZ() { return regionZ; }
    public int centerX() { return centerX; }
    public int centerZ() { return centerZ; }
    public List<BorderSide> attackingBorders() { return attackingBorders; }
}
