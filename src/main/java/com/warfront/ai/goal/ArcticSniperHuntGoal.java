package com.warfront.ai.goal;

import com.warfront.entity.AlliedFactionHelper;
import com.warfront.entity.PillagerRiflemanEntity;
import com.warfront.entity.SmokeScreenEntity;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.EnumSet;

/**
 * Mission-exclusive AI for TUNDRA_SNIPER_HUNT Arctic Pillager Snipers:
 * - Holds concealed crouch overwatch at range (> 10m), telegraphing with long-range scope glint.
 * - Takes 1-2 shots while crouched, never reloading crouched.
 * - Cancels crouch into standing shooting stance when a player closes within 10 blocks.
 * - Sprints away using the run animation when attacked, shot budget finishes, or magazine empties,
 *   reloading exclusively while relocating before re-establishing crouch cover.
 */
public class ArcticSniperHuntGoal extends Goal {

    private static final double ENGAGE_RANGE = 44.0D;
    private static final double CROUCH_CANCEL_RANGE = 10.0D;
    private static final double RECROUCH_RANGE = 16.0D;
    private static final double SPOT_COS_THRESHOLD = 0.81915D; // cos(35 deg)
    private static final double ESCAPE_RUN_SPEED = 1.18D;
    private static final double RELOAD_WALK_SPEED = 1.0D;
    private static final float ARCTIC_SPREAD = 0.05F;

    private static final int CROUCH_TRANSITION_TICKS = 10;
    private static final int CROUCH_AIM_TICKS = 28;
    private static final int STANDING_AIM_TICKS = 16;
    private static final int SHOOT_TICKS = 10;
    private static final int BASE_BOLT_TICKS = 20;
    private static final int FAST_BOLT_TICKS = 15;
    private static final int BASE_RELOAD_TICKS = 120;
    private static final int FAST_RELOAD_TICKS = 90;
    private static final int[] BASE_BULLET_TICKS = {23, 43, 63, 83, 103};
    private static final int[] FAST_BULLET_TICKS = {17, 32, 47, 62, 77};
    private static final int ANTI_STALL_OVERWATCH_TICKS = 240;
    private static final int STANDING_NO_LOS_RELOCATE_TICKS = 60;
    private static final int MAX_RELOCATE_MOVE_TICKS = 140;
    private static final int ESCAPE_RELOAD_DELAY_TICKS = 30;
    private static final int ESCAPE_REPLAN_COOLDOWN_TICKS = 20;
    private static final int CORNER_GRACE_TICKS = 50;

    private enum HuntState {
        CROUCH_OVERWATCH,
        CROUCH_SNIPING,
        STANDING_ENGAGE,
        RELOCATE_ESCAPE
    }

    private enum CrouchExitTarget {
        NONE,
        STANDING_ENGAGE,
        RELOCATE_ESCAPE
    }

    private final PillagerRiflemanEntity mob;
    private final int subMinX;
    private final int subMaxX;
    private final int subMinZ;
    private final int subMaxZ;

    private HuntState state = HuntState.CROUCH_OVERWATCH;
    private CrouchExitTarget pendingCrouchExit = CrouchExitTarget.NONE;
    private boolean standingFromAimToCrouch = false;

    @Nullable
    private Player activeTarget = null;
    @Nullable
    private LivingEntity escapeThreat = null;
    @Nullable
    private BlockPos relocateWaypoint = null;

    private int subPhaseTicks = 0;
    private int noActionTicks = 0;
    private int standingNoLosTicks = 0;
    private int relocateMoveTicks = 0;
    private int settleTicks = 0;
    private int reloadDelayTicks = 0;
    private int escapeReplanCooldown = 0;
    private int postEscapeCornerGraceTicks = 0;
    private int repathCooldown = 0;

    private int shotsFiredFromPerch = 0;
    private int shotBudget = 2;
    private int reloadTicks = 0;
    private int reloadMilestonesTriggered = 0;
    private boolean isActivelyReloading = false;
    private boolean seekLosBias = false;
    private boolean pendingEscapeFlag = false;

