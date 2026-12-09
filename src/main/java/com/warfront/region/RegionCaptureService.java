package com.warfront.region;

import com.warfront.Warfront;
import com.warfront.claim.PlayerConstructionTracker;
import com.warfront.faction.PlayerFaction;
import com.warfront.faction.PlayerFactionData;
import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.FieldBattleManager;
import com.warfront.network.RequestRegionMapPayload;
import com.warfront.region.RegionData.Region;
import com.warfront.region.RegionData.RegionState;
import com.warfront.region.RegionData.SiegeCampaign;
import com.warfront.region.RegionData.SourcePos;
import com.warfront.region.RegionData.SubRegionState;
import com.warfront.region.army.ClusterArmy;
import com.warfront.region.army.ClusterArmyManager;
import com.warfront.region.base.PersistentBaseProtectionManager;
import com.warfront.region.base.garrison.BaseGarrisonManager;
import com.warfront.region.generator.ProceduralRegionGenerator;
import com.warfront.region.strength.RegionalStrengthCalculator;
import com.warfront.spawn.SubregionPatrolManager;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Coordinates all stateful ownership transitions, sieges, subregion captures, region collapse,
 * outpost-to-HQ promotions, cluster overrides, gambits, and active vector re-evaluations.
 */
final class RegionCaptureService {
    private RegionCaptureService() {}

    static void setSiege(RegionData data, int regionX, int regionZ, int subX, int subZ, boolean underSiege) {
        long key = RegionData.subRegionKey(regionX, regionZ, subX, subZ);
        SubRegionState current = data.subRegionAt(regionX, regionZ, subX, subZ);
        data.subRegionMap().put(key, new SubRegionState(current.owner(), current.stability(), underSiege, current.clusterId(), current.playerFactionId()));
        data.setDirty();
    }

