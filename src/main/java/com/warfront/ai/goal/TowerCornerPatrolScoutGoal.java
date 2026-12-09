package com.warfront.ai.goal;

import com.warfront.entity.AlliedFactionHelper;
import com.warfront.entity.PillagerScoutEntity;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.generator.ProceduralRegionGenerator;
import com.warfront.region.terrain.TerrainType;
import com.warfront.spawn.RegionScoutManager;
import com.warfront.spawn.TerrainSpawnDoctrine;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

/**
 * AI Goal for Pillager Scouts stationed on an elevated tower walkway or roof perimeter.
 *
 * Continuously patrols clockwise from corner to corner, stopping at each corner to
 * perform a spyglass scan across that outward quadrant while preserving the Scout's
 * wide detection cone, damage interruption, and Goat Horn reinforcement alert mechanics.
 */
public class TowerCornerPatrolScoutGoal extends Goal {

    private enum PatrolState {
        MOVING_TO_CORNER,
        SCANNING_QUADRANT,
        ALERTING
    }

    private final PillagerScoutEntity scout;
    private final List<BlockPos> cornerPositions;
    private final List<BlockPos> edgeRing;
    private final List<Boolean> isCornerRingStep;
    private final int[] cornerRingIndices;
    private final BlockPos towerCenter;
    private final List<UUID> interiorGarrisonUuids;
    private final int minY;

    private PatrolState state = PatrolState.MOVING_TO_CORNER;
    private int cornerIndex = 0;
    private int ringIndex = 0;
    private int stateTicks = 0;
    private int navigationStuckTicks = 0;
    private Player spottedPlayer = null;
    private Player detectedPlayer = null;
    private int playerExposureTicks = 0;

