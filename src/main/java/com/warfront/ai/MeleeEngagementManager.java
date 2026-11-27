package com.warfront.ai;

import com.warfront.entity.PillagerEliteEntity;
import com.warfront.entity.PillagerLegionnaireEntity;
import com.warfront.entity.PillagerWarriorEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coordinates melee engagements against players to prevent mob dogpiling / lynching.
 * Enforces a strict limit of 2 active melee attackers (4 under Commander Flag Rally) per player.
 * Continuously flushes stale, escaped, stuck, or non-melee slot holders in favor of closer eligible
 * challengers, prioritizing distance first with a bounded Armored Elite preference and hysteresis
 * to prevent target-thrashing.
 */
public class MeleeEngagementManager {

    public static final int DEFENSIVE_ACTIVE_SLOTS = 1;
    public static final int BASE_ACTIVE_SLOTS = 2;
    public static final int OFFENSIVE_ACTIVE_SLOTS = 4;
    public static final int RALLIED_ACTIVE_SLOTS = OFFENSIVE_ACTIVE_SLOTS;
    public static final int MAX_ACTIVE_SLOTS = OFFENSIVE_ACTIVE_SLOTS;

    private static final long REBALANCE_INTERVAL_TICKS = 10L;
    private static final long FAST_REBALANCE_INTERVAL_TICKS = 2L;

    private static final double HARD_FLUSH_DISTANCE = 18.0D;
    private static final double HARD_FLUSH_DISTANCE_SQ = HARD_FLUSH_DISTANCE * HARD_FLUSH_DISTANCE;
    private static final double SOFT_FLUSH_INCUMBENT_DIST = 12.0D;
    private static final double SOFT_FLUSH_CHALLENGER_DIST = 8.0D;
    private static final double SOFT_FLUSH_CHALLENGER_DIST_SQ = SOFT_FLUSH_CHALLENGER_DIST * SOFT_FLUSH_CHALLENGER_DIST;
    private static final double MAX_PROMOTE_DISTANCE = 24.0D;
    private static final double MAX_PROMOTE_DISTANCE_SQ = MAX_PROMOTE_DISTANCE * MAX_PROMOTE_DISTANCE;
    private static final double MAX_RESERVE_TRACK_DISTANCE_SQ = 48.0D * 48.0D;

    private static final double PREEMPT_MARGIN = 3.5D;
    private static final double CLOSE_THREAT_DIST = 5.5D;
    private static final double FAR_INCUMBENT_DIST = 9.0D;
    private static final long MIN_SLOT_HOLD_TICKS = 20L;

    private static final double STUCK_CHECK_MIN_DIST = 4.5D;
    private static final long STUCK_FLUSH_TICKS = 50L;
    private static final long STUCK_REENTRY_COOLDOWN_TICKS = 60L;

    private static final double VERTICAL_PENALTY_THRESHOLD = 3.0D;
    private static final double VERTICAL_PENALTY_PER_BLOCK = 2.5D;
    private static final double NO_LOS_PENALTY = 4.0D;

    private static final double ELITE_BONUS_MAX_RANGE_SQ = 14.0D * 14.0D;
    private static final double ELITE_DISTANCE_BONUS = 4.0D;

    private static final double DIRECT_MELEE_MAX_RANGE_SQ = 6.5D * 6.5D;

    private static final Map<UUID, EngagementGroup> GROUPS = new ConcurrentHashMap<>();

    private record Candidate(UUID id, Mob mob, boolean isElite, double rawDist, double effDist) {
    }

    private static final class SlotTracker {
        long assignedTick;
        long lastProgressTick;
        double lastCheckX;
        double lastCheckZ;
        double lastDistToPlayer;

        SlotTracker(long now, Mob mob, double rawDist) {
            this.assignedTick = now;
            this.lastProgressTick = now;
            this.lastCheckX = mob.getX();
            this.lastCheckZ = mob.getZ();
            this.lastDistToPlayer = rawDist;
        }
    }