    static void setRegionSiege(RegionData data, int regionX, int regionZ, boolean underSiege) {
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                SubRegionState current = data.subRegionAt(regionX, regionZ, sx, sz);
                data.subRegionMap().put(RegionData.subRegionKey(regionX, regionZ, sx, sz),
                        new SubRegionState(current.owner(), current.stability(), underSiege, current.clusterId(), current.playerFactionId()));
            }
        }
        if (!underSiege) {
            data.activeSiegeMap().remove(ChunkPos.asLong(regionX, regionZ));
        }
        data.setDirty();
    }

    static void setRegionSiegeWithCampaign(RegionData data, int targetX, int targetZ, SiegeCampaign campaign) {
        int mask = campaign.activeSubRegionsMask();
        int defendedMask = campaign.defendedSubRegionsMask() & 0xF;
        int lostMask = campaign.lostSubRegionsMask() & 0xF;
        boolean isDefenseCampaign = !campaign.isFieldBattle() && campaign.attacker() != Faction.HUMANITY;
        RegionState targetRegion = data.getSavedRegionState(targetX, targetZ);
        if (targetRegion == null) {
            ServerLevel targetLevel = data.boundLevel();
            long seed = (targetLevel != null) ? targetLevel.getSeed() : 0L;
            targetRegion = ProceduralRegionGenerator.getInstance().generateRawRegionState(targetLevel, seed, targetX, targetZ);
        }
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                int bit = sz * 2 + sx;
                int bitMask = 1 << bit;
                boolean isSubActive = (mask & bitMask) != 0;
                SubRegionState current = data.subRegionAt(targetX, targetZ, sx, sz);
                if (isDefenseCampaign && (lostMask & bitMask) != 0) {
                    data.subRegionMap().put(RegionData.subRegionKey(targetX, targetZ, sx, sz),
                            new SubRegionState(campaign.attacker(), 0.0F, false, campaign.attackerClusterId(), null));
                    continue;
                }
                boolean siegeFlag;
                if (isDefenseCampaign) {
                    siegeFlag = (defendedMask & bitMask) == 0;
                } else if (targetRegion.owner() == Faction.HUMANITY) {
                    siegeFlag = isSubActive || current.underSiege();
                } else {
                    siegeFlag = isSubActive && current.owner() != Faction.HUMANITY;
                }
                setSiege(data, targetX, targetZ, sx, sz, siegeFlag);
            }
        }
        data.activeSiegeMap().put(ChunkPos.asLong(targetX, targetZ), campaign);
        data.setDirty();
    }

    static void claimSubRegion(RegionData data, ServerLevel level, int regionX, int regionZ, int subX, int subZ, Faction faction, float stability, UUID playerFactionId) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        SiegeCampaign activeCampaign = data.activeSiegeMap().get(regionKey);
        if (activeCampaign != null && activeCampaign.attacker() == faction) {
            int bit = subZ * 2 + subX;
            boolean isMissionActive = (activeCampaign.activeSubRegionsMask() & (1 << bit)) != 0;
            if (!isMissionActive) {
                return;
            }
        }

        Region targetRegion = data.regionAt(regionX, regionZ);
        boolean isDefenseWar = faction == Faction.HUMANITY && activeCampaign != null
                && !activeCampaign.isFieldBattle()
                && activeCampaign.attacker() != Faction.HUMANITY
                && (targetRegion.owner() == Faction.HUMANITY || (targetRegion.owner() == Faction.UNCLAIMED && activeCampaign.defenderPlayerFactionId() != null));
        if (isDefenseWar) {
            int bitMask = 1 << (subZ * 2 + subX);
            if ((activeCampaign.lostSubRegionsMask() & bitMask) != 0) {
                return;
            }
        }

        UUID effectivePfId = playerFactionId;
        if (effectivePfId == null && activeCampaign != null) {
            if (activeCampaign.attacker() == faction) {
                effectivePfId = activeCampaign.attackerPlayerFactionId();
            } else if (faction == Faction.HUMANITY) {
                effectivePfId = activeCampaign.defenderPlayerFactionId();
            }
        }

        long key = RegionData.subRegionKey(regionX, regionZ, subX, subZ);
        SubRegionState prevSubState = data.subRegionAt(regionX, regionZ, subX, subZ);
        if (faction == Faction.HUMANITY && prevSubState.owner() != null && prevSubState.owner().isAI()) {
            data.addFactionRetaliation(prevSubState.owner(), regionX, regionZ, 2);
        }
        long subClusterId = (faction == Faction.HUMANITY) ? 0L : prevSubState.clusterId();
        if (subClusterId == 0L && faction.isAI()) {
            if (activeCampaign != null && activeCampaign.attackerClusterId() != 0L) {
                subClusterId = activeCampaign.attackerClusterId();
            } else {
                subClusterId = RegionTopologyService.findAdjacentClusterId(data, regionX, regionZ, faction);
            }
        }
        data.subRegionMap().put(key, new SubRegionState(faction, (faction == Faction.HUMANITY) ? 20.0F : stability, false, subClusterId, effectivePfId));
        if (faction == Faction.HUMANITY && level != null) {
            SubregionPatrolManager.onSubregionCaptured(level, regionX, regionZ, subX, subZ);
        }

        int dominoThreshold = RegionBalanceCalculator.calculateDominoThreshold(data, regionX, regionZ);

        if (isDefenseWar) {
            int bitMask = 1 << (subZ * 2 + subX);
            int newLost = activeCampaign.lostSubRegionsMask() & 0xF;
            int newDefended = (activeCampaign.defendedSubRegionsMask() | bitMask) & ~newLost;
            int newActive = activeCampaign.activeSubRegionsMask() & ~bitMask;
            SiegeCampaign updatedCampaign = activeCampaign
                    .withActiveSubRegionsMask(newActive)
                    .withDefenseMasks(newDefended, newLost);
            data.activeSiegeMap().put(regionKey, updatedCampaign);

            if (RegionTopologyService.isDefenseWon(data, regionX, regionZ)) {
                concludeDefenseVictory(data, level, regionX, regionZ);
            } else {
                int defendedCount = Integer.bitCount(newDefended);
                int remainingFrontier = Integer.bitCount(RegionTopologyService.computeDefenseFrontierMask(data, regionX, regionZ));
                data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.defense_subregion_won",
                        subX, subZ, regionX, regionZ, defendedCount, defendedCount + remainingFrontier));
                if (level != null) {
                    RequestRegionMapPayload.notifyActiveMapTerminals(level);
                }
            }
        } else {
            int matchingCount = 0;
            for (int sx = 0; sx <= 1; sx++) {
                for (int sz = 0; sz <= 1; sz++) {
                    if (data.subRegionAt(regionX, regionZ, sx, sz).owner() == faction) {
                        matchingCount++;
                    }
                }
            }

            boolean allMandatoryCompleted = RegionTopologyService.areAllMandatoryBaseMissionsCompleted(data, regionX, regionZ, faction);
            boolean isArmyFieldRegion = (data.getArmyAt(regionX, regionZ) != null && targetRegion.baseTier() == BaseTier.BASE_TIER_0);
            boolean deferToPlayerCollapse = (faction == Faction.HUMANITY)
                    && (activeCampaign != null)
                    && (activeCampaign.attacker() == Faction.HUMANITY)
                    && !activeCampaign.isFieldBattle()
                    && !isArmyFieldRegion;

            if (matchingCount >= dominoThreshold && allMandatoryCompleted && !deferToPlayerCollapse) {
                long clusterId = 0L;
                SiegeCampaign campaign = data.activeSiegeMap().get(regionKey);
                if (campaign != null && campaign.attackerClusterId() != 0L) {
                    clusterId = campaign.attackerClusterId();
                } else if (faction.isAI()) {
                    clusterId = RegionTopologyService.findAdjacentClusterId(data, regionX, regionZ, faction);
                    if (clusterId == 0L) {
                        clusterId = RegionData.encodeClusterId(regionX, regionZ);
                    }
                }
                float subStab = (faction == Faction.HUMANITY) ? 20.0F : 100.0F;
                for (int sx = 0; sx <= 1; sx++) {
                    for (int sz = 0; sz <= 1; sz++) {
                        data.subRegionMap().put(RegionData.subRegionKey(regionX, regionZ, sx, sz),
                                new SubRegionState(faction, subStab, false, clusterId, effectivePfId));
                    }
                }
                BaseTier baseTier = RegionBalanceCalculator.determineBaseTierForConqueredRegion(data, level, regionX, regionZ, faction);
                float initialStab = 20.0F;
                float initialRes = 20.0F;
                if (faction != Faction.HUMANITY) {
                    RegionalStrengthCalculator.RegionalStrength strength =
                            RegionalStrengthCalculator.calculateInitialStrength(level, regionX, regionZ, faction, baseTier, clusterId, data.rawWorldSeedField());
                    initialStab = strength.stability();
                    initialRes = strength.resistance();
                }
                setRegion(data, level, regionX, regionZ, faction, initialStab, initialRes, baseTier, clusterId, effectivePfId);
                data.activeSiegeMap().remove(regionKey);
                ActiveCampaignMissionManager.clearCampaign(level, regionX, regionZ);
                if (faction == Faction.HUMANITY) {
                    if (level != null) {
                        BaseGarrisonManager.cleanupGarrisonOnConquest(level, regionX, regionZ);
                    }
                    Component attNameComp = Faction.HUMANITY.displayName();
                    if (level != null && effectivePfId != null) {
                        PlayerFaction pf = PlayerFactionData.get(level).getFactionById(effectivePfId);
                        if (pf != null) attNameComp = Component.literal(pf.getName());
                    }
                    if (targetRegion.baseTier() == BaseTier.BASE_TIER_3) {
                        data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.intel_base_tier_3_breached", regionX, regionZ, attNameComp));
                    } else if (targetRegion.baseTier() == BaseTier.BASE_TIER_2) {
                        data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.intel_base_tier_2_neutralized", regionX, regionZ, attNameComp));
                    } else if (targetRegion.baseTier() == BaseTier.BASE_TIER_1) {
                        data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.intel_base_tier_1_demolished", regionX, regionZ, attNameComp));
                    }
                    data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.region_conquered", regionX, regionZ, attNameComp));
                    RegionData.broadcastTitle(level, Component.translatable("title.warfront.attack_successful"), Component.translatable("subtitle.warfront.attack_successful", regionX, regionZ, attNameComp));
                }
                if (level != null) {
                    RequestRegionMapPayload.notifyActiveMapTerminals(level);
                }
            } else {
                if (activeCampaign != null) {
                    int bit = subZ * 2 + subX;
                    int newActiveMask = activeCampaign.activeSubRegionsMask() & ~(1 << bit);
                    data.activeSiegeMap().put(regionKey, activeCampaign.withActiveSubRegionsMask(newActiveMask));
                }

                if (matchingCount >= dominoThreshold && allMandatoryCompleted) {
                    data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.collapse_ready",
                            regionX, regionZ, matchingCount, dominoThreshold));
                } else if (matchingCount >= dominoThreshold && !allMandatoryCompleted) {
                    Warfront.LOGGER.info("Domino collapse held for Region ({}, {}): Mandatory base missions must be completed first.", regionX, regionZ);
                    data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.domino_pending", regionX, regionZ));
                } else {
                    data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.subregion_secured", regionX, regionZ, matchingCount, dominoThreshold));
                }
                if (level != null) {
                    RequestRegionMapPayload.notifyActiveMapTerminals(level);
                }
            }
        }

        data.setDirty();
    }

    static void failDefenseSubRegion(RegionData data, ServerLevel level, int regionX, int regionZ, int subX, int subZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        SiegeCampaign siege = data.activeSiegeMap().get(regionKey);
        if (siege == null || siege.isFieldBattle() || siege.attacker() == Faction.HUMANITY) {
            return;
        }
        int bit = subZ * 2 + subX;
        int bitMask = 1 << bit;
        if (((siege.defendedSubRegionsMask() | siege.lostSubRegionsMask()) & bitMask) != 0) {
            return;
        }

        int newLost = (siege.lostSubRegionsMask() | bitMask) & 0xF;
        int newDefended = (siege.defendedSubRegionsMask() & 0xF) & ~newLost;
        int newActive = siege.activeSubRegionsMask() & ~bitMask;
        SiegeCampaign updated = siege
                .withActiveSubRegionsMask(newActive)
                .withDefenseMasks(newDefended, newLost);
        data.activeSiegeMap().put(regionKey, updated);

        // Flip lost quadrant to enemy occupation and switch from siege roamer exclusion to ambient patrols (underSiege = false)
        data.subRegionMap().put(
                RegionData.subRegionKey(regionX, regionZ, subX, subZ),
                new SubRegionState(siege.attacker(), 0.0F, false, siege.attackerClusterId(), null));
        data.setDirty();

        int lostCount = Integer.bitCount(newLost);
        int maxLosses = RegionTopologyService.getDefenseMaxLosses(data, regionX, regionZ);
        data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.defense_subregion_lost",
                subX, subZ, regionX, regionZ, siege.attacker().displayName(), lostCount, maxLosses));
        Warfront.LOGGER.info("Defense subregion lost: Region ({}, {}) Sub ({}, {}) occupied by {} ({}/{} losses).",
                regionX, regionZ, subX, subZ, siege.attacker().commandName(), lostCount, maxLosses);

        if (RegionTopologyService.isDefenseLost(data, regionX, regionZ)) {
            concludeDefenseDefeat(data, level, regionX, regionZ);
        } else if (RegionTopologyService.isDefenseWon(data, regionX, regionZ)) {
            concludeDefenseVictory(data, level, regionX, regionZ);
        } else if (level != null) {
            reevaluateAllActiveSiegeVectors(data, level);
            RequestRegionMapPayload.notifyActiveMapTerminals(level);
        }
    }

    static void concludeDefenseVictory(RegionData data, ServerLevel level, int regionX, int regionZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        SiegeCampaign siege = data.activeSiegeMap().remove(regionKey);
        if (siege == null) {
            return;
        }

        Region targetRegion = data.regionAt(regionX, regionZ);
        UUID winningDefenderPfId = siege.defenderPlayerFactionId() != null ? siege.defenderPlayerFactionId() : targetRegion.playerFactionId();
        Component defNameComp = Faction.HUMANITY.displayName();
        if (level != null && winningDefenderPfId != null) {
            PlayerFaction pf = PlayerFactionData.get(level).getFactionById(winningDefenderPfId);
            if (pf != null) {
                defNameComp = Component.literal(pf.getName());
            }
        }

        int dominoThreshold = RegionBalanceCalculator.calculateDominoThreshold(data, regionX, regionZ);
        int defendedCount = Integer.bitCount(siege.defendedSubRegionsMask() & 0xF);
        int winSectors = Math.max(dominoThreshold, defendedCount);

        if (targetRegion.owner() == Faction.UNCLAIMED && winningDefenderPfId != null) {
            claim(data, level, regionX, regionZ, Faction.HUMANITY, 20.0F, 20.0F, BaseTier.BASE_TIER_0, winningDefenderPfId);
            ActiveCampaignMissionManager.endCampaignWithScenario(level, regionX, regionZ, winSectors, dominoThreshold, true);
            if (level != null) {
                SubregionPatrolManager.onRegionCaptured(level, regionX, regionZ);
                RequestRegionMapPayload.notifyActiveMapTerminals(level);
            }
            data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.wilderness_repelled", regionX, regionZ, defNameComp));
            RegionData.broadcastTitle(level, Component.translatable("title.warfront.wilderness_secured"), Component.translatable("subtitle.warfront.wilderness_secured", regionX, regionZ, defNameComp));
            Warfront.LOGGER.info("Wilderness incursion repelled: Region ({}, {}) claimed by {}.", regionX, regionZ, defNameComp.getString());
        } else {
            revertRegionSubRegionsToOwner(data, regionX, regionZ);
            ActiveCampaignMissionManager.endCampaignWithScenario(level, regionX, regionZ, winSectors, dominoThreshold, true);
            if (level != null) {
                SubregionPatrolManager.onRegionCaptured(level, regionX, regionZ);
                RequestRegionMapPayload.notifyActiveMapTerminals(level);
            }
            data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.defense_successful", regionX, regionZ, defNameComp));
            RegionData.broadcastTitle(level, Component.translatable("title.warfront.defense_successful"), Component.translatable("subtitle.warfront.defense_successful", regionX, regionZ, defNameComp));
            Warfront.LOGGER.info("Defense successful: Region ({}, {}), frontline cleared by {}.", regionX, regionZ, defNameComp.getString());
        }
        data.setDirty();
    }

    static void concludeDefenseDefeat(RegionData data, ServerLevel level, int regionX, int regionZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        SiegeCampaign siege = data.activeSiegeMap().get(regionKey);
        if (siege == null || siege.isFieldBattle() || siege.attacker() == Faction.HUMANITY) {
            return;
        }

        Faction attacker = siege.attacker();
        Region targetRegion = data.regionAt(regionX, regionZ);
        UUID defPfId = siege.defenderPlayerFactionId() != null ? siege.defenderPlayerFactionId() : targetRegion.playerFactionId();
        Component defenderComp = targetRegion.owner().displayName();
        if (level != null && defPfId != null) {
            PlayerFaction pf = PlayerFactionData.get(level).getFactionById(defPfId);
            if (pf != null) {
                defenderComp = Component.literal(pf.getName());
            }
        }

        int dominoThreshold = RegionBalanceCalculator.calculateDominoThreshold(data, regionX, regionZ);
        BaseTier baseTier = data.determineBaseTierForConqueredRegion(level, regionX, regionZ, attacker);
        // claim() reads attackerClusterId from activeSiegeMap before setRegion() clears the siege and active missions
        claim(data, level, regionX, regionZ, attacker, 0.0F, 0.0F, baseTier, null);
        data.activeSiegeMap().remove(regionKey);
        ActiveCampaignMissionManager.endCampaignWithScenario(level, regionX, regionZ, 0, dominoThreshold, false);
        data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.defense_collapsed",
                regionX, regionZ, defenderComp, attacker.displayName()));
        Warfront.LOGGER.info("Defense collapsed (loss quota exceeded): Region ({}, {}) [{}] conquered by {}.",
                regionX, regionZ, defenderComp.getString(), attacker.commandName());
        if (level != null) {
            RequestRegionMapPayload.notifyActiveMapTerminals(level);
        }
        data.setDirty();
    }

    static boolean canCollapseRegion(RegionData data, int regionX, int regionZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        SiegeCampaign siege = data.activeSiegeMap().get(regionKey);
        if (siege == null || siege.attacker() != Faction.HUMANITY || siege.isFieldBattle()) {
            return false;
        }
        Region targetRegion = data.regionAt(regionX, regionZ);
        if (!targetRegion.owner().isAI()) {
            return false;
        }
        ClusterArmy army = data.getArmyAt(regionX, regionZ);
        if (army != null && army.faction() == targetRegion.owner() && targetRegion.baseTier() == BaseTier.BASE_TIER_0) {
            return false;
        }
        int dominoThreshold = RegionBalanceCalculator.calculateDominoThreshold(data, regionX, regionZ);
        int heldSectors = 0;
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                if (data.subRegionAt(regionX, regionZ, sx, sz).owner() == Faction.HUMANITY) {
                    heldSectors++;
                }
            }
        }
        return heldSectors >= dominoThreshold && RegionTopologyService.areAllMandatoryBaseMissionsCompleted(data, regionX, regionZ, Faction.HUMANITY);
    }

    static void collapseRegionForHumanity(RegionData data, ServerLevel level, int regionX, int regionZ, UUID winningPfId, boolean viaTimeout) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        Region targetRegion = data.regionAt(regionX, regionZ);
        BaseTier prevBaseType = targetRegion.baseTier();
        int dominoThreshold = RegionBalanceCalculator.calculateDominoThreshold(data, regionX, regionZ);
        int heldSectors = Math.max(dominoThreshold, Integer.bitCount(RegionTopologyService.computeSecuredMask(data, regionX, regionZ, winningPfId)));

        data.activeSiegeMap().remove(regionKey);
        setRegion(data, level, regionX, regionZ, Faction.HUMANITY, 20.0F, 20.0F, BaseTier.BASE_TIER_0, 0L, winningPfId);
        ActiveCampaignMissionManager.endCampaignWithScenario(level, regionX, regionZ, heldSectors, dominoThreshold, true);

        if (level != null) {
            BaseGarrisonManager.cleanupGarrisonOnConquest(level, regionX, regionZ);
        }

        Component attNameComp = Faction.HUMANITY.displayName();
        if (level != null && winningPfId != null) {
            PlayerFaction pf = PlayerFactionData.get(level).getFactionById(winningPfId);
            if (pf != null) {
                attNameComp = Component.literal(pf.getName());
            }
        }

        if (prevBaseType == BaseTier.BASE_TIER_3) {
            data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.intel_base_tier_3_breached", regionX, regionZ, attNameComp));
        } else if (prevBaseType == BaseTier.BASE_TIER_2) {
            data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.intel_base_tier_2_neutralized", regionX, regionZ, attNameComp));
        } else if (prevBaseType == BaseTier.BASE_TIER_1) {
            data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.intel_base_tier_1_demolished", regionX, regionZ, attNameComp));
        }

        if (viaTimeout) {
            data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.campaign_victory_timeout", regionX, regionZ, attNameComp));
            Warfront.LOGGER.info("Campaign expired with victory: Region ({}, {}) captured by {}.", regionX, regionZ, attNameComp.getString());
        } else {
            data.addLog(level, regionX, regionZ, Component.translatable("log.warfront.region_collapsed", regionX, regionZ, attNameComp));
            Warfront.LOGGER.info("Region collapsed manually: Region ({}, {}) captured by {}.", regionX, regionZ, attNameComp.getString());
        }

        RegionData.broadcastTitle(level, Component.translatable("title.warfront.attack_successful"), Component.translatable("subtitle.warfront.attack_successful", regionX, regionZ, attNameComp));
        if (level != null) {
            RequestRegionMapPayload.notifyActiveMapTerminals(level);
        }
        data.setDirty();
    }

    static void setOwner(RegionData data, ServerLevel level, int regionX, int regionZ, Faction faction) {
        ServerLevel effectiveLevel = (level != null) ? level : data.boundLevel();
        long clusterId = 0L;
        if (faction.isAI()) {
            clusterId = RegionTopologyService.findAdjacentClusterId(data, regionX, regionZ, faction);
            if (clusterId == 0L) {
                clusterId = RegionData.encodeClusterId(regionX, regionZ);
            }
        }
        float stability = 20.0F;
        float resistance = 20.0F;
        if (faction != Faction.HUMANITY) {
            RegionalStrengthCalculator.RegionalStrength strength =
                    RegionalStrengthCalculator.calculateInitialStrength(effectiveLevel, regionX, regionZ, faction, BaseTier.BASE_TIER_0, clusterId, data.rawWorldSeedField());
            stability = strength.stability();
            resistance = strength.resistance();
        }
        setRegion(data, effectiveLevel, regionX, regionZ, faction, stability, resistance, BaseTier.BASE_TIER_0, clusterId, (UUID) null);
    }

    static void claim(RegionData data, ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseTier baseTier, UUID playerFactionId) {
        long clusterId = 0L;
        long regionId = ChunkPos.asLong(regionX, regionZ);
        SiegeCampaign campaign = data.activeSiegeMap().get(regionId);
        if (campaign != null && campaign.attackerClusterId() != 0L) {
            clusterId = campaign.attackerClusterId();
        } else if (faction.isAI()) {
            clusterId = RegionTopologyService.findAdjacentClusterId(data, regionX, regionZ, faction);
            if (clusterId == 0L) {
                clusterId = RegionData.encodeClusterId(regionX, regionZ);
            }
        }
        if (stability <= 0.0F && resistance <= 0.0F) {
            RegionalStrengthCalculator.RegionalStrength strength =
                    RegionalStrengthCalculator.calculateInitialStrength(level != null ? level : data.boundLevel(), regionX, regionZ, faction, baseTier, clusterId, data.rawWorldSeedField());
            stability = strength.stability();
            resistance = strength.resistance();
        }
        setRegion(data, level, regionX, regionZ, faction, stability, resistance, baseTier, clusterId, playerFactionId);
    }

    static void setRegion(RegionData data, ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseTier baseTier, long clusterId, BlockPos baseAnchor, UUID playerFactionId) {
        long regionId = ChunkPos.asLong(regionX, regionZ);
        RegionData.failedHqUpgradeAnchors().remove(regionId);
        ServerLevel effectiveLevel = (level != null) ? level : data.boundLevel();
        SiegeCampaign existingSiege = data.activeSiegeMap().remove(regionId);
        if (existingSiege != null && effectiveLevel != null) {
            setRegionSiege(data, regionX, regionZ, false);
            ActiveCampaignMissionManager.clearCampaign(effectiveLevel, regionX, regionZ);
            if (existingSiege.isFieldBattle()) {
                FieldBattleManager.clearHudForFieldBattle(effectiveLevel, regionX, regionZ, existingSiege.attackerPlayerFactionId(), existingSiege.defenderPlayerFactionId());
            }
        }

        long finalClusterId = (faction == Faction.HUMANITY) ? 0L : clusterId;
        RegionState existing = data.regionMap().get(regionId);
        Faction oldFaction = (existing != null)
                ? existing.owner()
                : (effectiveLevel != null
                        ? ProceduralRegionGenerator.getInstance().generateRawRegionState(
                                effectiveLevel, data.rawWorldSeedField(), regionX, regionZ).owner()
                        : Faction.UNCLAIMED);
        if (faction == Faction.HUMANITY && oldFaction != null && oldFaction.isAI()) {
            data.addFactionRetaliation(oldFaction, regionX, regionZ, 6);
            if (effectiveLevel != null) {
                data.setPostCaptureGraceUntil(regionX, regionZ,
                        effectiveLevel.getGameTime() + RegionData.POST_CAPTURE_GRACE_TICKS);
            }
        } else if (faction != Faction.HUMANITY) {
            data.clearPostCaptureGrace(regionX, regionZ);
            if (faction != null && faction.isAI()) {
                data.clearFactionRetaliation(faction, regionX, regionZ);
            }
        }
        UUID oldPlayerFactionId = (existing != null) ? existing.playerFactionId() : null;
        boolean basePlaced = (existing != null && existing.baseTier() == baseTier) && existing.basePlaced();
        float finalStability = (faction == Faction.HUMANITY) ? 20.0F : Math.clamp(stability, 0.0F, 100.0F);
        float finalResistance = (faction == Faction.HUMANITY) ? 20.0F : Math.clamp(resistance, 0.0F, 100.0F);
        data.regionMap().put(regionId, new RegionState(
                faction,
                finalStability,
                finalResistance,
                baseTier,
                finalClusterId,
                baseAnchor,
                basePlaced,
                playerFactionId));
        ProceduralRegionGenerator.getInstance().invalidateFullStateCacheAround(regionX, regionZ);
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                data.subRegionMap().put(RegionData.subRegionKey(regionX, regionZ, sx, sz),
                        new SubRegionState(faction, finalStability, false, finalClusterId, playerFactionId));
            }
        }

        ClusterArmy linkedArmy = data.getArmyByHq(regionId);
        if (linkedArmy != null && (faction != linkedArmy.faction() || baseTier != BaseTier.BASE_TIER_2)) {
            if (!linkedArmy.hqDestroyed()) {
                ClusterArmy decapitated = linkedArmy.withHqDestroyed(true);
                data.putClusterArmy(decapitated);
                ProceduralRegionGenerator.getInstance().invalidateFullStateCacheAround(decapitated.currentRegionX(), decapitated.currentRegionZ());
            }
        }
        ClusterArmy stationedArmy = data.getArmyAt(regionX, regionZ);
        if (stationedArmy != null) {
            if (faction != stationedArmy.faction()) {
                data.removeClusterArmy(stationedArmy.parentHqKey());
            } else if (baseTier != BaseTier.BASE_TIER_0 && effectiveLevel != null) {
                ClusterArmyManager.tickClusterArmies(effectiveLevel, data, new Random());
            }
        }

        refreshCardinalNeighborCohesion(data, effectiveLevel, regionX, regionZ);
        if (faction != null && faction.isAI()) {
            evaluateAndUpgradeSurroundingBaseTier1s(data, effectiveLevel, regionX, regionZ, faction);
        }

        if (effectiveLevel != null) {
            PlayerConstructionTracker.getInstance().onRegionOwnershipChanged(
                    effectiveLevel, regionX, regionZ, oldFaction, oldPlayerFactionId, faction, playerFactionId);
        }

        if (faction == Faction.HUMANITY && effectiveLevel != null) {
            checkAndExecuteGambit(data, effectiveLevel, regionX, regionZ);
            SubregionPatrolManager.onRegionCaptured(effectiveLevel, regionX, regionZ);

            if (existing != null && existing.baseAnchor() != null) {
                Region regView = new Region(regionX, regionZ, existing.owner(), existing.stability(), existing.resistance(), existing.baseTier(), existing.clusterId(), existing.baseAnchor(), existing.basePlaced(), existing.playerFactionId());
                PersistentBaseProtectionManager.decayBaseRemainsIfPresent(effectiveLevel, regionX, regionZ, regView, existing.baseAnchor(), data);
            }
        }

        if (effectiveLevel != null) {
            reevaluateAllActiveSiegeVectors(data, effectiveLevel);
            RequestRegionMapPayload.notifyActiveMapTerminals(effectiveLevel);
        }

        data.setDirty();
    }

    static void setRegion(RegionData data, ServerLevel level, int regionX, int regionZ, Faction faction, float stability, float resistance, BaseTier baseTier, long clusterId, UUID playerFactionId) {
        BlockPos anchor = null;
        if (baseTier != BaseTier.BASE_TIER_0) {
            Region existing = data.regionAt(regionX, regionZ);
            if (existing != null && existing.baseAnchor() != null && existing.baseTier() == baseTier) {
                anchor = existing.baseAnchor();
            } else {
                long seed = (level != null) ? level.getSeed() : (data.boundLevel() != null ? data.boundLevel().getSeed() : data.rawWorldSeedField());
                ServerLevel targetLevel = (level != null) ? level : data.boundLevel();
                anchor = ProceduralRegionGenerator.getInstance().findPhysicalBaseAnchor(targetLevel, seed, regionX, regionZ, baseTier).orElse(null);
            }
        }
        setRegion(data, level, regionX, regionZ, faction, stability, resistance, baseTier, clusterId, anchor, playerFactionId);
    }

    static int forceApplyEnemyCluster(RegionData data, ServerLevel level, int centerRX, int centerRZ, Faction faction, Map<ChunkPos, BaseTier> layout) {
        ServerLevel effectiveLevel = (level != null) ? level : data.boundLevel();
        if (effectiveLevel == null || faction == null || !faction.isAI() || layout == null || layout.isEmpty()) {
            return 0;
        }

        long seed = effectiveLevel.getSeed();
        long clusterId = RegionData.encodeClusterId(centerRX, centerRZ);

        for (Map.Entry<ChunkPos, BaseTier> entry : layout.entrySet()) {
            int rx = entry.getKey().x;
            int rz = entry.getKey().z;
            BaseTier baseTier = entry.getValue();
            long regionId = ChunkPos.asLong(rx, rz);

            RegionState existing = data.regionMap().get(regionId);
            if (existing != null) {
                BaseGarrisonManager.cleanupGarrisonOnConquest(effectiveLevel, rx, rz);
                if (existing.basePlaced() && existing.baseTier() == BaseTier.BASE_TIER_1 && existing.baseAnchor() != null) {
                    PersistentBaseProtectionManager.instantDemolishBaseTier1ForUpgrade(
                            effectiveLevel, rx, rz, existing.owner(), existing.baseAnchor());
                } else {
                    PersistentBaseProtectionManager.invalidateBaseCache(rx, rz);
                }
            } else {
                PersistentBaseProtectionManager.invalidateBaseCache(rx, rz);
            }

            data.initializedHqArmyKeySet().remove(regionId);
            data.removeClusterArmy(regionId);

            BlockPos anchor = null;
            if (baseTier != BaseTier.BASE_TIER_0) {
                anchor = ProceduralRegionGenerator.getInstance()
                        .findPhysicalBaseAnchor(effectiveLevel, seed, rx, rz, baseTier)
                        .orElseGet(() -> resolveForcedFallbackAnchor(effectiveLevel, rx, rz, baseTier));
            }

            setRegion(data, effectiveLevel, rx, rz, faction, 20.0F, 20.0F, baseTier, clusterId, anchor, null);
            data.setBasePlaced(rx, rz, false, anchor);
        }

        for (Map.Entry<ChunkPos, BaseTier> entry : layout.entrySet()) {
            int rx = entry.getKey().x;
            int rz = entry.getKey().z;
            long regionId = ChunkPos.asLong(rx, rz);
            RegionState current = data.regionMap().get(regionId);
            if (current == null || current.owner() != faction) {
                continue;
            }

            RegionalStrengthCalculator.RegionalStrength recalculated =
                    RegionalStrengthCalculator.calculateInitialStrength(
                            effectiveLevel, rx, rz, faction, current.baseTier(), current.clusterId(), seed);
            float stab = Math.clamp(recalculated.stability(), 0.0F, 100.0F);
            float res = Math.clamp(recalculated.resistance(), 0.0F, 100.0F);

            RegionState updated = new RegionState(
                    current.owner(), stab, res, current.baseTier(), current.clusterId(),
                    current.baseAnchor(), current.basePlaced(), current.playerFactionId());
            data.regionMap().put(regionId, updated);
            for (int sx = 0; sx <= 1; sx++) {
                for (int sz = 0; sz <= 1; sz++) {
                    data.subRegionMap().put(RegionData.subRegionKey(rx, rz, sx, sz),
                            new SubRegionState(faction, stab, false, current.clusterId(), null));
                }
            }
            ProceduralRegionGenerator.getInstance().invalidateFullStateCacheAround(rx, rz);
        }

        for (Map.Entry<ChunkPos, BaseTier> entry : layout.entrySet()) {
            int rx = entry.getKey().x;
            int rz = entry.getKey().z;
            long regionId = ChunkPos.asLong(rx, rz);
            RegionState current = data.regionMap().get(regionId);
            if (current != null && current.owner() == faction && current.baseTier() == BaseTier.BASE_TIER_2) {
                ClusterArmyManager.ensureBaseTier2ArmyInitialized(effectiveLevel, data, rx, rz, current);
            }
        }

        RequestRegionMapPayload.notifyActiveMapTerminals(effectiveLevel);
        data.setDirty();
        return layout.size();
    }

    private static BlockPos resolveForcedFallbackAnchor(ServerLevel level, int rx, int rz, BaseTier baseTier) {
        int startX = rx * RegionData.REGION_SIZE_BLOCKS;
        int startZ = rz * RegionData.REGION_SIZE_BLOCKS;
        int ox;
        int oz;
        switch (baseTier) {
            case BASE_TIER_1 -> {
                ox = 32;
                oz = 32;
            }
            case BASE_TIER_2 -> {
                ox = 96;
                oz = 64;
            }
            default -> {
                ox = 64;
                oz = 64;
            }
        }
        int x = startX + ox;
        int z = startZ + oz;
        int surfaceY = level.hasChunk(x >> 4, z >> 4)
                ? level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z)
                : ProceduralRegionGenerator.getSurfaceHeightAt(level, x, z);
        int clampedY = Math.clamp(surfaceY, level.getMinBuildHeight() + 10, level.getMaxBuildHeight() - 35);
        return new BlockPos(x, clampedY, z);
    }

    private static void refreshCardinalNeighborCohesion(RegionData data, ServerLevel level, int centerRX, int centerRZ) {
        ServerLevel effectiveLevel = (level != null) ? level : data.boundLevel();
        long seed = (effectiveLevel != null) ? effectiveLevel.getSeed() : data.rawWorldSeedField();
        int[][] cardinalOffsets = new int[][] { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };

        for (int[] offset : cardinalOffsets) {
            int nx = centerRX + offset[0];
            int nz = centerRZ + offset[1];
            long nKey = ChunkPos.asLong(nx, nz);
            RegionState nState = data.regionMap().get(nKey);
            if (nState == null || nState.owner() == null || !nState.owner().isAI()) {
                continue;
            }

            RegionalStrengthCalculator.RegionalStrength recalculated =
                    RegionalStrengthCalculator.calculateInitialStrength(
                            effectiveLevel, nx, nz, nState.owner(), nState.baseTier(), nState.clusterId(), seed);

            float newStab = Math.clamp(Math.max(nState.stability(), recalculated.stability()), 0.0F, 100.0F);
            float newRes = Math.clamp(Math.max(nState.resistance(), recalculated.resistance()), 0.0F, 100.0F);

            if (Math.abs(newStab - nState.stability()) > 0.001F || Math.abs(newRes - nState.resistance()) > 0.001F) {
                data.regionMap().put(nKey, new RegionState(
                        nState.owner(),
                        newStab,
                        newRes,
                        nState.baseTier(),
                        nState.clusterId(),
                        nState.baseAnchor(),
                        nState.basePlaced(),
                        nState.playerFactionId()));
                ProceduralRegionGenerator.getInstance().invalidateFullStateCacheAround(nx, nz);

                if (!data.activeSiegeMap().containsKey(nKey)) {
                    for (int sx = 0; sx <= 1; sx++) {
                        for (int sz = 0; sz <= 1; sz++) {
                            long subKey = RegionData.subRegionKey(nx, nz, sx, sz);
                            SubRegionState curSub = data.subRegionMap().get(subKey);
                            if (curSub != null && curSub.owner() == nState.owner() && !curSub.underSiege()) {
                                data.subRegionMap().put(subKey, new SubRegionState(
                                        curSub.owner(), newStab, false, curSub.clusterId(), curSub.playerFactionId()));
                            }
                        }
                    }
                }
            }
        }
    }

    private static void evaluateAndUpgradeSurroundingBaseTier1s(RegionData data, ServerLevel level, int centerRX, int centerRZ, Faction faction) {
        if (faction == null || !faction.isAI()) {
            return;
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                tryUpgradeBaseTier1ToTier2(data, level, centerRX + dx, centerRZ + dz);
            }
        }
    }

    static boolean tryUpgradeBaseTier1ToTier2(RegionData data, ServerLevel level, int ux, int uz) {
        ServerLevel effectiveLevel = (level != null) ? level : data.boundLevel();
        RegionState state = data.rawOrSavedRegionStateForBaseDet(effectiveLevel, ux, uz);
        if (state == null || state.owner() == null || !state.owner().isAI() || state.baseTier() != BaseTier.BASE_TIER_1) {
            return false;
        }

        long uKey = ChunkPos.asLong(ux, uz);
        if (RegionData.failedHqUpgradeAnchors().contains(uKey) || data.activeSiegeMap().containsKey(uKey)) {
            return false;
        }

        Faction owner = state.owner();

        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                int nx = ux + dx;
                int nz = uz + dz;
                if (data.activeSiegeMap().containsKey(ChunkPos.asLong(nx, nz))) {
                    return false;
                }
                RegionState neighbor = data.rawOrSavedRegionStateForBaseDet(effectiveLevel, nx, nz);
                if (neighbor == null || neighbor.owner() != owner) {
                    return false;
                }
            }
        }

        if (state.basePlaced() && effectiveLevel != null) {
            for (ServerPlayer player : effectiveLevel.players()) {
                int prx = Math.floorDiv(player.getBlockX(), RegionData.REGION_SIZE_BLOCKS);
                int prz = Math.floorDiv(player.getBlockZ(), RegionData.REGION_SIZE_BLOCKS);
                if (prx == ux && prz == uz) {
                    return false;
                }
            }
        }

        long seed = (effectiveLevel != null) ? effectiveLevel.getSeed() : data.rawWorldSeedField();
        Optional<BlockPos> hqAnchorOpt = ProceduralRegionGenerator.getInstance()
                .findPhysicalBaseAnchor(effectiveLevel, seed, ux, uz, BaseTier.BASE_TIER_2);
        if (hqAnchorOpt.isEmpty()) {
            RegionData.failedHqUpgradeAnchors().add(uKey);
            return false;
        }
        BlockPos hqAnchor = hqAnchorOpt.get();

        if (state.basePlaced() && effectiveLevel != null) {
            PersistentBaseProtectionManager.instantDemolishBaseTier1ForUpgrade(
                    effectiveLevel, ux, uz, owner, state.baseAnchor());
        } else {
            PersistentBaseProtectionManager.invalidateBaseCache(ux, uz);
        }

        long clusterId = state.clusterId();
        if (clusterId == 0L) {
            clusterId = RegionTopologyService.findAdjacentClusterId(data, ux, uz, owner);
            if (clusterId == 0L) {
                clusterId = RegionData.encodeClusterId(ux, uz);
            }
        }

        RegionalStrengthCalculator.RegionalStrength hqStrength =
                RegionalStrengthCalculator.calculateInitialStrength(
                        effectiveLevel, ux, uz, owner, BaseTier.BASE_TIER_2, clusterId, seed);

        float finalStab = Math.clamp(Math.max(state.stability(), hqStrength.stability()), 0.0F, 100.0F);
        float finalRes = Math.clamp(Math.max(state.resistance(), hqStrength.resistance()), 0.0F, 100.0F);

        RegionState newHqState = new RegionState(
                owner,
                finalStab,
                finalRes,
                BaseTier.BASE_TIER_2,
                clusterId,
                hqAnchor,
                false,
                null,
                state.basePlaced());
        data.regionMap().put(uKey, newHqState);
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                data.subRegionMap().put(RegionData.subRegionKey(ux, uz, sx, sz), new SubRegionState(owner, finalStab, false, clusterId, null));
            }
        }
        data.initializedHqArmyKeySet().remove(uKey);
        ClusterArmyManager.ensureBaseTier2ArmyInitialized(effectiveLevel, data, ux, uz, newHqState);

        ProceduralRegionGenerator.getInstance().invalidateFullStateCacheAround(ux, uz);
        data.setDirty();

        data.addLog(effectiveLevel, ux, uz, Component.translatable("log.warfront.intel_base_tier_1_fortified", ux, uz));
        Warfront.LOGGER.info("[Warfront] Upgraded fully surrounded {} Outpost at Region ({}, {}) to HEADQUARTERS (anchor: {}, Res: {}, Stab: {}).",
                owner.displayName().getString(), ux, uz, hqAnchor, finalRes, finalStab);
        return true;
    }

    static void unclaim(RegionData data, ServerLevel level, int regionX, int regionZ) {
        long regionId = ChunkPos.asLong(regionX, regionZ);
        RegionData.failedHqUpgradeAnchors().remove(regionId);
        data.activeSiegeMap().remove(regionId);
        data.regionMap().put(regionId, new RegionState(Faction.UNCLAIMED, 0.0F, 0.0F, BaseTier.BASE_TIER_0, 0L, null, false, null));
        ProceduralRegionGenerator.getInstance().invalidateFullStateCacheAround(regionX, regionZ);
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                data.subRegionMap().put(RegionData.subRegionKey(regionX, regionZ, sx, sz),
                        new SubRegionState(Faction.UNCLAIMED, 0.0F, false, 0L, null));
            }
        }
        if (level != null) {
            reevaluateAllActiveSiegeVectors(data, level);
        }
        data.setDirty();
    }

    static void revertRegionSubRegionsToOwner(RegionData data, int regionX, int regionZ) {
        Region region = data.regionAt(regionX, regionZ);
        long clusterId = (region.owner() == Faction.HUMANITY) ? 0L : region.clusterId();
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                data.subRegionMap().put(RegionData.subRegionKey(regionX, regionZ, sx, sz),
                        new SubRegionState(region.owner(), region.stability(), false, clusterId, region.playerFactionId()));
            }
        }
        data.setDirty();
    }

    static void cancelReinforcement(RegionData data, int regionX, int regionZ) {
        long key = ChunkPos.asLong(regionX, regionZ);
        if (data.activeReinforcementMap().remove(key) != null) {
            data.setDirty();
        }
    }

    static void checkAndExecuteGambit(RegionData data, ServerLevel level, int claimedRegionX, int claimedRegionZ) {
        List<Long> resolvedTargetIds = new ArrayList<>();

        for (Map.Entry<Long, SiegeCampaign> entry : data.activeSiegeMap().entrySet()) {
            SiegeCampaign campaign = entry.getValue();
            if (campaign.attacker() != Faction.HUMANITY) {
                for (SourcePos src : campaign.sources()) {
                    if (src.x() == claimedRegionX && src.z() == claimedRegionZ) {
                        resolvedTargetIds.add(entry.getKey());
                        break;
                    }
                }
            }
        }

        if (!resolvedTargetIds.isEmpty()) {
            for (long targetId : resolvedTargetIds) {
                SiegeCampaign campaign = data.activeSiegeMap().get(targetId);
                if (campaign != null) {
                    int targetX = campaign.targetRegionX();
                    int targetZ = campaign.targetRegionZ();

                    setRegionSiege(data, targetX, targetZ, false);
                    revertRegionSubRegionsToOwner(data, targetX, targetZ);
                    ActiveCampaignMissionManager.clearCampaign(level, targetX, targetZ);
                    if (level != null) {
                        SubregionPatrolManager.onRegionCaptured(level, targetX, targetZ);
                    }

                    data.addLog(level, claimedRegionX, claimedRegionZ, targetX, targetZ,
                            Component.translatable("log.warfront.staging_captured",
                                    claimedRegionX, claimedRegionZ, targetX, targetZ));

                    Warfront.LOGGER.info("Staging region captured: Region ({}, {}). Siege defense cleared for Region ({}, {}).",
                            claimedRegionX, claimedRegionZ, targetX, targetZ);
                }
            }
            RequestRegionMapPayload.notifyActiveMapTerminals(level);
        }
    }

    static void reevaluateAllActiveSiegeVectors(RegionData data, ServerLevel level) {
        if (level == null || data.activeSiegeMap().isEmpty()) {
            return;
        }

        List<Long> siegesToCancel = new ArrayList<>();
        Map<Long, SiegeCampaign> updatedSieges = new HashMap<>();

        for (Map.Entry<Long, SiegeCampaign> entry : data.activeSiegeMap().entrySet()) {
            SiegeCampaign campaign = entry.getValue();
            int trx = campaign.targetRegionX();
            int trz = campaign.targetRegionZ();

            if (campaign.attacker() == Faction.HUMANITY) {
                UUID attackerPfId = campaign.attackerPlayerFactionId();

                List<SourcePos> currentValidSources = new ArrayList<>();
                int[][] offsets = { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
                for (int[] off : offsets) {
                    int nx = trx + off[0];
                    int nz = trz + off[1];
                    Region neighbor = data.regionAt(nx, nz);
                    boolean validEdge = (attackerPfId == null)
                            ? (neighbor.owner() == Faction.HUMANITY)
                            : RegionTopologyService.hasFriendlyBorderEdge(data, trx, trz, nx, nz, attackerPfId);
                    if (validEdge) {
                        currentValidSources.add(new SourcePos(nx, nz));
                    }
                }

                if (currentValidSources.isEmpty()) {
                    siegesToCancel.add(entry.getKey());
                } else {
                    boolean changed = currentValidSources.size() != campaign.sources().size();
                    if (!changed) {
                        for (SourcePos s : currentValidSources) {
                            if (!campaign.sources().contains(s)) {
                                changed = true;
                                break;
                            }
                        }
                    }
                    if (changed) {
                        updatedSieges.put(entry.getKey(), campaign.withSources(currentValidSources));
                    }
                }
            } else {
                List<SourcePos> currentValidSources = new ArrayList<>();
                for (SourcePos s : campaign.sources()) {
                    Region srcReg = data.regionAt(s.x(), s.z());
                    if (srcReg.owner() == campaign.attacker()) {
                        currentValidSources.add(s);
                    }
                }
                if (currentValidSources.isEmpty()) {
                    siegesToCancel.add(entry.getKey());
                } else if (currentValidSources.size() != campaign.sources().size()) {
                    updatedSieges.put(entry.getKey(), campaign.withSources(currentValidSources));
                }
            }
        }

        boolean anyChanges = false;
        for (long key : siegesToCancel) {
            SiegeCampaign campaign = data.activeSiegeMap().remove(key);
            if (campaign != null) {
                int trx = campaign.targetRegionX();
                int trz = campaign.targetRegionZ();
                setRegionSiege(data, trx, trz, false);
                ActiveCampaignMissionManager.clearCampaign(level, trx, trz);
                revertRegionSubRegionsToOwner(data, trx, trz);
                SubregionPatrolManager.onRegionCaptured(level, trx, trz);
                if (campaign.isFieldBattle()) {
                    FieldBattleManager.clearHudForFieldBattle(level, trx, trz, campaign.attackerPlayerFactionId(), campaign.defenderPlayerFactionId());
                }
                data.addLog(level, trx, trz, Component.translatable("log.warfront.attack_collapsed_staging", trx, trz));
                anyChanges = true;
            }
        }

        for (Map.Entry<Long, SiegeCampaign> update : updatedSieges.entrySet()) {
            data.activeSiegeMap().put(update.getKey(), update.getValue());
            anyChanges = true;
        }

        for (Map.Entry<Long, SiegeCampaign> update : updatedSieges.entrySet()) {
            SiegeCampaign updated = update.getValue();
            if (!updated.isFieldBattle() && updated.attacker() != Faction.HUMANITY
                    && RegionTopologyService.isDefenseWon(data, updated.targetRegionX(), updated.targetRegionZ())) {
                concludeDefenseVictory(data, level, updated.targetRegionX(), updated.targetRegionZ());
            }
        }

        if (anyChanges) {
            data.setDirty();
            RequestRegionMapPayload.notifyActiveMapTerminals(level);
        }
    }
}
