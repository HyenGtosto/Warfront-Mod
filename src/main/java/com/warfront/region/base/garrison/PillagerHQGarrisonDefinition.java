package com.warfront.region.base.garrison;

import com.warfront.ai.goal.MissionPostGuardGoal;
import com.warfront.entity.*;
import com.warfront.entity.ai.goal.HQStablesScoutGuardGoal;
import com.warfront.entity.ai.goal.HQWallIroncladPatrolGoal;
import com.warfront.entity.ai.goal.HQWallSentryGuardGoal;
import com.warfront.region.RegionData;
import com.warfront.region.base.PillagerHeadquartersGenerator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.neoforged.neoforge.event.EventHooks;

import javax.annotation.Nullable;

/**
 * Concrete garrison definition for the modular Pillager Headquarters ($52 \times 93$ shell).
 * Governs 60 persistent tracked slots partitioned across two operational layers:
 * <ul>
 *   <li>Slots 0–48: Fortress Shell Wall, Tower &amp; Courtyard Sentries (49 entities)
 *       - 4 Corner Towers (20 entities: 4 loot warriors, 8 outlook rapidbows, 8 ballista warriors)
 *       - Long Side Walls (22 entities: 8 Cannoneers, 12 Marksmen/Riflemen with P(R) upgrade, 2 patrolling Ironclads)
 *       - Entrance Walls (6 entities: 4 cannoneers, 2 gatehouse elites)
 *       - Ground Courtyard Gate-to-Gate Patrol (1 patrolling Ironclad)</li>
 *   <li>Slots 49–59: Commander's Keep (11 entities)
 *       - Commander, Watchtower Cannoneer, Entrance Ironclad Bulwark, Office Elite,
 *         First Floor Warrior, 2 First Floor Marksmen, 2 Map Rapidbows, 2 Stables Scouts</li>
 * </ul>
 */
public final class PillagerHQGarrisonDefinition implements BaseGarrisonDefinition {

    public static final PillagerHQGarrisonDefinition INSTANCE = new PillagerHQGarrisonDefinition();
    public static final int TOTAL_SLOTS = 60;
    public static final int SHELL_SLOT_END = 48;
    public static final int KEEP_SLOT_START = 49;
    public static final int KEEP_SLOT_END = 59;

    public static final Vec3i SHELL_SIZE = new Vec3i(52, 17, 93);
    public static final Vec3i KEEP_SIZE = PillagerHeadquartersGenerator.KEEP_SIZE;

    private PillagerHQGarrisonDefinition() {
    }

    @Override
    public int getSlotCount() {
        return TOTAL_SLOTS;
    }