    private static boolean isEligibleForMelee(Mob mob) {
        if (mob == null || !mob.isAlive() || mob.isRemoved()) {
            return false;
        }
        if (mob instanceof PillagerEliteEntity elite) {
            byte action = elite.getActionState();
            return action != PillagerEliteEntity.ACTION_STANCE_XBOW
                    && action != PillagerEliteEntity.ACTION_SHOOT_XBOW
                    && action != PillagerEliteEntity.ACTION_SWORD_TO_XBOW;
        }
        if (mob instanceof PillagerLegionnaireEntity legionnaire) {
            return legionnaire.getStance() != PillagerLegionnaireEntity.STANCE_SPEARLESS_SHIELD
                    && legionnaire.getActionState() != PillagerLegionnaireEntity.ACTION_SPEAR_PICK_UP;
        }
        return true;
    }

    private static boolean isBusyAttacking(Mob mob) {
        if (mob instanceof PillagerWarriorEntity warrior) {
            return warrior.isAttacking();
        }
        if (mob instanceof PillagerLegionnaireEntity legionnaire) {
            return legionnaire.isBusyInAction();
        }
        if (mob instanceof PillagerEliteEntity elite) {
            byte action = elite.getActionState();
            return action == PillagerEliteEntity.ACTION_ATTACK_1
                    || action == PillagerEliteEntity.ACTION_ATTACK_2
                    || action == PillagerEliteEntity.ACTION_ATTACK_3
                    || action == PillagerEliteEntity.ACTION_ATTACK_4
                    || action == PillagerEliteEntity.ACTION_KICK
                    || action == PillagerEliteEntity.ACTION_STAB_WINDUP
                    || action == PillagerEliteEntity.ACTION_STAB_CHARGE
                    || action == PillagerEliteEntity.ACTION_STAB_THRUST;
        }
        return false;
    }

    private static double computeEffectiveDistance(Mob mob, Player player, boolean isElite) {
        double distSq = mob.distanceToSqr(player);
        double score = Math.sqrt(distSq);
        double dy = Math.abs(mob.getY() - player.getY());
        if (dy > VERTICAL_PENALTY_THRESHOLD) {
            score += (dy - VERTICAL_PENALTY_THRESHOLD) * VERTICAL_PENALTY_PER_BLOCK;
        }
        if (!mob.getSensing().hasLineOfSight(player)) {
            score += NO_LOS_PENALTY;
        }
        if (isElite && distSq <= ELITE_BONUS_MAX_RANGE_SQ) {
            score = Math.max(0.0D, score - ELITE_DISTANCE_BONUS);
        }
        return score;
    }

    private static boolean isEliteMob(Mob mob) {
        return mob instanceof PillagerEliteEntity;
    }

    private static class EngagementGroup {
        final UUID targetId;
        final UUID[] activeSlots = new UUID[MAX_ACTIVE_SLOTS];
        // Key: mob UUID, Value: boolean isElite
        final Map<UUID, Boolean> reserveMobs = new ConcurrentHashMap<>();
        final Map<UUID, SlotTracker> activeTrackers = new HashMap<>();
        final Map<UUID, Long> flushCooldownUntil = new HashMap<>();
        CommanderOrder activeOrder = CommanderOrder.NONE;
        long orderExpiryGameTime = 0L;
        long lastRebalanceGameTime = -100L;

        EngagementGroup(UUID targetId) {
            this.targetId = targetId;
        }

        int getMaxSlots(Level level) {
            if (level != null && level.getGameTime() < orderExpiryGameTime) {
                if (activeOrder == CommanderOrder.OFFENSIVE) {
                    return OFFENSIVE_ACTIVE_SLOTS;
                }
                if (activeOrder == CommanderOrder.DEFENSIVE) {
                    return DEFENSIVE_ACTIVE_SLOTS;
                }
            }
            return BASE_ACTIVE_SLOTS;
        }

        private boolean holdsActiveSlot(UUID mobId) {
            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                if (mobId.equals(activeSlots[i])) {
                    return true;
                }
            }
            return false;
        }

        private boolean isValidTargetingPlayer(Mob mob) {
            return mob != null
                    && mob.isAlive()
                    && !mob.isRemoved()
                    && mob.getTarget() != null
                    && targetId.equals(mob.getTarget().getUUID());
        }

