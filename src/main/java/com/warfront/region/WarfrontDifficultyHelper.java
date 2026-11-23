package com.warfront.region;

import net.minecraft.server.level.ServerLevel;

/**
 * Centralized balance hub applying integer {@link WarfrontDifficulty} modifiers
 * to all war timers, AI siege limits/cooldowns, and enemy squad sizes.
 */
public final class WarfrontDifficultyHelper {

    public static final double ATTACK_BASE_DELTA_MIN_PER_STEP = -3.0D;
    public static final double ATTACK_MIN_DELTA_MIN_PER_STEP = -2.0D;
    public static final double ATTACK_MAX_DELTA_MIN_PER_STEP = -3.0D;

    public static final double DEFENSE_BASE_DELTA_MIN_PER_STEP = -4.0D;
    public static final double DEFENSE_MIN_DELTA_MIN_PER_STEP = -2.0D;
    public static final double DEFENSE_MAX_DELTA_MIN_PER_STEP = -4.0D;

    public static final long REINFORCEMENT_DELTA_TICKS_PER_STEP = -2L * 60L * 20L;
    public static final long REINFORCEMENT_MIN_TICKS = 30L * 20L;

    public static final long AI_ATTACK_INTERVAL_DELTA_TICKS_PER_STEP = -2L * 60L * 20L;
    public static final long AI_ATTACK_INTERVAL_MIN_TICKS = 60L * 20L;

    public static final long ARMY_MOVEMENT_INTERVAL_DELTA_TICKS_PER_STEP = -3L * 60L * 20L;
    public static final long ARMY_MOVEMENT_INTERVAL_MIN_TICKS = 60L * 20L;

    public static final int AI_MAX_SIEGES_DELTA_PER_STEP = 1;
    public static final int AI_MAX_SIEGES_MIN = 1;

    public static final double AI_EXPANSION_CHANCE_DELTA_PER_STEP = 0.15D;

    public static final int ROAMER_MAX_SQUADS_DELTA_PER_STEP = 1;
    public static final int ROAMER_MAX_SQUADS_MIN = 1;

    public static final long ROAMER_SPAWN_INTERVAL_DELTA_TICKS_PER_STEP = -3L * 20L;
    public static final long ROAMER_SPAWN_INTERVAL_MIN_TICKS = 5L * 20L;

    public static final long PATROL_COOLDOWN_DELTA_TICKS_PER_STEP = -15L * 20L;
    public static final long PATROL_COOLDOWN_MIN_TICKS = 20L * 20L;

    public static final long SCOUT_COOLDOWN_DELTA_TICKS_PER_STEP = -1L * 60L * 20L;
    public static final long SCOUT_COOLDOWN_MIN_TICKS = 60L * 20L;

    public static final int SQUAD_SIZE_DELTA_PER_STEP = 2;
    public static final int MIN_SQUAD_SIZE = 2;
    public static final int MAX_SQUAD_SIZE = 18;

    private WarfrontDifficultyHelper() {
    }

    public static WarfrontDifficulty get(RegionData data) {
        return data != null ? data.getDifficulty() : WarfrontDifficulty.NORMAL;
    }

    public static WarfrontDifficulty get(ServerLevel level) {
        if (level == null) {
            return WarfrontDifficulty.NORMAL;
        }
        ServerLevel overworld = level.getServer() != null ? level.getServer().overworld() : level;
        ServerLevel target = overworld != null ? overworld : level;
        return RegionData.get(target).getDifficulty();
    }

    public static double getAttackDurationMinutes(RegionData data, float attackerRes, float defenderStab) {
        int mod = get(data).modifier();
        double baseMin = 18.0D + mod * ATTACK_BASE_DELTA_MIN_PER_STEP;
        double minMinutes = 10.0D + mod * ATTACK_MIN_DELTA_MIN_PER_STEP;
        double maxMinutes = 25.0D + mod * ATTACK_MAX_DELTA_MIN_PER_STEP;
        return Math.clamp(baseMin + 0.10D * (attackerRes - defenderStab), minMinutes, maxMinutes);
    }

    public static double getDefenseDurationMinutes(RegionData data, float defenderStab, float attackerRes) {
        int mod = get(data).modifier();
        double baseMin = 20.0D + mod * DEFENSE_BASE_DELTA_MIN_PER_STEP;
        double minMinutes = 12.0D + mod * DEFENSE_MIN_DELTA_MIN_PER_STEP;
        double maxMinutes = 30.0D + mod * DEFENSE_MAX_DELTA_MIN_PER_STEP;
        return Math.clamp(baseMin + 0.10D * (defenderStab - attackerRes), minMinutes, maxMinutes);
    }

    public static long scaleReinforcementDurationTicks(RegionData data, long baseTicks) {
        int mod = get(data).modifier();
        return Math.max(REINFORCEMENT_MIN_TICKS, baseTicks + mod * REINFORCEMENT_DELTA_TICKS_PER_STEP);
    }

    public static long getAiAttackIntervalTicks(RegionData data, long baseTicks) {
        int mod = get(data).modifier();
        return Math.max(AI_ATTACK_INTERVAL_MIN_TICKS, baseTicks + mod * AI_ATTACK_INTERVAL_DELTA_TICKS_PER_STEP);
    }

    public static long getArmyMovementIntervalTicks(RegionData data, long baseTicks) {
        int mod = get(data).modifier();
        return Math.max(ARMY_MOVEMENT_INTERVAL_MIN_TICKS, baseTicks + mod * ARMY_MOVEMENT_INTERVAL_DELTA_TICKS_PER_STEP);
    }

    public static int getMaxSimultaneousSieges(RegionData data, int baseCap) {
        int mod = get(data).modifier();
        return Math.max(AI_MAX_SIEGES_MIN, baseCap + mod * AI_MAX_SIEGES_DELTA_PER_STEP);
    }

    public static double getAiExpansionChance(RegionData data, double baseChance) {
        int mod = get(data).modifier();
        return Math.clamp(baseChance + mod * AI_EXPANSION_CHANCE_DELTA_PER_STEP, 0.05D, 1.0D);
    }

    public static int getRoamerMaxSquads(ServerLevel level, int baseCap) {
        int mod = get(level).modifier();
        return Math.max(ROAMER_MAX_SQUADS_MIN, baseCap + mod * ROAMER_MAX_SQUADS_DELTA_PER_STEP);
    }

    public static long getRoamerSpawnIntervalTicks(ServerLevel level, long baseTicks) {
        int mod = get(level).modifier();
        return Math.max(ROAMER_SPAWN_INTERVAL_MIN_TICKS, baseTicks + mod * ROAMER_SPAWN_INTERVAL_DELTA_TICKS_PER_STEP);
    }

    public static long scalePatrolCooldownTicks(ServerLevel level, long baseTicks) {
        int mod = get(level).modifier();
        return Math.max(PATROL_COOLDOWN_MIN_TICKS, baseTicks + mod * PATROL_COOLDOWN_DELTA_TICKS_PER_STEP);
    }

    public static long scaleScoutCooldownTicks(ServerLevel level, long baseTicks) {
        int mod = get(level).modifier();
        return Math.max(SCOUT_COOLDOWN_MIN_TICKS, baseTicks + mod * SCOUT_COOLDOWN_DELTA_TICKS_PER_STEP);
    }

    public static int scaleSquadSize(ServerLevel level, int rawSize) {
        int mod = get(level).modifier();
        return Math.clamp((long) rawSize + (long) mod * SQUAD_SIZE_DELTA_PER_STEP, MIN_SQUAD_SIZE, MAX_SQUAD_SIZE);
    }
}