    @Override
    public String getSlotRoleId(int slotIndex) {
        return switch (slotIndex) {
            // --- NW Tower (Slots 0-4) ---
            case 0 -> "WALL_NW_TOWER_LOOT_WARRIOR";
            case 1 -> "WALL_NW_TOWER_OUTLOOK_N";
            case 2 -> "WALL_NW_TOWER_OUTLOOK_W";
            case 3 -> "WALL_NW_TOWER_BALLISTA_W1";
            case 4 -> "WALL_NW_TOWER_BALLISTA_W2";

            // --- NE Tower (Slots 5-9) ---
            case 5 -> "WALL_NE_TOWER_LOOT_WARRIOR";
            case 6 -> "WALL_NE_TOWER_OUTLOOK_N";
            case 7 -> "WALL_NE_TOWER_OUTLOOK_E";
            case 8 -> "WALL_NE_TOWER_BALLISTA_W1";
            case 9 -> "WALL_NE_TOWER_BALLISTA_W2";

            // --- SW Tower (Slots 10-14) ---
            case 10 -> "WALL_SW_TOWER_LOOT_WARRIOR";
            case 11 -> "WALL_SW_TOWER_OUTLOOK_S";
            case 12 -> "WALL_SW_TOWER_OUTLOOK_W";
            case 13 -> "WALL_SW_TOWER_BALLISTA_W1";
            case 14 -> "WALL_SW_TOWER_BALLISTA_W2";

            // --- SE Tower (Slots 15-19) ---
            case 15 -> "WALL_SE_TOWER_LOOT_WARRIOR";
            case 16 -> "WALL_SE_TOWER_OUTLOOK_S";
            case 17 -> "WALL_SE_TOWER_OUTLOOK_E";
            case 18 -> "WALL_SE_TOWER_BALLISTA_W1";
            case 19 -> "WALL_SE_TOWER_BALLISTA_W2";

            // --- West Long Side Wall (Slots 20-30) ---
            case 20 -> "WALL_WEST_SENTRY_1";
            case 21 -> "WALL_WEST_SENTRY_2";
            case 22 -> "WALL_WEST_SENTRY_3";
            case 23 -> "WALL_WEST_SENTRY_4";
            case 24 -> "WALL_WEST_SENTRY_5";
            case 25 -> "WALL_WEST_SENTRY_6";
            case 26 -> "WALL_WEST_SENTRY_7";
            case 27 -> "WALL_WEST_SENTRY_8";
            case 28 -> "WALL_WEST_SENTRY_9";
            case 29 -> "WALL_WEST_SENTRY_10";
            case 30 -> "WALL_WEST_IRONCLAD_PATROL";

            // --- East Long Side Wall (Slots 31-41) ---
            case 31 -> "WALL_EAST_SENTRY_1";
            case 32 -> "WALL_EAST_SENTRY_2";
            case 33 -> "WALL_EAST_SENTRY_3";
            case 34 -> "WALL_EAST_SENTRY_4";
            case 35 -> "WALL_EAST_SENTRY_5";
            case 36 -> "WALL_EAST_SENTRY_6";
            case 37 -> "WALL_EAST_SENTRY_7";
            case 38 -> "WALL_EAST_SENTRY_8";
            case 39 -> "WALL_EAST_SENTRY_9";
            case 40 -> "WALL_EAST_SENTRY_10";
            case 41 -> "WALL_EAST_IRONCLAD_PATROL";

            // --- Entrance Walls (Slots 42-47) ---
            case 42 -> "WALL_NORTH_CANNONEER_WEST";
            case 43 -> "WALL_NORTH_GATE_ELITE";
            case 44 -> "WALL_NORTH_CANNONEER_EAST";
            case 45 -> "WALL_SOUTH_CANNONEER_WEST";
            case 46 -> "WALL_SOUTH_GATE_ELITE";
            case 47 -> "WALL_SOUTH_CANNONEER_EAST";

            // --- Ground Courtyard Patrol (Slot 48) ---
            case 48 -> "WALL_GROUND_IRONCLAD_PATROL";

            // --- Commander's Keep (Slots 49-59) ---
            case 49 -> "WING_A_COMMANDER";
            case 50 -> "WING_A_TOWER_CANNONEER";
            case 51 -> "WING_A_IRONCLAD";
            case 52 -> "WING_A_OFFICE_ELITE";
            case 53 -> "WING_A_FLOOR1_WARRIOR";
            case 54 -> "WING_A_FLOOR1_MARKSMAN_1";
            case 55 -> "WING_A_FLOOR1_MARKSMAN_2";
            case 56 -> "WING_A_MAP_RAPIDBOW_1";
            case 57 -> "WING_A_MAP_RAPIDBOW_2";
            case 58 -> "WING_A_STABLES_SCOUT_1";
            case 59 -> "WING_A_STABLES_SCOUT_2";

            default -> "UNKNOWN_" + slotIndex;
        };
    }