        private void updateTrackerProgress(UUID mobId, Mob mob, Player player, double rawDist, long now) {
            SlotTracker tracker = activeTrackers.get(mobId);
            if (tracker == null) {
                activeTrackers.put(mobId, new SlotTracker(now, mob, rawDist));
                return;
            }

            if (rawDist <= STUCK_CHECK_MIN_DIST || isBusyAttacking(mob)) {
                tracker.lastProgressTick = now;
                tracker.lastDistToPlayer = rawDist;
                tracker.lastCheckX = mob.getX();
                tracker.lastCheckZ = mob.getZ();
                return;
            }

            double dx = mob.getX() - tracker.lastCheckX;
            double dz = mob.getZ() - tracker.lastCheckZ;
            double horizMovedSq = dx * dx + dz * dz;
            if ((tracker.lastDistToPlayer - rawDist >= 0.75D)
                    || (horizMovedSq >= 1.25D && mob.getNavigation().isInProgress() && mob.getSensing().hasLineOfSight(player))) {
                tracker.lastProgressTick = now;
                tracker.lastDistToPlayer = rawDist;
                tracker.lastCheckX = mob.getX();
                tracker.lastCheckZ = mob.getZ();
            }
        }

        private boolean isStuck(Mob mob, SlotTracker tracker, double rawDist, long now) {
            return tracker != null
                    && rawDist > STUCK_CHECK_MIN_DIST
                    && !isBusyAttacking(mob)
                    && (now - tracker.lastProgressTick >= STUCK_FLUSH_TICKS);
        }

        synchronized void maybeRebalance(ServerLevel sl, Mob requester, Player player) {
            long now = sl.getGameTime();
            long elapsed = now - this.lastRebalanceGameTime;
            boolean fastTrigger = !holdsActiveSlot(requester.getUUID())
                    && isEligibleForMelee(requester)
                    && now >= this.flushCooldownUntil.getOrDefault(requester.getUUID(), 0L)
                    && requester.distanceToSqr(player) <= SOFT_FLUSH_CHALLENGER_DIST_SQ
                    && elapsed >= FAST_REBALANCE_INTERVAL_TICKS;
            if (elapsed >= REBALANCE_INTERVAL_TICKS || fastTrigger) {
                rebalance(sl);
            }
        }

        synchronized boolean requestSlot(Mob mob, Player player, boolean isElite) {
            UUID mobId = mob.getUUID();
            int maxSlots = getMaxSlots(mob.level());
            long now = mob.level().getGameTime();

            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                if (mobId.equals(activeSlots[i])) {
                    if (i < maxSlots) {
                        reserveMobs.remove(mobId);
                        activeTrackers.computeIfAbsent(mobId, k -> new SlotTracker(now, mob, mob.distanceTo(player)));
                        return true;
                    } else {
                        activeSlots[i] = null;
                        activeTrackers.remove(mobId);
                        reserveMobs.put(mobId, isElite);
                        return false;
                    }
                }
            }

            double distSq = mob.distanceToSqr(player);
            if (distSq <= MAX_PROMOTE_DISTANCE_SQ
                    && isEligibleForMelee(mob)
                    && now >= flushCooldownUntil.getOrDefault(mobId, 0L)) {
                for (int i = 0; i < maxSlots; i++) {
                    if (activeSlots[i] == null) {
                        activeSlots[i] = mobId;
                        reserveMobs.remove(mobId);
                        activeTrackers.put(mobId, new SlotTracker(now, mob, Math.sqrt(distSq)));
                        return true;
                    }
                }
            }

