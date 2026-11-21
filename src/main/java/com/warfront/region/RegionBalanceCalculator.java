package com.warfront.region;

import com.warfront.Warfront;
import com.warfront.ai.AIAttackManager;
import com.warfront.claim.PlayerConstructionTracker;
import com.warfront.region.RegionData.Region;
import com.warfront.region.RegionData.RegionState;
import com.warfront.region.RegionData.SiegeCampaign;
import com.warfront.region.RegionData.SourcePos;
import com.warfront.region.army.ClusterArmy;
import com.warfront.region.generator.ProceduralRegionGenerator;
import java.util.List;
import net.minecraft.server.level.ServerLevel;

/**
 * Pure domain calculations for effective resistance/stability, domino collapse thresholds,
 * war durations, reinforcement durations, and conquered base-tier qualification.
 */
final class RegionBalanceCalculator {
    private RegionBalanceCalculator() {}

    static float calculateArmyStatBoost(RegionData data, int regionX, int regionZ, Faction owner) {
        if (owner == null || !owner.isAI()) {
            return 0.0F;
        }
        ClusterArmy army = data.getArmyAt(regionX, regionZ);
        if (army == null || army.faction() != owner) {
            return 0.0F;
        }
        if (!army.hqDestroyed()) {
            RegionState hqState = data.getRawOrSavedRegionState(army.parentHqX(), army.parentHqZ());
            if (hqState.owner() != owner || hqState.baseType() != BaseType.HEADQUARTERS) {
                ClusterArmy updated = army.withHqDestroyed(true);
                data.putClusterArmy(updated);
                return updated.getStatBoost();
            }
        }
        return army.getStatBoost();
    }