    public static BlockPos getLocalShellPos(int slotIndex) {
        return switch (slotIndex) {
            // NW Tower
            case 0 -> new BlockPos(4, 1, 4);    // Bottom Loot Room Warrior
            case 1 -> new BlockPos(3, 7, 1);    // Outlook North
            case 2 -> new BlockPos(1, 7, 3);    // Outlook West
            case 3 -> new BlockPos(2, 12, 4);   // Ballista Floor Warrior 1
            case 4 -> new BlockPos(6, 12, 4);   // Ballista Floor Warrior 2

            // NE Tower
            case 5 -> new BlockPos(47, 1, 4);   // Bottom Loot Room Warrior
            case 6 -> new BlockPos(46, 7, 1);   // Outlook North
            case 7 -> new BlockPos(49, 7, 3);   // Outlook East
            case 8 -> new BlockPos(45, 12, 4);  // Ballista Floor Warrior 1
            case 9 -> new BlockPos(49, 12, 4);  // Ballista Floor Warrior 2

            // SW Tower
            case 10 -> new BlockPos(4, 1, 88);  // Bottom Loot Room Warrior
            case 11 -> new BlockPos(3, 7, 91);  // Outlook South
            case 12 -> new BlockPos(1, 7, 87);  // Outlook West
            case 13 -> new BlockPos(2, 12, 88); // Ballista Floor Warrior 1
            case 14 -> new BlockPos(6, 12, 88); // Ballista Floor Warrior 2

            // SE Tower
            case 15 -> new BlockPos(47, 1, 88); // Bottom Loot Room Warrior
            case 16 -> new BlockPos(46, 7, 91); // Outlook South
            case 17 -> new BlockPos(49, 7, 87); // Outlook East
            case 18 -> new BlockPos(45, 12, 88);// Ballista Floor Warrior 1
            case 19 -> new BlockPos(49, 12, 88);// Ballista Floor Warrior 2

            // West Long Side Wall (X=3, Y=7)
            case 20 -> new BlockPos(2, 7, 13);  // Cannoneer
            case 21 -> new BlockPos(2, 7, 23);  // Rifleman
            case 22 -> new BlockPos(2, 7, 28);  // Rifleman
            case 23 -> new BlockPos(2, 7, 38);  // Cannoneer
            case 24 -> new BlockPos(2, 7, 43);  // Rifleman
            case 25 -> new BlockPos(2, 7, 48);  // Rifleman
            case 26 -> new BlockPos(2, 7, 53);  // Cannoneer
            case 27 -> new BlockPos(2, 7, 63);  // Rifleman
            case 28 -> new BlockPos(2, 7, 68);  // Rifleman
            case 29 -> new BlockPos(2, 7, 78);  // Cannoneer
            case 30 -> new BlockPos(3, 7, 12);  // Ironclad Patrol Start

            // East Long Side Wall (X=48, Y=7)
            case 31 -> new BlockPos(49, 7, 13); // Cannoneer
            case 32 -> new BlockPos(49, 7, 23); // Rifleman
            case 33 -> new BlockPos(49, 7, 28); // Rifleman
            case 34 -> new BlockPos(49, 7, 38); // Cannoneer
            case 35 -> new BlockPos(49, 7, 43); // Rifleman
            case 36 -> new BlockPos(49, 7, 48); // Rifleman
            case 37 -> new BlockPos(49, 7, 53); // Cannoneer
            case 38 -> new BlockPos(49, 7, 63); // Rifleman
            case 39 -> new BlockPos(49, 7, 68); // Rifleman
            case 40 -> new BlockPos(49, 7, 78); // Cannoneer
            case 41 -> new BlockPos(49, 7, 12); // Ironclad Patrol Start

            // Entrance Walls (Y=7)
            case 42 -> new BlockPos(14, 7, 2);  // North Cannoneer West
            case 43 -> new BlockPos(26, 7, 4);  // North Gatehouse Elite
            case 44 -> new BlockPos(37, 7, 2);  // North Cannoneer East
            case 45 -> new BlockPos(14, 7, 90); // South Cannoneer West
            case 46 -> new BlockPos(26, 7, 88); // South Gatehouse Elite
            case 47 -> new BlockPos(37, 7, 90); // South Cannoneer East

            // Ground Main-Gate-to-Main-Gate Ironclad Start
            case 48 -> new BlockPos(25, 1, 7);

            default -> BlockPos.ZERO;
        };
    }

