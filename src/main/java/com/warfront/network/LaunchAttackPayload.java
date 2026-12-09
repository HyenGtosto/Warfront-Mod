package com.warfront.network;

import com.warfront.Warfront;
import com.warfront.region.RegionData;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record LaunchAttackPayload(int regionX, int regionZ, int subX, int subZ, int activeSubRegionsMask) implements CustomPacketPayload {
    public LaunchAttackPayload(int regionX, int regionZ, int subX, int subZ) {
        this(regionX, regionZ, subX, subZ, 0xF); // Default all 4 sub-regions active (mask = 15 = 0b1111)
    }

    public static final Type<LaunchAttackPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "launch_attack"));

    public static final StreamCodec<RegistryFriendlyByteBuf, LaunchAttackPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, LaunchAttackPayload::regionX,
            ByteBufCodecs.VAR_INT, LaunchAttackPayload::regionZ,
            ByteBufCodecs.VAR_INT, LaunchAttackPayload::subX,
            ByteBufCodecs.VAR_INT, LaunchAttackPayload::subZ,
            ByteBufCodecs.VAR_INT, LaunchAttackPayload::activeSubRegionsMask,
            LaunchAttackPayload::new);

    public static void handle(LaunchAttackPayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) {
            return;
        }
        ServerLevel level = player.serverLevel();
        if (level.dimension() != net.minecraft.world.level.Level.OVERWORLD) {
            player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.attack.overworld_only"));
            return;
        }
        RegionData regions = RegionData.get(level);

        com.warfront.faction.PlayerFaction playerFaction = com.warfront.faction.PlayerFactionData.get(level).getFactionByPlayer(player.getUUID());
        if (playerFaction == null) {
            player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.attack.must_be_in_faction"));
            return;
        }

        RegionData.Region targetRegion = regions.regionAt(payload.regionX(), payload.regionZ());
        RegionData.SiegeCampaign existingSiege = regions.getSiege(payload.regionX(), payload.regionZ());

        if (targetRegion.owner() == com.warfront.region.Faction.UNCLAIMED
                && existingSiege == null
                && !com.warfront.region.generator.ProceduralRegionGenerator.getInstance().biomeAvailableForExpansion(level, payload.regionX(), payload.regionZ())) {
            Warfront.LOGGER.warn("Rejected attack/expansion on non-land unclaimed region ({}, {}) from {}.",
                    payload.regionX(), payload.regionZ(), player.getName().getString());
            player.sendSystemMessage(Component.translatable("chat.warfront.attack.invalid_expansion_biome"));
            return;
        }

        if (existingSiege != null && existingSiege.isFieldBattle()) {
            player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.attack.field_battle_active"));
            return;
        }

        if (existingSiege != null && existingSiege.attacker() != com.warfront.region.Faction.HUMANITY) {
            UUID defPfId;
            if (targetRegion.owner() == com.warfront.region.Faction.HUMANITY) {
                // Defense Campaign Confirmation: player is activating defense missions for an ongoing AI siege
                UUID ownerPfId = targetRegion.playerFactionId();
                if (ownerPfId != null && !ownerPfId.equals(playerFaction.getId())) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.attack.defense_owner_only"));
                    return;
                }
                defPfId = ownerPfId;
            } else if (targetRegion.owner() == com.warfront.region.Faction.UNCLAIMED) {
                // Wilderness Incursion Defense: player faction commits to defending unowned wilderness against AI expansion
                if (existingSiege.defenderPlayerFactionId() != null && !existingSiege.defenderPlayerFactionId().equals(playerFaction.getId())) {
                    com.warfront.faction.PlayerFaction defPf = com.warfront.faction.PlayerFactionData.get(level).getFactionById(existingSiege.defenderPlayerFactionId());
                    Component defComp = (defPf != null) ? Component.literal(defPf.getName()) : Component.translatable("chat.warfront.faction.another_faction");
                    player.sendSystemMessage(Component.translatable("chat.warfront.attack.wilderness_already_defended", defComp));
                    return;
                }
                if (existingSiege.defenderPlayerFactionId() == null) {
                    if (!regions.isRegionReachable(payload.regionX(), payload.regionZ(), playerFaction.getId())) {
                        player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.attack.bordering_required_defend"));
                        return;
                    }
                    if (!regions.isPlayerInUnlostFactionSubRegion(player.blockPosition(), playerFaction.getId())) {
                        player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.attack.must_be_in_friendly_defend"));
                        return;
                    }
                }
                defPfId = playerFaction.getId();
            } else {
                // Region is an AI region engaged in war between AI factions
                player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.attack.ai_war_ongoing"));
                return;
            }

            int requestedMask = payload.activeSubRegionsMask() & 0xF;
            if (requestedMask == 0) {
                Warfront.LOGGER.warn("Rejected defense confirmation with empty mask on region ({}, {}) from {}.",
                        payload.regionX(), payload.regionZ(), player.getName().getString());
                player.sendSystemMessage(Component.translatable("chat.warfront.attack.no_subregions_selected"));
                return;
            }
            int defendedMask = existingSiege.defendedSubRegionsMask() & 0xF;
            int lostMask = existingSiege.lostSubRegionsMask() & 0xF;
            int frontierMask = regions.computeDefenseFrontierMask(payload.regionX(), payload.regionZ());
            int validDefenseMask = requestedMask & frontierMask & ~defendedMask & ~lostMask;
            if (validDefenseMask == 0) {
                if ((requestedMask & lostMask) != 0) {
                    player.sendSystemMessage(Component.translatable("chat.warfront.attack.defense_subregion_lost"));
                } else if ((requestedMask & defendedMask) != 0) {
                    player.sendSystemMessage(Component.translatable("chat.warfront.attack.defense_subregion_already_defended"));
                } else {
                    player.sendSystemMessage(Component.translatable("chat.warfront.attack.defense_backline_locked"));
                }
                return;
            }

            int finalMask = (existingSiege.activeSubRegionsMask() & ~(defendedMask | lostMask)) | validDefenseMask;
            regions.setRegionSiegeWithCampaign(payload.regionX(), payload.regionZ(),
                    new RegionData.SiegeCampaign(existingSiege.attacker(), payload.regionX(), payload.regionZ(),
                            existingSiege.sources(), existingSiege.encircled(),
                            existingSiege.startTick(), existingSiege.durationTicks(), finalMask,
                            existingSiege.attackerClusterId(), existingSiege.attackerPlayerFactionId(),
                            defPfId, existingSiege.attackerProgress(), existingSiege.defenderProgress(),
                            existingSiege.isFieldBattle(), defendedMask, lostMask));

            float effectiveResistance = regions.calculateEffectiveResistance(payload.regionX(), payload.regionZ());
            float effectiveStability = regions.calculateEffectiveStability(payload.regionX(), payload.regionZ());
            com.warfront.mission.ActiveCampaignMissionManager.startCampaign(
                    level, payload.regionX(), payload.regionZ(),
                    existingSiege.attacker(), targetRegion.baseTier(),
                    effectiveResistance, effectiveStability, validDefenseMask);

            Warfront.LOGGER.info("Defense missions confirmed: {} ({}) → Region ({}, {}), active mask {}.",
                    player.getName().getString(), playerFaction.getName(), payload.regionX(), payload.regionZ(), finalMask);
            if (targetRegion.owner() == com.warfront.region.Faction.UNCLAIMED) {
                regions.addLog(level, payload.regionX(), payload.regionZ(), Component.translatable("log.warfront.wilderness_defense_launched",
                        playerFaction.getName(), payload.regionX(), payload.regionZ(), existingSiege.attacker().displayName()));
            }
            RequestRegionMapPayload.notifyActiveMapTerminals(level);
            return;
        }

        boolean isAuthorizedDebug = RequestRegionMapPayload.getActiveSession(player) == com.warfront.map.MapViewType.DEBUG
                && RequestRegionMapPayload.canUseDebugMap(player);

        // Humanity vs Humanity War: Single King of the Hill Field Battle without subregions
        if (targetRegion.owner() == com.warfront.region.Faction.HUMANITY) {
            if (!isAuthorizedDebug && !regions.isRegionVisitedForPlayer(level, player.getUUID(), payload.regionX(), payload.regionZ())) {
                Warfront.LOGGER.warn("Rejected unvisited PvP attack on region ({}, {}) from {}.",
                        payload.regionX(), payload.regionZ(), player.getName().getString());
                player.sendSystemMessage(Component.translatable("chat.warfront.attack.region_not_scouted"));
                return;
            }
            if (!regions.isPlayerInUnlostFactionSubRegion(player.blockPosition(), playerFaction.getId())) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.attack.must_be_in_friendly_attack"));
                return;
            }

            UUID defenderPfId = targetRegion.playerFactionId();
            if (defenderPfId != null && defenderPfId.equals(playerFaction.getId())) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.attack.cannot_attack_own"));
                return;
            }
            if (existingSiege != null) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.attack.already_under_siege"));
                return;
            }

            // Find all bordering regions with an unlost allied subregion edge owned by the attacking faction
            java.util.List<RegionData.SourcePos> sources = new java.util.ArrayList<>();
            int[][] cardinalOffsets = new int[][] { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
            for (int[] offset : cardinalOffsets) {
                int nx = payload.regionX() + offset[0];
                int nz = payload.regionZ() + offset[1];
                if (regions.hasFriendlyBorderEdge(payload.regionX(), payload.regionZ(), nx, nz, playerFaction.getId())) {
                    sources.add(new RegionData.SourcePos(nx, nz));
                }
            }

            if (sources.isEmpty()) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.attack.bordering_required_attack"));
                return;
            }

            long startTick = level.getGameTime();
            long durationTicks = 12000L; // 10 minutes (600 seconds) baseline for player field battles

            RegionData.SiegeCampaign fieldBattleSiege = new RegionData.SiegeCampaign(
                    com.warfront.region.Faction.HUMANITY,
                    payload.regionX(), payload.regionZ(),
                    sources, false,
                    startTick, durationTicks,
                    0xF, 0L,
                    playerFaction.getId(), defenderPfId,
                    0.0F, 0.0F, true
            );
            regions.setRegionSiegeWithCampaign(payload.regionX(), payload.regionZ(), fieldBattleSiege);

            Component defenderComp = com.warfront.region.Faction.HUMANITY.displayName();
            if (defenderPfId != null) {
                com.warfront.faction.PlayerFaction defPf = com.warfront.faction.PlayerFactionData.get(level).getFactionById(defenderPfId);
                if (defPf != null) defenderComp = Component.literal(defPf.getName());
            }
            String attackerName = playerFaction.getName();

            if (sources.size() > 1) {
                regions.addLog(level, payload.regionX(), payload.regionZ(), Component.translatable("log.warfront.flank_field_battle_launched",
                        attackerName, sources.size(), payload.regionX(), payload.regionZ(), defenderComp));
                regions.broadcastTitle(level,
                        Component.translatable("title.warfront.flank_assault"),
                        Component.translatable("subtitle.warfront.flank_assault", attackerName, defenderComp, sources.size(), payload.regionX(), payload.regionZ()));
            } else {
                regions.addLog(level, payload.regionX(), payload.regionZ(), Component.translatable("log.warfront.field_battle_launched",
                        attackerName, payload.regionX(), payload.regionZ(), defenderComp));
                regions.broadcastTitle(level,
                        Component.translatable("title.warfront.field_battle"),
                        Component.translatable("subtitle.warfront.field_battle", attackerName, defenderComp, payload.regionX(), payload.regionZ()));
            }

            Warfront.LOGGER.info("Field battle launched: {} vs {} at Region ({}, {}) with {} vectors.",
                    attackerName, defenderComp.getString(), payload.regionX(), payload.regionZ(), sources.size());

            RequestRegionMapPayload.notifyActiveMapTerminals(level);
            return;
        }

        if (targetRegion.owner() == com.warfront.region.Faction.UNCLAIMED) {
            Warfront.LOGGER.warn("Rejected attack on unclaimed region ({}, {}) from {}.",
                    payload.regionX(), payload.regionZ(), player.getName().getString());
            player.sendSystemMessage(Component.translatable("chat.warfront.attack.unclaimed_region"));
            return;
        }
        if (!isAuthorizedDebug && !regions.isRegionVisitedForPlayer(level, player.getUUID(), payload.regionX(), payload.regionZ())) {
            Warfront.LOGGER.warn("Rejected unvisited attack on region ({}, {}) from {}.",
                    payload.regionX(), payload.regionZ(), player.getName().getString());
            player.sendSystemMessage(Component.translatable("chat.warfront.attack.region_not_scouted"));
            return;
        }

        // Filter out any requested sub-regions that are ALREADY conquered by HUMANITY or unreachable
        int requestedMask = payload.activeSubRegionsMask() & 0xF;
        if (targetRegion.baseTier() == com.warfront.region.BaseTier.BASE_TIER_0 && regions.hasArmyAt(payload.regionX(), payload.regionZ())) {
            requestedMask = 0xF;
        } else {
            int allowedMask = regions.computeReachableMask(payload.regionX(), payload.regionZ(), playerFaction.getId());
            if (existingSiege != null && existingSiege.attacker() == com.warfront.region.Faction.HUMANITY) {
                allowedMask |= (existingSiege.activeSubRegionsMask() & 0xF);
            }
            requestedMask &= allowedMask;
        }
        int validRequestedMask = 0;
        for (int sx = 0; sx <= 1; sx++) {
            for (int sz = 0; sz <= 1; sz++) {
                int bit = sz * 2 + sx;
                if ((requestedMask & (1 << bit)) != 0) {
                    RegionData.SubRegionState subState = regions.subRegionAt(payload.regionX(), payload.regionZ(), sx, sz);
                    if (subState.owner() != com.warfront.region.Faction.HUMANITY) {
                        validRequestedMask |= (1 << bit);
                    }
                }
            }
        }

        if (validRequestedMask == 0) {
            Warfront.LOGGER.warn("Rejected attack on region ({}, {}) with zero valid reachable subregions (reqMask={}) from {}.",
                    payload.regionX(), payload.regionZ(), payload.activeSubRegionsMask(), player.getName().getString());
            player.sendSystemMessage(Component.translatable("chat.warfront.attack.no_valid_subregions"));
            return;
        }

        int finalMask = validRequestedMask;
        long startTick = level.getGameTime();

        // Find all bordering regions with an unlost allied subregion edge owned by the attacking faction
        java.util.List<RegionData.SourcePos> sources = new java.util.ArrayList<>();
        int[][] cardinalOffsets = new int[][] { { 0, -1 }, { 0, 1 }, { -1, 0 }, { 1, 0 } };
        for (int[] offset : cardinalOffsets) {
            int nx = payload.regionX() + offset[0];
            int nz = payload.regionZ() + offset[1];
            if (regions.hasFriendlyBorderEdge(payload.regionX(), payload.regionZ(), nx, nz, playerFaction.getId())) {
                sources.add(new RegionData.SourcePos(nx, nz));
            }
        }
        long durationTicks = regions.calculateAttackDurationTicks(payload.regionX(), payload.regionZ(), sources);

        if (existingSiege == null) {
            if (!regions.isPlayerInUnlostFactionSubRegion(player.blockPosition(), playerFaction.getId())) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.attack.must_be_in_friendly_attack"));
                return;
            }

            if (sources.isEmpty()) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.translatable("chat.warfront.attack.bordering_required_attack"));
                return;
            }
        }

        if (existingSiege != null && existingSiege.attacker() == com.warfront.region.Faction.HUMANITY) {
            UUID currentAttackerId = existingSiege.attackerPlayerFactionId();
            if (currentAttackerId != null && !currentAttackerId.equals(playerFaction.getId())) {
                com.warfront.faction.PlayerFaction af = com.warfront.faction.PlayerFactionData.get(level).getFactionById(currentAttackerId);
                Component attackingFactionComp = (af != null) ? Component.literal(af.getName()) : Component.translatable("chat.warfront.faction.another_faction");
                player.sendSystemMessage(Component.translatable("chat.warfront.attack.already_under_siege_by", attackingFactionComp));
                return;
            }
            int conqueredMask = regions.computeConqueredMask(payload.regionX(), payload.regionZ(), playerFaction.getId());
            int cleanExistingMask = existingSiege.activeSubRegionsMask() & ~conqueredMask;
            finalMask = cleanExistingMask | validRequestedMask;
            startTick = existingSiege.startTick();
            durationTicks = existingSiege.durationTicks(); // preserve remaining campaign timer
            if (sources.isEmpty() && existingSiege.sources() != null && !existingSiege.sources().isEmpty()) {
                sources.addAll(existingSiege.sources());
            }
        }

        // Cancel awaiting reinforcement state if present so attack proceeds with degraded stats
        if (regions.hasActiveReinforcement(payload.regionX(), payload.regionZ())) {
            regions.cancelReinforcement(payload.regionX(), payload.regionZ());
        }

        regions.setRegionSiegeWithCampaign(payload.regionX(), payload.regionZ(),
                new RegionData.SiegeCampaign(
                        com.warfront.region.Faction.HUMANITY, payload.regionX(), payload.regionZ(),
                        sources, false, startTick, durationTicks, finalMask, 0L,
                        playerFaction.getId(), null, 0.0F, 0.0F, false));

        // Initialize server-side active campaign mission progress tracking
        float effectiveResistance = regions.calculateEffectiveResistance(payload.regionX(), payload.regionZ());
        float effectiveStability = regions.calculateEffectiveStability(payload.regionX(), payload.regionZ());
        com.warfront.mission.ActiveCampaignMissionManager.startCampaign(
                level, payload.regionX(), payload.regionZ(),
                targetRegion.owner(), targetRegion.baseTier(),
                effectiveResistance, effectiveStability, finalMask);

        Component targetFactionComp = targetRegion.owner().displayName();
        if (sources.size() > 1) {
            regions.addLog(level, payload.regionX(), payload.regionZ(), Component.translatable("log.warfront.flank_attack_launched",
                    playerFaction.getName(), sources.size(), payload.regionX(), payload.regionZ(), targetFactionComp));
            regions.broadcastTitle(level,
                    Component.translatable("title.warfront.flank_assault"),
                    Component.translatable("subtitle.warfront.player_flank_assault", playerFaction.getName(), payload.regionX(), payload.regionZ(), sources.size()));
        } else {
            regions.addLog(level, payload.regionX(), payload.regionZ(), Component.translatable("log.warfront.attack_launched",
                    playerFaction.getName(), payload.regionX(), payload.regionZ(), targetFactionComp));
            regions.broadcastTitle(level,
                    Component.translatable("title.warfront.attack_commenced"),
                    Component.translatable("subtitle.warfront.attack_commenced", playerFaction.getName(), payload.regionX(), payload.regionZ()));
        }

        Warfront.LOGGER.info("Campaign launched/updated: {} ({}) → Region ({}, {}), active mask {}, vectors {}.",
                player.getName().getString(), playerFaction.getName(), payload.regionX(), payload.regionZ(), finalMask, sources.size());

        // Re-send updated Map snapshots to active map terminals
        RequestRegionMapPayload.notifyActiveMapTerminals(level);
    }

    @Override
    public Type<LaunchAttackPayload> type() {
        return TYPE;
    }
}