    public ArcticSniperHuntGoal(PillagerRiflemanEntity mob, int regionX, int regionZ, int subX, int subZ) {
        this.mob = mob;
        this.subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        this.subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        this.subMaxX = this.subMinX + SubRegionPos.SUBREGION_SIZE_BLOCKS - 1;
        this.subMaxZ = this.subMinZ + SubRegionPos.SUBREGION_SIZE_BLOCKS - 1;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public boolean canUse() {
        return this.mob.isAlive();
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void start() {
        super.start();
        this.mob.setCombatState(PillagerRiflemanEntity.STATE_IDLE);
        this.mob.setSprinting(false);
        this.mob.setAggressive(false);
        this.mob.setTarget(null);
        this.pendingCrouchExit = CrouchExitTarget.NONE;
        this.standingFromAimToCrouch = false;
        this.isActivelyReloading = false;
        this.reloadTicks = 0;
        this.reloadMilestonesTriggered = 0;

        Player closePlayer = findNearestSurvivalPlayer(CROUCH_CANCEL_RANGE);
        if (closePlayer != null) {
            enterStandingEngage(closePlayer);
        } else {
            enterCrouchOverwatch();
        }
    }

    @Override
    public void stop() {
        super.stop();
        this.mob.setCombatState(PillagerRiflemanEntity.STATE_IDLE);
        this.mob.setSprinting(false);
        this.mob.setAggressive(false);
        this.mob.setTarget(null);
        this.mob.getNavigation().stop();
        this.isActivelyReloading = false;
        this.pendingCrouchExit = CrouchExitTarget.NONE;
        this.standingFromAimToCrouch = false;
    }

    public void onHurt(DamageSource source, float amount, @Nullable Entity attacker) {
        if (!(attacker instanceof LivingEntity living) || !living.isAlive()) {
            return;
        }
        if (AlliedFactionHelper.isAllied(this.mob, living)) {
            return;
        }
        if (living instanceof Player player && (player.isCreative() || player.isSpectator())) {
            return;
        }

        // Preserve empty-mag reload invariant: never interrupt when ammo == 0
        if (this.isActivelyReloading && this.mob.getAmmo() <= 0) {
            this.escapeThreat = living;
            return;
        }

        // Interrupt mid-reload with remaining ammo -> switch straight back to run escape mode
        if (this.isActivelyReloading && this.mob.getAmmo() > 0) {
            this.isActivelyReloading = false;
            this.reloadTicks = 0;
            this.reloadMilestonesTriggered = 0;
            this.reloadDelayTicks = ESCAPE_RELOAD_DELAY_TICKS;
            this.escapeThreat = living;
            this.seekLosBias = false;
            this.mob.setCombatState(PillagerRiflemanEntity.STATE_IDLE);
            this.mob.setAggressive(true);
            this.mob.setSprinting(true);
            if (this.escapeReplanCooldown <= 0 && this.mob.level() instanceof ServerLevel sl) {
                this.relocateWaypoint = findRelocateWaypoint(sl, living, false);
                this.escapeReplanCooldown = ESCAPE_REPLAN_COOLDOWN_TICKS;
                this.repathCooldown = 0;
            }
            return;
        }

        // Anti-stunlock grace: when cornered in standing stance right after an escape, finish firing back
        if (this.state == HuntState.STANDING_ENGAGE
                && this.postEscapeCornerGraceTicks > 0
                && this.mob.distanceToSqr(living) <= CROUCH_CANCEL_RANGE * CROUCH_CANCEL_RANGE) {
            if (living instanceof Player player) {
                this.activeTarget = player;
                this.mob.setTarget(player);
            }
            return;
        }

        this.escapeThreat = living;
        this.seekLosBias = false;

        if (this.state == HuntState.RELOCATE_ESCAPE) {
            // Already standing up out of crouch? Do NOT reset crouch_to_idle timer!
            if (this.mob.getCombatState() == PillagerRiflemanEntity.STATE_CROUCH_TO_IDLE) {
                this.pendingEscapeFlag = true;
                return;
            }
            if (!this.isActivelyReloading) {
                this.reloadDelayTicks = Math.max(this.reloadDelayTicks, ESCAPE_RELOAD_DELAY_TICKS);
                if (this.escapeReplanCooldown <= 0 && this.mob.level() instanceof ServerLevel sl) {
                    this.relocateWaypoint = findRelocateWaypoint(sl, living, false);
                    this.escapeReplanCooldown = ESCAPE_REPLAN_COOLDOWN_TICKS;
                    this.repathCooldown = 0;
                }
            }
            return;
        }

        triggerRelocateEscape(true, living, false);
    }

    @Override
    public void tick() {
        if (!(this.mob.level() instanceof ServerLevel level)) {
            return;
        }

        if (this.settleTicks > 0) this.settleTicks--;
        if (this.reloadDelayTicks > 0) this.reloadDelayTicks--;
        if (this.escapeReplanCooldown > 0) this.escapeReplanCooldown--;
        if (this.postEscapeCornerGraceTicks > 0) this.postEscapeCornerGraceTicks--;
        if (this.repathCooldown > 0) this.repathCooldown--;

        // Handle pending stand-up transition (crouch_to_idle) cleanly before starting next stance
        if (this.pendingCrouchExit != CrouchExitTarget.NONE) {
            tickCrouchExitTransition(level);
            return;
        }

        // Handle smooth aim_to_idle before re-entering crouch
        if (this.standingFromAimToCrouch) {
            this.subPhaseTicks++;
            this.mob.getNavigation().stop();
            this.mob.setSprinting(false);
            this.mob.setCombatState(PillagerRiflemanEntity.STATE_AIM_TO_IDLE);
            if (this.subPhaseTicks >= CROUCH_TRANSITION_TICKS) {
                this.standingFromAimToCrouch = false;
                enterCrouchOverwatch();
            }
            return;
        }

        // Keep sniper inside assigned subregion unless still crouched
        if (this.state == HuntState.RELOCATE_ESCAPE
                && this.mob.getCombatState() == PillagerRiflemanEntity.STATE_IDLE
                && isOutsideSubregionLeash()) {
            BlockPos inside = findRelocateWaypoint(level, this.escapeThreat, this.seekLosBias);
            if (inside != null) {
                this.relocateWaypoint = inside;
            }
        }

        switch (this.state) {
            case CROUCH_OVERWATCH -> tickCrouchOverwatch(level);
            case CROUCH_SNIPING -> tickCrouchSniping(level);
            case STANDING_ENGAGE -> tickStandingEngage(level);
            case RELOCATE_ESCAPE -> tickRelocateEscape(level);
        }
    }

    private void tickCrouchExitTransition(ServerLevel level) {
        this.subPhaseTicks++;
        this.mob.getNavigation().stop();
        this.mob.setSprinting(false);
        this.mob.setCombatState(PillagerRiflemanEntity.STATE_CROUCH_TO_IDLE);
        if (this.subPhaseTicks < CROUCH_TRANSITION_TICKS) {
            return;
        }

        CrouchExitTarget targetMode = this.pendingCrouchExit;
        this.pendingCrouchExit = CrouchExitTarget.NONE;
        if (targetMode == CrouchExitTarget.STANDING_ENGAGE) {
            Player close = findNearestSurvivalPlayer(CROUCH_CANCEL_RANGE);
            if (close != null) {
                enterStandingEngage(close);
            } else if (this.activeTarget != null && isValidSurvivalPlayer(this.activeTarget)) {
                enterStandingEngage(this.activeTarget);
            } else {
                enterCrouchOverwatch();
            }
        } else {
            enterRelocateEscapeRunning(level);
        }
    }

    private void tickCrouchOverwatch(ServerLevel level) {
        this.mob.getNavigation().stop();
        this.mob.setSprinting(false);
        this.mob.setAggressive(false);
        this.mob.setTarget(null);

        byte cs = this.mob.getCombatState();
        if (cs != PillagerRiflemanEntity.STATE_CROUCH_STANCE) {
            this.subPhaseTicks++;
            this.mob.setCombatState(PillagerRiflemanEntity.STATE_IDLE_TO_CROUCH);
            if (this.subPhaseTicks >= CROUCH_TRANSITION_TICKS) {
                this.mob.setCombatState(PillagerRiflemanEntity.STATE_CROUCH_STANCE);
                this.subPhaseTicks = 0;
            }
        } else {
            this.subPhaseTicks++;
        }

        // 10-block close proximity cancels crouch immediately into standing shooting stance
        Player closePlayer = findNearestSurvivalPlayer(CROUCH_CANCEL_RANGE);
        if (closePlayer != null) {
            this.activeTarget = closePlayer;
            beginCrouchExit(CrouchExitTarget.STANDING_ENGAGE);
            return;
        }

        // Never sit crouched on an empty mag
        if (this.mob.getAmmo() <= 0) {
            this.seekLosBias = false;
            this.pendingEscapeFlag = false;
            beginCrouchExit(CrouchExitTarget.RELOCATE_ESCAPE);
            return;
        }

        Player target = findBestOverwatchTarget(true);
        if (target != null && this.settleTicks <= 0 && cs == PillagerRiflemanEntity.STATE_CROUCH_STANCE) {
            this.noActionTicks = 0;
            enterCrouchSniping(target);
            return;
        }

        // Anti-stall: if a player is in the subregion and sniper hasn't had a shot for 12s, stand & seek LOS
        if (hasAnySurvivalPlayerInSubregion()) {
            this.noActionTicks++;
            if (this.noActionTicks >= ANTI_STALL_OVERWATCH_TICKS && cs == PillagerRiflemanEntity.STATE_CROUCH_STANCE) {
                this.noActionTicks = 0;
                this.seekLosBias = true;
                this.pendingEscapeFlag = false;
                this.escapeThreat = findNearestSurvivalPlayer(64.0D);
                beginCrouchExit(CrouchExitTarget.RELOCATE_ESCAPE);
            }
        } else {
            this.noActionTicks = 0;
        }
    }

    private void tickCrouchSniping(ServerLevel level) {
        if (!isValidSurvivalPlayer(this.activeTarget)) {
            enterCrouchOverwatch();
            return;
        }

        // 10-block close-proximity cancel (allow an already-triggered shot animation to finish cleanly)
        byte cs = this.mob.getCombatState();
        Player closePlayer = findNearestSurvivalPlayer(CROUCH_CANCEL_RANGE);
        if (closePlayer != null && cs != PillagerRiflemanEntity.STATE_CROUCH_SHOOT) {
            this.activeTarget = closePlayer;
            beginCrouchExit(CrouchExitTarget.STANDING_ENGAGE);
            return;
        }

        this.mob.getNavigation().stop();
        this.mob.setSprinting(false);
        this.mob.setAggressive(true);
        this.mob.setTarget(this.activeTarget);
        lockFacingToward(this.activeTarget);
        this.subPhaseTicks++;

        switch (cs) {
            case PillagerRiflemanEntity.STATE_CROUCH_STANCE -> {
                double distSq = this.mob.distanceToSqr(this.activeTarget);
                if (distSq > ENGAGE_RANGE * ENGAGE_RANGE || !hasClearShot(level, this.activeTarget, true)) {
                    this.seekLosBias = true;
                    this.pendingEscapeFlag = false;
                    this.escapeThreat = this.activeTarget;
                    beginCrouchExit(CrouchExitTarget.RELOCATE_ESCAPE);
                    return;
                }

                // Telegraphed scope glint at aiming ticks 10 and 20
                if (this.subPhaseTicks == 10 || this.subPhaseTicks == 20) {
                    emitScopeGlint(level, this.activeTarget, true);
                }

                if (this.subPhaseTicks >= CROUCH_AIM_TICKS) {
                    this.subPhaseTicks = 0;
                    this.mob.setCombatState(PillagerRiflemanEntity.STATE_CROUCH_SHOOT);
                }
            }
            case PillagerRiflemanEntity.STATE_CROUCH_SHOOT -> {
                if (this.subPhaseTicks == 2) {
                    if (!this.mob.isRiflemanInLineOfSight(this.activeTarget, true)) {
                        this.mob.fireRifleShot(this.activeTarget, ARCTIC_SPREAD, true, true);
                        this.mob.setAmmo(this.mob.getAmmo() - 1);
                        this.shotsFiredFromPerch++;
                    }
                }
                if (this.subPhaseTicks >= SHOOT_TICKS) {
                    this.subPhaseTicks = 0;
                    if (findNearestSurvivalPlayer(CROUCH_CANCEL_RANGE) != null) {
                        beginCrouchExit(CrouchExitTarget.STANDING_ENGAGE);
                    } else if (this.mob.getAmmo() <= 0) {
                        // Never reload while crouched -> stand and relocate to reload
                        this.pendingEscapeFlag = false;
                        this.seekLosBias = false;
                        this.escapeThreat = this.activeTarget;
                        beginCrouchExit(CrouchExitTarget.RELOCATE_ESCAPE);
                    } else {
                        this.mob.setCombatState(PillagerRiflemanEntity.STATE_CROUCH_BOLT_CYCLE);
                    }
                }
            }
            case PillagerRiflemanEntity.STATE_CROUCH_BOLT_CYCLE -> {
                boolean fast = this.mob.isUnderOffensiveOrder();
                int soundTick = fast ? 3 : 4;
                int boltLen = fast ? FAST_BOLT_TICKS : BASE_BOLT_TICKS;
                if (this.subPhaseTicks == soundTick) {
                    this.mob.playSound(SoundEvents.PILLAGER_AMBIENT, 0.45F, 1.8F);
                }
                if (this.subPhaseTicks >= boltLen) {
                    this.subPhaseTicks = 0;
                    if (findNearestSurvivalPlayer(CROUCH_CANCEL_RANGE) != null) {
                        beginCrouchExit(CrouchExitTarget.STANDING_ENGAGE);
                    } else if (this.shotsFiredFromPerch >= this.shotBudget || this.mob.getAmmo() <= 0) {
                        this.pendingEscapeFlag = false;
                        this.seekLosBias = false;
                        this.escapeThreat = this.activeTarget;
                        beginCrouchExit(CrouchExitTarget.RELOCATE_ESCAPE);
                    } else {
                        // Set up 2nd shot from current perch
                        this.mob.setCombatState(PillagerRiflemanEntity.STATE_CROUCH_STANCE);
                    }
                }
            }
            default -> {
                this.subPhaseTicks = 0;
                this.mob.setCombatState(PillagerRiflemanEntity.STATE_CROUCH_STANCE);
            }
        }
    }

    private void tickStandingEngage(ServerLevel level) {
        if (!isValidSurvivalPlayer(this.activeTarget)) {
            this.activeTarget = findNearestSurvivalPlayer(RECROUCH_RANGE);
            if (this.activeTarget == null) {
                this.standingFromAimToCrouch = true;
                this.subPhaseTicks = 0;
                return;
            }
        }

        // If player backs beyond 16m without attacking, smoothly drop back into crouch overwatch
        double distSq = this.mob.distanceToSqr(this.activeTarget);
        byte cs = this.mob.getCombatState();
        if (distSq > RECROUCH_RANGE * RECROUCH_RANGE && cs != PillagerRiflemanEntity.STATE_SHOOTING) {
            this.standingFromAimToCrouch = true;
            this.subPhaseTicks = 0;
            this.mob.setTarget(null);
            return;
        }

        if (this.mob.getAmmo() <= 0 && cs != PillagerRiflemanEntity.STATE_SHOOTING) {
            triggerRelocateEscape(false, this.activeTarget, false);
            return;
        }

        this.mob.getNavigation().stop();
        this.mob.setSprinting(false);
        this.mob.setAggressive(true);
        this.mob.setTarget(this.activeTarget);
        lockFacingToward(this.activeTarget);
        this.subPhaseTicks++;

        switch (cs) {
            case PillagerRiflemanEntity.STATE_IDLE, PillagerRiflemanEntity.STATE_IDLE_TO_AIM -> {
                this.mob.setCombatState(PillagerRiflemanEntity.STATE_IDLE_TO_AIM);
                if (this.subPhaseTicks >= CROUCH_TRANSITION_TICKS) {
                    this.subPhaseTicks = 0;
                    this.standingNoLosTicks = 0;
                    this.mob.setCombatState(PillagerRiflemanEntity.STATE_AIMING);
                }
            }
            case PillagerRiflemanEntity.STATE_AIMING -> {
                boolean canShoot = hasClearShot(level, this.activeTarget, false);
                if (!canShoot) {
                    this.standingNoLosTicks++;
                    if (this.standingNoLosTicks >= STANDING_NO_LOS_RELOCATE_TICKS) {
                        triggerRelocateEscape(false, this.activeTarget, true);
                        return;
                    }
                } else {
                    this.standingNoLosTicks = 0;
                    if (this.subPhaseTicks == 8) {
                        emitScopeGlint(level, this.activeTarget, false);
                    }
                    if (this.subPhaseTicks >= STANDING_AIM_TICKS) {
                        this.subPhaseTicks = 0;
                        this.mob.setCombatState(PillagerRiflemanEntity.STATE_SHOOTING);
                    }
                }
            }
            case PillagerRiflemanEntity.STATE_SHOOTING -> {
                if (this.subPhaseTicks == 2) {
                    if (!this.mob.isRiflemanInLineOfSight(this.activeTarget, false)) {
                        this.mob.fireRifleShot(this.activeTarget, ARCTIC_SPREAD, true, false);
                        this.mob.setAmmo(this.mob.getAmmo() - 1);
                    }
                }
                if (this.subPhaseTicks >= SHOOT_TICKS) {
                    this.subPhaseTicks = 0;
                    if (this.mob.getAmmo() <= 0) {
                        triggerRelocateEscape(false, this.activeTarget, false);
                    } else {
                        this.mob.setCombatState(PillagerRiflemanEntity.STATE_BOLT_CYCLE);
                    }
                }
            }
            case PillagerRiflemanEntity.STATE_BOLT_CYCLE -> {
                boolean fast = this.mob.isUnderOffensiveOrder();
                int soundTick = fast ? 3 : 4;
                int boltLen = fast ? FAST_BOLT_TICKS : BASE_BOLT_TICKS;
                if (this.subPhaseTicks == soundTick) {
                    this.mob.playSound(SoundEvents.PILLAGER_AMBIENT, 0.45F, 1.8F);
                }
                if (this.subPhaseTicks >= boltLen) {
                    this.subPhaseTicks = 0;
                    this.mob.setCombatState(PillagerRiflemanEntity.STATE_AIMING);
                }
            }
            default -> {
                this.subPhaseTicks = 0;
                this.mob.setCombatState(PillagerRiflemanEntity.STATE_IDLE_TO_AIM);
            }
        }
    }

    private void tickRelocateEscape(ServerLevel level) {
        this.relocateMoveTicks++;

        // Guarantee valid waypoint
        if (this.relocateWaypoint == null) {
            this.relocateWaypoint = findRelocateWaypoint(level, this.escapeThreat, this.seekLosBias);
        }

        // Transition into reload ONLY during RELOCATE_ESCAPE (standing/moving), never crouched
        if (!this.isActivelyReloading
                && this.mob.getAmmo() < PillagerRiflemanEntity.MAX_AMMO
                && this.reloadDelayTicks <= 0) {
            this.isActivelyReloading = true;
            this.reloadTicks = 0;
            this.reloadMilestonesTriggered = 0;
            this.mob.setSprinting(false);
            this.mob.setCombatState(PillagerRiflemanEntity.STATE_RELOADING);
        }

        if (this.isActivelyReloading) {
            this.mob.setSprinting(false);
            this.mob.setCombatState(PillagerRiflemanEntity.STATE_RELOADING);
            this.mob.setAggressive(true);
            advanceRelocateReload();
        } else {
            // Pure escape run mode: play RUN animation cleanly
            this.mob.setCombatState(PillagerRiflemanEntity.STATE_IDLE);
            this.mob.setAggressive(true);
            this.mob.setSprinting(true);
            this.mob.setTarget(this.escapeThreat);
        }

        boolean arrived = this.relocateWaypoint != null
                && this.mob.blockPosition().closerThan(this.relocateWaypoint, 2.5D);

        if (arrived || this.relocateMoveTicks >= MAX_RELOCATE_MOVE_TICKS) {
            if (this.isActivelyReloading || this.mob.getAmmo() <= 0) {
                // Reached cover mid-reload: finish reloading in place before crouching/engaging
                this.mob.getNavigation().stop();
                this.mob.setSprinting(false);
                if (!this.isActivelyReloading) {
                    this.isActivelyReloading = true;
                    this.reloadTicks = 0;
                    this.reloadMilestonesTriggered = 0;
                    this.mob.setCombatState(PillagerRiflemanEntity.STATE_RELOADING);
                }
                return;
            }

            finishRelocateEscape();
            return;
        }

        if (this.relocateWaypoint != null) {
            if (this.repathCooldown <= 0 || this.mob.getNavigation().isDone()) {
                double moveSpeed = this.isActivelyReloading ? RELOAD_WALK_SPEED : ESCAPE_RUN_SPEED;
                this.mob.getNavigation().moveTo(
                        this.relocateWaypoint.getX() + 0.5D,
                        this.relocateWaypoint.getY(),
                        this.relocateWaypoint.getZ() + 0.5D,
                        moveSpeed
                );
                this.repathCooldown = 10;
            }
            if (this.relocateThreatLookTarget() != null && this.isActivelyReloading) {
                this.mob.getLookControl().setLookAt(this.relocateThreatLookTarget(), 30.0F, 30.0F);
            } else {
                this.mob.getLookControl().setLookAt(
                        this.relocateWaypoint.getX() + 0.5D,
                        this.relocateWaypoint.getY() + 1.4D,
                        this.relocateWaypoint.getZ() + 0.5D,
                        30.0F,
                        30.0F
                );
            }
        }
    }

    @Nullable
    private LivingEntity relocateThreatLookTarget() {
        if (this.escapeThreat != null && this.escapeThreat.isAlive()) {
            return this.escapeThreat;
        }
        return this.activeTarget;
    }

    private void advanceRelocateReload() {
        this.reloadTicks++;
        boolean fast = this.mob.isUnderOffensiveOrder();
        int[] bulletTicks = fast ? FAST_BULLET_TICKS : BASE_BULLET_TICKS;
        int reloadDuration = fast ? FAST_RELOAD_TICKS : BASE_RELOAD_TICKS;

        while (this.reloadMilestonesTriggered < bulletTicks.length
                && this.reloadTicks >= bulletTicks[this.reloadMilestonesTriggered]) {
            this.reloadMilestonesTriggered++;
            this.mob.setAmmo(this.mob.getAmmo() + 1);
            this.mob.playSound(SoundEvents.CROSSBOW_LOADING_MIDDLE.value(), 0.85F, 1.3F);
        }

        if (this.reloadTicks >= reloadDuration) {
            this.mob.setAmmo(PillagerRiflemanEntity.MAX_AMMO);
            this.isActivelyReloading = false;
            this.reloadTicks = 0;
            this.reloadMilestonesTriggered = 0;
            this.mob.setCombatState(PillagerRiflemanEntity.STATE_IDLE);
        }
    }

    private void finishRelocateEscape() {
        this.mob.getNavigation().stop();
        this.mob.setSprinting(false);
        this.mob.setCombatState(PillagerRiflemanEntity.STATE_IDLE);
        this.settleTicks = 15;
        this.postEscapeCornerGraceTicks = CORNER_GRACE_TICKS;
        this.seekLosBias = false;
        this.pendingEscapeFlag = false;

        Player closePlayer = findNearestSurvivalPlayer(CROUCH_CANCEL_RANGE);
        if (closePlayer != null) {
            enterStandingEngage(closePlayer);
        } else {
            enterCrouchOverwatch();
        }
    }

    private void enterCrouchOverwatch() {
        this.state = HuntState.CROUCH_OVERWATCH;
        this.pendingCrouchExit = CrouchExitTarget.NONE;
        this.standingFromAimToCrouch = false;
        this.isActivelyReloading = false;
        this.subPhaseTicks = 0;
        this.noActionTicks = 0;
        this.activeTarget = null;
        this.mob.setTarget(null);
        this.mob.setAggressive(false);
        this.mob.setSprinting(false);
        this.mob.getNavigation().stop();
        if (this.mob.getCombatState() != PillagerRiflemanEntity.STATE_CROUCH_STANCE) {
            this.mob.setCombatState(PillagerRiflemanEntity.STATE_IDLE_TO_CROUCH);
        }
    }

    private void enterCrouchSniping(Player target) {
        this.state = HuntState.CROUCH_SNIPING;
        this.pendingCrouchExit = CrouchExitTarget.NONE;
        this.standingFromAimToCrouch = false;
        this.activeTarget = target;
        this.subPhaseTicks = 0;
        this.shotsFiredFromPerch = 0;
        this.shotBudget = isPlayerLookingAtMob(target) ? 1 : 2;
        this.mob.setTarget(target);
        this.mob.setAggressive(true);
        this.mob.setSprinting(false);
        this.mob.setCombatState(PillagerRiflemanEntity.STATE_CROUCH_STANCE);
    }

    private void enterStandingEngage(Player target) {
        this.state = HuntState.STANDING_ENGAGE;
        this.pendingCrouchExit = CrouchExitTarget.NONE;
        this.standingFromAimToCrouch = false;
        this.isActivelyReloading = false;
        this.activeTarget = target;
        this.subPhaseTicks = 0;
        this.standingNoLosTicks = 0;
        this.mob.setTarget(target);
        this.mob.setAggressive(true);
        this.mob.setSprinting(false);
        this.mob.getNavigation().stop();
        this.mob.setCombatState(PillagerRiflemanEntity.STATE_IDLE_TO_AIM);
    }

    private void beginCrouchExit(CrouchExitTarget exitTarget) {
        if (this.pendingCrouchExit == CrouchExitTarget.NONE) {
            this.subPhaseTicks = 0;
        }
        this.pendingCrouchExit = exitTarget;
        this.mob.setSprinting(false);
        this.mob.setCombatState(PillagerRiflemanEntity.STATE_CROUCH_TO_IDLE);
    }

    private void triggerRelocateEscape(boolean escapeFromHit, @Nullable LivingEntity threat, boolean seekLos) {
        this.escapeThreat = threat;
        this.seekLosBias = seekLos;
        this.pendingEscapeFlag = escapeFromHit;
        this.standingFromAimToCrouch = false;

        if (this.mob.isCrouchedCombatState(this.mob.getCombatState())) {
            beginCrouchExit(CrouchExitTarget.RELOCATE_ESCAPE);
        } else if (this.mob.level() instanceof ServerLevel sl) {
            enterRelocateEscapeRunning(sl);
        }
    }

    private void enterRelocateEscapeRunning(ServerLevel level) {
        this.state = HuntState.RELOCATE_ESCAPE;
        this.pendingCrouchExit = CrouchExitTarget.NONE;
        this.standingFromAimToCrouch = false;
        this.relocateMoveTicks = 0;
        this.repathCooldown = 0;
        this.isActivelyReloading = false;
        this.reloadTicks = 0;
        this.reloadMilestonesTriggered = 0;
        this.reloadDelayTicks = (this.pendingEscapeFlag && this.mob.getAmmo() > 0) ? ESCAPE_RELOAD_DELAY_TICKS : 0;
        this.pendingEscapeFlag = false;
        this.relocateWaypoint = findRelocateWaypoint(level, this.escapeThreat, this.seekLosBias);
        this.escapeReplanCooldown = ESCAPE_REPLAN_COOLDOWN_TICKS;

        this.mob.setCombatState(PillagerRiflemanEntity.STATE_IDLE);
        this.mob.setAggressive(true);
        this.mob.setSprinting(true);
        this.mob.setTarget(this.escapeThreat);
    }

    private void lockFacingToward(LivingEntity target) {
        double dX = target.getX() - this.mob.getX();
        double dZ = target.getZ() - this.mob.getZ();
        float targetYaw = (float) (Math.atan2(dZ, dX) * (180.0D / Math.PI)) - 90.0F;
        this.mob.setYRot(targetYaw);
        this.mob.yBodyRot = targetYaw;
        this.mob.yHeadRot = targetYaw;
        this.mob.getLookControl().setLookAt(target, 60.0F, 60.0F);
    }

    private void emitScopeGlint(ServerLevel level, LivingEntity target, boolean crouched) {
        Vec3 eye = this.mob.getShotOriginEyePos(crouched);
        Vec3 dir = target.getEyePosition().subtract(eye);
        if (dir.lengthSqr() > 1.0E-4D) {
            dir = dir.normalize();
        } else {
            dir = this.mob.getLookAngle();
        }
        Vec3 glintPos = eye.add(dir.scale(0.65D));
        for (ServerPlayer sp : level.players()) {
            if (sp.distanceToSqr(glintPos.x, glintPos.y, glintPos.z) <= 96.0D * 96.0D) {
                level.sendParticles(sp, ParticleTypes.END_ROD, true, glintPos.x, glintPos.y, glintPos.z, 2, 0.04D, 0.04D, 0.04D, 0.01D);
            }
        }
    }

    private boolean isPlayerLookingAtMob(Player player) {
        Vec3 toMob = this.mob.getEyePosition().subtract(player.getEyePosition());
        if (toMob.lengthSqr() < 1.0E-4D) {
            return true;
        }
        Vec3 look = player.getLookAngle().normalize();
        return look.dot(toMob.normalize()) > SPOT_COS_THRESHOLD;
    }

    @Nullable
    private Player findBestOverwatchTarget(boolean crouched) {
        if (!(this.mob.level() instanceof ServerLevel level)) {
            return null;
        }
        Player best = null;
        double bestDistSq = ENGAGE_RANGE * ENGAGE_RANGE;
        for (Player player : level.players()) {
            if (!isValidSurvivalPlayer(player)) continue;
            double distSq = this.mob.distanceToSqr(player);
            if (distSq <= bestDistSq && hasClearShot(level, player, crouched)) {
                bestDistSq = distSq;
                best = player;
            }
        }
        return best;
    }

    @Nullable
    private Player findNearestSurvivalPlayer(double range) {
        double rangeSq = range * range;
        Player best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Player player : this.mob.level().players()) {
            if (!isValidSurvivalPlayer(player)) continue;
            double distSq = this.mob.distanceToSqr(player);
            if (distSq <= rangeSq && distSq < bestDistSq) {
                bestDistSq = distSq;
                best = player;
            }
        }
        return best;
    }

    private boolean hasAnySurvivalPlayerInSubregion() {
        for (Player player : this.mob.level().players()) {
            if (!isValidSurvivalPlayer(player)) continue;
            int px = player.getBlockX();
            int pz = player.getBlockZ();
            if (px >= this.subMinX - 8 && px <= this.subMaxX + 8
                    && pz >= this.subMinZ - 8 && pz <= this.subMaxZ + 8) {
                return true;
            }
        }
        return false;
    }

    private static boolean isValidSurvivalPlayer(@Nullable Player player) {
        return player != null && player.isAlive() && !player.isCreative() && !player.isSpectator();
    }

    private boolean hasClearShot(ServerLevel level, Player player, boolean crouched) {
        Vec3 origin = this.mob.getShotOriginEyePos(crouched);
        Vec3 aimPoint = new Vec3(player.getX(), player.getY(0.5D), player.getZ());
        Vec3 eyePoint = player.getEyePosition();

        if (SmokeScreenEntity.isObstructedBySmoke(origin, eyePoint)
                || SmokeScreenEntity.isObstructedBySmoke(origin, aimPoint)) {
            return false;
        }

        HitResult visualHit = level.clip(new ClipContext(origin, eyePoint, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, this.mob));
        if (visualHit.getType() != HitResult.Type.MISS) {
            return false;
        }

        HitResult bulletHit = level.clip(new ClipContext(origin, aimPoint, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this.mob));
        if (bulletHit.getType() != HitResult.Type.MISS) {
            return false;
        }

        return !this.mob.isRiflemanInLineOfSight(player, crouched);
    }

    private boolean isOutsideSubregionLeash() {
        int x = this.mob.getBlockX();
        int z = this.mob.getBlockZ();
        return x < this.subMinX + 2 || x > this.subMaxX - 2 || z < this.subMinZ + 2 || z > this.subMaxZ - 2;
    }

    @Nullable
    private BlockPos findRelocateWaypoint(ServerLevel level, @Nullable LivingEntity threat, boolean seekLos) {
        int minX = this.subMinX + 4;
        int maxX = this.subMaxX - 4;
        int minZ = this.subMinZ + 4;
        int maxZ = this.subMaxZ - 4;

        BlockPos origin = this.mob.blockPosition();
        Vec3 awayDir = null;
        if (threat != null) {
            Vec3 delta = this.mob.position().subtract(threat.position());
            Vec3 horiz = new Vec3(delta.x, 0.0D, delta.z);
            if (horiz.lengthSqr() > 1.0E-4D) {
                awayDir = horiz.normalize();
            }
        }

        BlockPos best = null;
        double bestScore = -Double.MAX_VALUE;
        for (int attempt = 0; attempt < 26; attempt++) {
            double baseAngle = awayDir != null
                    ? Math.atan2(awayDir.z, awayDir.x)
                    : this.mob.getRandom().nextDouble() * Math.PI * 2.0D;
            double flankSign = (attempt % 2 == 0) ? 1.0D : -1.0D;
            double offsetAngle = seekLos
                    ? (this.mob.getRandom().nextDouble() - 0.5D) * Math.PI * 1.4D
                    : flankSign * (Math.PI * 0.35D + this.mob.getRandom().nextDouble() * Math.PI * 0.35D);
            double angle = baseAngle + offsetAngle;
            double dist = 16.0D + this.mob.getRandom().nextDouble() * 14.0D;

            int tx = Mth.clamp((int) Math.round(origin.getX() + Math.cos(angle) * dist), minX, maxX);
            int tz = Mth.clamp((int) Math.round(origin.getZ() + Math.sin(angle) * dist), minZ, maxZ);

            // Use ignoreIceBlocks = false so frozen rivers are skipped and ice peaks keep open-air surface
            int groundY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, tx, tz, false);
            if (groundY == Integer.MIN_VALUE) continue;

            BlockPos candidate = new BlockPos(tx, groundY, tz);
            if (!isPassableStandSpot(level, candidate)) continue;

            double moveDist = Math.sqrt(candidate.distSqr(origin));
            double score = 0.0D;
            if (moveDist >= 12.0D) {
                score += 10.0D;
            } else {
                score -= (12.0D - moveDist) * 1.5D;
            }

            // Elevation advantage
            score += (candidate.getY() - origin.getY()) * 2.0D;
            // Nearby arctic cover bonus (spruce, snow hills, ice)
            score += countNearbyArcticCover(level, candidate) * 2.0D;

            if (threat != null && threat.isAlive()) {
                double threatDist = Math.sqrt(candidate.distToCenterSqr(threat.getX(), candidate.getY(), threat.getZ()));
                if (threatDist >= 22.0D && threatDist <= 38.0D) {
                    score += 18.0D;
                } else if (threatDist >= 14.0D && threatDist <= 38.0D) {
                    score += 8.0D;
                } else {
                    score -= Math.abs(threatDist - 28.0D) * 0.9D;
                }

                // Flank angle relative to threat-to-mob axis
                if (awayDir != null) {
                    Vec3 candVec = new Vec3(candidate.getX() + 0.5D - threat.getX(), 0.0D, candidate.getZ() + 0.5D - threat.getZ());
                    if (candVec.lengthSqr() > 1.0E-4D) {
                        double dot = candVec.normalize().dot(awayDir);
                        if (dot >= -0.45D && dot <= 0.55D) {
                            score += 12.0D; // ~60-115 deg flank
                        }
                    }
                }

                boolean losBlocked = isLosBlockedFrom(level, candidate, threat);
                if (seekLos) {
                    score += losBlocked ? -10.0D : 22.0D;
                } else {
                    score += losBlocked ? 14.0D : -4.0D;
                }
            }

            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best;
    }

    private static boolean isPassableStandSpot(ServerLevel level, BlockPos standPos) {
        if (!level.hasChunkAt(standPos)) {
            return false;
        }
        if (!level.getFluidState(standPos).isEmpty() || !level.getFluidState(standPos.below()).isEmpty()) {
            return false;
        }
        BlockState below = level.getBlockState(standPos.below());
        if (!below.blocksMotion() || below.is(Blocks.POWDER_SNOW)) {
            return false;
        }
        return !level.getBlockState(standPos).blocksMotion()
                && !level.getBlockState(standPos.above()).blocksMotion();
    }

    private static int countNearbyArcticCover(ServerLevel level, BlockPos pos) {
        int cover = 0;
        for (int dx = -2; dx <= 2; dx += 2) {
            for (int dz = -2; dz <= 2; dz += 2) {
                if (dx == 0 && dz == 0) continue;
                BlockState s = level.getBlockState(pos.offset(dx, 1, dz));
                if (s.blocksMotion() || s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS)) {
                    cover++;
                }
            }
        }
        return cover;
    }

    private boolean isLosBlockedFrom(ServerLevel level, BlockPos standPos, LivingEntity threat) {
        Vec3 from = new Vec3(standPos.getX() + 0.5D, standPos.getY() + 1.35D, standPos.getZ() + 0.5D);
        Vec3 to = threat.getEyePosition();
        HitResult hit = level.clip(new ClipContext(from, to, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, this.mob));
        return hit.getType() != HitResult.Type.MISS;
    }
}