    public static Direction getLocalShellFacing(int slotIndex) {
        return switch (slotIndex) {
            // NW Tower
            case 0, 1, 3, 4 -> Direction.NORTH;
            case 2 -> Direction.WEST;

            // NE Tower
            case 5, 6, 8, 9 -> Direction.NORTH;
            case 7 -> Direction.EAST;

            // SW Tower
            case 10, 11, 13, 14 -> Direction.SOUTH;
            case 12 -> Direction.WEST;

            // SE Tower
            case 15, 16, 18, 19 -> Direction.SOUTH;
            case 17 -> Direction.EAST;

            // West Wall sentries & patrol
            case 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30 -> Direction.WEST;

            // East Wall sentries & patrol
            case 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41 -> Direction.EAST;

            // North Entrance
            case 42, 43, 44 -> Direction.NORTH;

            // South Entrance & Ground Patrol facing courtyard
            case 45, 46, 47, 48 -> Direction.SOUTH;

            default -> Direction.SOUTH;
        };
    }

    public static BlockPos getLocalKeepPos(int slotIndex) {
        return switch (slotIndex) {
            case 49 -> new BlockPos(7, 9, 10);  // Commander (2nd floor office desk)
            case 50 -> new BlockPos(13, 9, 16); // Watchtower Balcony Cannoneer
            case 51 -> new BlockPos(14, 1, 15); // Entrance Archway Ironclad Bulwark
            case 52 -> new BlockPos(10, 9, 15); // 2nd Floor Office Elite Guard
            case 53 -> new BlockPos(8, 1, 16);  // First Floor Hall Center Warrior
            case 54 -> new BlockPos(11, 1, 13); // First Floor Hall West Marksman
            case 55 -> new BlockPos(11, 1, 19); // First Floor Hall East Marksman (near stairs)
            case 56 -> new BlockPos(28, 1, 30); // Outdoor Map Pavilion Rapidbow 1
            case 57 -> new BlockPos(30, 1, 30); // Outdoor Map Pavilion Rapidbow 2
            case 58 -> new BlockPos(29, 1, 6);  // Courtyard Stables Scout 1
            case 59 -> new BlockPos(29, 1, 10); // Courtyard Stables Scout 2
            default -> BlockPos.ZERO;
        };
    }

    public static Direction getLocalKeepFacing(int slotIndex) {
        return switch (slotIndex) {
            case 56, 57 -> Direction.NORTH;
            case 58, 59 -> Direction.WEST;
            default -> Direction.SOUTH;
        };
    }

    @Override
    public boolean isSlotApplicable(ServerLevel level, BlockPos anchor, int slotIndex) {
        if (slotIndex >= KEEP_SLOT_START && slotIndex <= KEEP_SLOT_END) {
            return PillagerHeadquartersGenerator.resolveKeepIsSlotA(level, anchor) != null;
        }
        return slotIndex >= 0 && slotIndex <= KEEP_SLOT_END;
    }

    @Override
    public BlockPos getSlotSpawnPos(BlockPos anchor, int slotIndex) {
        return getSlotSpawnPosInternal(null, anchor, slotIndex);
    }

    @Override
    public BlockPos getSlotSpawnPos(ServerLevel level, BlockPos anchor, int slotIndex) {
        return getSlotSpawnPosInternal(level, anchor, slotIndex);
    }

    private BlockPos getSlotSpawnPosInternal(@Nullable ServerLevel level, BlockPos anchor, int slotIndex) {
        boolean isEastWest = PillagerHeadquartersGenerator.isEastWest(anchor);
        BlockPos shellBoxMin = PillagerHeadquartersGenerator.getShellBoxMin(anchor);

        if (slotIndex >= 0 && slotIndex <= SHELL_SLOT_END) {
            // Shell sentry & ground patrol slots
            Direction targetShellFacing = isEastWest ? Direction.SOUTH : Direction.WEST;
            Rotation shellRot = PillagerHeadquartersGenerator.getRotationBetween(
                    PillagerHeadquartersGenerator.SHELL_INITIAL_FACING, targetShellFacing);
            BlockPos shellOrigin = PillagerHeadquartersGenerator.getRotatedOrigin(shellBoxMin, SHELL_SIZE, shellRot);

            BlockPos localPos = getLocalShellPos(slotIndex);
            return shellOrigin.offset(StructureTemplate.transform(localPos, Mirror.NONE, shellRot, BlockPos.ZERO));
        } else if (slotIndex >= KEEP_SLOT_START && slotIndex <= KEEP_SLOT_END) {
            // Commander's Keep slots (placed dynamically in Slot A or Slot B per HQWingContract)
            Boolean resolvedIsSlotA = PillagerHeadquartersGenerator.resolveKeepIsSlotA(level, anchor);
            if (level != null && resolvedIsSlotA == null) {
                return anchor;
            }
            boolean isSlotA = (resolvedIsSlotA == null) || resolvedIsSlotA;
            Rotation keepRot = PillagerHeadquartersGenerator.getKeepRotation(anchor, isSlotA);
            BlockPos keepOrigin = PillagerHeadquartersGenerator.getKeepOrigin(anchor, isSlotA);

            BlockPos localPos = getLocalKeepPos(slotIndex);
            return keepOrigin.offset(StructureTemplate.transform(localPos, Mirror.NONE, keepRot, BlockPos.ZERO));
        }

        return anchor;
    }