    public TowerCornerPatrolScoutGoal(
            PillagerScoutEntity scout,
            List<BlockPos> cornerPositions,
            BlockPos towerCenter,
            List<UUID> interiorGarrisonUuids
    ) {
        this.scout = scout;
        this.cornerPositions = new ArrayList<>(cornerPositions);
        this.edgeRing = new ArrayList<>();
        this.isCornerRingStep = new ArrayList<>();
        this.cornerRingIndices = new int[this.cornerPositions.size()];
        buildOuterEdgeRing();
        this.towerCenter = towerCenter;
        this.interiorGarrisonUuids = new ArrayList<>(interiorGarrisonUuids);
        int minCornerY = Integer.MAX_VALUE;
        for (BlockPos pos : this.cornerPositions) {
            minCornerY = Math.min(minCornerY, pos.getY());
        }
        this.minY = (minCornerY == Integer.MAX_VALUE) ? 0 : (minCornerY - 2);
        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    private void buildOuterEdgeRing() {
        int n = this.cornerPositions.size();
        if (n == 0) return;
        for (int i = 0; i < n; i++) {
            BlockPos a = this.cornerPositions.get(i).immutable();
            BlockPos b = this.cornerPositions.get((i + 1) % n).immutable();
            this.cornerRingIndices[i] = this.edgeRing.size();
            this.edgeRing.add(a);
            this.isCornerRingStep.add(true);

            int dx = b.getX() - a.getX();
            int dy = b.getY() - a.getY();
            int dz = b.getZ() - a.getZ();
            int steps = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)));
            for (int s = 1; s < steps; s++) {
                int sx = a.getX() + Math.round((float) (dx * s) / steps);
                int sy = a.getY() + Math.round((float) (dy * s) / steps);
                int sz = a.getZ() + Math.round((float) (dz * s) / steps);
                BlockPos stepPos = new BlockPos(sx, sy, sz);
                if (!stepPos.equals(a) && !stepPos.equals(b)) {
                    this.edgeRing.add(stepPos);
                    this.isCornerRingStep.add(false);
                }
            }
        }
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public boolean canUse() {
        if (!this.scout.isAlive() || this.cornerPositions.isEmpty()) {
            return false;
        }
        if (!hasAnyIntactCorner()) {
            return false;
        }
        if (this.scout.getTarget() != null && this.scout.getTarget().isAlive()) {
            return false;
        }
        return !this.scout.areDaggersDrawn();
    }

    @Override
    public boolean canContinueToUse() {
        if (!this.scout.isAlive()) {
            return false;
        }
        if (this.state == PatrolState.ALERTING) {
            return this.scout.getActionState() == PillagerScoutEntity.ACTION_ALERT;
        }
        return canUse();
    }

    @Override
    public void start() {
        this.state = PatrolState.MOVING_TO_CORNER;
        this.stateTicks = 0;
        this.navigationStuckTicks = 0;
        this.spottedPlayer = null;
        this.detectedPlayer = null;
        this.playerExposureTicks = 0;
        selectNearestOuterEdgeStep();
        advanceToIntactCorner();
    }

    @Override
    public void stop() {
        this.scout.getNavigation().stop();
        if (this.scout.getActionState() == PillagerScoutEntity.ACTION_LOOK
                || this.scout.getActionState() == PillagerScoutEntity.ACTION_ALERT) {
            this.scout.setActionState(PillagerScoutEntity.ACTION_NONE, 0);
        }
        this.spottedPlayer = null;
        this.playerExposureTicks = 0;
    }

    @Override
    public void tick() {
        if (this.scout.level().isClientSide) {
            return;
        }

        switch (this.state) {
            case MOVING_TO_CORNER -> tickMovingToCorner();
            case SCANNING_QUADRANT -> tickScanningQuadrant();
            case ALERTING -> tickAlerting();
        }
    }

    private void tickMovingToCorner() {
        if (this.scout.getActionState() != PillagerScoutEntity.ACTION_NONE) {
            return;
        }

        if (!advanceToIntactCorner() || this.edgeRing.isEmpty()) {
            this.scout.goalSelector.removeGoal(this);
            return;
        }

        BlockPos targetCorner = this.cornerPositions.get(this.cornerIndex);

        // Guard against falling off intact balcony walkway
        if (this.scout.getBlockY() < this.minY) {
            if (!isCornerIntact(targetCorner)) {
                this.scout.goalSelector.removeGoal(this);
                return;
            }
            this.scout.teleportTo(targetCorner.getX() + 0.5D, targetCorner.getY(), targetCorner.getZ() + 0.5D);
            this.scout.setDeltaMovement(0.0D, 0.0D, 0.0D);
            this.ringIndex = this.cornerRingIndices[this.cornerIndex];
            enterScanState(targetCorner);
            return;
        }

        BlockPos stepPos = this.edgeRing.get(this.ringIndex);
        boolean stepIsCorner = this.isCornerRingStep.get(this.ringIndex);

        double dx = this.scout.getX() - (stepPos.getX() + 0.5D);
        double dz = this.scout.getZ() - (stepPos.getZ() + 0.5D);
        double horizDistSq = dx * dx + dz * dz;
        double vertDiff = Math.abs(this.scout.getY() - stepPos.getY());

        if (stepIsCorner && horizDistSq <= 0.36D && vertDiff <= 1.0D) {
            this.cornerIndex = findCornerIndexForRingStep(this.ringIndex);
            enterScanState(stepPos);
            return;
        }
        if (!stepIsCorner && horizDistSq <= 0.42D && vertDiff <= 1.0D) {
            this.ringIndex = (this.ringIndex + 1) % this.edgeRing.size();
            this.navigationStuckTicks = 0;
            stepPos = this.edgeRing.get(this.ringIndex);
            dx = this.scout.getX() - (stepPos.getX() + 0.5D);
            dz = this.scout.getZ() - (stepPos.getZ() + 0.5D);
            horizDistSq = dx * dx + dz * dz;
            vertDiff = Math.abs(this.scout.getY() - stepPos.getY());
        }

        this.navigationStuckTicks++;
        if (this.navigationStuckTicks > 160) {
            // Skip to next corner if current path was obstructed by fire or damage
            this.navigationStuckTicks = 0;
            this.cornerIndex = (this.cornerIndex + 1) % this.cornerPositions.size();
            this.ringIndex = this.cornerRingIndices[this.cornerIndex];
            return;
        }

        if (vertDiff <= 0.5D && horizDistSq <= 2.56D
                && isWalkableBalconyTile(stepPos)
                && hasClearStraightStep(stepPos)) {
            this.scout.getNavigation().stop();
            this.scout.getMoveControl().setWantedPosition(
                    stepPos.getX() + 0.5D, stepPos.getY(), stepPos.getZ() + 0.5D, 0.90D);
            this.scout.getLookControl().setLookAt(
                    stepPos.getX() + 0.5D, this.scout.getEyeY(), stepPos.getZ() + 0.5D, 30.0F, 30.0F);
        } else {
            BlockPos navTarget = isWalkableBalconyTile(stepPos) ? stepPos : targetCorner;
            if (this.scout.getNavigation().isDone() || this.navigationStuckTicks % 15 == 1) {
                this.scout.getNavigation().moveTo(
                        navTarget.getX() + 0.5D, navTarget.getY(), navTarget.getZ() + 0.5D, 1.0D);
            }
        }

        // Also scan forward outward while patrolling between corners
        if (this.navigationStuckTicks % 4 == 0) {
            Player candidate = scanForHostilePlayer(this.scout, true);
            if (candidate != null) {
                this.spottedPlayer = candidate;
                this.playerExposureTicks += 4;
                if (this.playerExposureTicks >= ScoutReconGoal.REQUIRED_EXPOSURE_TICKS) {
                    enterAlertState(candidate);
                }
            } else {
                this.playerExposureTicks = 0;
                this.spottedPlayer = null;
            }
        }
    }

    private void enterScanState(BlockPos corner) {
        this.state = PatrolState.SCANNING_QUADRANT;
        this.stateTicks = ScoutReconGoal.LOOK_DURATION_TICKS;
        this.navigationStuckTicks = 0;
        this.spottedPlayer = null;
        this.playerExposureTicks = 0;
        this.scout.getNavigation().stop();
        faceOutwardQuadrant(corner);
        this.scout.setActionState(PillagerScoutEntity.ACTION_LOOK, ScoutReconGoal.LOOK_DURATION_TICKS + 20);
    }

    private void tickScanningQuadrant() {
        // Interrupted by damage or external action override
        if (this.scout.getActionState() != PillagerScoutEntity.ACTION_LOOK) {
            this.state = PatrolState.MOVING_TO_CORNER;
            this.spottedPlayer = null;
            this.playerExposureTicks = 0;
            return;
        }

        this.scout.getNavigation().stop();
        BlockPos corner = this.cornerPositions.get(this.cornerIndex);
        faceOutwardQuadrant(corner);
        this.stateTicks--;

        Player candidate = null;
        if (this.stateTicks % 4 == 0 || this.stateTicks <= 0) {
            candidate = scanForHostilePlayer(this.scout, true);
            if (candidate != null) {
                this.spottedPlayer = candidate;
                this.playerExposureTicks += 4;
                if (this.playerExposureTicks >= ScoutReconGoal.REQUIRED_EXPOSURE_TICKS) {
                    enterAlertState(candidate);
                    return;
                }
            } else {
                this.playerExposureTicks = 0;
                this.spottedPlayer = null;
            }
        }

        if (this.stateTicks <= 0) {
            if (this.spottedPlayer != null && this.spottedPlayer.isAlive()
                    && (this.playerExposureTicks >= ScoutReconGoal.REQUIRED_EXPOSURE_TICKS || candidate != null)) {
                enterAlertState(this.spottedPlayer);
            } else {
                this.scout.setActionState(PillagerScoutEntity.ACTION_NONE, 0);
                this.cornerIndex = (this.cornerIndex + 1) % this.cornerPositions.size();
                if (!this.edgeRing.isEmpty()) {
                    this.ringIndex = (this.ringIndex + 1) % this.edgeRing.size();
                }
                this.state = PatrolState.MOVING_TO_CORNER;
                this.spottedPlayer = null;
                this.playerExposureTicks = 0;
            }
        }
    }

    private void enterAlertState(Player player) {
        if (startHornAlertOrEngage(this.scout, player, this.interiorGarrisonUuids)) {
            this.state = PatrolState.ALERTING;
            this.detectedPlayer = player;
            this.stateTicks = ScoutReconGoal.ALERT_HORN_DURATION_TICKS;
        } else {
            this.state = PatrolState.MOVING_TO_CORNER;
            this.detectedPlayer = null;
            this.spottedPlayer = null;
        }
    }

    /**
     * Alerts living garrison allies, sounds the Goat Horn + triggers reinforcements when off cooldown,
     * and returns true if the Scout entered the 60-tick ACTION_ALERT horn sequence (false if engaging directly).
     */
    public static boolean startHornAlertOrEngage(PillagerScoutEntity scout, Player player, List<UUID> allyUuids) {
        if (scout.level() instanceof ServerLevel sl && player != null && player.isAlive() && allyUuids != null) {
            for (UUID uuid : allyUuids) {
                if (!uuid.equals(scout.getUUID())
                        && sl.getEntity(uuid) instanceof Mob ally
                        && ally.isAlive()
                        && ally.getTarget() == null) {
                    ally.setTarget(player);
                }
            }
        }

        int rx = Math.floorDiv(scout.getBlockX(), 128);
        int rz = Math.floorDiv(scout.getBlockZ(), 128);
        int localX = Math.floorMod(scout.getBlockX(), 128);
        int localZ = Math.floorMod(scout.getBlockZ(), 128);
        int sx = localX >= 64 ? 1 : 0;
        int sz = localZ >= 64 ? 1 : 0;

        boolean canCallReinforcements = scout.level() instanceof ServerLevel sl
                && RegionData.get(sl).subRegionAt(rx, rz, sx, sz).owner() == Faction.PILLAGER_CONQUERORS
                && !RegionScoutManager.isReinforcementOnCooldown(sl, scout.level().getGameTime(), rx, rz, sx, sz);

        if (!canCallReinforcements) {
            scout.getNavigation().stop();
            scout.setActionState(PillagerScoutEntity.ACTION_NONE, 0);
            scout.setDaggersDrawn(true);
            scout.setActionState(PillagerScoutEntity.ACTION_UNSHEATHE, 18);
            scout.setTarget(player);
            return false;
        }

        scout.getNavigation().stop();
        scout.setActionState(PillagerScoutEntity.ACTION_ALERT, ScoutReconGoal.ALERT_HORN_DURATION_TICKS + 20);
        scout.getLookControl().setLookAt(player, 40.0F, 40.0F);

        scout.level().playSound(
                null,
                scout.blockPosition(),
                SoundEvents.GOAT_HORN_SOUND_VARIANTS.get(2).value(),
                SoundSource.HOSTILE,
                16.0F,
                1.0F
        );

        player.displayClientMessage(Component.translatable("chat.warfront.scout.spotted"), true);

        if (scout.level() instanceof ServerLevel sl) {
            sl.sendParticles(
                    ParticleTypes.ANGRY_VILLAGER,
                    scout.getX(),
                    scout.getY() + 2.0D,
                    scout.getZ(),
                    8,
                    0.35D, 0.35D, 0.35D, 0.02D
            );
            RegionScoutManager.triggerScoutReinforcements(sl, rx, rz, sx, sz, player);
        }
        return true;
    }

    private void tickAlerting() {
        this.scout.getNavigation().stop();
        if (this.detectedPlayer != null && this.detectedPlayer.isAlive()) {
            this.scout.getLookControl().setLookAt(this.detectedPlayer, 30.0F, 30.0F);
        }

        this.stateTicks--;
        if (this.stateTicks <= 0) {
            this.scout.setActionState(PillagerScoutEntity.ACTION_NONE, 0);
            this.scout.setDaggersDrawn(true);
            this.scout.setActionState(PillagerScoutEntity.ACTION_UNSHEATHE, 18);

            if (this.detectedPlayer != null && this.detectedPlayer.isAlive()) {
                this.scout.setTarget(this.detectedPlayer);
            }

            this.state = PatrolState.MOVING_TO_CORNER;
            this.detectedPlayer = null;
            this.spottedPlayer = null;
            this.playerExposureTicks = 0;
        }
    }

    private void faceOutwardQuadrant(BlockPos corner) {
        double dx = corner.getX() - this.towerCenter.getX();
        double dz = corner.getZ() - this.towerCenter.getZ();
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 0.001D) {
            dx = 0.0D;
            dz = 1.0D;
        } else {
            dx /= len;
            dz /= len;
        }
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        this.scout.setYRot(yaw);
        this.scout.setYHeadRot(yaw);
        this.scout.setYBodyRot(yaw);
        this.scout.getLookControl().setLookAt(
                this.scout.getX() + dx * 12.0D,
                this.scout.getEyeY() - 2.0D,
                this.scout.getZ() + dz * 12.0D,
                40.0F,
                40.0F
        );
    }

    public static Player scanForHostilePlayer(PillagerScoutEntity scout) {
        return scanForHostilePlayer(scout, false);
    }

    /**
     * Scans for hostile non-creative, non-spectator players inside the Scout's 150-degree
     * horizontal spyglass cone with line of sight. When {@code elevatedTowerWatch} is true,
     * grants extended lookout range and parapet-aware sightlines over waist-high balcony fences.
     */
    public static Player scanForHostilePlayer(PillagerScoutEntity scout, boolean elevatedTowerWatch) {
        Player closest = null;
        double closestDistSq = Double.MAX_VALUE;

        Vec3 scoutPos = scout.getEyePosition();
        Vec3 lookVec = scout.getViewVector(1.0F);
        double lookHorizLen = Math.sqrt(lookVec.x * lookVec.x + lookVec.z * lookVec.z);
        if (lookHorizLen < 0.0001D) {
            return null;
        }

        double effectiveScanRange = elevatedTowerWatch
                ? Math.max(58.0D, getEffectiveScanRange(scout))
                : getEffectiveScanRange(scout);
        double effectiveScanRangeSq = effectiveScanRange * effectiveScanRange;

        for (Player player : scout.level().players()) {
            if (!player.isAlive() || player.isSpectator() || player.isCreative()) {
                continue;
            }
            if (AlliedFactionHelper.isAllied(scout, player)) {
                continue;
            }

            double distSq = scout.distanceToSqr(player);
            if (distSq > effectiveScanRangeSq) {
                continue;
            }
            boolean hasSight = elevatedTowerWatch
                    ? hasClearLookoutSight(scout, player)
                    : scout.hasLineOfSight(player);
            if (!hasSight) {
                continue;
            }

            Vec3 toPlayer = player.getEyePosition().subtract(scoutPos);
            double toPlayerHorizLen = Math.sqrt(toPlayer.x * toPlayer.x + toPlayer.z * toPlayer.z);
            if (toPlayerHorizLen < 0.0001D) {
                return player;
            }

            double dot = (lookVec.x * toPlayer.x + lookVec.z * toPlayer.z) / (lookHorizLen * toPlayerHorizLen);
            if (dot >= ScoutReconGoal.HORIZONTAL_COS_HALF_ANGLE && distSq < closestDistSq) {
                closestDistSq = distSq;
                closest = player;
            }
        }

        return closest;
    }

    private static boolean hasClearLookoutSight(PillagerScoutEntity scout, Player player) {
        if (scout.hasLineOfSight(player)) {
            return true;
        }

        Vec3 scoutEye = scout.getEyePosition();
        Vec3 playerEye = player.getEyePosition();
        double dx = playerEye.x - scoutEye.x;
        double dz = playerEye.z - scoutEye.z;
        double horizLen = Math.sqrt(dx * dx + dz * dz);
        if (horizLen < 0.01D) {
            return false;
        }

        // Step outward over the waist-high balcony fence & corner balustrade at eye height
        Vec3 stepEnd = new Vec3(
                scoutEye.x + (dx / horizLen) * 1.65D,
                scoutEye.y,
                scoutEye.z + (dz / horizLen) * 1.65D
        );
        HitResult parapetCheck = scout.level().clip(new ClipContext(
                scoutEye, stepEnd, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, scout));
        if (parapetCheck.getType() != HitResult.Type.MISS) {
            return false;
        }

        Vec3 vantage = new Vec3(stepEnd.x, scoutEye.y + 0.25D, stepEnd.z);
        HitResult skyToEye = scout.level().clip(new ClipContext(
                vantage, playerEye, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, scout));
        return skyToEye.getType() == HitResult.Type.MISS;
    }

    public static double getEffectiveScanRange(PillagerScoutEntity scout) {
        int y = scout.getBlockY();
        if (y >= 105) {
            return 40.0D;
        }
        if (scout.level() instanceof ServerLevel sl) {
            Holder<Biome> biome = ProceduralRegionGenerator.sampleBiomeFast(sl, scout.getBlockX(), y, scout.getBlockZ());
            TerrainType terrain = TerrainType.fromBiome(biome);
            return TerrainSpawnDoctrine.getScoutScanRange(terrain, y);
        }
        return ScoutReconGoal.SCAN_RANGE_BLOCKS;
    }

    private void selectNearestOuterEdgeStep() {
        if (this.edgeRing.isEmpty()) return;
        int bestIdx = 0;
        double bestDistSq = Double.MAX_VALUE;
        for (int i = 0; i < this.edgeRing.size(); i++) {
            BlockPos tile = this.edgeRing.get(i);
            if (!isWalkableBalconyTile(tile)) continue;
            double dx = this.scout.getX() - (tile.getX() + 0.5D);
            double dz = this.scout.getZ() - (tile.getZ() + 0.5D);
            double d = dx * dx + dz * dz;
            if (d < bestDistSq) {
                bestDistSq = d;
                bestIdx = i;
            }
        }
        // Step forward by 1 tile if already standing right on an intermediate ring tile
        if (bestDistSq <= 0.36D && !this.isCornerRingStep.get(bestIdx)) {
            bestIdx = (bestIdx + 1) % this.edgeRing.size();
        }
        this.ringIndex = bestIdx;
        this.cornerIndex = findUpcomingCornerIndex(bestIdx);
    }

    private int findCornerIndexForRingStep(int ringIdx) {
        for (int i = 0; i < this.cornerRingIndices.length; i++) {
            if (this.cornerRingIndices[i] == ringIdx) {
                return i;
            }
        }
        return this.cornerIndex;
    }

    private int findUpcomingCornerIndex(int ringIdx) {
        for (int i = 0; i < this.cornerRingIndices.length; i++) {
            if (this.cornerRingIndices[i] >= ringIdx) {
                return i;
            }
        }
        return 0;
    }

    private boolean isWalkableBalconyTile(BlockPos pos) {
        if (!this.scout.level().hasChunkAt(pos)) {
            return true;
        }
        BlockState support = this.scout.level().getBlockState(pos.below());
        if (support.isAir() || !support.blocksMotion()) {
            return false;
        }
        return !this.scout.level().getBlockState(pos).blocksMotion()
                && !this.scout.level().getBlockState(pos.above()).blocksMotion();
    }

    private boolean hasClearStraightStep(BlockPos targetTile) {
        double midX = (this.scout.getX() + targetTile.getX() + 0.5D) * 0.5D;
        double midZ = (this.scout.getZ() + targetTile.getZ() + 0.5D) * 0.5D;
        BlockPos midFoot = BlockPos.containing(midX, targetTile.getY(), midZ);
        if (!this.scout.level().hasChunkAt(midFoot)) {
            return true;
        }
        return !this.scout.level().getBlockState(midFoot).blocksMotion()
                && !this.scout.level().getBlockState(midFoot.above()).blocksMotion();
    }

    private boolean isCornerIntact(BlockPos corner) {
        if (!this.scout.level().hasChunkAt(corner)) {
            return true;
        }
        BlockState support = this.scout.level().getBlockState(corner.below());
        return !support.isAir() && support.blocksMotion();
    }

    private boolean hasAnyIntactCorner() {
        for (BlockPos corner : this.cornerPositions) {
            if (isCornerIntact(corner)) {
                return true;
            }
        }
        return false;
    }

    private boolean advanceToIntactCorner() {
        for (int i = 0; i < this.cornerPositions.size(); i++) {
            int idx = (this.cornerIndex + i) % this.cornerPositions.size();
            if (isCornerIntact(this.cornerPositions.get(idx))) {
                if (idx != this.cornerIndex) {
                    this.cornerIndex = idx;
                    if (this.cornerRingIndices.length > idx) {
                        this.ringIndex = this.cornerRingIndices[idx];
                    }
                }
                return true;
            }
        }
        return false;
    }
}