            if (distSq <= MAX_RESERVE_TRACK_DISTANCE_SQ) {
                reserveMobs.put(mobId, isElite);
            } else {
                reserveMobs.remove(mobId);
            }
            return false;
        }

        synchronized boolean isEngaged(Mob mob) {
            UUID mobId = mob.getUUID();
            int maxSlots = getMaxSlots(mob.level());
            for (int i = 0; i < maxSlots; i++) {
                if (mobId.equals(activeSlots[i])) {
                    return true;
                }
            }
            return false;
        }

        synchronized int getSlotIndex(Mob mob) {
            UUID mobId = mob.getUUID();
            int maxSlots = getMaxSlots(mob.level());
            for (int i = 0; i < maxSlots; i++) {
                if (mobId.equals(activeSlots[i])) {
                    return i;
                }
            }
            return -1;
        }

        synchronized void releaseSlot(Mob mob, Level level) {
            UUID mobId = mob.getUUID();
            reserveMobs.remove(mobId);
            activeTrackers.remove(mobId);

            boolean released = false;
            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                if (mobId.equals(activeSlots[i])) {
                    activeSlots[i] = null;
                    released = true;
                    break;
                }
            }

            if (released) {
                promoteReserve(level);
            }
        }

        synchronized void promoteReserve(Level level) {
            if (!(level instanceof ServerLevel sl)) return;
            Player player = sl.getPlayerByUUID(targetId);
            if (player == null || !player.isAlive() || player.isCreative() || player.isSpectator()) {
                GROUPS.remove(targetId);
                return;
            }

            int maxSlots = getMaxSlots(level);
            int vacantIdx = -1;
            for (int i = 0; i < maxSlots; i++) {
                if (activeSlots[i] == null) {
                    vacantIdx = i;
                    break;
                }
            }
            if (vacantIdx == -1 || reserveMobs.isEmpty()) return;

            long now = sl.getGameTime();
            Candidate best = null;
            Iterator<Map.Entry<UUID, Boolean>> it = reserveMobs.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<UUID, Boolean> entry = it.next();
                UUID candidateId = entry.getKey();
                if (holdsActiveSlot(candidateId)) {
                    it.remove();
                    continue;
                }
                Entity candidateEntity = sl.getEntity(candidateId);
                if (!(candidateEntity instanceof Mob m) || !isValidTargetingPlayer(m)) {
                    it.remove();
                    continue;
                }
                double distSq = m.distanceToSqr(player);
                if (distSq > MAX_RESERVE_TRACK_DISTANCE_SQ) {
                    it.remove();
                    continue;
                }
                if (distSq > MAX_PROMOTE_DISTANCE_SQ
                        || !isEligibleForMelee(m)
                        || now < flushCooldownUntil.getOrDefault(candidateId, 0L)) {
                    continue;
                }
                boolean isElite = entry.getValue() || isEliteMob(m);
                double rawDist = Math.sqrt(distSq);
                double effDist = computeEffectiveDistance(m, player, isElite);
                if (best == null
                        || effDist < best.effDist() - 1.0E-4D
                        || (Math.abs(effDist - best.effDist()) <= 1.0E-4D && rawDist < best.rawDist())) {
                    best = new Candidate(candidateId, m, isElite, rawDist, effDist);
                }
            }

            if (best != null) {
                activeSlots[vacantIdx] = best.id();
                reserveMobs.remove(best.id());
                activeTrackers.put(best.id(), new SlotTracker(now, best.mob(), best.rawDist()));
            }
        }

        synchronized void rebalance(ServerLevel sl) {
            Player player = sl.getPlayerByUUID(targetId);
            if (player == null || !player.isAlive() || player.isCreative() || player.isSpectator()) {
                GROUPS.remove(targetId);
                return;
            }

            long now = sl.getGameTime();
            this.lastRebalanceGameTime = now;
            int maxSlots = getMaxSlots(sl);

            // 1. Clear expired cooldowns
            flushCooldownUntil.entrySet().removeIf(e -> e.getValue() <= now);

            // 2. Prune dead, retargeted, or distant reserve mobs
            Iterator<Map.Entry<UUID, Boolean>> reserveIt = reserveMobs.entrySet().iterator();
            while (reserveIt.hasNext()) {
                Map.Entry<UUID, Boolean> entry = reserveIt.next();
                Entity ent = sl.getEntity(entry.getKey());
                if (!(ent instanceof Mob m) || !isValidTargetingPlayer(m) || m.distanceToSqr(player) > MAX_RESERVE_TRACK_DISTANCE_SQ) {
                    reserveIt.remove();
                }
            }

            // 3. Validate active slots and hard-flush non-melee / out-of-range incumbents
            Mob[] activeMobs = new Mob[MAX_ACTIVE_SLOTS];
            double[] activeRawDists = new double[MAX_ACTIVE_SLOTS];
            double[] activeEffDists = new double[MAX_ACTIVE_SLOTS];
            List<Integer> occupiedIndices = new ArrayList<>();

            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                UUID id = activeSlots[i];
                if (id == null) continue;

                Entity ent = sl.getEntity(id);
                if (!(ent instanceof Mob m) || !isValidTargetingPlayer(m) || !isEligibleForMelee(m)) {
                    activeSlots[i] = null;
                    activeTrackers.remove(id);
                    continue;
                }

                double distSq = m.distanceToSqr(player);
                if (distSq > HARD_FLUSH_DISTANCE_SQ) {
                    activeSlots[i] = null;
                    activeTrackers.remove(id);
                    if (distSq <= MAX_RESERVE_TRACK_DISTANCE_SQ) {
                        reserveMobs.put(id, isEliteMob(m));
                    }
                    continue;
                }

                double rawDist = Math.sqrt(distSq);
                updateTrackerProgress(id, m, player, rawDist, now);
                activeMobs[i] = m;
                activeRawDists[i] = rawDist;
                activeEffDists[i] = computeEffectiveDistance(m, player, isEliteMob(m));
                occupiedIndices.add(i);
            }

            // 4. Compact and enforce maxSlots (e.g. after Commander Flag Rally expires)
            if (occupiedIndices.size() > maxSlots) {
                final double[] sortEffDists = activeEffDists;
                occupiedIndices.sort((idx1, idx2) -> Double.compare(sortEffDists[idx1], sortEffDists[idx2]));
                UUID[] nextSlots = new UUID[MAX_ACTIVE_SLOTS];
                Mob[] nextMobs = new Mob[MAX_ACTIVE_SLOTS];
                double[] nextRaw = new double[MAX_ACTIVE_SLOTS];
                double[] nextEff = new double[MAX_ACTIVE_SLOTS];

                for (int rank = 0; rank < occupiedIndices.size(); rank++) {
                    int oldIdx = occupiedIndices.get(rank);
                    UUID id = activeSlots[oldIdx];
                    Mob m = activeMobs[oldIdx];
                    if (rank < maxSlots) {
                        nextSlots[rank] = id;
                        nextMobs[rank] = m;
                        nextRaw[rank] = activeRawDists[oldIdx];
                        nextEff[rank] = activeEffDists[oldIdx];
                    } else {
                        reserveMobs.put(id, isEliteMob(m));
                        activeTrackers.remove(id);
                    }
                }
                System.arraycopy(nextSlots, 0, activeSlots, 0, MAX_ACTIVE_SLOTS);
                activeMobs = nextMobs;
                activeRawDists = nextRaw;
                activeEffDists = nextEff;
            } else {
                // Demote any single active mob sitting in slots >= maxSlots into a vacant lower slot or reserve
                for (int i = maxSlots; i < MAX_ACTIVE_SLOTS; i++) {
                    if (activeSlots[i] != null) {
                        UUID id = activeSlots[i];
                        Mob m = activeMobs[i];
                        double rDist = activeRawDists[i];
                        double eDist = activeEffDists[i];
                        activeSlots[i] = null;
                        activeMobs[i] = null;
                        int targetSlot = -1;
                        for (int j = 0; j < maxSlots; j++) {
                            if (activeSlots[j] == null) {
                                targetSlot = j;
                                break;
                            }
                        }
                        if (targetSlot != -1) {
                            activeSlots[targetSlot] = id;
                            activeMobs[targetSlot] = m;
                            activeRawDists[targetSlot] = rDist;
                            activeEffDists[targetSlot] = eDist;
                        } else {
                            reserveMobs.put(id, isEliteMob(m));
                            activeTrackers.remove(id);
                        }
                    }
                }
            }

            // 5. Gather and sort eligible reserve challengers within promotion distance
            List<Candidate> eligibleReserves = new ArrayList<>();
            for (Map.Entry<UUID, Boolean> entry : reserveMobs.entrySet()) {
                UUID id = entry.getKey();
                if (holdsActiveSlot(id)) continue;
                if (now < flushCooldownUntil.getOrDefault(id, 0L)) continue;
                Entity ent = sl.getEntity(id);
                if (!(ent instanceof Mob m) || !isValidTargetingPlayer(m) || !isEligibleForMelee(m)) continue;
                double distSq = m.distanceToSqr(player);
                if (distSq > MAX_PROMOTE_DISTANCE_SQ) continue;

                boolean isElite = entry.getValue() || isEliteMob(m);
                double rawDist = Math.sqrt(distSq);
                double effDist = computeEffectiveDistance(m, player, isElite);
                eligibleReserves.add(new Candidate(id, m, isElite, rawDist, effDist));
            }
            eligibleReserves.sort((a, b) -> {
                int cmp = Double.compare(a.effDist(), b.effDist());
                return cmp != 0 ? cmp : Double.compare(a.rawDist(), b.rawDist());
            });

            // 6. Soft-escape flush and stuck flush (only when an eligible challenger is waiting)
            if (!eligibleReserves.isEmpty()) {
                double closestReserveRawDist = Double.MAX_VALUE;
                for (Candidate c : eligibleReserves) {
                    if (c.rawDist() < closestReserveRawDist) {
                        closestReserveRawDist = c.rawDist();
                    }
                }

                for (int i = 0; i < maxSlots; i++) {
                    UUID id = activeSlots[i];
                    if (id == null) continue;
                    Mob m = activeMobs[i];
                    double rDist = activeRawDists[i];
                    SlotTracker tracker = activeTrackers.get(id);

                    boolean escapedSoftFlush = rDist > SOFT_FLUSH_INCUMBENT_DIST && closestReserveRawDist <= SOFT_FLUSH_CHALLENGER_DIST;
                    boolean stuckFlush = isStuck(m, tracker, rDist, now);

                    if (escapedSoftFlush || stuckFlush) {
                        activeSlots[i] = null;
                        activeMobs[i] = null;
                        activeTrackers.remove(id);
                        reserveMobs.put(id, isEliteMob(m));
                        if (stuckFlush) {
                            flushCooldownUntil.put(id, now + STUCK_REENTRY_COOLDOWN_TICKS);
                        }
                    }
                }
            }

            // 7. Fill any vacant active slots with best eligible reserves
            for (int i = 0; i < maxSlots && !eligibleReserves.isEmpty(); i++) {
                if (activeSlots[i] == null) {
                    Candidate c = eligibleReserves.remove(0);
                    activeSlots[i] = c.id();
                    activeMobs[i] = c.mob();
                    activeRawDists[i] = c.rawDist();
                    activeEffDists[i] = c.effDist();
                    reserveMobs.remove(c.id());
                    activeTrackers.put(c.id(), new SlotTracker(now, c.mob(), c.rawDist()));
                }
            }

            // 8. Distance-based preemption with hysteresis and mid-attack protection
            while (!eligibleReserves.isEmpty()) {
                int bestChallengerIdx = -1;
                int targetSlotIdx = -1;
                double bestGain = 0.0D;

                for (int cIdx = 0; cIdx < eligibleReserves.size(); cIdx++) {
                    Candidate c = eligibleReserves.get(cIdx);
                    for (int i = 0; i < maxSlots; i++) {
                        UUID incId = activeSlots[i];
                        Mob incMob = activeMobs[i];
                        if (incId == null || incMob == null) continue;
                        if (isBusyAttacking(incMob)) continue;

                        SlotTracker tracker = activeTrackers.get(incId);
                        long heldTicks = (tracker != null) ? (now - tracker.assignedTick) : MIN_SLOT_HOLD_TICKS;
                        if (heldTicks < MIN_SLOT_HOLD_TICKS && activeRawDists[i] <= SOFT_FLUSH_INCUMBENT_DIST) {
                            continue;
                        }

                        double marginTrigger = c.effDist() + PREEMPT_MARGIN < activeEffDists[i] ? (activeEffDists[i] - c.effDist()) : 0.0D;
                        double closeTrigger = (c.rawDist() <= CLOSE_THREAT_DIST
                                && activeRawDists[i] >= FAR_INCUMBENT_DIST
                                && c.effDist() < activeEffDists[i])
                                ? (activeEffDists[i] - c.effDist() + 1.0D)
                                : 0.0D;
                        double gain = Math.max(marginTrigger, closeTrigger);
                        if (gain > bestGain) {
                            bestGain = gain;
                            bestChallengerIdx = cIdx;
                            targetSlotIdx = i;
                        }
                    }
                    // Because eligibleReserves is sorted by effDist, once effDist cannot beat even max incumbent we can stop if already found
                    if (bestChallengerIdx == 0) {
                        break;
                    }
                }

                if (bestChallengerIdx == -1 || targetSlotIdx == -1) {
                    break;
                }

                Candidate challenger = eligibleReserves.remove(bestChallengerIdx);
                UUID oldId = activeSlots[targetSlotIdx];
                Mob oldMob = activeMobs[targetSlotIdx];

                activeTrackers.remove(oldId);
                reserveMobs.put(oldId, isEliteMob(oldMob));

                activeSlots[targetSlotIdx] = challenger.id();
                activeMobs[targetSlotIdx] = challenger.mob();
                activeRawDists[targetSlotIdx] = challenger.rawDist();
                activeEffDists[targetSlotIdx] = challenger.effDist();
                reserveMobs.remove(challenger.id());
                activeTrackers.put(challenger.id(), new SlotTracker(now, challenger.mob(), challenger.rawDist()));
            }
        }

        synchronized void requestPriorityPreemption(Mob mob, Player player, boolean isElite) {
            if (!(mob.level() instanceof ServerLevel sl)) return;
            UUID mobId = mob.getUUID();
            long now = sl.getGameTime();
            int maxSlots = getMaxSlots(sl);

            flushCooldownUntil.remove(mobId);

            // Already holding a valid active slot: refresh tracker
            for (int i = 0; i < maxSlots; i++) {
                if (mobId.equals(activeSlots[i])) {
                    reserveMobs.remove(mobId);
                    activeTrackers.put(mobId, new SlotTracker(now, mob, mob.distanceTo(player)));
                    return;
                }
            }

            // Clear any dead/invalid slots and look for a vacancy
            int vacantIdx = -1;
            for (int i = 0; i < maxSlots; i++) {
                if (activeSlots[i] == null) {
                    if (vacantIdx == -1) vacantIdx = i;
                    continue;
                }
                Entity ent = sl.getEntity(activeSlots[i]);
                if (!(ent instanceof Mob inc) || !isValidTargetingPlayer(inc) || !isEligibleForMelee(inc)) {
                    activeTrackers.remove(activeSlots[i]);
                    activeSlots[i] = null;
                    if (vacantIdx == -1) vacantIdx = i;
                }
            }

            if (vacantIdx != -1) {
                activeSlots[vacantIdx] = mobId;
                reserveMobs.remove(mobId);
                activeTrackers.put(mobId, new SlotTracker(now, mob, mob.distanceTo(player)));
                return;
            }

            // Find worst replaceable incumbent (preferring non-attacking, then far attacking if all busy)
            int worstIdx = -1;
            double worstEff = -1.0D;
            int fallbackFarIdx = -1;
            double fallbackFarEff = -1.0D;

            for (int i = 0; i < maxSlots; i++) {
                UUID incId = activeSlots[i];
                if (incId == null) continue;
                Mob inc = (Mob) sl.getEntity(incId);
                if (inc == null) continue;

                double eff = computeEffectiveDistance(inc, player, isEliteMob(inc));
                if (!isBusyAttacking(inc)) {
                    if (eff > worstEff) {
                        worstEff = eff;
                        worstIdx = i;
                    }
                } else if (inc.distanceToSqr(player) > FAR_INCUMBENT_DIST * FAR_INCUMBENT_DIST && eff > fallbackFarEff) {
                    fallbackFarEff = eff;
                    fallbackFarIdx = i;
                }
            }

            int replaceIdx = (worstIdx != -1) ? worstIdx : fallbackFarIdx;
            if (replaceIdx != -1) {
                UUID oldId = activeSlots[replaceIdx];
                Mob oldMob = (Mob) sl.getEntity(oldId);
                activeTrackers.remove(oldId);
                if (oldMob != null && isValidTargetingPlayer(oldMob) && oldMob.distanceToSqr(player) <= MAX_RESERVE_TRACK_DISTANCE_SQ) {
                    reserveMobs.put(oldId, isEliteMob(oldMob));
                }
                activeSlots[replaceIdx] = mobId;
                reserveMobs.remove(mobId);
                activeTrackers.put(mobId, new SlotTracker(now, mob, mob.distanceTo(player)));
            } else {
                reserveMobs.put(mobId, isElite);
            }
        }

        synchronized void applyCommanderOrder(Level level, CommanderOrder order, int durationTicks) {
            CommanderOrder nextOrder = (order != null && durationTicks > 0) ? order : CommanderOrder.NONE;
            this.activeOrder = nextOrder;
            this.orderExpiryGameTime = (nextOrder == CommanderOrder.NONE) ? 0L : (level.getGameTime() + durationTicks);
            if (level instanceof ServerLevel sl) {
                rebalance(sl);
            } else {
                promoteReserve(level);
            }
        }
    }

    /**
     * Queries if the mob can engage in active melee combat with the target.
     * Rebalances active slots by distance, stuck status, and bounded Elite priority.
     */
    public static boolean requestSlot(LivingEntity target, Mob mob, boolean isElite) {
        if (!(target instanceof Player player)) {
            return true; // Non-player targets allow unrestricted engagement
        }
        if (!mob.isAlive()) return false;

        EngagementGroup group = GROUPS.computeIfAbsent(player.getUUID(), EngagementGroup::new);
        if (!isEligibleForMelee(mob)) {
            group.releaseSlot(mob, mob.level());
            return false;
        }

        if (mob.level() instanceof ServerLevel sl) {
            group.maybeRebalance(sl, mob, player);
        }
        return group.requestSlot(mob, player, isElite);
    }

    /**
     * Immediately promotes a reserve melee mob when a player directly strikes it in close melee
     * (rejects arrows, projectiles, fire, explosions, and long-range indirect damage).
     */
    public static void onDirectMeleeHitByPlayer(DamageSource source, Mob mob, boolean isElite) {
        if (source == null || mob == null || !mob.isAlive() || mob.level().isClientSide) {
            return;
        }
        if (!source.isDirect()
                || !(source.getDirectEntity() instanceof Player player)
                || source.getEntity() != player) {
            return;
        }
        if (!player.isAlive() || player.isCreative() || player.isSpectator()) {
            return;
        }
        if (mob.distanceToSqr(player) > DIRECT_MELEE_MAX_RANGE_SQ || !isEligibleForMelee(mob)) {
            return;
        }
        if (mob.getTarget() != null && !mob.getTarget().equals(player)) {
            return;
        }

        EngagementGroup group = GROUPS.computeIfAbsent(player.getUUID(), EngagementGroup::new);
        group.requestPriorityPreemption(mob, player, isElite);
    }

    /**
     * Checks if the mob currently holds an active melee combat slot for the target.
     */
    public static boolean isEngaged(LivingEntity target, Mob mob) {
        if (!(target instanceof Player)) return true;
        EngagementGroup group = GROUPS.get(target.getUUID());
        if (group == null) return false;
        return group.isEngaged(mob);
    }

    /**
     * Returns the active slot index (0..3) if engaged, or -1 if in reserve / not engaged.
     */
    public static int getEngagedSlotIndex(LivingEntity target, Mob mob) {
        if (!(target instanceof Player)) return 0;
        EngagementGroup group = GROUPS.get(target.getUUID());
        if (group == null) return -1;
        return group.getSlotIndex(mob);
    }

    /**
     * Applies a Commander formation order to the target player, adjusting active melee engagement slots
     * (4 under Offensive Formation, 1 under Defensive Formation, 2 baseline).
     */
    public static void applyCommanderOrder(UUID targetId, Level level, CommanderOrder order, int durationTicks) {
        if (targetId == null || level == null) return;
        EngagementGroup group = GROUPS.computeIfAbsent(targetId, EngagementGroup::new);
        group.applyCommanderOrder(level, order, durationTicks);
    }

    /**
     * Releases any slot held by this mob for the given target, promoting the best nearby reserve mob if available.
     */
    public static void releaseSlot(LivingEntity target, Mob mob) {
        if (target != null) {
            EngagementGroup group = GROUPS.get(target.getUUID());
            if (group != null) {
                group.releaseSlot(mob, mob.level());
            }
        } else {
            releaseAll(mob);
        }
    }

    /**
     * Releases any slot held by this mob across all targets (e.g. on mob death / unload).
     */
    public static void releaseAll(Mob mob) {
        for (EngagementGroup group : GROUPS.values()) {
            group.releaseSlot(mob, mob.level());
        }
    }

    /**
     * Called when an engaged mob dies, immediately freeing its slot and promoting the best reserve mob.
     */
    public static void onMobDied(LivingEntity target, Mob mob) {
        releaseSlot(target, mob);
    }

    public static void clearAll() {
        GROUPS.clear();
    }
}
