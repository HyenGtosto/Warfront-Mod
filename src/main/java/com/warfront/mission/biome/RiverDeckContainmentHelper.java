package com.warfront.mission.biome;

import com.warfront.ai.goal.TrenchGarrisonLeashGoal;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.pathfinder.PathType;

import java.util.List;

/**
 * Keeps River mission defenders strictly on walkable above-water deck/pontoon/pier surfaces.
 * Rejects water pathing and attaches a priority-0 deck fence + overboard recovery leash.
 */
public final class RiverDeckContainmentHelper {

    private RiverDeckContainmentHelper() {
    }

    public static void applyDeckContainment(
            Mob mob,
            BlockPos postPos,
            double maxLeashRadius,
            List<BoundingBox> allowedDeckBoxes,
            double returnSpeed
    ) {
        if (mob == null || postPos == null || allowedDeckBoxes == null || allowedDeckBoxes.isEmpty()) {
            return;
        }
        mob.setPathfindingMalus(PathType.WATER, -1.0F);
        mob.setPathfindingMalus(PathType.WATER_BORDER, 2.0F);
        BiomeMissionSiteHelper.stripWanderGoals(mob);

        CompoundTag nbt = mob.getPersistentData();
        nbt.putBoolean("warfront_deck_contained", true);
        nbt.putInt("riverPostX", postPos.getX());
        nbt.putInt("riverPostY", postPos.getY());
        nbt.putInt("riverPostZ", postPos.getZ());
        nbt.putDouble("riverLeashRadius", maxLeashRadius);

        TrenchGarrisonLeashGoal.attach(mob, postPos, maxLeashRadius, allowedDeckBoxes, returnSpeed, true);
    }

    public static BlockPos readSavedPost(Mob mob, BlockPos fallback) {
        if (mob == null) return fallback;
        CompoundTag nbt = mob.getPersistentData();
        if (nbt.contains("riverPostX") && nbt.contains("riverPostY") && nbt.contains("riverPostZ")) {
            return new BlockPos(nbt.getInt("riverPostX"), nbt.getInt("riverPostY"), nbt.getInt("riverPostZ"));
        }
        return fallback;
    }

    public static double readSavedRadius(Mob mob, double fallback) {
        if (mob == null) return fallback;
        CompoundTag nbt = mob.getPersistentData();
        return nbt.contains("riverLeashRadius") ? nbt.getDouble("riverLeashRadius") : fallback;
    }
}
