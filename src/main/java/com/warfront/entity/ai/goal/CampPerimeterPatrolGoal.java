package com.warfront.entity.ai.goal;

import com.warfront.ai.goal.ScoutReconGoal;
import com.warfront.entity.PillagerScoutEntity;
import com.warfront.spawn.EnemyEncounterSpawner;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

/**
 * AI Goal for outer camp perimeter sentries (Pillager Warriors & Pillager Scout).
 *
 * Patrols an 8-point perimeter ring around the camp center, periodically stopping to watch
 * outward away from the camp. When assigned to a {@link PillagerScoutEntity}, performs
 * spyglass scans outward and triggers Goat Horn reinforcements + garrison alerts on sighting.
 */
public class CampPerimeterPatrolGoal extends Goal {

    private enum PatrolState {
        MOVING_TO_WAYPOINT,
        WATCHING_OUTWARD,
        ALERTING
    }

    private final Mob mob;
    private final BlockPos campCenter;
    private final double maxLeashDistanceSq;
    private final int[][] perimeterOffsets;
    private final List<UUID> campGarrisonUuids;

    private PatrolState state = PatrolState.MOVING_TO_WAYPOINT;
    private int waypointIndex;
    private int stateTicks = 0;
    private int moveTicks = 0;
    private boolean isRetreating = false;
    private BlockPos resolvedWaypoint = null;

    private Player spottedPlayer = null;
    private Player detectedPlayer = null;
    private int playerExposureTicks = 0;

