package com.warfront.ai.goal;

import com.warfront.entity.PillagerScoutEntity;
import com.warfront.entity.SmokeScreenEntity;
import com.warfront.mission.site.MissionSiteAnchorResolver;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;

/**
 * 3-state evasive ambush AI for WETLAND_SCOUT_AMBUSH Scouts:
 * - PROWLING: patrols dry cover within the assigned subregion with daggers sheathed.
 * - AMBUSH_STRIKE: darts in for a fast 2-hit burst when a player stumbles close or is flanked.
 * - SMOKE_EVADE: pops a smoke bomb at impact timing and sprints to a secluded dry cover waypoint.
 */
public class ScoutAmbushGoal extends Goal {

    private static final double PROWL_SPEED = 0.95D;
    private static final double STRIKE_SPEED = 1.28D;
    private static final double EVADE_SPEED = 1.32D;

    private static final double PROXIMITY_AMBUSH_RANGE = 6.5D;
    private static final double FLANK_AMBUSH_RANGE = 8.0D;
    private static final double SPOT_EVADE_RANGE = 18.0D;
    private static final double SMOKE_TRIGGER_RANGE = 16.0D;
    private static final double STRIKE_ABORT_RANGE = 11.0D;
    private static final int MAX_STRIKE_TICKS = 45;
    private static final int MAX_EVADE_TICKS = 120;
    private static final int SAFE_BREAK_LOS_TICKS = 40;
    private static final int STRIKE_COOLDOWN_TICKS = 120;

    private enum AmbushState {
        PROWLING,
        AMBUSH_STRIKE,
        SMOKE_EVADE
    }

    private final PillagerScoutEntity scout;
    private final int subMinX;
    private final int subMaxX;
    private final int subMinZ;
    private final int subMaxZ;

    private AmbushState state = AmbushState.PROWLING;
    private BlockPos currentWaypoint = null;
    private Player activePlayerTarget = null;
    private LivingEntity evadeThreat = null;
    private int stateTicks = 0;
    private int safeTicks = 0;
    private int strikeHitsLanded = 0;
    private int strikeAttackCooldown = 0;
    private int strikeCooldownTicks = 0;
    private int repathCooldown = 0;

