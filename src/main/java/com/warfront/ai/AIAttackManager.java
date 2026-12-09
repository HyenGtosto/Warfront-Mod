package com.warfront.ai;

import com.warfront.Warfront;
import com.warfront.ai.strategy.AttackContext;
import com.warfront.ai.strategy.HQPos;
import com.warfront.region.BaseTier;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.WarfrontDifficultyHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

public final class AIAttackManager {
    private static final Random RANDOM = new Random();
    private static final int PLAYER_SQUARE_RADIUS_REGIONS = 12; // 24x24 region grid (radius 12)
    private static long lastEvaluationTick = 0L;
    private static long lastArmyMovementTick = 0L;
    public enum TurboScope {
        COOLDOWN("cooldown"),
        TIMER("timer"),
        BOTH("both");

        private final String commandName;

        TurboScope(String commandName) {
            this.commandName = commandName;
        }

        public String commandName() {
            return commandName;
        }

        public static Optional<TurboScope> byCommandName(String name) {
            if (name == null) return Optional.empty();
            for (TurboScope scope : values()) {
                if (scope.commandName.equalsIgnoreCase(name)) {
                    return Optional.of(scope);
                }
            }
            return Optional.empty();
        }
    }

    private static volatile boolean turboCooldown = false;
    private static volatile boolean turboAttackTimer = false;

    public static final long AI_ATTACK_INTERVAL_TICKS = 6000L; // 5 minutes (300 seconds)
    public static final double AI_EXPANSION_CHANCE = 0.60D;
    public static final int AI_MAX_SIMULTANEOUS_SIEGES = 6;

    public static final long ARMY_MOVEMENT_INTERVAL_TICKS = 12000L; // 10 minutes between moving
    public static final long ARMY_MOVEMENT_TURBO_TICKS = 400L;      // 20 seconds in turbo mode

    private AIAttackManager() {
    }

    public static boolean isTurboMode() {
        return turboCooldown || turboAttackTimer;
    }

    public static boolean isTurboCooldown() {
        return turboCooldown;
    }

    public static boolean isTurboAttackTimer() {
        return turboAttackTimer;
    }

    public static void resetSessionState() {
        lastEvaluationTick = 0L;
        lastArmyMovementTick = 0L;
        turboCooldown = false;
        turboAttackTimer = false;
    }

    public static void setTurboMode(ServerLevel level, boolean enabled) {
        setTurboMode(level, enabled, TurboScope.BOTH);
    }

