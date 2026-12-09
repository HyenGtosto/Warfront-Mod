package com.warfront.entity;

import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.AbstractIllager;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.raid.Raider;
import net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingKnockBackEvent;

/**
 * Utility to prevent infighting and friendly fire retaliation among allied hostile mobs.
 */
public final class AlliedFactionHelper {

    private static final Int2LongOpenHashMap PENDING_HALF_KNOCKBACK = new Int2LongOpenHashMap();

    static {
        PENDING_HALF_KNOCKBACK.defaultReturnValue(Long.MIN_VALUE);
    }

    private AlliedFactionHelper() {}

    /**
     * Checks if an entity belongs to the Pillager faction.
     */
    public static boolean isPillager(Entity entity) {
        if (entity == null) return false;
        if (entity instanceof Raider || entity instanceof AbstractIllager) return true;
        if (entity.getType().is(net.minecraft.tags.EntityTypeTags.RAIDERS) ||
            entity.getType().is(net.minecraft.tags.EntityTypeTags.ILLAGER) ||
            entity.getType().is(net.minecraft.tags.EntityTypeTags.ILLAGER_FRIENDS)) {
            return true;
        }
        if (entity.getPersistentData().contains("faction")) {
            return entity.getPersistentData().getInt("faction") == com.warfront.region.Faction.PILLAGER_CONQUERORS.id();
        }
        return false;
    }

    /**
     * Checks if an entity belongs to the Undead Horde faction (mindless Zombies and Skeletal Lords).
     */
    public static boolean isUndead(Entity entity) {
        if (entity == null) return false;
        if (entity instanceof Zombie || entity instanceof AbstractSkeleton) return true;
        if (entity.getPersistentData().contains("faction")) {
            return entity.getPersistentData().getInt("faction") == com.warfront.region.Faction.UNDEAD_HORDE.id();
        }
        return false;
    }

    /**
     * Determines whether two entities are allies and should never fight each other.
     */
    public static boolean isAllied(Entity a, Entity b) {
        if (a == null || b == null || a == b) return true;

        if (a instanceof LivingEntity livingA && b instanceof LivingEntity livingB) {
            // 1. Both are Pillagers / Raiders / Illagers (Pillager Conquerors faction)
            if (isPillager(livingA) && isPillager(livingB)) {
                return true;
            }

            // 2. Both are Undead (Undead Horde faction: Zombies & Skeletal Necromancer/Warlock Lords)
            if (isUndead(livingA) && isUndead(livingB)) {
                return true;
            }

            // 3. Vanilla scoreboard teams
            if (livingA.getTeam() != null && livingB.getTeam() != null && livingA.getTeam().isAlliedTo(livingB.getTeam())) {
                return true;
            }

            // 4. Same squad UUID
            if (livingA.getPersistentData().contains("squadId") && livingB.getPersistentData().contains("squadId")) {
                if (livingA.getPersistentData().getUUID("squadId").equals(livingB.getPersistentData().getUUID("squadId"))) {
                    return true;
                }
            }

            // 5. Same Warfront faction ID
            if (livingA.getPersistentData().contains("faction") && livingB.getPersistentData().contains("faction")) {
                if (livingA.getPersistentData().getInt("faction") == livingB.getPersistentData().getInt("faction")) {
                    return true;
                }
            }
        }

        return false;
    }

    /**
     * NeoForge event listener: intercepts all target changes across all living entities.
     * If an entity attempts to target an ally, cancels the target change completely.
     */
    public static void onLivingChangeTarget(LivingChangeTargetEvent event) {
        LivingEntity entity = event.getEntity();
        LivingEntity newTarget = event.getNewAboutToBeSetTarget();
        if (entity != null && newTarget != null) {
            if (entity.getPersistentData().getBoolean("warfront_deck_contained")
                    && (entity.isInWater() || entity.isUnderWater())) {
                event.setNewAboutToBeSetTarget(null);
                event.setCanceled(true);
                return;
            }
            if (newTarget.getTags().contains("warfront_prisoner")) {
                event.setNewAboutToBeSetTarget(null);
                event.setCanceled(true);
                return;
            }
            if (isAllied(entity, newTarget)) {
                event.setNewAboutToBeSetTarget(null);
                event.setCanceled(true);
                return;
            }

            // Smoke Screen: Blocks target acquisition if either entity is inside smoke or line of sight is obstructed
            if (SmokeScreenEntity.isInsideSmoke(entity.position())
                    || SmokeScreenEntity.isInsideSmoke(newTarget.position())
                    || SmokeScreenEntity.isObstructedBySmoke(entity.getEyePosition(), newTarget.getEyePosition())) {
                event.setNewAboutToBeSetTarget(null);
                event.setCanceled(true);
            }
        }
    }

    /**
     * NeoForge event listener: allows allied projectiles (Marksman, Rapidbow, Cannoneer, vanilla Pillager)
     * to pass straight through a guarding Pillager Ironclad without colliding, stopping, or triggering its shield.
     */
    public static void onProjectileImpact(net.neoforged.neoforge.event.entity.ProjectileImpactEvent event) {
        if (event.getRayTraceResult() instanceof net.minecraft.world.phys.EntityHitResult entityHit) {
            Entity target = entityHit.getEntity();
            if (target instanceof PillagerIroncladEntity ironclad) {
                Entity owner = event.getProjectile().getOwner();
                if (owner != null && isAllied(owner, ironclad)) {
                    event.setCanceled(true);
                }
            }
        }
    }

    private static boolean isReducedKnockbackProjectile(DamageSource source) {
        if (source == null) {
            return false;
        }
        Entity direct = source.getDirectEntity();
        if (direct instanceof RifleBulletEntity) {
            return true;
        }
        return direct instanceof AbstractArrow && source.getEntity() instanceof PillagerMarksmanEntity;
    }

    public static void clearPendingKnockback() {
        PENDING_HALF_KNOCKBACK.clear();
    }

    public static void onLivingIncomingDamage(LivingIncomingDamageEvent event) {
        LivingEntity target = event.getEntity();
        if (target == null || target.level().isClientSide() || event.isCanceled()) {
            return;
        }
        if (target.getTags().contains("warfront_prisoner")) {
            event.setCanceled(true);
            return;
        }
        if (isReducedKnockbackProjectile(event.getSource())) {
            PENDING_HALF_KNOCKBACK.put(target.getId(), target.level().getGameTime());
        } else {
            PENDING_HALF_KNOCKBACK.remove(target.getId());
        }
    }

    public static void onLivingKnockBack(LivingKnockBackEvent event) {
        LivingEntity target = event.getEntity();
        if (target == null || target.level().isClientSide()) {
            return;
        }
        long markedTick = PENDING_HALF_KNOCKBACK.remove(target.getId());
        if (markedTick == target.level().getGameTime()) {
            event.setStrength(event.getStrength() * 0.5F);
        }
    }
}
