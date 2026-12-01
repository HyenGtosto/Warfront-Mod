package com.warfront.ai.goal;

import com.warfront.entity.PillagerScoutEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.EnumSet;
import java.util.List;

/**
 * Keeps a garrison Pillager Scout concealed and stationary inside a narrow nook
 * (such as behind the tavern attic barrels) until a player passes nearby, takes
 * a swing at it, or burns/breaks away its floor, at which point it unsheathes
 * its daggers and springs an ambush.
 */
public class StationaryAmbushScoutGoal extends Goal {

    private static final double TRIGGER_PASS_RANGE_SQ = 4.2D * 4.2D;
    private static final double DIRECT_CLOSE_RANGE_SQ = 2.8D * 2.8D;
    private static final double FLOOR_BREAK_AGGRO_RANGE = 16.0D;

    private final PillagerScoutEntity scout;
    private final BlockPos nookPos;
    private final BlockPos triggerHallPos;
    private final float hideYaw;

    private boolean ambushSprung = false;
    private int scanCooldown = 0;

    public StationaryAmbushScoutGoal(
            PillagerScoutEntity scout,
            BlockPos nookPos,
            BlockPos triggerHallPos,
            float hideYaw
    ) {
        this.scout = scout;
        this.nookPos = nookPos.immutable();
        this.triggerHallPos = triggerHallPos.immutable();
        this.hideYaw = hideYaw;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    public boolean isAmbushSprung() {
        return ambushSprung;
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public boolean canUse() {
        return this.scout.isAlive() && !this.ambushSprung;
    }

    @Override
    public boolean canContinueToUse() {
        return this.scout.isAlive() && !this.ambushSprung;
    }

    @Override
    public void start() {
        this.scanCooldown = 0;
        this.scout.getNavigation().stop();
        this.scout.setTarget(null);
        this.scout.setAggressive(false);
        this.scout.setDaggersDrawn(false);
        this.scout.setTacticalSprint(false);
    }

    @Override
    public void tick() {
        if (!(this.scout.level() instanceof ServerLevel level) || this.ambushSprung) {
            return;
        }

        // Check immediate triggers every tick: hurt or floor broken/burned
        LivingEntity attacker = this.scout.getLastHurtByMob();
        if (attacker != null && attacker.isAlive()
                && (this.scout.tickCount - this.scout.getLastHurtByMobTimestamp()) <= 20) {
            springAmbush(attacker);
            return;
        }

        BlockState below = level.getBlockState(this.nookPos.below());
        if (below.isAir() || below.is(Blocks.FIRE) || below.is(Blocks.SOUL_FIRE)) {
            Player nearest = findNearestSurvivalPlayer(level, this.nookPos, FLOOR_BREAK_AGGRO_RANGE);
            springAmbush(nearest);
            return;
        }

        // Hold stationary inside the barrel gap facing toward the attic passage
        this.scout.getNavigation().stop();
        this.scout.setTarget(null);
        this.scout.setDaggersDrawn(false);
        this.scout.setTacticalSprint(false);

        double dx = this.scout.getX() - (this.nookPos.getX() + 0.5D);
        double dz = this.scout.getZ() - (this.nookPos.getZ() + 0.5D);
        if ((dx * dx + dz * dz) > 0.65D * 0.65D) {
            this.scout.getNavigation().moveTo(
                    this.nookPos.getX() + 0.5D, this.nookPos.getY(), this.nookPos.getZ() + 0.5D, 1.0D);
        } else {
            this.scout.setYRot(this.hideYaw);
            this.scout.setYHeadRot(this.hideYaw);
            this.scout.yBodyRot = this.hideYaw;
        }

        if (this.scanCooldown > 0) {
            this.scanCooldown--;
            return;
        }
        this.scanCooldown = 3;

        List<? extends Player> players = level.players();
        for (Player player : players) {
            if (!player.isAlive() || player.isCreative() || player.isSpectator()) {
                continue;
            }
            if (Math.abs(player.getY() - this.nookPos.getY()) > 1.8D) {
                continue;
            }
            double distHallSq = player.distanceToSqr(
                    this.triggerHallPos.getX() + 0.5D,
                    this.triggerHallPos.getY(),
                    this.triggerHallPos.getZ() + 0.5D);
            double distSelfSq = player.distanceToSqr(
                    this.scout.getX(), this.scout.getY(), this.scout.getZ());

            if (distHallSq <= TRIGGER_PASS_RANGE_SQ
                    || (distSelfSq <= DIRECT_CLOSE_RANGE_SQ && this.scout.hasLineOfSight(player))) {
                springAmbush(player);
                return;
            }
        }
    }

    private void springAmbush(LivingEntity target) {
        this.ambushSprung = true;
        this.scout.setDaggersDrawn(true);
        this.scout.setActionState(PillagerScoutEntity.ACTION_UNSHEATHE, 18);
        this.scout.playSound(SoundEvents.PILLAGER_AMBIENT, 1.0F, 1.15F);
        if (target != null && target.isAlive()) {
            this.scout.setTarget(target);
            this.scout.setAggressive(true);
        }
        boolean hasPlayerTarget = this.scout.targetSelector.getAvailableGoals().stream()
                .anyMatch(w -> w.getGoal() instanceof NearestAttackableTargetGoal<?>);
        if (!hasPlayerTarget) {
            this.scout.targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(
                    this.scout, Player.class, 10, true, false,
                    living -> living instanceof Player p && !p.isCreative() && !p.isSpectator()));
        }
    }

    private Player findNearestSurvivalPlayer(ServerLevel level, BlockPos origin, double radius) {
        double maxSq = radius * radius;
        Player best = null;
        double bestSq = maxSq;
        for (Player player : level.players()) {
            if (!player.isAlive() || player.isCreative() || player.isSpectator()) {
                continue;
            }
            double dSq = player.distanceToSqr(origin.getX() + 0.5D, origin.getY(), origin.getZ() + 0.5D);
            if (dSq <= bestSq) {
                bestSq = dSq;
                best = player;
            }
        }
        return best;
    }
}