    public ScoutAmbushGoal(PillagerScoutEntity scout, int regionX, int regionZ, int subX, int subZ) {
        this.scout = scout;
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
        return this.scout.isAlive() && this.scout.isAmbushScout();
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void start() {
        enterProwling();
    }

    @Override
    public void stop() {
        this.scout.setTacticalSprint(false);
        this.scout.setTarget(null);
        this.scout.getNavigation().stop();
    }

    @Override
    public void tick() {
        if (!(this.scout.level() instanceof ServerLevel serverLevel)) {
            return;
        }

        this.stateTicks++;
        if (this.strikeCooldownTicks > 0) {
            this.strikeCooldownTicks--;
        }
        if (this.strikeAttackCooldown > 0) {
            this.strikeAttackCooldown--;
        }
        if (this.repathCooldown > 0) {
            this.repathCooldown--;
        }

        // Enforce subregion containment unless currently winding up the stationary smoke slam
        if (!this.scout.isSmokeBombImpactPending() && isOutsideSubregionLeash()) {
            BlockPos returnPos = findDryProwlWaypoint(serverLevel);
            if (returnPos != null) {
                this.currentWaypoint = returnPos;
                this.scout.getNavigation().moveTo(returnPos.getX() + 0.5D, returnPos.getY(), returnPos.getZ() + 0.5D, EVADE_SPEED);
            }
        }

        switch (this.state) {
            case PROWLING -> tickProwling(serverLevel);
            case AMBUSH_STRIKE -> tickAmbushStrike(serverLevel);
            case SMOKE_EVADE -> tickSmokeEvade(serverLevel);
        }
    }

    private void tickProwling(ServerLevel level) {
        this.scout.setTacticalSprint(false);
        this.scout.setTarget(null);

        // React immediately to taking damage
        LivingEntity attacker = this.scout.getLastHurtByMob();
        if (attacker != null && attacker.isAlive() && this.scout.tickCount - this.scout.getLastHurtByMobTimestamp() <= 20) {
            enterSmokeEvade(level, attacker);
            return;
        }

        Player nearestPlayer = findNearestSurvivalPlayer(SPOT_EVADE_RANGE);
        if (nearestPlayer != null) {
            double distSq = this.scout.distanceToSqr(nearestPlayer);
            boolean canAmbush = distSq <= PROXIMITY_AMBUSH_RANGE * PROXIMITY_AMBUSH_RANGE
                    || (this.strikeCooldownTicks <= 0
                    && distSq <= FLANK_AMBUSH_RANGE * FLANK_AMBUSH_RANGE
                    && isFlankingOrBehind(nearestPlayer));

            if (canAmbush && this.strikeCooldownTicks <= 0) {
                enterAmbushStrike(nearestPlayer);
                return;
            }

            if (hasClearVisualContact(nearestPlayer)) {
                enterSmokeEvade(level, nearestPlayer);
                return;
            }
        }

        boolean needNewWaypoint = this.currentWaypoint == null
                || this.scout.blockPosition().closerThan(this.currentWaypoint, 2.5D)
                || (this.repathCooldown <= 0 && this.scout.getNavigation().isDone());
        if (needNewWaypoint) {
            this.currentWaypoint = findDryProwlWaypoint(level);
            this.repathCooldown = 20;
        }
        if (this.currentWaypoint != null && (this.scout.getNavigation().isDone() || this.stateTicks % 20 == 0)) {
            this.scout.getNavigation().moveTo(
                    this.currentWaypoint.getX() + 0.5D,
                    this.currentWaypoint.getY(),
                    this.currentWaypoint.getZ() + 0.5D,
                    PROWL_SPEED
            );
        }
    }

    private void tickAmbushStrike(ServerLevel level) {
        if (this.activePlayerTarget == null
                || !this.activePlayerTarget.isAlive()
                || this.activePlayerTarget.isCreative()
                || this.activePlayerTarget.isSpectator()) {
            enterProwling();
            return;
        }

        double distSq = this.scout.distanceToSqr(this.activePlayerTarget);
        if (this.strikeHitsLanded >= 2
                || this.stateTicks >= MAX_STRIKE_TICKS
                || this.scout.hurtTime > 0
                || distSq > STRIKE_ABORT_RANGE * STRIKE_ABORT_RANGE) {
            this.strikeCooldownTicks = STRIKE_COOLDOWN_TICKS;
            enterSmokeEvade(level, this.activePlayerTarget);
            return;
        }

        this.scout.setTacticalSprint(true);
        this.scout.setTarget(this.activePlayerTarget);
        this.scout.getLookControl().setLookAt(this.activePlayerTarget, 30.0F, 30.0F);

        if (this.repathCooldown <= 0) {
            this.scout.getNavigation().moveTo(this.activePlayerTarget, STRIKE_SPEED);
            this.repathCooldown = 5;
        }

        double reachSq = 2.6D * 2.6D;
        if (distSq <= reachSq && this.strikeAttackCooldown <= 0) {
            if (this.scout.doHurtTarget(this.activePlayerTarget)) {
                this.strikeHitsLanded++;
                this.strikeAttackCooldown = 10;
            }
        }
    }

    private void tickSmokeEvade(ServerLevel level) {
        this.scout.setTarget(null);
        this.scout.setLastHurtByMob(null);

        LivingEntity threat = resolveActiveThreat();
        if (this.scout.isSmokeBombImpactPending()) {
            this.scout.setTacticalSprint(false);
            this.scout.getNavigation().stop();
            if (threat != null) {
                this.scout.getLookControl().setLookAt(threat, 30.0F, 30.0F);
            }
            return;
        }

        this.scout.setTacticalSprint(true);

        boolean threatSafe = threat == null
                || !threat.isAlive()
                || (this.scout.distanceToSqr(threat) >= SPOT_EVADE_RANGE * SPOT_EVADE_RANGE
                && !hasClearVisualContact(threat));
        if (threatSafe) {
            this.safeTicks++;
        } else {
            this.safeTicks = 0;
        }

        if (this.safeTicks >= SAFE_BREAK_LOS_TICKS || this.stateTicks >= MAX_EVADE_TICKS) {
            enterProwling();
            return;
        }

        boolean needNewEscape = this.currentWaypoint == null
                || this.scout.blockPosition().closerThan(this.currentWaypoint, 2.5D)
                || (this.repathCooldown <= 0 && this.scout.getNavigation().isDone());
        if (needNewEscape) {
            this.currentWaypoint = findDryEscapeWaypoint(level, threat);
            this.repathCooldown = 12;
        }
        if (this.currentWaypoint != null && (this.scout.getNavigation().isDone() || this.stateTicks % 10 == 0)) {
            this.scout.getNavigation().moveTo(
                    this.currentWaypoint.getX() + 0.5D,
                    this.currentWaypoint.getY(),
                    this.currentWaypoint.getZ() + 0.5D,
                    EVADE_SPEED
            );
        }
    }

    private void enterProwling() {
        this.state = AmbushState.PROWLING;
        this.stateTicks = 0;
        this.safeTicks = 0;
        this.activePlayerTarget = null;
        this.evadeThreat = null;
        this.currentWaypoint = null;
        this.scout.setTacticalSprint(false);
        this.scout.setTarget(null);
    }

    private void enterAmbushStrike(Player player) {
        this.state = AmbushState.AMBUSH_STRIKE;
        this.stateTicks = 0;
        this.strikeHitsLanded = 0;
        this.strikeAttackCooldown = 0;
        this.repathCooldown = 0;
        this.activePlayerTarget = player;
        this.scout.setDaggersDrawn(true);
        this.scout.setTacticalSprint(true);
        this.scout.setTarget(player);
    }

    private void enterSmokeEvade(ServerLevel level, LivingEntity threat) {
        this.state = AmbushState.SMOKE_EVADE;
        this.stateTicks = 0;
        this.safeTicks = 0;
        this.repathCooldown = 0;
        this.activePlayerTarget = null;
        this.evadeThreat = threat;
        this.scout.setTarget(null);
        this.scout.setLastHurtByMob(null);

        if (this.scout.canUseSmokeBomb()
                && (threat == null || this.scout.distanceToSqr(threat) <= SMOKE_TRIGGER_RANGE * SMOKE_TRIGGER_RANGE)) {
            this.scout.triggerSmokeBomb();
        }
        this.currentWaypoint = findDryEscapeWaypoint(level, threat);
        if (!this.scout.isSmokeBombImpactPending() && this.currentWaypoint != null) {
            this.scout.setTacticalSprint(true);
            this.scout.getNavigation().moveTo(
                    this.currentWaypoint.getX() + 0.5D,
                    this.currentWaypoint.getY(),
                    this.currentWaypoint.getZ() + 0.5D,
                    EVADE_SPEED
            );
        }
    }

    private LivingEntity resolveActiveThreat() {
        if (this.evadeThreat != null && this.evadeThreat.isAlive()) {
            if (!(this.evadeThreat instanceof Player p) || (!p.isCreative() && !p.isSpectator())) {
                return this.evadeThreat;
            }
        }
        return findNearestSurvivalPlayer(24.0D);
    }

    private Player findNearestSurvivalPlayer(double range) {
        double rangeSq = range * range;
        Player best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Player player : this.scout.level().players()) {
            if (!player.isAlive() || player.isCreative() || player.isSpectator()) {
                continue;
            }
            double distSq = this.scout.distanceToSqr(player);
            if (distSq <= rangeSq && distSq < bestDistSq) {
                bestDistSq = distSq;
                best = player;
            }
        }
        return best;
    }

