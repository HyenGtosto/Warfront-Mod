package com.warfront.ai.goal;

import com.warfront.ai.WallBreakerDistressManager;
import com.warfront.entity.AbstractWarfrontPillager;
import com.warfront.entity.PillagerCannoneerEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;

/**
 * Priority-0 survival goal forcing Pillager units inside a Wall-Breaker's targeted
 * blast zone to immediately vacate out of the explosion radius.
 */
public class EvacuateBlastZoneGoal extends Goal {

    private final AbstractWarfrontPillager mob;
    private WallBreakerDistressManager.BlastZone activeZone = null;
    private Vec3 fleeTarget = null;
    private int repathTicks = 0;

    public EvacuateBlastZoneGoal(AbstractWarfrontPillager mob) {
        this.mob = mob;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        if (!mob.isAlive() || (mob instanceof PillagerCannoneerEntity c && c.isWallBreaker())) {
            return false;
        }
        WallBreakerDistressManager.BlastZone zone =
                WallBreakerDistressManager.findActiveBlastZoneContaining(mob.level(), mob.position());
        if (zone != null) {
            this.activeZone = zone;
            return true;
        }
        return false;
    }

    @Override
    public boolean canContinueToUse() {
        if (!mob.isAlive() || (mob instanceof PillagerCannoneerEntity c && c.isWallBreaker())) {
            return false;
        }
        WallBreakerDistressManager.BlastZone zone =
                WallBreakerDistressManager.findActiveBlastZoneContaining(mob.level(), mob.position());
        this.activeZone = zone;
        return zone != null;
    }

    @Override
    public void start() {
        this.repathTicks = 0;
        this.fleeTarget = null;
        mob.setSprinting(true);
        computeAndNavigate();
    }

    @Override
    public void tick() {
        if (--repathTicks <= 0 || mob.getNavigation().isDone()) {
            repathTicks = 10;
            computeAndNavigate();
        }
    }

    @Override
    public void stop() {
        this.activeZone = null;
        this.fleeTarget = null;
        mob.setSprinting(false);
    }

    private void computeAndNavigate() {
        if (activeZone == null) {
            return;
        }
        Vec3 blastCenter = Vec3.atCenterOf(activeZone.center());
        Vec3 away = DefaultRandomPos.getPosAway(mob, 18, 7, blastCenter);
        if (away != null && away.distanceToSqr(blastCenter) > mob.position().distanceToSqr(blastCenter)) {
            this.fleeTarget = away;
        } else {
            double dx = mob.getX() - blastCenter.x;
            double dz = mob.getZ() - blastCenter.z;
            double lenSq = dx * dx + dz * dz;
            if (lenSq < 0.01D) {
                double angle = mob.getRandom().nextDouble() * Math.PI * 2.0D;
                dx = Math.cos(angle);
                dz = Math.sin(angle);
            } else {
                double len = Math.sqrt(lenSq);
                dx /= len;
                dz /= len;
            }
            BlockPos fallback = BlockPos.containing(blastCenter.x + dx * 17.0D, mob.getY(), blastCenter.z + dz * 17.0D);
            this.fleeTarget = Vec3.atBottomCenterOf(fallback);
        }

        if (this.fleeTarget != null) {
            mob.getLookControl().setLookAt(this.fleeTarget.x, this.fleeTarget.y + mob.getEyeHeight(), this.fleeTarget.z);
            mob.getNavigation().moveTo(this.fleeTarget.x, this.fleeTarget.y, this.fleeTarget.z, 1.35D);
        }
    }
}
