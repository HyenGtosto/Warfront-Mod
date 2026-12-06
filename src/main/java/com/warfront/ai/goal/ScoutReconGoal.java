package com.warfront.ai.goal;

import com.warfront.entity.AlliedFactionHelper;
import com.warfront.entity.PillagerScoutEntity;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.spawn.EnemyEncounterSpawner;
import com.warfront.spawn.RegionScoutManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * AI Goal for Pillager Scout Reconnaissance:
 *
 * Behavior:
 *   1. Swiftly navigates through its assigned region (128×128 blocks) between strategic vantage waypoints.
 *   2. Every 20–30 seconds (or upon reaching a waypoint), stops and enters the "Look" state (~82 ticks / 4.125s).
 *   3. During "Look", the Scout raises its spyglass and scans the horizon with a 150-degree horizontal field of view.
 *   4. Taking damage during "Look" interrupts the scan immediately (Option 2A), drawing daggers without sounding the horn.
 *   5. If a player is detected within the 150° arc and 30-block range with line of sight at the conclusion of the look:
 *      - Enters Horn state (60 ticks / 3.0s).
 *      - Holds a Goat Horn and plays "Seek" (item.goat_horn.sound.2).
 *      - Calls SubregionPatrolManager to trigger coordinated squad reinforcements in its current subregion.
 *      - Once the horn finishes, draws daggers and engages the player in melee combat to stall them (Option 1B).
 */
public class ScoutReconGoal extends Goal {

    public static final int LOOK_DURATION_TICKS = 82; // 4.125s animation length
    public static final int LOOK_COOLDOWN_TICKS = 10 * 20; // 10 seconds = 200 ticks
    public static final int ALERT_HORN_DURATION_TICKS = 60; // 3.0s horn alert
    public static final int REQUIRED_EXPOSURE_TICKS = 12; // ~0.6s exposure in 150° cone required to trigger alarm
    public static final double SCAN_RANGE_BLOCKS = 30.0D;
    public static final double SCAN_RANGE_SQ = SCAN_RANGE_BLOCKS * SCAN_RANGE_BLOCKS;
    // 150 degree frontal arc: cos(75°) ≈ 0.258819
    public static final double HORIZONTAL_COS_HALF_ANGLE = Math.cos(Math.toRadians(75.0D));
    public static final double MOVING_SIGHT_RANGE_BLOCKS = 16.0D;
    public static final double MOVING_COS_HALF_ANGLE = Math.cos(Math.toRadians(60.0D));
    private static final double LOOK_SWEEP_HALF_ANGLE_DEG = 70.0D;

    private final PillagerScoutEntity scout;
    private BlockPos currentWaypoint = null;
    private int stateTicks = 0;
    private int moveTicks = 0;
    private int lookCooldownTicks = 0;
    private Player detectedPlayer = null;
    private Player spottedPlayer = null;
    private int playerExposureTicks = 0;
    private double lookCenterAngleRad = 0.0D;
    private double lookSweepDirection = 1.0D;
    private boolean forcedLookDirection = false;

    private enum ReconSubState {
        MOVING,
        LOOKING,
        ALERTING
    }

    private ReconSubState currentState = ReconSubState.MOVING;