    public Direction getSlotFacing(BlockPos anchor, int slotIndex) {
        return getSlotFacing(null, anchor, slotIndex);
    }

    public Direction getSlotFacing(@Nullable ServerLevel level, BlockPos anchor, int slotIndex) {
        boolean isEastWest = PillagerHeadquartersGenerator.isEastWest(anchor);

        if (slotIndex >= 0 && slotIndex <= SHELL_SLOT_END) {
            Direction targetShellFacing = isEastWest ? Direction.SOUTH : Direction.WEST;
            Rotation shellRot = PillagerHeadquartersGenerator.getRotationBetween(
                    PillagerHeadquartersGenerator.SHELL_INITIAL_FACING, targetShellFacing);
            return shellRot.rotate(getLocalShellFacing(slotIndex));
        } else if (slotIndex >= KEEP_SLOT_START && slotIndex <= KEEP_SLOT_END) {
            Boolean resolvedIsSlotA = PillagerHeadquartersGenerator.resolveKeepIsSlotA(level, anchor);
            boolean isSlotA = (resolvedIsSlotA == null) || resolvedIsSlotA;
            Rotation keepRot = PillagerHeadquartersGenerator.getKeepRotation(anchor, isSlotA);
            return keepRot.rotate(getLocalKeepFacing(slotIndex));
        }

        return Direction.SOUTH;
    }

