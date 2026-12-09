package com.warfront.block.entity;

import com.warfront.block.LandmineBlock;
import com.warfront.entity.AlliedFactionHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.util.List;

/**
 * Periodically scans the 2-block column directly above a landmine and triggers detonation
 * when a valid target enters range.
 */
public class LandmineBlockEntity extends BlockEntity {

    public LandmineBlockEntity(BlockPos pos, BlockState state) {
        super(WarfrontBlockEntities.LANDMINE.get(), pos, state);
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, LandmineBlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }
        // Stagger checks every 2 ticks across placed mines
        if (((serverLevel.getGameTime() + pos.asLong()) & 1L) != 0L) {
            return;
        }
        boolean pillagerOwned = state.getBlock() instanceof LandmineBlock lb && lb.isPillagerOwned();
        AABB detectionBox = new AABB(
                pos.getX(), pos.getY() + 1.0D, pos.getZ(),
                pos.getX() + 1.0D, pos.getY() + 3.0D, pos.getZ() + 1.0D
        );
        List<LivingEntity> targets = serverLevel.getEntitiesOfClass(
                LivingEntity.class, detectionBox, entity -> shouldTrigger(entity, pillagerOwned));
        if (!targets.isEmpty()) {
            LandmineBlock.detonate(serverLevel, pos);
        }
    }

    private static boolean shouldTrigger(LivingEntity entity, boolean pillagerOwned) {
        if (entity == null || !entity.isAlive() || entity.isSpectator()) {
            return false;
        }
        if (entity instanceof Player player && (player.isCreative() || player.isSpectator())) {
            return false;
        }
        if (!pillagerOwned) {
            if (entity instanceof Player) {
                return false;
            }
            return entity instanceof Enemy
                    || AlliedFactionHelper.isPillager(entity)
                    || AlliedFactionHelper.isUndead(entity);
        }
        return true;
    }
}