    public static void setTurboMode(ServerLevel level, boolean enabled, TurboScope scope) {
        TurboScope effectiveScope = (scope != null) ? scope : TurboScope.BOTH;
        boolean applyCooldown = effectiveScope == TurboScope.COOLDOWN || effectiveScope == TurboScope.BOTH;
        boolean applyTimer = effectiveScope == TurboScope.TIMER || effectiveScope == TurboScope.BOTH;

        if (applyCooldown) {
            turboCooldown = enabled;
        }
        if (applyTimer) {
            turboAttackTimer = enabled;
        }
        if (enabled && level != null) {
            ServerLevel overworld = level.getServer() != null ? level.getServer().overworld() : level;
            if (overworld != null) {
                long gameTime = overworld.getGameTime();
                RegionData regions = RegionData.get(overworld);

                if (applyTimer) {
                    boolean modified = false;

                    for (Map.Entry<Long, RegionData.SiegeCampaign> entry : new ArrayList<>(regions.getActiveSieges().entrySet())) {
                        RegionData.SiegeCampaign sc = entry.getValue();
                        if (sc != null && sc.attacker() != Faction.HUMANITY) {
                            long elapsed = Math.max(0L, gameTime - sc.startTick());
                            long maxDuration = elapsed + 120L; // 6 seconds remaining
                            if (sc.durationTicks() > maxDuration) {
                                regions.getActiveSieges().put(entry.getKey(), sc.withDurationTicks(maxDuration));
                                modified = true;
                            }
                        }
                    }

                    for (Map.Entry<Long, RegionData.ReinforcementState> entry : new ArrayList<>(regions.getActiveReinforcements().entrySet())) {
                        RegionData.ReinforcementState rs = entry.getValue();
                        if (rs != null) {
                            long elapsed = Math.max(0L, gameTime - rs.startTick());
                            long maxDuration = elapsed + 300L; // 15 seconds remaining
                            if (rs.durationTicks() > maxDuration) {
                                regions.getActiveReinforcements().put(entry.getKey(),
                                        new RegionData.ReinforcementState(rs.regionX(), rs.regionZ(), rs.owner(),
                                                rs.originalStability(), rs.originalResistance(), rs.startTick(), maxDuration, rs.salt()));
                                modified = true;
                            }
                        }
                    }

                    if (modified) {
                        regions.setDirty();
                        com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(overworld);
                    }
                }

                if (applyCooldown) {
                    // Immediately trigger AI attacks to populate up to 6 sieges without waiting 20s
                    lastEvaluationTick = gameTime;
                    evaluateAIFactionAttacks(overworld);
                }
            }
        }
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        ServerLevel level = event.getServer().overworld();
        if (level == null) {
            return;
        }

        long gameTime = level.getGameTime();
        RegionData regions = RegionData.get(level);

        // 1. Check active siege resolution timeouts (evaluated every second / 20 ticks)
        if (gameTime % 20L == 0L) {
            checkSiegeTimeouts(level, gameTime);
        }

        // 2. Evaluate Field Army maneuver cycles (scaled by Warfront difficulty)
        long armyInterval = turboCooldown
                ? ARMY_MOVEMENT_TURBO_TICKS
                : WarfrontDifficultyHelper.getArmyMovementIntervalTicks(regions, ARMY_MOVEMENT_INTERVAL_TICKS);
        if (gameTime - lastArmyMovementTick >= armyInterval) {
            lastArmyMovementTick = gameTime;
            boolean armiesMoved = com.warfront.region.army.ClusterArmyManager.tickClusterArmies(level, regions, RANDOM);
            if (armiesMoved) {
                com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);
            }
        }

        // 3. Evaluate AI expansion cycles (scaled by Warfront difficulty)
        long intervalTicks = turboCooldown
                ? 400L
                : WarfrontDifficultyHelper.getAiAttackIntervalTicks(regions, AI_ATTACK_INTERVAL_TICKS);
        if (gameTime - lastEvaluationTick < intervalTicks) {
            return;
        }
        lastEvaluationTick = gameTime;