    @Override
    public void rehydrateGoals(ServerLevel level, Mob mob, BlockPos anchor, int slotIndex) {
        if (mob == null || anchor == null || !isSlotApplicable(level, anchor, slotIndex)) {
            return;
        }
        mob.goalSelector.getAvailableGoals().removeIf(w ->
                w.getGoal() instanceof WaterAvoidingRandomStrollGoal
                        || w.getGoal() instanceof RandomStrollGoal
                        || w.getGoal() instanceof com.warfront.ai.goal.ScoutReconGoal);

        BlockPos pos = getSlotSpawnPos(level, anchor, slotIndex);
        Direction facing = getSlotFacing(level, anchor, slotIndex);

        if ((slotIndex == 30 || slotIndex == 41 || slotIndex == 48) && mob instanceof PillagerIroncladEntity ironclad) {
            boolean hasGoal = ironclad.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof HQWallIroncladPatrolGoal);
            if (!hasGoal) {
                BlockPos worldEnd = computeIroncladPatrolEnd(anchor, slotIndex);
                ironclad.goalSelector.addGoal(1, new HQWallIroncladPatrolGoal(ironclad, pos, worldEnd, anchor));
            }
        } else if (slotIndex >= 0 && slotIndex <= SHELL_SLOT_END) {
            boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof HQWallSentryGuardGoal);
            if (!hasGoal) {
                mob.goalSelector.addGoal(1, new HQWallSentryGuardGoal(mob, pos, facing, anchor));
            }
        } else if ((slotIndex == 58 || slotIndex == 59) && mob instanceof PillagerScoutEntity scout) {
            boolean hasGoal = scout.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof HQStablesScoutGuardGoal);
            if (!hasGoal) {
                scout.goalSelector.addGoal(1, new HQStablesScoutGuardGoal(scout, pos, facing, 14.0D, 18.0D));
            }
        } else if (slotIndex >= KEEP_SLOT_START && slotIndex <= KEEP_SLOT_END) {
            boolean hasGoal = mob.goalSelector.getAvailableGoals().stream()
                    .anyMatch(w -> w.getGoal() instanceof MissionPostGuardGoal);
            if (!hasGoal) {
                double leash = getKeepSlotLeash(slotIndex);
                double speed = getKeepSlotSpeed(slotIndex);
                mob.goalSelector.addGoal(1, new MissionPostGuardGoal(mob, pos, leash, speed));
            }
        }

        mob.setPersistenceRequired();
    }

    private static BlockPos computeIroncladPatrolEnd(BlockPos anchor, int slotIndex) {
        boolean isEastWest = PillagerHeadquartersGenerator.isEastWest(anchor);
        BlockPos shellBoxMin = PillagerHeadquartersGenerator.getShellBoxMin(anchor);
        Direction targetShellFacing = isEastWest ? Direction.SOUTH : Direction.WEST;
        Rotation shellRot = PillagerHeadquartersGenerator.getRotationBetween(
                PillagerHeadquartersGenerator.SHELL_INITIAL_FACING, targetShellFacing);
        BlockPos shellOrigin = PillagerHeadquartersGenerator.getRotatedOrigin(shellBoxMin, SHELL_SIZE, shellRot);

        BlockPos localEnd = switch (slotIndex) {
            case 30 -> new BlockPos(3, 7, 80);
            case 41 -> new BlockPos(48, 7, 80);
            default -> new BlockPos(25, 1, 85); // Slot 48 ground gate-to-gate patrol end
        };
        return shellOrigin.offset(StructureTemplate.transform(localEnd, Mirror.NONE, shellRot, BlockPos.ZERO));
    }

    private static double getKeepSlotLeash(int slotIndex) {
        return switch (slotIndex) {
            case 50 -> 4.0D;
            case 51 -> 6.0D;
            case 56, 57 -> 5.0D;
            default -> 8.0D;
        };
    }

    private static double getKeepSlotSpeed(int slotIndex) {
        return switch (slotIndex) {
            case 49 -> 1.15D;
            case 50, 51, 56, 57 -> 1.0D;
            default -> 1.10D;
        };
    }

    @Override
    @Nullable
    public Mob spawnSlot(ServerLevel level, BlockPos anchor, int slotIndex) {
        if (!isSlotApplicable(level, anchor, slotIndex)) {
            return null;
        }
        BlockPos pos = getSlotSpawnPos(level, anchor, slotIndex);
        Direction facing = getSlotFacing(level, anchor, slotIndex);
        float yaw = facing.toYRot();

        // 1. Patrolling Side-Wall & Ground-Gate Ironclads (Slots 30, 41, 48)
        if (slotIndex == 30 || slotIndex == 41 || slotIndex == 48) {
            return spawnAndConfigure(ModEntities.PILLAGER_IRONCLAD.get().create(level), level, pos, yaw, anchor, slotIndex);
        }

        // 2. Stationary Wall Cannoneers (West: 20,23,26,29; East: 31,34,37,40; Entrances: 42,44,45,47)
        if (isWallCannoneer(slotIndex)) {
            return spawnAndConfigure(ModEntities.PILLAGER_CANNONEER.get().create(level), level, pos, yaw, anchor, slotIndex);
        }

        // 3. Stationary Wall Marksmen / Riflemen (West: 21,22,24,25,27,28; East: 32,33,35,36,38,39)
        // Scaled with quadratic resistance upgrade probability P(R) = (R / 100)^2 to Pillager Rifleman
        if (isWallMarksman(slotIndex)) {
            RegionData regions = RegionData.get(level);
            int rx = Math.floorDiv(anchor.getX(), RegionData.REGION_SIZE_BLOCKS);
            int rz = Math.floorDiv(anchor.getZ(), RegionData.REGION_SIZE_BLOCKS);
            float resistance = regions.calculateEffectiveResistance(rx, rz);
            float clampedR = Math.clamp(resistance, 0.0F, 100.0F);
            float pRifleman = (clampedR / 100.0F) * (clampedR / 100.0F);
            boolean isRifleman = level.getRandom().nextFloat() < pRifleman;

            Mob sentry = isRifleman
                    ? ModEntities.PILLAGER_RIFLEMAN.get().create(level)
                    : ModEntities.PILLAGER_MARKSMAN.get().create(level);
            return spawnAndConfigure(sentry, level, pos, yaw, anchor, slotIndex);
        }

        // 4. Tower Outlook Rapidbows (Slots 1,2, 6,7, 11,12, 16,17)
        if (isTowerOutlookRapidbow(slotIndex)) {
            return spawnAndConfigure(ModEntities.PILLAGER_RAPIDBOW.get().create(level), level, pos, yaw, anchor, slotIndex);
        }

        // 5. Tower Loot & Ballista Warriors (Slots 0,3,4, 5,8,9, 10,13,14, 15,18,19)
        if (isTowerWarrior(slotIndex)) {
            return spawnAndConfigure(ModEntities.PILLAGER_WARRIOR.get().create(level), level, pos, yaw, anchor, slotIndex);
        }

        // 6. Gatehouse Armored Elites (Slots 43 & 46)
        if (slotIndex == 43 || slotIndex == 46) {
            return spawnAndConfigure(ModEntities.PILLAGER_ELITE.get().create(level), level, pos, yaw, anchor, slotIndex);
        }

        // 7. Commander's Keep Defenders (Slots 49-59)
        Mob keepMob = switch (slotIndex) {
            case 49 -> ModEntities.PILLAGER_COMMANDER.get().create(level);
            case 50 -> ModEntities.PILLAGER_CANNONEER.get().create(level);
            case 51 -> ModEntities.PILLAGER_IRONCLAD.get().create(level);
            case 52 -> ModEntities.PILLAGER_ELITE.get().create(level);
            case 53 -> ModEntities.PILLAGER_WARRIOR.get().create(level);
            case 54, 55 -> ModEntities.PILLAGER_MARKSMAN.get().create(level);
            case 56, 57 -> ModEntities.PILLAGER_RAPIDBOW.get().create(level);
            case 58, 59 -> ModEntities.PILLAGER_SCOUT.get().create(level);
            default -> null;
        };
        return spawnAndConfigure(keepMob, level, pos, yaw, anchor, slotIndex);
    }

    @Nullable
    private Mob spawnAndConfigure(@Nullable Mob mob, ServerLevel level, BlockPos pos, float yaw, BlockPos anchor, int slotIndex) {
        if (mob == null) {
            return null;
        }
        setupMobOrientation(mob, pos, yaw);
        EventHooks.finalizeMobSpawn(mob, level, level.getCurrentDifficultyAt(pos), MobSpawnType.EVENT, null);
        rehydrateGoals(level, mob, anchor, slotIndex);
        return mob;
    }

    private static boolean isWallCannoneer(int s) {
        return s == 20 || s == 23 || s == 26 || s == 29
                || s == 31 || s == 34 || s == 37 || s == 40
                || s == 42 || s == 44 || s == 45 || s == 47;
    }

    private static boolean isWallMarksman(int s) {
        return s == 21 || s == 22 || s == 24 || s == 25 || s == 27 || s == 28
                || s == 32 || s == 33 || s == 35 || s == 36 || s == 38 || s == 39;
    }

    private static boolean isTowerOutlookRapidbow(int s) {
        return s == 1 || s == 2 || s == 6 || s == 7
                || s == 11 || s == 12 || s == 16 || s == 17;
    }

    private static boolean isTowerWarrior(int s) {
        return s == 0 || s == 3 || s == 4 || s == 5 || s == 8 || s == 9
                || s == 10 || s == 13 || s == 14 || s == 15 || s == 18 || s == 19;
    }

    private void setupMobOrientation(Mob mob, BlockPos pos, float yaw) {
        mob.moveTo(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D, yaw, 0.0F);
        mob.setYRot(yaw);
        mob.setYHeadRot(yaw);
        mob.setYBodyRot(yaw);
    }
}