    private boolean hasClearVisualContact(LivingEntity target) {
        if (!this.scout.hasLineOfSight(target)) {
            return false;
        }
        return !SmokeScreenEntity.isObstructedBySmoke(this.scout.getEyePosition(), target.getEyePosition());
    }

    private boolean isFlankingOrBehind(Player player) {
        Vec3 toScout = this.scout.position().subtract(player.position());
        Vec3 horizToScout = new Vec3(toScout.x, 0.0D, toScout.z);
        if (horizToScout.lengthSqr() < 1.0E-4D) {
            return false;
        }
        Vec3 look = player.getLookAngle();
        Vec3 horizLook = new Vec3(look.x, 0.0D, look.z);
        if (horizLook.lengthSqr() < 1.0E-4D) {
            return false;
        }
        return horizLook.normalize().dot(horizToScout.normalize()) < 0.25D;
    }

    private boolean isOutsideSubregionLeash() {
        int x = this.scout.getBlockX();
        int z = this.scout.getBlockZ();
        return x < this.subMinX + 2 || x > this.subMaxX - 2 || z < this.subMinZ + 2 || z > this.subMaxZ - 2;
    }

    private BlockPos findDryProwlWaypoint(ServerLevel level) {
        int minX = this.subMinX + 4;
        int maxX = this.subMaxX - 4;
        int minZ = this.subMinZ + 4;
        int maxZ = this.subMaxZ - 4;

        BlockPos origin = this.scout.blockPosition();
        BlockPos best = null;
        double bestScore = -Double.MAX_VALUE;

        for (int attempt = 0; attempt < 18; attempt++) {
            double angle = this.scout.getRandom().nextDouble() * Math.PI * 2.0D;
            double dist = 8.0D + this.scout.getRandom().nextDouble() * 8.0D;
            int tx = Mth.clamp((int) Math.round(origin.getX() + Math.cos(angle) * dist), minX, maxX);
            int tz = Mth.clamp((int) Math.round(origin.getZ() + Math.sin(angle) * dist), minZ, maxZ);

            int groundY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, tx, tz);
            if (groundY == Integer.MIN_VALUE) {
                continue;
            }
            BlockPos candidate = new BlockPos(tx, groundY, tz);
            if (!isPassableStandSpot(level, candidate)) {
                continue;
            }
            double score = countNearbyFoliageCover(level, candidate) * 3.0D + this.scout.getRandom().nextDouble();
            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best;
    }