        evaluateAIFactionAttacks(level);
    }

    private static void checkSiegeTimeouts(ServerLevel level, long gameTime) {
        RegionData regions = RegionData.get(level);
        if (regions.getActiveSieges().isEmpty()) {
            return;
        }
        boolean mapStateChanged = false;

        Iterator<RegionData.SiegeCampaign> iterator = new ArrayList<>(regions.getActiveSieges().values()).iterator();
        while (iterator.hasNext()) {
            RegionData.SiegeCampaign campaign = iterator.next();
            if (campaign.isFieldBattle()) {
                continue;
            }
            try {
                if (gameTime - campaign.startTick() >= campaign.durationTicks()) {
                    int trx = campaign.targetRegionX();
                    int trz = campaign.targetRegionZ();
                    Faction attacker = campaign.attacker();

                    if (attacker != Faction.HUMANITY) {
                        int dominoThreshold = regions.calculateDominoThreshold(trx, trz);
                        RegionData.Region targetReg = regions.regionAt(trx, trz);
                        Component defenderComp = targetReg.owner().displayName();
                        java.util.UUID defPfId = campaign.defenderPlayerFactionId();
                        if (defPfId == null) {
                            defPfId = targetReg.playerFactionId();
                        }
                        if (defPfId != null) {
                            com.warfront.faction.PlayerFaction pf = com.warfront.faction.PlayerFactionData.get(level).getFactionById(defPfId);
                            if (pf != null) defenderComp = Component.literal(pf.getName());
                        }

                        if (regions.isDefenseWon(trx, trz)) {
                            regions.concludeDefenseVictory(level, trx, trz);
                        } else {
                            // Defense failed -> Defending region falls to attacking AI faction!
                            BaseTier baseTier = regions.determineBaseTierForConqueredRegion(trx, trz, attacker);
                            regions.claim(level, trx, trz, attacker, 0.0F, 0.0F, baseTier);
                            com.warfront.mission.ActiveCampaignMissionManager.endCampaignWithScenario(level, trx, trz, 0, dominoThreshold, false);
                            regions.addLog(level, trx, trz,
                                    Component.translatable("log.warfront.siege_expired_conquered", trx, trz, defenderComp, attacker.displayName()));
                            Warfront.LOGGER.info("Siege expired: Region ({}, {}) [{}] conquered by {}.", trx, trz, defenderComp.getString(), attacker.commandName());
                        }
                    } else {
                        // Player campaign expired
                        java.util.UUID attackerPfId = campaign.attackerPlayerFactionId();
                        regions.setRegionSiege(trx, trz, false);
                        regions.getActiveSieges().remove(net.minecraft.world.level.ChunkPos.asLong(trx, trz));

                        int heldSectors = Integer.bitCount(regions.computeConqueredMask(trx, trz));
                        int dominoThreshold = regions.calculateDominoThreshold(trx, trz);
                        boolean allMandatoryCompleted = regions.areAllMandatoryBaseMissionsCompleted(trx, trz, Faction.HUMANITY);
                        RegionData.Region targetRegion = regions.regionAt(trx, trz);
                        Faction enemyFaction = targetRegion.owner();

                        if (heldSectors >= dominoThreshold && allMandatoryCompleted) {
                            // Full domino collapse threshold reached AND mandatory base missions completed -> Scenario 3 War Victory!
                            regions.collapseRegionForHumanity(level, trx, trz, attackerPfId, true);
                        } else if (heldSectors > 0) {
                            // Partial victory (Scenario 2): Player won subregions but not war -> salvaged until timer end -> builds decay after timer ends
                            com.warfront.mission.ActiveCampaignMissionManager.endCampaignWithScenario(level, trx, trz, heldSectors, dominoThreshold, allMandatoryCompleted);
                            float lossPerSector = switch (targetRegion.baseTier()) {
                                case BASE_TIER_3 -> 5.0F;
                                case BASE_TIER_2 -> 10.0F;
                                default -> 15.0F;
                            };

                            float stabLoss = heldSectors * lossPerSector;
                            float resLoss = heldSectors * lossPerSector;

                            float currentStab = regions.calculateEffectiveStability(trx, trz);
                            float currentRes = regions.calculateEffectiveResistance(trx, trz);

                            // Preserve original baseline if already awaiting reinforcements, otherwise record current as original
                            RegionData.ReinforcementState existingReinf = regions.getReinforcement(trx, trz);
                            float origStab = (existingReinf != null) ? existingReinf.originalStability() : currentStab;
                            float origRes = (existingReinf != null) ? existingReinf.originalResistance() : currentRes;

                            float newStab = Math.max(5.0F, currentStab - stabLoss);
                            float newRes = Math.max(5.0F, currentRes - resLoss);

                            // Reset subregions and set degraded region stats
                            regions.setRegion(level, trx, trz, enemyFaction, newStab, newRes, targetRegion.baseTier(), targetRegion.clusterId());

                            // Start / reset reinforcement timer
                            long durationTicks = regions.calculateReinforcementDurationTicks(trx, trz, enemyFaction, targetRegion.baseTier());
                            regions.startReinforcement(trx, trz, enemyFaction, origStab, origRes, durationTicks, gameTime);

                            boolean encircled = regions.isEncircled(trx, trz, enemyFaction);
                            Component statusComp = encircled
                                    ? Component.translatable("log.warfront.status_encircled")
                                    : Component.translatable("log.warfront.status_reinforcements_mins", durationTicks / (20 * 60));

                            Component outcome = Component.translatable("log.warfront.campaign_partial_victory",
                                    trx, trz, heldSectors,
                                    String.format(java.util.Locale.ROOT, "%.0f", stabLoss),
                                    String.format(java.util.Locale.ROOT, "%.0f", resLoss),
                                    statusComp);
                            regions.addLog(level, trx, trz, outcome);
                            Warfront.LOGGER.info("Campaign partial victory: Region ({}, {}) , {} sectors. New stats: stab={}, res={}. {}",
                                    trx, trz, heldSectors, newStab, newRes, statusComp.getString());
                        } else {
                            // Complete failure (Scenario 1): Zero missions finished when war timer ends -> builds decay without further checks
                            com.warfront.mission.ActiveCampaignMissionManager.endCampaignWithScenario(level, trx, trz, heldSectors, dominoThreshold, allMandatoryCompleted);
                            regions.revertRegionSubRegionsToOwner(level, trx, trz);
                            float curStab = regions.calculateEffectiveStability(trx, trz);
                            float curRes = regions.calculateEffectiveResistance(trx, trz);
                            float hardenedStab = Math.min(100.0F, curStab + 10.0F);
                            float hardenedRes = Math.min(100.0F, curRes + 10.0F);
                            regions.setRegion(level, trx, trz, enemyFaction, hardenedStab, hardenedRes, targetRegion.baseTier(), targetRegion.clusterId());

                            regions.addLog(level, trx, trz, Component.translatable("log.warfront.campaign_defeat", trx, trz));
                            Warfront.LOGGER.info("Campaign expired with defeat: Region ({}, {}). Hardened to stab={}, res={}.", trx, trz, hardenedStab, hardenedRes);
                        }
                    }

                    mapStateChanged = true;
                }
            } catch (Exception e) {
                Warfront.LOGGER.error("Siege timeout error: Region ({}, {}): {}", campaign.targetRegionX(), campaign.targetRegionZ(), e.getMessage(), e);
            }
        }

        // Check Awaiting-Reinforcement timeouts
        List<Long> expiredReinforcements = new ArrayList<>();
        for (Map.Entry<Long, RegionData.ReinforcementState> entry : regions.getActiveReinforcements().entrySet()) {
            RegionData.ReinforcementState rs = entry.getValue();
            boolean encircled = regions.isEncircled(rs.regionX(), rs.regionZ(), rs.owner());
            if (encircled) {
                // Reinforcement timer paused while encircled
                continue;
            }
            if (gameTime - rs.startTick() >= rs.durationTicks()) {
                expiredReinforcements.add(entry.getKey());
            }
        }
        for (Long regKey : expiredReinforcements) {
            RegionData.ReinforcementState rs = regions.getActiveReinforcements().remove(regKey);
            if (rs != null) {
                RegionData.Region reg = regions.regionAt(rs.regionX(), rs.regionZ());
                if (reg.owner() == rs.owner()) {
                    regions.setRegion(level, rs.regionX(), rs.regionZ(), rs.owner(), rs.originalStability(), rs.originalResistance(), reg.baseTier(), reg.clusterId());
                    regions.addLog(level, rs.regionX(), rs.regionZ(),
                            Component.translatable("log.warfront.reinforcements_arrived", rs.regionX(), rs.regionZ()));
                    Warfront.LOGGER.info("Reinforcements arrived for Region ({}, {}). Defenses restored to stab={}, res={}.",
                            rs.regionX(), rs.regionZ(), rs.originalStability(), rs.originalResistance());
                    mapStateChanged = true;
                }
            }
        }

        if (mapStateChanged) {
            com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);
        }
    }

    private static int countActiveAISieges(RegionData regions) {
        int count = 0;
        for (RegionData.SiegeCampaign campaign : regions.getActiveSieges().values()) {
            if (campaign != null && campaign.attacker() != null && campaign.attacker().isAI() && !campaign.isFieldBattle()) {
                count++;
            }
        }
        return count;
    }

    private static void evaluateAIFactionAttacks(ServerLevel level) {
        RegionData regions = RegionData.get(level);
        long gameTime = level.getGameTime();

        Set<Long> pillagerClusterIds = regions.getAllClusterIds(level, Faction.PILLAGER_CONQUERORS);
        Set<Long> zombieClusterIds = regions.getAllClusterIds(level, Faction.UNDEAD_HORDE);

        double expansionChance = turboCooldown
                ? 1.0D
                : WarfrontDifficultyHelper.getAiExpansionChance(regions, AI_EXPANSION_CHANCE);
        int baseCap = WarfrontDifficultyHelper.getMaxSimultaneousSieges(regions, AI_MAX_SIMULTANEOUS_SIEGES);
        int maxSieges = turboCooldown ? Math.max(7, baseCap) : baseCap;

        int activeAiSiegesCount = countActiveAISieges(regions);
        if (activeAiSiegesCount >= maxSieges) {
            return;
        }

        int openSlots = maxSieges - activeAiSiegesCount;

        List<StrategicActor> actors = new ArrayList<>();
        if (pillagerClusterIds.isEmpty()) {
            actors.add(new StrategicActor(Faction.PILLAGER_CONQUERORS, 0L));
        } else {
            for (long cid : pillagerClusterIds) {
                actors.add(new StrategicActor(Faction.PILLAGER_CONQUERORS, cid));
            }
        }
        if (zombieClusterIds.isEmpty()) {
            actors.add(new StrategicActor(Faction.UNDEAD_HORDE, 0L));
        } else {
            for (long cid : zombieClusterIds) {
                actors.add(new StrategicActor(Faction.UNDEAD_HORDE, cid));
            }
        }

        // Randomize the complete actor pool without replacement for emergent warfare patterns
        Collections.shuffle(actors, RANDOM);

        // Instantiate short-lived BFS component cache for this evaluation cycle
        Map<Long, Optional<HQPos>> evaluationCache = new HashMap<>();

        // Precompute Humanity-owned regions and perimeter scan origins once for this evaluation cycle
        List<RegionData.Region> humanityRegions = regions.getRegionsOwnedBy(Faction.HUMANITY);
        Set<Long> humanityKeys = new HashSet<>();
        for (RegionData.Region hr : humanityRegions) {
            humanityKeys.add(ChunkPos.asLong(hr.x(), hr.z()));
        }

        List<ChunkPos> playerRegionPositions = new ArrayList<>();
        Set<Long> playerPosKeys = new HashSet<>();
        if (level != null && level.getServer() != null) {
            for (ServerPlayer player : level.getServer().getPlayerList().getPlayers()) {
                if (player.level() == level) {
                    int prx = Math.floorDiv(player.chunkPosition().x, 8);
                    int prz = Math.floorDiv(player.chunkPosition().z, 8);
                    long pKey = ChunkPos.asLong(prx, prz);
                    if (playerPosKeys.add(pKey)) {
                        playerRegionPositions.add(new ChunkPos(prx, prz));
                    }
                }
            }
        }

        int[][] cardinalOffsets = new int[][] { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
        List<ChunkPos> scanOrigins = new ArrayList<>(playerRegionPositions);
        for (RegionData.Region hr : humanityRegions) {
            boolean isPerimeter = false;
            for (int[] offset : cardinalOffsets) {
                if (!humanityKeys.contains(ChunkPos.asLong(hr.x() + offset[0], hr.z() + offset[1]))) {
                    isPerimeter = true;
                    break;
                }
            }
            if (isPerimeter) {
                long hKey = ChunkPos.asLong(hr.x(), hr.z());
                if (!playerPosKeys.contains(hKey)) {
                    scanOrigins.add(new ChunkPos(hr.x(), hr.z()));
                }
            }
        }

        // Cache discovered candidate attacker regions by faction across strategic actors in this cycle
        Map<Faction, List<RegionData.Region>> discoveredNearbyAIRegionsCache = new HashMap<>();

        int slotAttemptsExecuted = 0;
        int turnIndex = 0;
        Set<StrategicActor> exhaustedActors = new HashSet<>();
        Set<Faction> evaluatedFactions = EnumSet.noneOf(Faction.class);
        boolean anyAttackLaunched = false;

        while (slotAttemptsExecuted < openSlots && countActiveAISieges(regions) < maxSieges) {
            if (exhaustedActors.size() >= actors.size()) {
                break; // All strategic actors candidate-exhausted -> Terminate cycle cleanly
            }

            StrategicActor actor = actors.get(turnIndex % actors.size());
            turnIndex++;

            if (exhaustedActors.contains(actor)) {
                continue; // Skip exhausted actor without consuming slot attempt opportunity
            }

            Faction faction = actor.faction();
            List<com.warfront.ai.strategy.AttackCandidate> localCandidates = new ArrayList<>();
            List<com.warfront.ai.strategy.AttackCandidate> remoteCandidates = new ArrayList<>();
            findFrontlineAttackCandidatesDualZone(level, regions, faction, actor.clusterId(),
                    humanityRegions, playerRegionPositions, scanOrigins, discoveredNearbyAIRegionsCache,
                    localCandidates, remoteCandidates);

            List<com.warfront.ai.strategy.AttackCandidate> candidates;
            if (!localCandidates.isEmpty() && !remoteCandidates.isEmpty()) {
                // Weighted Dual-Zone: 80% chance for local active player grid (24x24), 20% for remote territory
                candidates = (RANDOM.nextDouble() < 0.8D) ? localCandidates : remoteCandidates;
            } else if (!localCandidates.isEmpty()) {
                candidates = localCandidates;
            } else {
                candidates = remoteCandidates;
            }

            if (candidates.isEmpty()) {
                exhaustedActors.add(actor);
                continue; // Do NOT count as slot attempt opportunity; pass turn immediately
            }

            // Actor has candidates -> consume 1 slot attempt opportunity
            slotAttemptsExecuted++;
            evaluatedFactions.add(faction);

            // Roll independent per-slot expansion chance
            if (!turboCooldown && RANDOM.nextDouble() > expansionChance) {
                continue; // Skipped slot attempt based on roll
            }

            com.warfront.ai.strategy.FactionAttackStrategy strategy = com.warfront.ai.strategy.FactionStrategyRegistry.getStrategy(faction);
            AttackContext context = new AttackContext(level, regions, faction, PLAYER_SQUARE_RADIUS_REGIONS, RANDOM, evaluationCache);

            Optional<com.warfront.ai.strategy.AttackTarget> targetOpt = strategy.chooseAttackTarget(faction, context, candidates);
            if (targetOpt.isEmpty()) {
                exhaustedActors.add(actor);
                continue;
            }

            com.warfront.ai.strategy.AttackTarget chosen = targetOpt.get();

            // Calculate reinforcements & encirclement status
            SiegeDetails details = calculateSiegeDetails(level, regions, chosen.targetRegionX(), chosen.targetRegionZ(),
                    chosen.sourceRegionX(), chosen.sourceRegionZ(), faction);

            long durationTicks = regions.calculateDefenseDurationTicks(chosen.targetRegionX(), chosen.targetRegionZ(), details.encircled(), details.sources());

            long attackerClusterId = chosen.attackerClusterId();
            if (attackerClusterId == 0L && faction.isAI()) {
                attackerClusterId = getRawOrSavedRegionState(level, regions, chosen.sourceRegionX(), chosen.sourceRegionZ()).clusterId();
            }

            RegionData.SiegeCampaign campaign = new RegionData.SiegeCampaign(
                    faction, // Explicit AI attacker identifier
                    chosen.targetRegionX(), chosen.targetRegionZ(),
                    details.sources(),
                    details.encircled(),
                    level.getGameTime(),
                    durationTicks,
                    0xF,
                    attackerClusterId);

            regions.setRegionSiegeWithCampaign(chosen.targetRegionX(), chosen.targetRegionZ(), campaign);
            regions.clearFactionRetaliation(faction, chosen.targetRegionX(), chosen.targetRegionZ());
            anyAttackLaunched = true;

            RegionData.RegionState targetRegion = getRawOrSavedRegionState(level, regions, chosen.targetRegionX(), chosen.targetRegionZ());
            String ownerName = targetRegion.owner().commandName();
            Component ownerComp = targetRegion.owner().displayName();
            if (targetRegion.playerFactionId() != null) {
                com.warfront.faction.PlayerFaction pf = com.warfront.faction.PlayerFactionData.get(level).getFactionById(targetRegion.playerFactionId());
                if (pf != null) {
                    ownerName = pf.getName();
                    ownerComp = Component.literal(ownerName);
                }
            }
            String defenderInfo = String.format("[%s - %s]", ownerName, targetRegion.baseTier().name());
            Component baseComp = targetRegion.baseTier().neutralLabel();

            Component logMsg;
            if (details.encircled()) {
                logMsg = Component.translatable("log.warfront.ai_attack_encircled",
                        faction.displayName(), chosen.targetRegionX(), chosen.targetRegionZ(), ownerComp, baseComp);
            } else if (details.sources().size() > 1) {
                logMsg = Component.translatable("log.warfront.ai_attack_multi",
                        faction.displayName(), chosen.targetRegionX(), chosen.targetRegionZ(), ownerComp, baseComp, details.sources().size());
            } else {
                logMsg = Component.translatable("log.warfront.ai_attack",
                        faction.displayName(), chosen.targetRegionX(), chosen.targetRegionZ(), ownerComp, baseComp);
            }
            regions.addLog(level, chosen.targetRegionX(), chosen.targetRegionZ(), logMsg);

            Warfront.LOGGER.info("Attack launched: {} → Region ({}, {}) {}, {} sources.",
                    faction.commandName(), chosen.targetRegionX(), chosen.targetRegionZ(), defenderInfo,
                    details.sources().size());
        }

        for (Faction evaluatedFaction : evaluatedFactions) {
            regions.decayFactionRetaliation(evaluatedFaction, gameTime);
        }

        // Force update strategic map screen for active map terminals AT MOST ONCE after complete loop
        if (anyAttackLaunched) {
            com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(level);
        }
    }

    private record StrategicActor(Faction faction, long clusterId) {}

    private record SiegeDetails(List<RegionData.SourcePos> sources, boolean encircled) {
    }

    private static RegionData.RegionState getRawOrSavedRegionState(ServerLevel level, RegionData regions, int rx, int rz) {
        RegionData.RegionState state = regions.getSavedRegionState(rx, rz);
        if (state != null) {
            return state;
        }
        long seed = (level != null) ? level.getSeed() : 0L;
        return com.warfront.region.generator.ProceduralRegionGenerator.getInstance().generateRawRegionState(level, seed, rx, rz);
    }

    private static SiegeDetails calculateSiegeDetails(ServerLevel level, RegionData regions, int targetRX, int targetRZ, int primarySrcX,
            int primarySrcZ, Faction attacker) {
        int[][] cardinalOffsets = new int[][] { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
        int hostileNeighborCount = 0;
        List<RegionData.SourcePos> sources = new ArrayList<>();
        sources.add(new RegionData.SourcePos(primarySrcX, primarySrcZ));

        for (int[] offset : cardinalOffsets) {
            int nrx = targetRX + offset[0];
            int nrz = targetRZ + offset[1];
            RegionData.RegionState neighbor = getRawOrSavedRegionState(level, regions, nrx, nrz);

            if (neighbor.owner() != Faction.HUMANITY && neighbor.owner() != Faction.UNCLAIMED) {
                hostileNeighborCount++;
            }

            if (neighbor.owner() == attacker) {
                RegionData.SourcePos srcPos = new RegionData.SourcePos(nrx, nrz);
                boolean neighborHasArmy = regions.hasArmyAt(nrx, nrz);
                if ((nrx == primarySrcX && nrz == primarySrcZ) || neighborHasArmy || RANDOM.nextDouble() < 0.5D) {
                    if (!sources.contains(srcPos)) {
                        sources.add(srcPos);
                    }
                }
            }
        }

        boolean encircled = (hostileNeighborCount >= 4);
        return new SiegeDetails(sources, encircled);
    }

    private static void findFrontlineAttackCandidatesDualZone(ServerLevel level, RegionData regions, Faction attacker, long clusterId,
            List<RegionData.Region> humanityRegions, List<ChunkPos> playerRegionPositions, List<ChunkPos> scanOrigins,
            Map<Faction, List<RegionData.Region>> discoveredNearbyAIRegionsCache,
            List<com.warfront.ai.strategy.AttackCandidate> localOut, List<com.warfront.ai.strategy.AttackCandidate> remoteOut) {
        long startNano = System.nanoTime();

        List<RegionData.Region> attackerRegions = discoveredNearbyAIRegionsCache.get(attacker);
        int rawStateLookups = 0;

        if (attackerRegions == null) {
            attackerRegions = new ArrayList<>(regions.getRegionsOwnedBy(attacker));
            Set<Long> processedKeys = new HashSet<>();
            for (RegionData.Region r : attackerRegions) {
                processedKeys.add(ChunkPos.asLong(r.x(), r.z()));
            }

            int scanRadius = 15;
            for (ChunkPos origin : scanOrigins) {
                for (int rx = origin.x - scanRadius; rx <= origin.x + scanRadius; rx++) {
                    for (int rz = origin.z - scanRadius; rz <= origin.z + scanRadius; rz++) {
                        long key = ChunkPos.asLong(rx, rz);
                        if (processedKeys.add(key)) {
                            rawStateLookups++;
                            RegionData.RegionState state = getRawOrSavedRegionState(level, regions, rx, rz);
                            if (state.owner() == attacker) {
                                attackerRegions.add(new RegionData.Region(rx, rz, state.owner(), state.stability(), state.resistance(), state.baseTier(), state.clusterId()));
                            }
                        }
                    }
                }
            }
            discoveredNearbyAIRegionsCache.put(attacker, attackerRegions);
        }

        int[][] offsets = new int[][] { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };

        for (RegionData.Region sourceRegion : attackerRegions) {
            if (clusterId != 0L && sourceRegion.clusterId() != clusterId) {
                continue;
            }

            int rx = sourceRegion.x();
            int rz = sourceRegion.z();

            boolean isLocal = isNearPlayerEntity(playerRegionPositions, rx, rz, PLAYER_SQUARE_RADIUS_REGIONS);
            boolean isRemote = !isLocal && isNearHumanityTerritory(humanityRegions, rx, rz, PLAYER_SQUARE_RADIUS_REGIONS);

            if (!isLocal && !isRemote) {
                continue;
            }

            for (int[] offset : offsets) {
                int targetRX = rx + offset[0];
                int targetRZ = rz + offset[1];

                RegionData.RegionState targetState = getRawOrSavedRegionState(level, regions, targetRX, targetRZ);

                if (targetState.owner() != attacker
                        && regions.getSiege(targetRX, targetRZ) == null
                        && !(!turboCooldown && targetState.owner() == Faction.HUMANITY
                                && regions.isUnderPostCaptureGrace(targetRX, targetRZ, level.getGameTime()))
                        && com.warfront.region.generator.ProceduralRegionGenerator.getInstance().biomeAvailableForExpansion(level, targetRX, targetRZ)) {
                    com.warfront.ai.strategy.AttackCandidate candidate = new com.warfront.ai.strategy.AttackCandidate(rx, rz, targetRX, targetRZ);
                    if (isLocal) {
                        localOut.add(candidate);
                    } else {
                        remoteOut.add(candidate);
                    }
                }
            }
        }

        long elapsedMs = (System.nanoTime() - startNano) / 1_000_000L;
        Warfront.LOGGER.info("AI Candidate Scan ({}) completed in {} ms: {} regions evaluated, {} Humanity regions ({} scan origins), local candidates: {}, remote candidates: {}",
                attacker.commandName(), elapsedMs, rawStateLookups, humanityRegions.size(), scanOrigins.size(), localOut.size(), remoteOut.size());
    }

    private static boolean isNearPlayerEntity(List<ChunkPos> playerRegionPositions, int rx, int rz, int radiusRegions) {
        for (ChunkPos pos : playerRegionPositions) {
            if (Math.abs(rx - pos.x) <= radiusRegions && Math.abs(rz - pos.z) <= radiusRegions) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNearHumanityTerritory(List<RegionData.Region> humanityRegions, int rx, int rz, int radiusRegions) {
        for (RegionData.Region hr : humanityRegions) {
            if (Math.abs(rx - hr.x()) <= radiusRegions && Math.abs(rz - hr.z()) <= radiusRegions) {
                return true;
            }
        }
        return false;
    }
}
