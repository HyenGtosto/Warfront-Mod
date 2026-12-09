package com.warfront.faction;

import com.warfront.Warfront;
import com.warfront.network.faction.FactionActionFeedbackPayload;
import com.warfront.network.faction.SyncFactionDataPayload;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.neoforge.network.PacketDistributor;

public final class PlayerFactionData extends SavedData {
    public static final String DATA_FILE_ID = "warfront_player_factions";

    private final Map<UUID, PlayerFaction> factionsById = new HashMap<>();
    private final Map<String, UUID> factionIdByName = new HashMap<>();
    private final Map<UUID, UUID> playerToFactionMap = new HashMap<>();

    public static final Factory<PlayerFactionData> FACTORY = new Factory<>(
            PlayerFactionData::new,
            PlayerFactionData::load
    );

    public static PlayerFactionData get(ServerLevel level) {
        return level.getServer().overworld().getDataStorage().computeIfAbsent(FACTORY, DATA_FILE_ID);
    }

    public static PlayerFactionData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, DATA_FILE_ID);
    }

    public PlayerFactionData() {
    }

    @Nullable
    public PlayerFaction getFactionById(UUID id) {
        return factionsById.get(id);
    }

    public Collection<PlayerFaction> getAllFactions() {
        return Collections.unmodifiableCollection(factionsById.values());
    }

    @Nullable
    public PlayerFaction getFactionByPlayer(UUID playerUuid) {
        UUID factionId = playerToFactionMap.get(playerUuid);
        return factionId != null ? factionsById.get(factionId) : null;
    }

    @Nullable
    public PlayerFaction getFactionByName(String name) {
        if (name == null) return null;
        UUID id = factionIdByName.get(name.trim().toLowerCase(Locale.ROOT));
        return id != null ? factionsById.get(id) : null;
    }

    public boolean createFaction(ServerPlayer player, String name, String description, int color) {
        UUID playerUuid = player.getUUID();
        if (getFactionByPlayer(playerUuid) != null) {
            sendFeedback(player, false, Component.translatable("feedback.warfront.faction.already_in_faction"));
            return false;
        }

        String trimmedName = name != null ? name.trim() : "";
        if (trimmedName.length() < 2 || trimmedName.length() > 24) {
            sendFeedback(player, false, Component.translatable("feedback.warfront.faction.name_length"));
            return false;
        }

        String nameKey = trimmedName.toLowerCase(Locale.ROOT);
        if (factionIdByName.containsKey(nameKey)) {
            sendFeedback(player, false, Component.translatable("feedback.warfront.faction.name_taken", trimmedName));
            return false;
        }

        UUID factionId = UUID.randomUUID();
        PlayerFaction faction = new PlayerFaction(factionId, trimmedName, description, color, playerUuid);
        faction.addMember(new FactionMember(playerUuid, player.getName().getString(), FactionRole.LEADER));
        faction.addChatMessage(FactionChatMessage.createSystem(
                Component.translatable("chat.warfront.faction.sys_created", trimmedName, player.getName().getString())));

        factionsById.put(factionId, faction);
        factionIdByName.put(nameKey, factionId);
        playerToFactionMap.put(playerUuid, factionId);

        setDirty();
        sendFeedback(player, true, Component.translatable("feedback.warfront.faction.created_success", trimmedName));
        syncToPlayer(player);
        return true;
    }

    public boolean requestJoin(ServerPlayer player, String targetFactionName) {
        UUID playerUuid = player.getUUID();
        if (getFactionByPlayer(playerUuid) != null) {
            sendFeedback(player, false, Component.translatable("feedback.warfront.faction.already_in_faction"));
            return false;
        }

        PlayerFaction target = getFactionByName(targetFactionName);
        if (target == null) {
            sendFeedback(player, false, Component.translatable("feedback.warfront.faction.does_not_exist", targetFactionName));
            return false;
        }

        if (target.hasJoinRequest(playerUuid)) {
            sendFeedback(player, false, Component.translatable("feedback.warfront.faction.pending_request_exists", target.getName()));
            return false;
        }

        target.addJoinRequest(playerUuid);
        FactionChatMessage requestMsg = FactionChatMessage.createJoinRequest(playerUuid, player.getName().getString());
        target.addChatMessage(requestMsg);

        setDirty();
        sendFeedback(player, true, Component.translatable("feedback.warfront.faction.join_request_sent", target.getName()));
        syncToFaction(target, player.server);
        return true;
    }

    public boolean acceptJoinRequest(ServerPlayer approver, UUID requesterUuid) {
        PlayerFaction faction = getFactionByPlayer(approver.getUUID());
        if (faction == null) {
            sendFeedback(approver, false, Component.translatable("feedback.warfront.faction.not_in_faction"));
            return false;
        }

        if (!faction.isOwner(approver.getUUID())) {
            sendFeedback(approver, false, Component.translatable("feedback.warfront.faction.owner_only_approve"));
            return false;
        }

        if (!faction.removeJoinRequest(requesterUuid)) {
            sendFeedback(approver, false, Component.translatable("feedback.warfront.faction.no_join_request_found"));
            return false;
        }

        if (playerToFactionMap.containsKey(requesterUuid)) {
            sendFeedback(approver, false, Component.translatable("feedback.warfront.faction.player_already_in_other"));
            setDirty();
            syncToFaction(faction, approver.server);
            return false;
        }

        ServerPlayer requesterPlayer = approver.server.getPlayerList().getPlayer(requesterUuid);
        String requesterName = requesterPlayer != null ? requesterPlayer.getName().getString() : requesterUuid.toString().substring(0, 8);

        // If requester is not online, find their name from previous chat message if possible
        if (requesterPlayer == null) {
            for (FactionChatMessage chat : faction.getChatHistory()) {
                if (chat.type() == FactionMessageType.JOIN_REQUEST && requesterUuid.equals(chat.targetPlayerUuid())) {
                    if (chat.targetPlayerName() != null) {
                        requesterName = chat.targetPlayerName();
                        break;
                    }
                }
            }
        }

        faction.addMember(new FactionMember(requesterUuid, requesterName, FactionRole.MEMBER));
        playerToFactionMap.put(requesterUuid, faction.getId());
        faction.addChatMessage(FactionChatMessage.createSystem(
                Component.translatable("chat.warfront.faction.sys_joined", requesterName)));

        setDirty();
        syncToFaction(faction, approver.server);

        if (requesterPlayer != null) {
            requesterPlayer.sendSystemMessage(Component.translatable("chat.warfront.faction.accepted", faction.getName()));
            syncToPlayer(requesterPlayer);
        }

        return true;
    }

    public boolean invitePlayer(ServerPlayer inviter, String targetPlayerName) {
        PlayerFaction faction = getFactionByPlayer(inviter.getUUID());
        if (faction == null) {
            sendFeedback(inviter, false, Component.translatable("feedback.warfront.faction.not_in_faction"));
            return false;
        }

        ServerPlayer target = inviter.server.getPlayerList().getPlayerByName(targetPlayerName);
        if (target == null) {
            sendFeedback(inviter, false, Component.translatable("feedback.warfront.faction.player_offline", targetPlayerName));
            return false;
        }

        if (getFactionByPlayer(target.getUUID()) != null) {
            sendFeedback(inviter, false, Component.translatable("feedback.warfront.faction.player_already_in_faction", targetPlayerName));
            return false;
        }

        faction.addInvite(target.getUUID());
        faction.addChatMessage(FactionChatMessage.createSystem(
                Component.translatable("chat.warfront.faction.sys_invited", inviter.getName().getString(), targetPlayerName)));

        setDirty();
        sendFeedback(inviter, true, Component.translatable("feedback.warfront.faction.invited_player", targetPlayerName));
        target.sendSystemMessage(Component.translatable("chat.warfront.faction.invited_target", inviter.getName().getString(), faction.getName(), faction.getName()));
        syncToFaction(faction, inviter.server);
        return true;
    }

    public boolean kickPlayer(ServerPlayer kicker, UUID targetUuid) {
        PlayerFaction faction = getFactionByPlayer(kicker.getUUID());
        if (faction == null) {
            sendFeedback(kicker, false, Component.translatable("feedback.warfront.faction.not_in_faction"));
            return false;
        }

        if (!faction.isOwner(kicker.getUUID())) {
            sendFeedback(kicker, false, Component.translatable("feedback.warfront.faction.owner_only_kick"));
            return false;
        }

        if (kicker.getUUID().equals(targetUuid)) {
            sendFeedback(kicker, false, Component.translatable("feedback.warfront.faction.cannot_kick_self"));
            return false;
        }

        FactionMember targetMember = faction.getMember(targetUuid);
        if (targetMember == null) {
            sendFeedback(kicker, false, Component.translatable("feedback.warfront.faction.player_not_in_your_faction"));
            return false;
        }

        faction.removeMember(targetUuid);
        playerToFactionMap.remove(targetUuid);
        faction.addChatMessage(FactionChatMessage.createSystem(
                Component.translatable("chat.warfront.faction.sys_kicked", targetMember.name())));

        setDirty();
        sendFeedback(kicker, true, Component.translatable("feedback.warfront.faction.kicked_player", targetMember.name()));
        syncToFaction(faction, kicker.server);

        ServerPlayer kickedPlayer = kicker.server.getPlayerList().getPlayer(targetUuid);
        if (kickedPlayer != null) {
            kickedPlayer.sendSystemMessage(Component.translatable("chat.warfront.faction.kicked_notify", faction.getName()));
            syncToPlayer(kickedPlayer);
        }

        return true;
    }

    public boolean leaveFaction(ServerPlayer player) {
        UUID playerUuid = player.getUUID();
        PlayerFaction faction = getFactionByPlayer(playerUuid);
        if (faction == null) {
            sendFeedback(player, false, Component.translatable("feedback.warfront.faction.not_in_faction"));
            return false;
        }

        FactionMember member = faction.getMember(playerUuid);
        String playerName = member != null ? member.name() : player.getName().getString();

        if (faction.isOwner(playerUuid)) {
            // Owner is leaving
            if (faction.getMembers().size() <= 1) {
                // Last member -> disband
                return disbandFaction(player);
            } else {
                // Transfer ownership to another member
                UUID newOwnerUuid = null;
                for (UUID otherId : faction.getMembers().keySet()) {
                    if (!otherId.equals(playerUuid)) {
                        newOwnerUuid = otherId;
                        break;
                    }
                }
                if (newOwnerUuid != null) {
                    faction.setOwnerId(newOwnerUuid);
                    FactionMember oldLeader = faction.getMember(newOwnerUuid);
                    faction.addMember(new FactionMember(newOwnerUuid, oldLeader.name(), FactionRole.LEADER));
                    faction.addChatMessage(FactionChatMessage.createSystem(
                            Component.translatable("chat.warfront.faction.sys_leadership_transferred", oldLeader.name())));
                }
            }
        }

        faction.removeMember(playerUuid);
        playerToFactionMap.remove(playerUuid);
        faction.addChatMessage(FactionChatMessage.createSystem(
                Component.translatable("chat.warfront.faction.sys_left", playerName)));

        setDirty();
        sendFeedback(player, true, Component.translatable("feedback.warfront.faction.left_faction", faction.getName()));
        syncToPlayer(player);
        syncToFaction(faction, player.server);
        return true;
    }

    public boolean disbandFaction(ServerPlayer owner) {
        PlayerFaction faction = getFactionByPlayer(owner.getUUID());
        if (faction == null) {
            sendFeedback(owner, false, Component.translatable("feedback.warfront.faction.not_in_faction"));
            return false;
        }

        if (!faction.isOwner(owner.getUUID())) {
            sendFeedback(owner, false, Component.translatable("feedback.warfront.faction.owner_only_disband"));
            return false;
        }

        String name = faction.getName();
        factionsById.remove(faction.getId());
        factionIdByName.remove(name.toLowerCase(Locale.ROOT));

        List<UUID> memberUuids = new ArrayList<>(faction.getMembers().keySet());
        for (UUID memberUuid : memberUuids) {
            playerToFactionMap.remove(memberUuid);
            ServerPlayer memberPlayer = owner.server.getPlayerList().getPlayer(memberUuid);
            if (memberPlayer != null) {
                memberPlayer.sendSystemMessage(Component.translatable("chat.warfront.faction.disbanded_notify", name));
                syncToPlayer(memberPlayer);
            }
        }

        // Return all regions owned by that faction to unowned state and delete all attack campaigns
        ServerLevel overworld = owner.server.overworld();
        if (overworld != null) {
            com.warfront.region.RegionData regionData = com.warfront.region.RegionData.get(overworld);

            // 1. Instantly delete all attack campaigns started by this faction (and any field battles it participates in)
            List<Long> siegesToCancel = new ArrayList<>();
            for (Map.Entry<Long, com.warfront.region.RegionData.SiegeCampaign> entry : regionData.getActiveSieges().entrySet()) {
                com.warfront.region.RegionData.SiegeCampaign siege = entry.getValue();
                boolean isAttacker = siege.attackerPlayerFactionId() != null && siege.attackerPlayerFactionId().equals(faction.getId());
                boolean isDefender = siege.defenderPlayerFactionId() != null && siege.defenderPlayerFactionId().equals(faction.getId());
                if (isAttacker || isDefender) {
                    siegesToCancel.add(entry.getKey());
                }
            }

            for (long regKey : siegesToCancel) {
                int srx = net.minecraft.world.level.ChunkPos.getX(regKey);
                int srz = net.minecraft.world.level.ChunkPos.getZ(regKey);
                com.warfront.region.RegionData.SiegeCampaign sc = regionData.getActiveSieges().remove(regKey);
                regionData.setRegionSiege(srx, srz, false);
                com.warfront.mission.ActiveCampaignMissionManager.clearCampaign(overworld, srx, srz);
                regionData.revertRegionSubRegionsToOwner(overworld, srx, srz);
                if (sc != null && sc.isFieldBattle()) {
                    com.warfront.mission.FieldBattleManager.clearHudForFieldBattle(overworld, srx, srz, sc.attackerPlayerFactionId(), sc.defenderPlayerFactionId());
                }
                regionData.addLog(overworld, srx, srz,
                        Component.translatable("log.warfront.faction_disband_campaign_cancelled", srx, srz));
            }

            // 2. Revert any owned regions to unowned
            List<com.warfront.region.RegionData.Region> ownedRegions = regionData.getRegionsOwnedBy(faction.getId());
            for (com.warfront.region.RegionData.Region reg : ownedRegions) {
                regionData.unclaim(overworld, reg.x(), reg.z());
            }

            if (!ownedRegions.isEmpty() || !siegesToCancel.isEmpty()) {
                com.warfront.network.RequestRegionMapPayload.notifyActiveMapTerminals(overworld);
                regionData.addFactionLog(overworld, faction.getId(), Component.translatable("log.warfront.faction_disbanded",
                        name, ownedRegions.size(), siegesToCancel.size()));
            }
        }

        setDirty();
        sendFeedback(owner, true, Component.translatable("feedback.warfront.faction.disbanded", name));
        return true;
    }

    public boolean updateFactionSettings(ServerPlayer owner, String newName, String newDesc, int newColor) {
        PlayerFaction faction = getFactionByPlayer(owner.getUUID());
        if (faction == null) {
            sendFeedback(owner, false, Component.translatable("feedback.warfront.faction.not_in_faction"));
            return false;
        }

        if (!faction.isOwner(owner.getUUID())) {
            sendFeedback(owner, false, Component.translatable("feedback.warfront.faction.owner_only_settings"));
            return false;
        }

        String trimmedName = newName != null ? newName.trim() : "";
        if (trimmedName.length() < 2 || trimmedName.length() > 24) {
            sendFeedback(owner, false, Component.translatable("feedback.warfront.faction.name_length"));
            return false;
        }

        if (!trimmedName.equalsIgnoreCase(faction.getName())) {
            String nameKey = trimmedName.toLowerCase(Locale.ROOT);
            if (factionIdByName.containsKey(nameKey)) {
                sendFeedback(owner, false, Component.translatable("feedback.warfront.faction.name_taken", trimmedName));
                return false;
            }
            factionIdByName.remove(faction.getName().toLowerCase(Locale.ROOT));
            factionIdByName.put(nameKey, faction.getId());
            faction.setName(trimmedName);
        }

        faction.setDescription(newDesc != null ? newDesc.trim() : "");
        faction.setColor(newColor);
        faction.addChatMessage(FactionChatMessage.createSystem(
                Component.translatable("chat.warfront.faction.sys_settings_updated")));

        setDirty();
        sendFeedback(owner, true, Component.translatable("feedback.warfront.faction.settings_updated"));
        syncToFaction(faction, owner.server);
        return true;
    }

    public boolean sendChatMessage(ServerPlayer sender, String message) {
        PlayerFaction faction = getFactionByPlayer(sender.getUUID());
        if (faction == null) {
            sendFeedback(sender, false, Component.translatable("feedback.warfront.faction.not_in_faction"));
            return false;
        }

        String trimmed = message != null ? message.trim() : "";
        if (trimmed.isEmpty()) {
            return false;
        }

        faction.addChatMessage(FactionChatMessage.createChat(sender.getUUID(), sender.getName().getString(), trimmed));
        setDirty();
        syncToFaction(faction, sender.server);
        return true;
    }

    public void syncToPlayer(ServerPlayer player) {
        PlayerFaction faction = getFactionByPlayer(player.getUUID());
        if (faction == null) {
            PacketDistributor.sendToPlayer(player, SyncFactionDataPayload.createEmpty());
        } else {
            PacketDistributor.sendToPlayer(player, SyncFactionDataPayload.fromFaction(faction));
        }
    }

    public void syncToFaction(PlayerFaction faction, MinecraftServer server) {
        SyncFactionDataPayload payload = SyncFactionDataPayload.fromFaction(faction);
        for (UUID memberUuid : faction.getMembers().keySet()) {
            ServerPlayer memberPlayer = server.getPlayerList().getPlayer(memberUuid);
            if (memberPlayer != null) {
                PacketDistributor.sendToPlayer(memberPlayer, payload);
            }
        }
    }

    private void sendFeedback(ServerPlayer player, boolean success, Component message) {
        PacketDistributor.sendToPlayer(player, new FactionActionFeedbackPayload(success, message));
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag factionsTag = new ListTag();
        for (PlayerFaction faction : factionsById.values()) {
            factionsTag.add(faction.toNbt(registries));
        }
        tag.put("factions", factionsTag);

        CompoundTag mappingsTag = new CompoundTag();
        for (Map.Entry<UUID, UUID> entry : playerToFactionMap.entrySet()) {
            mappingsTag.putUUID(entry.getKey().toString(), entry.getValue());
        }
        tag.put("player_mappings", mappingsTag);

        return tag;
    }

    public static PlayerFactionData load(CompoundTag tag, HolderLookup.Provider registries) {
        PlayerFactionData data = new PlayerFactionData();

        ListTag factionsTag = tag.getList("factions", Tag.TAG_COMPOUND);
        for (int i = 0; i < factionsTag.size(); i++) {
            CompoundTag fTag = factionsTag.getCompound(i);
            PlayerFaction faction = PlayerFaction.fromNbt(fTag, registries);
            data.factionsById.put(faction.getId(), faction);
            data.factionIdByName.put(faction.getName().toLowerCase(Locale.ROOT), faction.getId());
        }

        if (tag.contains("player_mappings", Tag.TAG_COMPOUND)) {
            CompoundTag mappingsTag = tag.getCompound("player_mappings");
            for (String key : mappingsTag.getAllKeys()) {
                try {
                    UUID playerUuid = UUID.fromString(key);
                    UUID factionId = mappingsTag.getUUID(key);
                    if (data.factionsById.containsKey(factionId)) {
                        data.playerToFactionMap.put(playerUuid, factionId);
                    }
                } catch (Exception ignored) {
                }
            }
        } else {
            // Rebuild from factions
            for (PlayerFaction faction : data.factionsById.values()) {
                for (UUID memberUuid : faction.getMembers().keySet()) {
                    data.playerToFactionMap.put(memberUuid, faction.getId());
                }
            }
        }

        return data;
    }
}
