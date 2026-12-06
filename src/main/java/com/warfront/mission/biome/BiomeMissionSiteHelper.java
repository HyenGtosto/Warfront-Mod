package com.warfront.mission.biome;

import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.spawn.MissionEntityTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.neoforged.neoforge.event.EventHooks;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Shared garrison spawning, goal stripping, and chest loot protection helpers
 * used across biome-specific mission objective handlers.
 */
public final class BiomeMissionSiteHelper {

    private BiomeMissionSiteHelper() {
    }

    public static boolean placeMissionMobAtExactPos(
            ServerLevel level,
            Mob mob,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos pos
    ) {
        return placeMissionMobAtExactPos(level, mob, instanceId, rx, rz, sx, sz, progress, pos, 0.0D);
    }

    public static boolean placeMissionMobAtExactPos(
            ServerLevel level,
            Mob mob,
            UUID instanceId,
            int rx, int rz, int sx, int sz,
            ActiveSubRegionProgress progress,
            BlockPos pos,
            double yOffset
    ) {
        mob.moveTo(pos.getX() + 0.5D, pos.getY() + yOffset, pos.getZ() + 0.5D, level.random.nextFloat() * 360.0F, 0.0F);
        EventHooks.finalizeMobSpawn(mob, level, level.getCurrentDifficultyAt(pos), MobSpawnType.EVENT, null);
        mob.setPersistenceRequired();
        mob.getPersistentData().putBoolean("preventActiveDespawn", true);
        if (level.addFreshEntity(mob)) {
            mob.addTag("warfront_mission");
            mob.getPersistentData().putBoolean("isMissionMob", true);
            mob.getPersistentData().putUUID("missionInstanceId", instanceId);
            mob.getPersistentData().putInt("originRegionX", rx);
            mob.getPersistentData().putInt("originRegionZ", rz);
            mob.getPersistentData().putInt("originSubX", sx);
            mob.getPersistentData().putInt("originSubZ", sz);
            mob.getPersistentData().putInt("faction", progress.targetFaction().id());
            MissionEntityTracker.registerMissionMob(mob, instanceId, rx, rz, sx, sz, progress.targetFaction());
            progress.trackedEntityUuids().add(mob.getUUID());
            return true;
        }
        return false;
    }

    public static void stripWanderGoals(Mob mob) {
        mob.goalSelector.getAvailableGoals().removeIf(w -> {
            var goal = w.getGoal();
            if (goal instanceof WaterAvoidingRandomStrollGoal
                    || goal instanceof RandomStrollGoal
                    || goal instanceof RandomLookAroundGoal) {
                return true;
            }
            String simpleName = goal.getClass().getSimpleName();
            return "LongDistancePatrolGoal".equals(simpleName)
                    || "HoldGroundAttackGoal".equals(simpleName)
                    || "PathfindToRaidGoal".equals(simpleName)
                    || "RaiderMoveThroughVillageGoal".equals(simpleName);
        });
    }

    public static List<ItemStack> snapshotChestItems(ServerLevel level, BlockPos chestPos) {
        List<ItemStack> items = new ArrayList<>();
        if (chestPos != null && level.hasChunkAt(chestPos)
                && level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
            for (int i = 0; i < chest.getContainerSize(); i++) {
                ItemStack stack = chest.getItem(i);
                if (!stack.isEmpty()) {
                    items.add(stack.copy());
                }
            }
        }
        return items;
    }

    public static void dropProtectedChestLoot(ServerLevel level, BlockPos pos, List<ItemStack> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        for (ItemStack stack : items) {
            if (!stack.isEmpty()) {
                ItemEntity entity = new ItemEntity(level, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, stack.copy());
                entity.setInvulnerable(true);
                entity.setRemainingFireTicks(0);
                entity.setDefaultPickUpDelay();
                level.addFreshEntity(entity);
            }
        }
    }
}