    private BlockPos findDryEscapeWaypoint(ServerLevel level, LivingEntity threat) {
        int minX = this.subMinX + 4;
        int maxX = this.subMaxX - 4;
        int minZ = this.subMinZ + 4;
        int maxZ = this.subMaxZ - 4;

        Vec3 awayDir = null;
        if (threat != null) {
            Vec3 delta = this.scout.position().subtract(threat.position());
            Vec3 horiz = new Vec3(delta.x, 0.0D, delta.z);
            if (horiz.lengthSqr() > 1.0E-4D) {
                awayDir = horiz.normalize();
            }
        }

        BlockPos best = null;
        double bestScore = -Double.MAX_VALUE;
        for (int attempt = 0; attempt < 24; attempt++) {
            double baseAngle = awayDir != null
                    ? Math.atan2(awayDir.z, awayDir.x)
                    : this.scout.getRandom().nextDouble() * Math.PI * 2.0D;
            double spread = (this.scout.getRandom().nextDouble() - 0.5D) * Math.PI * 1.1D;
            double angle = baseAngle + spread;
            double dist = 18.0D + this.scout.getRandom().nextDouble() * 8.0D;

            int tx = Mth.clamp((int) Math.round(this.scout.getX() + Math.cos(angle) * dist), minX, maxX);
            int tz = Mth.clamp((int) Math.round(this.scout.getZ() + Math.sin(angle) * dist), minZ, maxZ);

            int groundY = MissionSiteAnchorResolver.findBareTerrainSurfaceY(level, tx, tz);
            if (groundY == Integer.MIN_VALUE) {
                continue;
            }
            BlockPos candidate = new BlockPos(tx, groundY, tz);
            if (!isPassableStandSpot(level, candidate)) {
                continue;
            }

            double score = 0.0D;
            if (threat != null) {
                double threatDist = Math.sqrt(candidate.distToCenterSqr(threat.getX(), candidate.getY(), threat.getZ()));
                score += threatDist;
                if (isLosBlockedBetween(level, candidate, threat)) {
                    score += 14.0D;
                }
            } else {
                score += Math.sqrt(candidate.distSqr(this.scout.blockPosition()));
            }
            score += countNearbyFoliageCover(level, candidate) * 2.5D;

            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best != null ? best : findDryProwlWaypoint(level);
    }

    private boolean isPassableStandSpot(ServerLevel level, BlockPos standPos) {
        if (!level.getFluidState(standPos).isEmpty() || !level.getFluidState(standPos.below()).isEmpty()) {
            return false;
        }
        BlockState below = level.getBlockState(standPos.below());
        if (!below.blocksMotion()) {
            return false;
        }
        return !level.getBlockState(standPos).blocksMotion()
                && !level.getBlockState(standPos.above()).blocksMotion();
    }

    private int countNearbyFoliageCover(ServerLevel level, BlockPos pos) {
        int cover = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockState s = level.getBlockState(pos.offset(dx, 1, dz));
                if (s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS)) {
                    cover++;
                }
            }
        }
        return cover;
    }

    private boolean isLosBlockedBetween(ServerLevel level, BlockPos standPos, LivingEntity threat) {
        Vec3 from = new Vec3(standPos.getX() + 0.5D, standPos.getY() + 1.5D, standPos.getZ() + 0.5D);
        Vec3 to = threat.getEyePosition();
        HitResult hit = level.clip(new ClipContext(from, to, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, this.scout));
        return hit.getType() != HitResult.Type.MISS;
    }
}