    public ScoutReconGoal(PillagerScoutEntity scout) {
        this.scout = scout;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public boolean canUse() {
        if (!this.scout.isAlive()) return false;
        if (this.scout.isAmbushScout()) return false;
        // Yield if already engaged in combat
        if (this.scout.getTarget() != null && this.scout.getTarget().isAlive()) return false;
        if (this.scout.areDaggersDrawn()) return false;
        return true;
    }

    @Override
    public boolean canContinueToUse() {
        if (!this.scout.isAlive()) return false;
        // If actively sounding the horn, allow alert to conclude unless interrupted by damage
        if (this.currentState == ReconSubState.ALERTING) {
            return this.scout.getActionState() == PillagerScoutEntity.ACTION_ALERT;
        }
        if (this.scout.getTarget() != null && this.scout.getTarget().isAlive()) return false;
        if (this.scout.areDaggersDrawn()) return false;
        return true;
    }

    @Override
    public void start() {
        this.currentState = ReconSubState.MOVING;
        this.moveTicks = 0;
        this.stateTicks = 0;
        this.lookCooldownTicks = 0;
        this.detectedPlayer = null;
        this.spottedPlayer = null;
        this.playerExposureTicks = 0;
        this.forcedLookDirection = false;
        pickNextRegionWaypoint();
    }

    @Override
    public void stop() {
        this.scout.getNavigation().stop();
        if (this.scout.getActionState() == PillagerScoutEntity.ACTION_LOOK ||
            this.scout.getActionState() == PillagerScoutEntity.ACTION_ALERT) {
            this.scout.setActionState(PillagerScoutEntity.ACTION_NONE, 0);
        }
        this.spottedPlayer = null;
        this.playerExposureTicks = 0;
        this.forcedLookDirection = false;
    }

    @Override
    public void tick() {
        if (this.scout.level().isClientSide) return;

        switch (this.currentState) {
            case MOVING -> tickMoving();
            case LOOKING -> tickLooking();
            case ALERTING -> tickAlerting();
        }
    }

    private void tickMoving() {
        this.moveTicks++;
        if (this.lookCooldownTicks > 0) {
            this.lookCooldownTicks--;
        }

        // If interrupted by damage, scout state changes outside this goal
        if (this.scout.getActionState() != PillagerScoutEntity.ACTION_NONE) {
            return;
        }

        // Close-range frontal check while moving so sprinting past a Scout stops and focuses on them
        if (this.moveTicks % 4 == 0) {
            Player glimpsed = scanForHostilePlayer(MOVING_SIGHT_RANGE_BLOCKS, MOVING_COS_HALF_ANGLE);
            if (glimpsed != null) {
                this.forcedLookDirection = true;
                this.lookCenterAngleRad = Math.atan2(
                        glimpsed.getZ() - this.scout.getZ(),
                        glimpsed.getX() - this.scout.getX());
                enterLookState();
                return;
            }
        }

        boolean arrivedAtWaypoint = this.currentWaypoint == null || this.scout.blockPosition().closerThan(this.currentWaypoint, 3.5D);

        // Can enter look state if 10-second cooldown has expired and either arrived at waypoint or moved for 10 seconds
        if (this.lookCooldownTicks <= 0 && (arrivedAtWaypoint || this.moveTicks >= LOOK_COOLDOWN_TICKS)) {
            this.forcedLookDirection = false;
            enterLookState();
            return;
        }

        // If arrived at waypoint before cooldown has expired, pick next waypoint to keep moving
        if (arrivedAtWaypoint) {
            pickNextRegionWaypoint();
        }

        if (this.scout.getNavigation().isDone() || this.moveTicks % 40 == 0) {
            this.scout.getNavigation().moveTo(
                    this.currentWaypoint.getX() + 0.5D,
                    this.currentWaypoint.getY(),
                    this.currentWaypoint.getZ() + 0.5D,
                    1.20D
            );
        }
    }

    private void enterLookState() {
        this.currentState = ReconSubState.LOOKING;
        this.stateTicks = LOOK_DURATION_TICKS;
        this.spottedPlayer = null;
        this.playerExposureTicks = 0;
        if (!this.forcedLookDirection) {
            this.lookCenterAngleRad = chooseBestLookAngleRad();
        }
        this.lookSweepDirection = this.scout.getRandom().nextBoolean() ? 1.0D : -1.0D;
        double startAngle = this.forcedLookDirection
                ? this.lookCenterAngleRad
                : this.lookCenterAngleRad + this.lookSweepDirection * Math.toRadians(-LOOK_SWEEP_HALF_ANGLE_DEG);
        this.scout.getNavigation().stop();
        this.scout.setActionState(PillagerScoutEntity.ACTION_LOOK, LOOK_DURATION_TICKS + 20);
        this.scout.getLookControl().setLookAt(
                this.scout.getX() + Math.cos(startAngle) * 16.0D,
                this.scout.getEyeY(),
                this.scout.getZ() + Math.sin(startAngle) * 16.0D,
                25.0F,
                25.0F
        );
    }

    private void tickLooking() {
        // Option 2A: Check if interrupted by damage or external force
        if (this.scout.getActionState() != PillagerScoutEntity.ACTION_LOOK) {
            this.currentState = ReconSubState.MOVING;
            this.moveTicks = 0;
            this.lookCooldownTicks = LOOK_COOLDOWN_TICKS;
            this.spottedPlayer = null;
            this.playerExposureTicks = 0;
            this.forcedLookDirection = false;
            pickNextRegionWaypoint();
            return;
        }

        this.scout.getNavigation().stop();
        this.stateTicks--;

        double progress = Math.clamp(
                1.0D - ((double) this.stateTicks / (double) LOOK_DURATION_TICKS),
                0.0D,
                1.0D
        );
        double targetAngle;
        if (this.forcedLookDirection) {
            if (progress < 0.25D) {
                targetAngle = this.lookCenterAngleRad;
            } else {
                double sweepT = (progress - 0.25D) / 0.75D;
                double offsetRad = this.lookSweepDirection * Math.toRadians(-45.0D + 90.0D * sweepT);
                targetAngle = this.lookCenterAngleRad + offsetRad;
            }
        } else {
            double offsetRad = this.lookSweepDirection
                    * Math.toRadians(-LOOK_SWEEP_HALF_ANGLE_DEG + (2.0D * LOOK_SWEEP_HALF_ANGLE_DEG) * progress);
            targetAngle = this.lookCenterAngleRad + offsetRad;
        }
        this.scout.getLookControl().setLookAt(
                this.scout.getX() + Math.cos(targetAngle) * 16.0D,
                this.scout.getEyeY(),
                this.scout.getZ() + Math.sin(targetAngle) * 16.0D,
                20.0F,
                20.0F
        );

        // Accumulate player exposure in the 150-degree arc with line-of-sight and fire alarm once lock threshold completes
        Player candidate = null;
        if (this.stateTicks % 2 == 0 || this.stateTicks <= 0) {
            candidate = scanForHostilePlayer();
            if (candidate != null) {
                this.spottedPlayer = candidate;
                this.playerExposureTicks += 2;
                if (this.spottedPlayer.isAlive() && this.playerExposureTicks >= REQUIRED_EXPOSURE_TICKS) {
                    this.forcedLookDirection = false;
                    enterAlertState(this.spottedPlayer);
                    return;
                }
            }
        }

        if (this.stateTicks <= 0) {
            this.forcedLookDirection = false;
            if (this.spottedPlayer != null && this.spottedPlayer.isAlive()
                    && (this.playerExposureTicks >= REQUIRED_EXPOSURE_TICKS || candidate != null)) {
                enterAlertState(this.spottedPlayer);
            } else {
                // Clear horizon: resume swift patrol with 10-second cooldown
                this.scout.setActionState(PillagerScoutEntity.ACTION_NONE, 0);
                this.currentState = ReconSubState.MOVING;
                this.moveTicks = 0;
                this.lookCooldownTicks = LOOK_COOLDOWN_TICKS;
                this.spottedPlayer = null;
                this.playerExposureTicks = 0;
                pickNextRegionWaypoint();
            }
        }
    }

    private void enterAlertState(Player player) {
        int rx = Math.floorDiv(this.scout.getBlockX(), 128);
        int rz = Math.floorDiv(this.scout.getBlockZ(), 128);
        int localX = Math.floorMod(this.scout.getBlockX(), 128);
        int localZ = Math.floorMod(this.scout.getBlockZ(), 128);
        int sx = localX >= 64 ? 1 : 0;
        int sz = localZ >= 64 ? 1 : 0;

        boolean canCallReinforcements = this.scout.level() instanceof ServerLevel sl
                && RegionData.get(sl).subRegionAt(rx, rz, sx, sz).owner() == Faction.PILLAGER_CONQUERORS
                && !RegionScoutManager.isReinforcementOnCooldown(sl, this.scout.level().getGameTime(), rx, rz, sx, sz);

        // If outside Pillager territory or reinforcement call is on cooldown in this subregion, bypass horn alarm and engage directly
        if (!canCallReinforcements) {
            this.scout.getNavigation().stop();
            this.scout.setActionState(PillagerScoutEntity.ACTION_NONE, 0);
            this.scout.setDaggersDrawn(true);
            this.scout.setActionState(PillagerScoutEntity.ACTION_UNSHEATHE, 18);
            this.scout.setTarget(player);
            this.currentState = ReconSubState.MOVING;
            this.moveTicks = 0;
            this.detectedPlayer = null;
            this.spottedPlayer = null;
            return;
        }

        this.currentState = ReconSubState.ALERTING;
        this.detectedPlayer = player;
        this.stateTicks = ALERT_HORN_DURATION_TICKS;

        this.scout.getNavigation().stop();
        this.scout.setActionState(PillagerScoutEntity.ACTION_ALERT, ALERT_HORN_DURATION_TICKS + 20);

        // Face the detected threat
        this.scout.getLookControl().setLookAt(player, 40.0F, 40.0F);

        // Play Goat Horn "Seek" sound (item.goat_horn.sound.2) with 16.0F volume (subregion-wide audible)
        this.scout.level().playSound(
                null,
                this.scout.blockPosition(),
                SoundEvents.GOAT_HORN_SOUND_VARIANTS.get(2).value(),
                SoundSource.HOSTILE,
                16.0F,
                1.0F
        );

        // Notify spotted player
        player.displayClientMessage(
                net.minecraft.network.chat.Component.translatable("chat.warfront.scout.spotted"),
                true
        );

        // Particle alert cue
        if (this.scout.level() instanceof ServerLevel sl) {
            sl.sendParticles(
                    ParticleTypes.ANGRY_VILLAGER,
                    this.scout.getX(),
                    this.scout.getY() + 2.0D,
                    this.scout.getZ(),
                    8,
                    0.35D, 0.35D, 0.35D, 0.02D
            );
            RegionScoutManager.triggerScoutReinforcements(sl, rx, rz, sx, sz, player);
        }
    }

    private void tickAlerting() {
        this.scout.getNavigation().stop();
        if (this.detectedPlayer != null && this.detectedPlayer.isAlive()) {
            this.scout.getLookControl().setLookAt(this.detectedPlayer, 30.0F, 30.0F);
        }

        this.stateTicks--;
        if (this.stateTicks <= 0) {
            // Horn sequence completed! Draw daggers and engage player in melee to stall them
            this.scout.setActionState(PillagerScoutEntity.ACTION_NONE, 0);
            this.scout.setDaggersDrawn(true);
            this.scout.setActionState(PillagerScoutEntity.ACTION_UNSHEATHE, 18);

            if (this.detectedPlayer != null && this.detectedPlayer.isAlive()) {
                this.scout.setTarget(this.detectedPlayer);
            }

            this.currentState = ReconSubState.MOVING;
            this.moveTicks = 0;
            this.detectedPlayer = null;
            this.spottedPlayer = null;
            this.playerExposureTicks = 0;
        }
    }

    private Player scanForHostilePlayer() {
        return scanForHostilePlayer(getEffectiveScanRange(), HORIZONTAL_COS_HALF_ANGLE);
    }

    /**
     * Evaluates all players within range for horizontal field of view and line-of-sight.
     */
    private Player scanForHostilePlayer(double rangeBlocks, double cosHalfAngle) {
        Player closest = null;
        double closestDistSq = Double.MAX_VALUE;

        Vec3 scoutPos = this.scout.getEyePosition();
        Vec3 lookVec = this.scout.getViewVector(1.0F);
        double lookHorizLen = Math.sqrt(lookVec.x * lookVec.x + lookVec.z * lookVec.z);
        if (lookHorizLen < 0.0001D) {
            return null;
        }

        double effectiveScanRangeSq = rangeBlocks * rangeBlocks;

        for (Player player : this.scout.level().players()) {
            if (!player.isAlive() || player.isSpectator() || player.isCreative()) {
                continue;
            }
            if (AlliedFactionHelper.isAllied(this.scout, player)) {
                continue;
            }

            double distSq = this.scout.distanceToSqr(player);
            if (distSq > effectiveScanRangeSq) {
                continue;
            }

            if (!this.scout.hasLineOfSight(player)) {
                continue;
            }

            Vec3 toPlayer = player.getEyePosition().subtract(scoutPos);
            double toPlayerHorizLen = Math.sqrt(toPlayer.x * toPlayer.x + toPlayer.z * toPlayer.z);
            if (toPlayerHorizLen < 0.0001D) {
                return player; // Right on top of scout
            }

            double dot = (lookVec.x * toPlayer.x + lookVec.z * toPlayer.z) / (lookHorizLen * toPlayerHorizLen);
            if (dot >= cosHalfAngle) {
                if (distSq < closestDistSq) {
                    closestDistSq = distSq;
                    closest = player;
                }
            }
        }

        return closest;
    }

    private double chooseBestLookAngleRad() {
        Vec3 eyePos = this.scout.getEyePosition();
        CompoundTag data = this.scout.getPersistentData();
        int curRx = Math.floorDiv(this.scout.getBlockX(), 128);
        int curRz = Math.floorDiv(this.scout.getBlockZ(), 128);
        int rx = data.contains("originRegionX") ? data.getInt("originRegionX") : curRx;
        int rz = data.contains("originRegionZ") ? data.getInt("originRegionZ") : curRz;

        double regCenterX = rx * 128 + 64.0D;
        double regCenterZ = rz * 128 + 64.0D;
        double toCenterX = regCenterX - this.scout.getX();
        double toCenterZ = regCenterZ - this.scout.getZ();
        double toCenterLen = Math.hypot(toCenterX, toCenterZ);
        boolean nearRegionEdge = Math.abs(toCenterX) >= 24.0D || Math.abs(toCenterZ) >= 24.0D;

        Player nearbyPlayer = findNearestActiveHostilePlayer(rx, rz, 64.0D);
        double toPlayerX = 0.0D;
        double toPlayerZ = 0.0D;
        double toPlayerLen = 0.0D;
        if (nearbyPlayer != null) {
            toPlayerX = nearbyPlayer.getX() - this.scout.getX();
            toPlayerZ = nearbyPlayer.getZ() - this.scout.getZ();
            toPlayerLen = Math.hypot(toPlayerX, toPlayerZ);
        }

        double bestAngle = this.scout.getYHeadRot() * (Math.PI / 180.0D) + Math.PI / 2.0D;
        double bestScore = Double.NEGATIVE_INFINITY;

        for (int i = 0; i < 8; i++) {
            double angle = i * (Math.PI / 4.0D);
            double dirX = Math.cos(angle);
            double dirZ = Math.sin(angle);

            double openDist = 24.0D;
            Vec3 endPos = eyePos.add(dirX * 24.0D, 0.0D, dirZ * 24.0D);
            BlockHitResult hit = this.scout.level().clip(new ClipContext(
                    eyePos,
                    endPos,
                    ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE,
                    this.scout
            ));
            if (hit.getType() != HitResult.Type.MISS) {
                openDist = hit.getLocation().distanceTo(eyePos);
            }

            double score = openDist;
            if (nearRegionEdge && toCenterLen > 0.001D) {
                double dotCenter = (dirX * toCenterX + dirZ * toCenterZ) / toCenterLen;
                score += 8.0D * Math.max(0.0D, dotCenter);
            }
            if (nearbyPlayer != null && openDist >= 8.0D && toPlayerLen > 0.001D) {
                double dotPlayer = (dirX * toPlayerX + dirZ * toPlayerZ) / toPlayerLen;
                if (dotPlayer > 0.35D) {
                    score += 10.0D * dotPlayer;
                }
            }
            score += (this.scout.getRandom().nextDouble() - 0.5D) * 3.0D;

            if (score > bestScore) {
                bestScore = score;
                bestAngle = angle;
            }
        }

        return bestAngle;
    }

    private Player findNearestActiveHostilePlayer(int regionX, int regionZ, double maxRangeBlocks) {
        Player best = null;
        double bestDistSq = Double.MAX_VALUE;
        double maxRangeSq = maxRangeBlocks * maxRangeBlocks;

        for (Player player : this.scout.level().players()) {
            if (!player.isAlive() || player.isSpectator() || player.isCreative()) {
                continue;
            }
            if (AlliedFactionHelper.isAllied(this.scout, player)) {
                continue;
            }
            int prx = Math.floorDiv(player.getBlockX(), 128);
            int prz = Math.floorDiv(player.getBlockZ(), 128);
            double dx = player.getX() - this.scout.getX();
            double dz = player.getZ() - this.scout.getZ();
            double horizSq = dx * dx + dz * dz;
            if ((prx == regionX && prz == regionZ) || horizSq <= maxRangeSq) {
                if (horizSq < bestDistSq) {
                    bestDistSq = horizSq;
                    best = player;
                }
            }
        }
        return best;
    }

    private void pickNextRegionWaypoint() {
        CompoundTag data = this.scout.getPersistentData();
        int curRx = Math.floorDiv(this.scout.getBlockX(), 128);
        int curRz = Math.floorDiv(this.scout.getBlockZ(), 128);
        int rx = data.contains("originRegionX") ? data.getInt("originRegionX") : curRx;
        int rz = data.contains("originRegionZ") ? data.getInt("originRegionZ") : curRz;

        int minX = rx * 128 + 8;
        int maxX = rx * 128 + 120;
        int minZ = rz * 128 + 8;
        int maxZ = rz * 128 + 120;

        List<int[]> eligible = new ArrayList<>(4);
        if (this.scout.level() instanceof ServerLevel sl) {
            RegionData regions = RegionData.get(sl);
            for (int sx = 0; sx <= 1; sx++) {
                for (int sz = 0; sz <= 1; sz++) {
                    if (RegionScoutManager.isEligibleScoutSubRegion(regions, rx, rz, sx, sz)) {
                        eligible.add(new int[]{sx, sz});
                    }
                }
            }

            Player activityPlayer = findNearestActiveHostilePlayer(rx, rz, 96.0D);
            if (activityPlayer != null && !eligible.isEmpty() && this.scout.getRandom().nextDouble() < 0.70D) {
                BlockPos bestRingPos = null;
                double bestRingScore = Double.NEGATIVE_INFINITY;
                int regMinX = rx * 128 + 4;
                int regMaxX = rx * 128 + 123;
                int regMinZ = rz * 128 + 4;
                int regMaxZ = rz * 128 + 123;

                for (int i = 0; i < 6; i++) {
                    double angle = this.scout.getRandom().nextDouble() * (Math.PI * 2.0D);
                    double dist = 20.0D + this.scout.getRandom().nextDouble() * 25.0D;
                    int cx = (int) Math.round(activityPlayer.getX() + Math.cos(angle) * dist);
                    int cz = (int) Math.round(activityPlayer.getZ() + Math.sin(angle) * dist);
                    if (cx < regMinX || cx > regMaxX || cz < regMinZ || cz > regMaxZ) {
                        continue;
                    }
                    int candSx = Math.floorMod(cx, 128) >= 64 ? 1 : 0;
                    int candSz = Math.floorMod(cz, 128) >= 64 ? 1 : 0;
                    boolean isEligible = false;
                    for (int[] e : eligible) {
                        if (e[0] == candSx && e[1] == candSz) {
                            isEligible = true;
                            break;
                        }
                    }
                    if (!isEligible) {
                        continue;
                    }
                    int surfaceY = EnemyEncounterSpawner.findDryLandSurfaceY(sl, cx, cz);
                    if (surfaceY == Integer.MIN_VALUE) {
                        continue;
                    }
                    double score = scoreVantagePoint(sl, cx, surfaceY, cz);
                    if (dist < 24.0D) {
                        score -= (24.0D - dist) * 1.5D;
                    } else if (dist > 40.0D) {
                        score -= (dist - 40.0D) * 1.5D;
                    }
                    if (score > bestRingScore) {
                        bestRingScore = score;
                        bestRingPos = new BlockPos(cx, surfaceY, cz);
                    }
                }
                if (bestRingPos != null) {
                    this.currentWaypoint = bestRingPos;
                    return;
                }
            }

            if (!eligible.isEmpty()) {
                int[] chosen;
                boolean insideAssignedRegion = curRx == rx && curRz == rz;
                if (eligible.size() > 1 && insideAssignedRegion && this.scout.getRandom().nextDouble() < 0.75D) {
                    int curSx = Math.floorMod(this.scout.getBlockX(), 128) >= 64 ? 1 : 0;
                    int curSz = Math.floorMod(this.scout.getBlockZ(), 128) >= 64 ? 1 : 0;
                    List<int[]> otherSubregions = new ArrayList<>(3);
                    for (int[] s : eligible) {
                        if (s[0] != curSx || s[1] != curSz) {
                            otherSubregions.add(s);
                        }
                    }
                    chosen = otherSubregions.isEmpty()
                            ? eligible.get(this.scout.getRandom().nextInt(eligible.size()))
                            : otherSubregions.get(this.scout.getRandom().nextInt(otherSubregions.size()));
                } else {
                    chosen = eligible.get(this.scout.getRandom().nextInt(eligible.size()));
                }
                minX = rx * 128 + chosen[0] * 64 + 8;
                maxX = rx * 128 + chosen[0] * 64 + 56;
                minZ = rz * 128 + chosen[1] * 64 + 8;
                maxZ = rz * 128 + chosen[1] * 64 + 56;
            }
        }

        if (this.scout.level() instanceof ServerLevel sl) {
            BlockPos bestPos = null;
            double bestScore = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < 5; i++) {
                int targetX = minX + this.scout.getRandom().nextInt(Math.max(1, maxX - minX));
                int targetZ = minZ + this.scout.getRandom().nextInt(Math.max(1, maxZ - minZ));
                int surfaceY = EnemyEncounterSpawner.findDryLandSurfaceY(sl, targetX, targetZ);
                if (surfaceY != Integer.MIN_VALUE) {
                    double score = scoreVantagePoint(sl, targetX, surfaceY, targetZ);
                    if (score > bestScore) {
                        bestScore = score;
                        bestPos = new BlockPos(targetX, surfaceY, targetZ);
                    }
                }
            }
            if (bestPos != null) {
                this.currentWaypoint = bestPos;
                return;
            }
        }
        int targetX = minX + this.scout.getRandom().nextInt(Math.max(1, maxX - minX));
        int targetZ = minZ + this.scout.getRandom().nextInt(Math.max(1, maxZ - minZ));
        this.currentWaypoint = new BlockPos(targetX, this.scout.getBlockY(), targetZ);
    }

    private static double scoreVantagePoint(ServerLevel sl, int x, int y, int z) {
        int openSides = 0;
        int[][] cardinals = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };
        for (int[] c : cardinals) {
            BlockPos adj = new BlockPos(x + c[0], y + 1, z + c[1]);
            if (!sl.getBlockState(adj).blocksMotion()) {
                openSides++;
            }
        }
        return y * 1.2D + openSides * 3.0D;
    }

    private double getEffectiveScanRange() {
        int y = this.scout.getBlockY();
        if (y >= 105) {
            return 40.0D;
        }
        if (this.scout.level() instanceof ServerLevel sl) {
            net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> biome =
                    com.warfront.region.generator.ProceduralRegionGenerator.sampleBiomeFast(sl, this.scout.getBlockX(), y, this.scout.getBlockZ());
            com.warfront.region.terrain.TerrainType terrain = com.warfront.region.terrain.TerrainType.fromBiome(biome);
            return com.warfront.spawn.TerrainSpawnDoctrine.getScoutScanRange(terrain, y);
        }
        return SCAN_RANGE_BLOCKS;
    }
}
