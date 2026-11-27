package com.warfront.ai.goal;

import com.warfront.entity.PillagerAlchemistEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

/**
 * Coordinates Alchemist #2 in WETLAND_ALCHEMICAL_COMPOUND:
 * - Stays indoors until one of the 2 custom exterior patrol squads engages an enemy.
 * - Unlocks indoor containment and rushes outside via the doorway waypoint to support the engaged squad.
 * - Returns inside to defend the compound lab once the exterior threat clears or all patrol guards fall.
 */
public class AlchemistCompoundSupportGoal extends Goal {

    private enum SupportState {
        IDLE_INDOORS,
        SUPPORTING_OUTSIDE,
        RETURNING_INDOORS
    }

    private final PillagerAlchemistEntity alchemist;
    private final List<UUID> patrolUuids;
    private final BlockPos homePos;
    private final BlockPos doorOutsidePos;

    private SupportState state = SupportState.IDLE_INDOORS;
    private int noThreatTicks = 0;
    private boolean clearedDoorway = false;

    public AlchemistCompoundSupportGoal(
            PillagerAlchemistEntity alchemist,
            List<UUID> patrolUuids,
            BlockPos homePos,
            BlockPos doorOutsidePos
    ) {
        this.alchemist = alchemist;
        this.patrolUuids = patrolUuids != null ? new ArrayList<>(patrolUuids) : new ArrayList<>();
        this.homePos = homePos.immutable();
        this.doorOutsidePos = doorOutsidePos.immutable();
        this.setFlags(EnumSet.noneOf(Flag.class));
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public boolean canUse() {
        return this.alchemist.isAlive();
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void stop() {
        this.alchemist.setTransitOverride(false);
    }

    @Override
    public void tick() {
        if (!(this.alchemist.level() instanceof ServerLevel level)) {
            return;
        }
        if (this.alchemist.getActionState() == PillagerAlchemistEntity.ACTION_DRINK_INVISIBILITY) {
            this.alchemist.setTransitOverride(false);
            return;
        }
        if ((this.alchemist.tickCount + this.alchemist.getId()) % 10 != 0) {
            return;
        }

        switch (this.state) {
            case IDLE_INDOORS -> tickIdleIndoors(level);
            case SUPPORTING_OUTSIDE -> tickSupportingOutside(level);
            case RETURNING_INDOORS -> tickReturningIndoors();
        }
    }

    private void tickIdleIndoors(ServerLevel level) {
        this.alchemist.setIndoorBoundsEnforced(true);
        this.alchemist.setTransitOverride(false);

        PatrolStatus status = scanPatrolStatus(level);
        if (status.engagedGuard != null && status.threat != null) {
            this.state = SupportState.SUPPORTING_OUTSIDE;
            this.noThreatTicks = 0;
            this.clearedDoorway = !this.alchemist.isWithinIndoorBounds();
            this.alchemist.setIndoorBoundsEnforced(false);
            this.alchemist.setTarget(status.threat);
            navigateOutsideToSupport(status.engagedGuard);
        }
    }

    private void tickSupportingOutside(ServerLevel level) {
        this.alchemist.setIndoorBoundsEnforced(false);
        PatrolStatus status = scanPatrolStatus(level);

        if (status.livingCount == 0) {
            // Option 2A: all exterior patrol guards fell -> fall back inside to defend the lab
            enterReturningIndoors();
            return;
        }

        if (status.engagedGuard == null || status.threat == null) {
            this.noThreatTicks += 10;
            if (this.noThreatTicks >= 80) {
                enterReturningIndoors();
            }
            return;
        }

        this.noThreatTicks = 0;
        if (this.alchemist.getTarget() == null || !this.alchemist.getTarget().isAlive()) {
            this.alchemist.setTarget(status.threat);
        }

        double distSqToSquad = this.alchemist.distanceToSqr(status.engagedGuard);
        if (distSqToSquad > 15.0D * 15.0D) {
            navigateOutsideToSupport(status.engagedGuard);
        } else {
            this.clearedDoorway = true;
            this.alchemist.setTransitOverride(false);
        }
    }

    private void tickReturningIndoors() {
        this.alchemist.setIndoorBoundsEnforced(false);
        if (this.alchemist.isWithinIndoorBounds()
                || this.alchemist.blockPosition().closerThan(this.homePos, 3.5D)) {
            this.alchemist.setIndoorBoundsEnforced(true);
            this.alchemist.setTransitOverride(false);
            this.alchemist.getNavigation().stop();
            this.state = SupportState.IDLE_INDOORS;
            return;
        }

        this.alchemist.setTransitOverride(true);
        double distToDoorSq = this.alchemist.distanceToSqr(
                this.doorOutsidePos.getX() + 0.5D, this.doorOutsidePos.getY(), this.doorOutsidePos.getZ() + 0.5D);
        if (!this.alchemist.isWithinIndoorBounds() && distToDoorSq > 9.0D) {
            this.alchemist.getNavigation().moveTo(
                    this.doorOutsidePos.getX() + 0.5D, this.doorOutsidePos.getY(), this.doorOutsidePos.getZ() + 0.5D, 1.15D);
        } else {
            this.alchemist.getNavigation().moveTo(
                    this.homePos.getX() + 0.5D, this.homePos.getY(), this.homePos.getZ() + 0.5D, 1.15D);
        }
    }

    private void navigateOutsideToSupport(Mob engagedGuard) {
        this.alchemist.setTransitOverride(true);
        if (!this.clearedDoorway && this.alchemist.isWithinIndoorBounds()) {
            this.alchemist.getNavigation().moveTo(
                    this.doorOutsidePos.getX() + 0.5D,
                    this.doorOutsidePos.getY(),
                    this.doorOutsidePos.getZ() + 0.5D,
                    1.20D
            );
            if (this.alchemist.blockPosition().closerThan(this.doorOutsidePos, 3.0D)) {
                this.clearedDoorway = true;
            }
        } else {
            this.clearedDoorway = true;
            this.alchemist.getNavigation().moveTo(engagedGuard, 1.20D);
        }
    }

    private void enterReturningIndoors() {
        this.state = SupportState.RETURNING_INDOORS;
        this.noThreatTicks = 0;
        LivingEntity curr = this.alchemist.getTarget();
        if (curr != null && this.alchemist.distanceToSqr(curr) > 12.0D * 12.0D) {
            this.alchemist.setTarget(null);
        }
        this.alchemist.setTransitOverride(true);
    }

    private PatrolStatus scanPatrolStatus(ServerLevel level) {
        int livingCount = 0;
        Mob engagedGuard = null;
        LivingEntity threat = null;

        for (UUID uuid : this.patrolUuids) {
            Entity entity = level.getEntity(uuid);
            if (entity instanceof Mob mob && mob.isAlive()) {
                livingCount++;
                LivingEntity target = mob.getTarget();
                if (target != null && target.isAlive() && engagedGuard == null) {
                    engagedGuard = mob;
                    threat = target;
                }
            }
        }
        return new PatrolStatus(livingCount, engagedGuard, threat);
    }

    private record PatrolStatus(int livingCount, Mob engagedGuard, LivingEntity threat) {}
}