    static BaseType determineBaseTypeForConqueredRegion(RegionData data, ServerLevel level, int regionX, int regionZ, Faction faction) {
        if (faction == Faction.UNCLAIMED) {
            return BaseType.NONE;
        }

        long startNano = System.nanoTime();
        ServerLevel targetLevel = (level != null) ? level : data.boundLevel();
        RegionState currentRegion = data.rawOrSavedRegionStateForBaseDet(targetLevel, regionX, regionZ);
        long targetClusterId = currentRegion.clusterId();

        // Count nearby same-cluster regions owned by the conquering faction (MD <= 2)
        int sameClusterRegionCount = 0;
        boolean hasNearbyBaseInCluster = false;
        int radius = 2;

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (Math.abs(dx) + Math.abs(dz) > radius) continue;

                int nx = regionX + dx;
                int nz = regionZ + dz;
                RegionState neighbor = data.rawOrSavedRegionStateForBaseDet(targetLevel, nx, nz);

                if (neighbor.owner() == faction && (targetClusterId == 0L || neighbor.clusterId() == targetClusterId)) {
                    sameClusterRegionCount++;
                    if (dx != 0 || dz != 0) {
                        if (neighbor.baseType() == BaseType.OUTPOST || neighbor.baseType() == BaseType.HEADQUARTERS || neighbor.baseType() == BaseType.MEGA_BASE) {
                            hasNearbyBaseInCluster = true;
                        }
                    }
                }
            }
        }

        long elapsedMs = (System.nanoTime() - startNano) / 1_000_000L;
        Warfront.LOGGER.info("[PERF AI] Conquered base determination for Region ({}, {}) completed in {} ms (13 neighbor raw states evaluated, 0 strength calculations)",
                regionX, regionZ, elapsedMs);

        if (sameClusterRegionCount >= 3 && !hasNearbyBaseInCluster) {
            long seed = (targetLevel != null) ? targetLevel.getSeed() : 0L;
            if (targetLevel == null || ProceduralRegionGenerator.getInstance()
                    .resolveBasePlacement(targetLevel, seed, regionX, regionZ, BaseType.OUTPOST).baseType() == BaseType.OUTPOST) {
                return BaseType.OUTPOST;
            }
        }

        return BaseType.NONE;
    }

    static int calculateDominoThreshold(RegionData data, int regionX, int regionZ) {
        Region region = data.regionAt(regionX, regionZ);
        SiegeCampaign siege = data.getSiege(regionX, regionZ);

        if (region.owner() == Faction.HUMANITY || (siege != null && siege.attacker() != Faction.HUMANITY)) {
            if (siege == null) {
                return 2;
            }
            boolean armyAttacking = false;
            boolean intactArmyAttacking = false;
            if (siege.sources() != null) {
                for (SourcePos src : siege.sources()) {
                    ClusterArmy srcArmy = data.getArmyAt(src.x(), src.z());
                    if (srcArmy != null && srcArmy.faction() == siege.attacker()) {
                        armyAttacking = true;
                        if (!srcArmy.hqDestroyed()) {
                            intactArmyAttacking = true;
                        }
                    }
                }
            }
            if (siege.encircled() || (siege.sources() != null && siege.sources().size() >= 3)) {
                return 4;
            } else if (siege.sources() != null && siege.sources().size() == 2) {
                return armyAttacking ? 4 : 3;
            } else {
                float attackerRes = 50.0F;
                if (siege.sources() != null && !siege.sources().isEmpty()) {
                    SourcePos src = siege.sources().get(0);
                    attackerRes = calculateEffectiveResistance(data, src.x(), src.z());
                }
                int baseThreshold = (attackerRes >= 65.0F) ? 3 :
                                    (attackerRes >= 40.0F) ? 2 : 1;
                if (intactArmyAttacking && attackerRes >= 75.0F) {
                    return 4;
                }
                if (armyAttacking) {
                    return Math.max(3, baseThreshold);
                }
                return baseThreshold;
            }
        } else {
            float effectiveStability = calculateEffectiveStability(data, regionX, regionZ);
            return (effectiveStability <= 35.0F) ? 1 :
                   (effectiveStability <= 55.0F) ? 2 :
                   (effectiveStability <= 78.0F) ? 3 : 4;
        }
    }

    static long calculateAttackDurationTicks(int targetRX, int targetRZ) {
        return 10L * 60L * 20L; // 10 minutes (12,000 ticks) flat
    }

    static long calculateDefenseDurationTicks(RegionData data, int targetRX, int targetRZ, boolean encircled, List<SourcePos> sources) {
        if (AIAttackManager.isTurboMode()) {
            return 200L; // 10 seconds in turbo mode
        }
        long baseDefenseTicks = 20L * 60L * 20L; // 20 minutes = 24,000 ticks

        float totalRes = 0.0F;
        int count = 0;
        boolean hasAttackingArmy = false;
        if (sources != null) {
            for (SourcePos src : sources) {
                totalRes += calculateEffectiveResistance(data, src.x(), src.z());
                count++;
                if (data.hasArmyAt(src.x(), src.z())) {
                    hasAttackingArmy = true;
                }
            }
        }
        float avgAttackerRes = (count > 0) ? (totalRes / count) : 50.0F;

        double resFactor = 1.0D - (0.25D * (avgAttackerRes / 100.0D));
        boolean isFlank = (sources != null && sources.size() > 1) || encircled;
        double flankFactor = isFlank ? 0.75D : 1.0D;
        double armyOffenseFactor = hasAttackingArmy ? 0.80D : 1.0D;

        long computedTicks = Math.round(baseDefenseTicks * resFactor * flankFactor * armyOffenseFactor);
        return Math.max(12000L, computedTicks);
    }

    static long calculateReinforcementDurationTicks(RegionData data, int regionX, int regionZ, Faction faction, BaseType baseType) {
        if (AIAttackManager.isTurboMode()) {
            return 400L; // 20 seconds in turbo mode
        }
        long baseTicks = 6L * 60L * 20L; // 6 minutes = 7,200 ticks
        int borderingAllies = RegionTopologyService.countBorderingAllies(data, regionX, regionZ, faction);
        long allyReduction = borderingAllies * (60L * 20L); // -1 minute per ally

        long baseTypeReduction = switch (baseType) {
            case MEGA_BASE -> 60L * 20L; // -1 minute for Mega Base
            case HEADQUARTERS -> 30L * 20L; // -30 seconds for Headquarters
            default -> 0L;
        };

        long finalTicks = baseTicks - allyReduction - baseTypeReduction;
        return Math.max(20L * 30L, finalTicks); // Minimum floor: 30 seconds
    }

    static float calculateSurroundingBaseBoost(RegionData data, int centerRX, int centerRZ, Faction faction) {
        if (faction == Faction.UNCLAIMED || faction == Faction.HUMANITY) {
            return 0.0F;
        }

        float totalBoost = 0.0F;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;

                boolean isCardinal = (dx == 0 || dz == 0);
                RegionState neighbor = data.getRawOrSavedRegionState(centerRX + dx, centerRZ + dz);

                if (neighbor.owner() == faction) {
                    switch (neighbor.baseType()) {
                        case MEGA_BASE -> {
                            if (isCardinal) {
                                totalBoost += 20.0F;
                            }
                        }
                        case HEADQUARTERS -> {
                            if (isCardinal) {
                                totalBoost += 15.0F;
                            }
                        }
                        case OUTPOST -> totalBoost += 10.0F;
                        default -> {}
                    }
                }
            }
        }
        return totalBoost;
    }

    static float calculateEffectiveResistance(RegionData data, int regionX, int regionZ) {
        Region region = data.regionAt(regionX, regionZ);
        if (region.owner() == Faction.UNCLAIMED) {
            return 0.0F;
        }
        float baseValue = region.resistance();
        float boost = calculateSurroundingBaseBoost(data, regionX, regionZ, region.owner());
        float armyBoost = calculateArmyStatBoost(data, regionX, regionZ, region.owner());
        float fortificationBoost = 0.0F;
        ServerLevel level = data.boundLevel();
        if (region.owner() == Faction.HUMANITY && level != null) {
            int operationalMortars = PlayerConstructionTracker.getInstance()
                    .getOperationalFriendlyMortarCount(level, regionX, regionZ);
            fortificationBoost = Math.min(4, operationalMortars) * 5.0F;
        }
        return Math.clamp(baseValue + boost + armyBoost + fortificationBoost, 0.0F, 100.0F);
    }

    static float calculateEffectiveStability(RegionData data, int regionX, int regionZ) {
        Region region = data.regionAt(regionX, regionZ);
        if (region.owner() == Faction.UNCLAIMED) {
            return 0.0F;
        }
        float baseValue = region.stability();
        float boost = calculateSurroundingBaseBoost(data, regionX, regionZ, region.owner());
        float armyBoost = calculateArmyStatBoost(data, regionX, regionZ, region.owner());
        float fortificationBoost = 0.0F;
        ServerLevel level = data.boundLevel();
        if (region.owner() == Faction.HUMANITY && level != null) {
            int operationalMortars = PlayerConstructionTracker.getInstance()
                    .getOperationalFriendlyMortarCount(level, regionX, regionZ);
            fortificationBoost = Math.min(4, operationalMortars) * 5.0F;
        }
        return Math.clamp(baseValue + boost + armyBoost + fortificationBoost, 0.0F, 100.0F);
    }
}
