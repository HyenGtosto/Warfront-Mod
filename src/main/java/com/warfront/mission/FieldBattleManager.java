package com.warfront.mission;

import com.warfront.Warfront;
import com.warfront.faction.PlayerFaction;
import com.warfront.faction.PlayerFactionData;
import com.warfront.network.ActiveMissionHudPayload;
import com.warfront.network.RequestRegionMapPayload;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.*;

/**
 * Server-authoritative manager for King of the Hill Field Battles between player factions.
 * Ticks every 1 second (20 server ticks), calculating player presence, differential progress,
 * stalemate detection, victory resolution, and broadcasting live HUD updates.
 */
public final class FieldBattleManager {

    private FieldBattleManager() {
    }

    private static int tickCounter = 0;
    private static final Set<UUID> playersTrackingFieldBattle = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static void clearAll() {
        tickCounter = 0;
        playersTrackingFieldBattle.clear();
    }

    public static void removePlayer(UUID uuid) {
        if (uuid != null) {
            playersTrackingFieldBattle.remove(uuid);
        }
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        tickCounter++;
        if (tickCounter % 20 != 0) {
            return;
        }

        ServerLevel overworld = event.getServer().overworld();
        if (overworld != null) {
            tickLevel(overworld);
        }
    }

    private static void tickLevel(ServerLevel level) {
        RegionData regions = RegionData.get(level);
        if (regions == null) {
            return;
        }

        PlayerFactionData factionData = PlayerFactionData.get(level);
        if (factionData == null) {
            return;
        }

        Map<Long, RegionData.SiegeCampaign> sieges = regions.getActiveSieges();
        if (sieges.isEmpty()) {
            return;
        }

        List<Map.Entry<Long, RegionData.SiegeCampaign>> entries = new ArrayList<>(sieges.entrySet());
        List<Long> resolvedSieges = new ArrayList<>();
        Set<UUID> currentTracking = new HashSet<>();

        for (Map.Entry<Long, RegionData.SiegeCampaign> entry : entries) {
            long regionKey = entry.getKey();
            RegionData.SiegeCampaign siege = entry.getValue();

            if (!siege.isFieldBattle()) {
                continue;
            }

            int rx = ChunkPos.getX(regionKey);
            int rz = ChunkPos.getZ(regionKey);

            UUID attackerPfId = siege.attackerPlayerFactionId();
            UUID defenderPfId = siege.defenderPlayerFactionId();

            PlayerFaction attackerPf = (attackerPfId != null) ? factionData.getFactionById(attackerPfId) : null;
            PlayerFaction defenderPf = (defenderPfId != null) ? factionData.getFactionById(defenderPfId) : null;

            String attackerName = (attackerPf != null) ? attackerPf.getName() : "Attacker";
            String defenderName = (defenderPf != null) ? defenderPf.getName() : "Defender";

            int minX = rx * RegionData.REGION_SIZE_BLOCKS;
            int maxX = minX + RegionData.REGION_SIZE_BLOCKS;
            int minZ = rz * RegionData.REGION_SIZE_BLOCKS;
            int maxZ = minZ + RegionData.REGION_SIZE_BLOCKS;

            int attackerCount = 0;
            int defenderCount = 0;

            for (ServerPlayer player : level.players()) {
                if (!player.isAlive() || player.isSpectator()) {
                    continue;
                }
                double px = player.getX();
                double pz = player.getZ();
                if (px >= minX && px < maxX && pz >= minZ && pz < maxZ) {
                    PlayerFaction pf = factionData.getFactionByPlayer(player.getUUID());
                    if (pf != null) {
                        if (attackerPfId != null && pf.getId().equals(attackerPfId)) {
                            attackerCount++;
                        } else if (defenderPfId != null && pf.getId().equals(defenderPfId)) {
                            defenderCount++;
                        }
                    }
                }
            }

            float currentAttProg = siege.attackerProgress();
            float currentDefProg = siege.defenderProgress();

            // King of the Hill progress calculation:
            // The faction with more players inside the region gets their progress bar increased.
            // Each extra player accelerates progress.
            // Stalemate (equal player count, including 0 vs 0) causes zero progress gain for both sides.
            if (attackerCount > defenderCount) {
                int diff = attackerCount - defenderCount;
                currentAttProg = Math.min(100.0F, currentAttProg + (diff * 1.0F));
            } else if (defenderCount > attackerCount) {
                int diff = defenderCount - attackerCount;
                currentDefProg = Math.min(100.0F, currentDefProg + (diff * 1.0F));
            }

            long elapsed = level.getGameTime() - siege.startTick();
            long remainingTicks = Math.max(0L, siege.durationTicks() - elapsed);

            boolean attackerWon = (currentAttProg >= 100.0F);
            boolean defenderWon = (currentDefProg >= 100.0F) || (remainingTicks <= 0L);

            if (attackerWon) {
                resolvedSieges.add(regionKey);

                // Transfer region and subregions to Attacking Faction
                regions.setRegion(level, rx, rz, Faction.HUMANITY, 20.0F, 20.0F, com.warfront.region.BaseTier.BASE_TIER_0, 0L, null, attackerPfId);

                regions.addLog(level, rx, rz, Component.translatable("log.warfront.field_battle_won",
                        rx, rz, attackerName, defenderName));
                regions.broadcastTitle(level,
                        Component.translatable("title.warfront.field_battle_won"),
                        Component.translatable("subtitle.warfront.attack_successful", rx, rz, attackerName));

                Warfront.LOGGER.info("Field battle won: Region ({}, {}) captured by {} against {}.",
                        rx, rz, attackerName, defenderName);

                clearHudForFieldBattle(level, rx, rz, attackerPfId, defenderPfId);
            } else if (defenderWon) {
                resolvedSieges.add(regionKey);

                // Defender held their territory: retain current owner
                regions.setRegionSiege(rx, rz, false);
                regions.setDirty();

                regions.addLog(level, rx, rz, Component.translatable("log.warfront.field_battle_defended",
                        rx, rz, defenderName, attackerName));
                regions.broadcastTitle(level,
                        Component.translatable("title.warfront.field_battle_defended"),
                        Component.translatable("subtitle.warfront.defense_successful", rx, rz, defenderName));

                Warfront.LOGGER.info("Field battle defended: Region ({}, {}) held by {} against {}.",
                        rx, rz, defenderName, attackerName);

                clearHudForFieldBattle(level, rx, rz, attackerPfId, defenderPfId);
            } else {
                // Battle is ongoing: persist updated progress in SiegeCampaign only when changed
                if (currentAttProg != siege.attackerProgress() || currentDefProg != siege.defenderProgress()) {
                    RegionData.SiegeCampaign updated = new RegionData.SiegeCampaign(
                            siege.attacker(),
                            siege.targetRegionX(), siege.targetRegionZ(),
                            siege.sources(), siege.encircled(),
                            siege.startTick(), siege.durationTicks(),
                            siege.activeSubRegionsMask(), siege.attackerClusterId(),
                            attackerPfId, defenderPfId,
                            currentAttProg, currentDefProg, true
                    );
                    regions.setRegionSiegeWithCampaign(rx, rz, updated);
                }

                Component statusDesc;
                if (attackerCount == defenderCount) {
                    statusDesc = (attackerCount == 0)
                            ? Component.translatable("hud.warfront.field_battle.stalemate_empty")
                            : Component.translatable("hud.warfront.field_battle.stalemate_contested", attackerCount, defenderCount);
                } else if (attackerCount > defenderCount) {
                    statusDesc = Component.translatable("hud.warfront.field_battle.capturing", attackerName, attackerCount - defenderCount);
                } else {
                    statusDesc = Component.translatable("hud.warfront.field_battle.holding", defenderName, defenderCount - attackerCount);
                }

                Component progDisplay = Component.translatable("hud.warfront.field_battle.progress_vs",
                        Math.round(currentAttProg), Math.round(currentDefProg));

                ActiveMissionHudPayload hudPayload = new ActiveMissionHudPayload(
                        true,
                        rx, rz, 0, 0,
                        Component.translatable("hud.warfront.field_battle"),
                        statusDesc,
                        Math.round(currentAttProg),
                        100,
                        progDisplay,
                        remainingTicks,
                        Faction.HUMANITY.id(),
                        false,
                        true,
                        currentAttProg,
                        currentDefProg,
                        attackerName,
                        defenderName,
                        attackerCount,
                        defenderCount,
                        false, 0, 0, Component.empty()
                );

                for (ServerPlayer player : level.players()) {
                    boolean inRegion = (player.getX() >= minX && player.getX() < maxX && player.getZ() >= minZ && player.getZ() < maxZ);

                    if (inRegion) {
                        currentTracking.add(player.getUUID());
                        PacketDistributor.sendToPlayer(player, hudPayload);
                    }
                }
            }
        }

        // Send empty HUD to players who left the field battle
        for (UUID trackedUuid : playersTrackingFieldBattle) {
            if (!currentTracking.contains(trackedUuid)) {
                ServerPlayer player = level.getServer().getPlayerList().getPlayer(trackedUuid);
                if (player != null) {
                    PacketDistributor.sendToPlayer(player, ActiveMissionHudPayload.empty());
                }
            }
        }
        playersTrackingFieldBattle.clear();
        playersTrackingFieldBattle.addAll(currentTracking);

        if (!resolvedSieges.isEmpty()) {
            for (long key : resolvedSieges) {
                regions.getActiveSieges().remove(key);
                regions.setRegionSiege(ChunkPos.getX(key), ChunkPos.getZ(key), false);
            }
            RequestRegionMapPayload.notifyActiveMapTerminals(level);
        }
    }

    public static void clearHudForFieldBattle(ServerLevel level, int rx, int rz, UUID attackerPfId, UUID defenderPfId) {
        int minX = rx * RegionData.REGION_SIZE_BLOCKS;
        int maxX = minX + RegionData.REGION_SIZE_BLOCKS;
        int minZ = rz * RegionData.REGION_SIZE_BLOCKS;
        int maxZ = minZ + RegionData.REGION_SIZE_BLOCKS;
        PlayerFactionData factionData = PlayerFactionData.get(level);

        ActiveMissionHudPayload emptyPayload = ActiveMissionHudPayload.empty();
        for (ServerPlayer player : level.players()) {
            boolean inRegion = (player.getX() >= minX && player.getX() < maxX && player.getZ() >= minZ && player.getZ() < maxZ);
            PlayerFaction pf = (factionData != null) ? factionData.getFactionByPlayer(player.getUUID()) : null;
            boolean inInvolvedFaction = (pf != null && (pf.getId().equals(attackerPfId) || pf.getId().equals(defenderPfId)));

            if (inRegion || inInvolvedFaction) {
                PacketDistributor.sendToPlayer(player, emptyPayload);
                playersTrackingFieldBattle.remove(player.getUUID());
            }
        }
    }
}