    public CampPerimeterPatrolGoal(
            Mob mob,
            BlockPos campCenter,
            double perimeterRadius,
            double maxLeashDistance,
            int startWaypointIndex,
            List<UUID> campGarrisonUuids
    ) {
        this.mob = mob;
        this.campCenter = campCenter.immutable();
        this.maxLeashDistanceSq = maxLeashDistance * maxLeashDistance;
        this.waypointIndex = Math.floorMod(startWaypointIndex, 8);
        this.campGarrisonUuids = (campGarrisonUuids != null) ? new ArrayList<>(campGarrisonUuids) : new ArrayList<>();

        int r = Math.max(4, (int) Math.round(perimeterRadius));
        int diag = Math.max(3, (int) Math.round(perimeterRadius * 0.7071D));
        this.perimeterOffsets = new int[][]{
                {0, -r},
                {diag, -diag},
                {r, 0},
                {diag, diag},
                {0, r},
                {-diag, diag},
                {-r, 0},
                {-diag, -diag}
        };

        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public boolean canUse() {
        if (!this.mob.isAlive()) {
            return false;
        }
        if (this.isRetreating) {
            return true;
        }

        LivingEntity target = this.mob.getTarget();
        if (target != null && target.isAlive()) {
            double distSq = this.mob.distanceToSqr(this.campCenter.getX() + 0.5D, this.mob.getY(), this.campCenter.getZ() + 0.5D);
            if (distSq > this.maxLeashDistanceSq) {
                this.isRetreating = true;
                this.mob.setTarget(null);
                return true;
            }
            return false;
        }

        if (this.mob instanceof PillagerScoutEntity scout && scout.areDaggersDrawn()) {
            return false;
        }
        return true;
    }

    @Override
    public boolean canContinueToUse() {
        if (!this.mob.isAlive()) {
            return false;
        }
        if (this.mob instanceof PillagerScoutEntity scout && this.state == PatrolState.ALERTING) {
            return scout.getActionState() == PillagerScoutEntity.ACTION_ALERT;
        }
        return canUse();
    }

    @Override
    public void start() {
        this.state = PatrolState.MOVING_TO_WAYPOINT;
        this.stateTicks = 0;
        this.moveTicks = 0;
        this.spottedPlayer = null;
        this.detectedPlayer = null;
        this.playerExposureTicks = 0;
        this.resolvedWaypoint = resolveWaypointPos(this.waypointIndex);
    }

    @Override
    public void stop() {
        this.isRetreating = false;
        this.mob.getNavigation().stop();
        if (this.mob instanceof PillagerScoutEntity scout) {
            if (scout.getActionState() == PillagerScoutEntity.ACTION_LOOK
                    || scout.getActionState() == PillagerScoutEntity.ACTION_ALERT) {
                scout.setActionState(PillagerScoutEntity.ACTION_NONE, 0);
            }
        }
        this.spottedPlayer = null;
        this.playerExposureTicks = 0;
    }

    @Override
    public void tick() {
        if (this.mob.level().isClientSide) {
            return;
        }

        if (this.isRetreating) {
            tickRetreating();
            return;
        }

        switch (this.state) {
            case MOVING_TO_WAYPOINT -> tickMovingToWaypoint();
            case WATCHING_OUTWARD -> tickWatchingOutward();
            case ALERTING -> tickAlerting();
        }
    }

    private void tickRetreating() {
        if (this.resolvedWaypoint == null) {
            this.resolvedWaypoint = resolveWaypointPos(this.waypointIndex);
        }
        double distSq = this.mob.distanceToSqr(
                this.resolvedWaypoint.getX() + 0.5D,
                this.resolvedWaypoint.getY(),
                this.resolvedWaypoint.getZ() + 0.5D
        );
        if (distSq <= 6.25D) {
            this.isRetreating = false;
            this.mob.getNavigation().stop();
            this.state = PatrolState.MOVING_TO_WAYPOINT;
            return;
        }
        if (this.mob.getNavigation().isDone() || this.mob.tickCount % 15 == 0) {
            this.mob.getNavigation().moveTo(
                    this.resolvedWaypoint.getX() + 0.5D,
                    this.resolvedWaypoint.getY(),
                    this.resolvedWaypoint.getZ() + 0.5D,
                    1.10D
            );
        }
    }

    private void tickMovingToWaypoint() {
        if (this.mob instanceof PillagerScoutEntity scout && scout.getActionState() != PillagerScoutEntity.ACTION_NONE) {
            return;
        }

        if (this.resolvedWaypoint == null) {
            this.resolvedWaypoint = resolveWaypointPos(this.waypointIndex);
        }

        double distSq = this.mob.distanceToSqr(
                this.resolvedWaypoint.getX() + 0.5D,
                this.resolvedWaypoint.getY(),
                this.resolvedWaypoint.getZ() + 0.5D
        );

        this.moveTicks++;
        if (distSq <= 2.5D || this.moveTicks > 140) {
            enterWatchState();
            return;
        }

        if (this.mob.getNavigation().isDone() || this.moveTicks % 20 == 1) {
            this.mob.getNavigation().moveTo(
                    this.resolvedWaypoint.getX() + 0.5D,
                    this.resolvedWaypoint.getY(),
                    this.resolvedWaypoint.getZ() + 0.5D,
                    0.95D
            );
        }
    }

    private void enterWatchState() {
        this.state = PatrolState.WATCHING_OUTWARD;
        this.moveTicks = 0;
        this.spottedPlayer = null;
        this.playerExposureTicks = 0;
        this.mob.getNavigation().stop();
        faceOutwardFromCamp();

        if (this.mob instanceof PillagerScoutEntity scout) {
            this.stateTicks = ScoutReconGoal.LOOK_DURATION_TICKS;
            scout.setActionState(PillagerScoutEntity.ACTION_LOOK, ScoutReconGoal.LOOK_DURATION_TICKS + 20);
        } else {
            this.stateTicks = 100 + this.mob.getRandom().nextInt(81);
        }
    }

    private void tickWatchingOutward() {
        this.mob.getNavigation().stop();
        faceOutwardFromCamp();

        if (this.mob instanceof PillagerScoutEntity scout) {
            if (scout.getActionState() != PillagerScoutEntity.ACTION_LOOK) {
                this.state = PatrolState.MOVING_TO_WAYPOINT;
                this.spottedPlayer = null;
                this.playerExposureTicks = 0;
                return;
            }

            this.stateTicks--;
            Player candidate = null;
            if (this.stateTicks % 4 == 0 || this.stateTicks <= 0) {
                candidate = TowerCornerPatrolScoutGoal.scanForHostilePlayer(scout);
                if (candidate != null) {
                    this.spottedPlayer = candidate;
                    this.playerExposureTicks += 4;
                }
            }

            if (this.stateTicks <= 0) {
                if (this.spottedPlayer != null && this.spottedPlayer.isAlive()
                        && (this.playerExposureTicks >= ScoutReconGoal.REQUIRED_EXPOSURE_TICKS || candidate != null)) {
                    if (TowerCornerPatrolScoutGoal.startHornAlertOrEngage(scout, this.spottedPlayer, this.campGarrisonUuids)) {
                        this.state = PatrolState.ALERTING;
                        this.detectedPlayer = this.spottedPlayer;
                        this.stateTicks = ScoutReconGoal.ALERT_HORN_DURATION_TICKS;
                    } else {
                        this.state = PatrolState.MOVING_TO_WAYPOINT;
                        this.spottedPlayer = null;
                        this.detectedPlayer = null;
                    }
                } else {
                    scout.setActionState(PillagerScoutEntity.ACTION_NONE, 0);
                    advanceWaypoint();
                }
            }
            return;
        }

        this.stateTicks--;
        if (this.stateTicks <= 0) {
            advanceWaypoint();
        }
    }

    private void tickAlerting() {
        if (!(this.mob instanceof PillagerScoutEntity scout)) {
            this.state = PatrolState.MOVING_TO_WAYPOINT;
            return;
        }
        scout.getNavigation().stop();
        if (this.detectedPlayer != null && this.detectedPlayer.isAlive()) {
            scout.getLookControl().setLookAt(this.detectedPlayer, 30.0F, 30.0F);
        }

        this.stateTicks--;
        if (this.stateTicks <= 0) {
            scout.setActionState(PillagerScoutEntity.ACTION_NONE, 0);
            scout.setDaggersDrawn(true);
            scout.setActionState(PillagerScoutEntity.ACTION_UNSHEATHE, 18);

            if (this.detectedPlayer != null && this.detectedPlayer.isAlive()) {
                scout.setTarget(this.detectedPlayer);
            }

            this.state = PatrolState.MOVING_TO_WAYPOINT;
            this.detectedPlayer = null;
            this.spottedPlayer = null;
            this.playerExposureTicks = 0;
        }
    }

    private void advanceWaypoint() {
        this.waypointIndex = (this.waypointIndex + 1) % this.perimeterOffsets.length;
        this.resolvedWaypoint = resolveWaypointPos(this.waypointIndex);
        this.state = PatrolState.MOVING_TO_WAYPOINT;
        this.moveTicks = 0;
        this.spottedPlayer = null;
        this.playerExposureTicks = 0;
    }

    private BlockPos resolveWaypointPos(int idx) {
        int[] off = this.perimeterOffsets[Math.floorMod(idx, this.perimeterOffsets.length)];
        int wx = this.campCenter.getX() + off[0];
        int wz = this.campCenter.getZ() + off[1];
        int wy = this.campCenter.getY() + 1;
        if (this.mob.level() instanceof ServerLevel sl) {
            int surfaceY = EnemyEncounterSpawner.findDryLandSurfaceY(sl, wx, wz);
            if (surfaceY != Integer.MIN_VALUE && Math.abs(surfaceY - this.campCenter.getY()) <= 6) {
                wy = surfaceY;
            }
        }
        return new BlockPos(wx, wy, wz);
    }

    private void faceOutwardFromCamp() {
        double dx = this.mob.getX() - (this.campCenter.getX() + 0.5D);
        double dz = this.mob.getZ() - (this.campCenter.getZ() + 0.5D);
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 0.001D) {
            int[] off = this.perimeterOffsets[this.waypointIndex];
            dx = off[0];
            dz = off[1];
            len = Math.max(1.0D, Math.sqrt(dx * dx + dz * dz));
        }
        dx /= len;
        dz /= len;

        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        this.mob.setYRot(yaw);
        this.mob.setYHeadRot(yaw);
        this.mob.setYBodyRot(yaw);
        this.mob.getLookControl().setLookAt(
                this.mob.getX() + dx * 10.0D,
                this.mob.getEyeY(),
                this.mob.getZ() + dz * 10.0D,
                30.0F,
                30.0F
        );
    }
}
