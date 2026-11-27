package com.warfront.spawn;

import com.warfront.entity.ModEntities;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;

/**
 * Centralized resolver that maps enemy roles to their concrete entity implementation.
 */
public final class EnemyEntityResolver {

    private EnemyEntityResolver() {
    }

    /**
     * Creates the entity corresponding to the given Zombie role.
     * Returns null if the entity could not be created.
     *
     * @param role  the zombie enemy role
     * @param level the server level to create the entity in
     * @return a new Entity instance, or null on failure
     */
    public static Entity resolveUndeadRole(UndeadEnemyRole role, ServerLevel level) {
        return switch (role) {
            case FODDER, FAST_CHASER, RANGED, TANK, HIVEMIND_CONTROLLER ->
                    EntityType.ZOMBIE.create(level);
        };
    }

    /**
     * Creates the entity corresponding to the given Pillager role.
     *
     * @param role  the pillager enemy role
     * @param level the server level to create the entity in
     * @return a new Entity instance, or null on failure
     */
    public static Entity resolvePillagerRole(PillagerEnemyRole role, ServerLevel level) {
        return resolvePillagerRole(role, level, 0.0F);
    }

    /**
     * Creates the entity corresponding to the given Pillager role with resistance-based spawn interception.
     *
     * @param role       the pillager enemy role
     * @param level      the server level to create the entity in
     * @param resistance regional resistance level (0 to 100)
     * @return a new Entity instance, or null on failure
     */
    public static Entity resolvePillagerRole(PillagerEnemyRole role, ServerLevel level, float resistance) {
        return resolvePillagerRole(role, level, resistance, null);
    }

    /**
     * Creates the entity corresponding to the given Pillager role with resistance-based spawn interception
     * and squad-level upgrade quota enforcement.
     *
     * For RANGED roles, intercepts Marksman spawns with quadratic probability P(R) = (R / 100)^2,
     * replacing with Pillager Rifleman up to the tracker's RANGED quota.
     *
     * For FIGHTER roles, intercepts Warrior spawns with the same quadratic probability P(R) = (R / 100)^2,
     * replacing with Pillager Legionnaire up to the tracker's independent FIGHTER quota.
     *
     * For COMMANDER roles, splits 50/50 between Pillager Commander and Pillager Alchemist.
     *
     * @param role       the pillager enemy role
     * @param level      the server level to create the entity in
     * @param resistance regional resistance level (0 to 100)
     * @param tracker    squad upgrade tracker enforcing independent per-role upgrade limits (may be null)
     * @return a new Entity instance, or null on failure
     */
    public static Entity resolvePillagerRole(
            PillagerEnemyRole role,
            ServerLevel level,
            float resistance,
            SquadUpgradeTracker tracker) {

        if (role == PillagerEnemyRole.RANGED) {
            if (shouldUpgrade(PillagerEnemyRole.RANGED, level, resistance, tracker)) {
                return ModEntities.PILLAGER_RIFLEMAN.get().create(level);
            }
            return ModEntities.PILLAGER_MARKSMAN.get().create(level);
        }

        if (role == PillagerEnemyRole.FIGHTER) {
            if (shouldUpgrade(PillagerEnemyRole.FIGHTER, level, resistance, tracker)) {
                return ModEntities.PILLAGER_LEGIONNAIRE.get().create(level);
            }
            return ModEntities.PILLAGER_WARRIOR.get().create(level);
        }

        return switch (role) {
            case ARMORED_ELITE ->
                    ModEntities.PILLAGER_ELITE.get().create(level);
            case FIGHTER ->
                    ModEntities.PILLAGER_WARRIOR.get().create(level);
            case SCOUT ->
                    ModEntities.PILLAGER_SCOUT.get().create(level);
            case RANGED ->
                    ModEntities.PILLAGER_MARKSMAN.get().create(level);
            case COMMANDER -> level.getRandom().nextBoolean()
                    ? ModEntities.PILLAGER_ALCHEMIST.get().create(level)
                    : ModEntities.PILLAGER_COMMANDER.get().create(level);
            case CANNONEER ->
                    ModEntities.PILLAGER_CANNONEER.get().create(level);
            case RAPIDBOW ->
                    ModEntities.PILLAGER_RAPIDBOW.get().create(level);
            case IRONCLAD ->
                    ModEntities.PILLAGER_IRONCLAD.get().create(level);
        };
    }

    private static boolean shouldUpgrade(
            PillagerEnemyRole role,
            ServerLevel level,
            float resistance,
            SquadUpgradeTracker tracker) {
        boolean canUpgrade = tracker == null || tracker.canUpgrade(role);
        if (resistance <= 0.0F || !canUpgrade) {
            return false;
        }
        float clampedR = Math.clamp(resistance, 0.0F, 100.0F);
        float upgradeChance = (clampedR / 100.0F) * (clampedR / 100.0F);
        if (level.getRandom().nextFloat() < upgradeChance) {
            if (tracker != null) {
                tracker.recordUpgrade(role);
            }
            return true;
        }
        return false;
    }
}
