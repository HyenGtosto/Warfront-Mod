package com.warfront.event;

import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
import com.warfront.mission.MissionType;
import com.warfront.network.ActiveMissionHudPayload;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class RegionTriggerEvents {
    // Tracks last known chunk position per player to detect chunk entry
    private static final Map<UUID, Long> LAST_PLAYER_CHUNK = new ConcurrentHashMap<>();

    // Tracks last known subregion per player to trigger immediate HUD sync on entrance/exit
    private static final Map<UUID, SubRegionPos> LAST_PLAYER_SUBREGION = new ConcurrentHashMap<>();

    // Tracks if player currently has the active mission HUD open
    private static final Map<UUID, Boolean> PLAYER_IN_ACTIVE_MISSION = new ConcurrentHashMap<>();

    // Throttles projectile shield-raise AABB scan to at most once every 10 ticks per player
    private static final Map<UUID, Long> LAST_PROJECTILE_ALERT_TICK = new ConcurrentHashMap<>();

    private RegionTriggerEvents() {
    }

    public static void clearAll() {
        LAST_PLAYER_CHUNK.clear();
        LAST_PLAYER_SUBREGION.clear();
        PLAYER_IN_ACTIVE_MISSION.clear();
        LAST_PROJECTILE_ALERT_TICK.clear();
    }

    public static void removePlayer(UUID uuid) {
        if (uuid == null) return;
        LAST_PLAYER_CHUNK.remove(uuid);
        LAST_PLAYER_SUBREGION.remove(uuid);
        PLAYER_IN_ACTIVE_MISSION.remove(uuid);
        LAST_PROJECTILE_ALERT_TICK.remove(uuid);
    }

    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !(player.level() instanceof ServerLevel level)) {
            return;
        }

        UUID playerUUID = player.getUUID();
        if (level.dimension() != net.minecraft.world.level.Level.OVERWORLD) {
            LAST_PLAYER_SUBREGION.remove(playerUUID);
            syncPlayerHud(level, player, false);
            return;
        }

        ChunkPos currentChunk = player.chunkPosition();
        long currentChunkLong = currentChunk.toLong();
        Long previousChunkLong = LAST_PLAYER_CHUNK.put(playerUUID, currentChunkLong);

        int chunkX = currentChunk.x;
        int chunkZ = currentChunk.z;
        SubRegionPos subPos = SubRegionPos.fromChunk(chunkX, chunkZ);
        int rx = subPos.regionX();
        int rz = subPos.regionZ();

        SubRegionPos previousSubPos = LAST_PLAYER_SUBREGION.put(playerUUID, subPos);
        boolean subregionChanged = (previousSubPos == null || !previousSubPos.equals(subPos));

        // 1. Chunk entry trigger for unlocking map regions & tracking world owner's last location
        if (previousChunkLong == null || !previousChunkLong.equals(currentChunkLong)) {
            RegionData regions = RegionData.get(level);
            regions.updateOwnerLocation(player);
            regions.unlock3x3AroundForPlayer(playerUUID, rx, rz);
        }

        // 2. Immediate HUD sync on subregion entrance/exit + 20-tick periodic timer refresh
        if (subregionChanged || player.tickCount % 20 == 0) {
            syncPlayerHud(level, player, false);
        }
    }

    /**
     * Authoritatively resolves and synchronizes the active mission HUD for a single player:
     * exact subregion mission takes priority, otherwise falls back to the nearest uncompleted
     * mission in 3x3 subregion range. Yields to active PvP Field Battles managed by FieldBattleManager.
     */
    public static void syncPlayerHud(ServerLevel level, ServerPlayer player, boolean forceFlushIfEmpty) {
        if (level == null || player == null) {
            return;
        }

        UUID playerUUID = player.getUUID();
        if (level.dimension() != net.minecraft.world.level.Level.OVERWORLD) {
            Boolean prev = PLAYER_IN_ACTIVE_MISSION.put(playerUUID, false);
            if (Boolean.TRUE.equals(prev) || forceFlushIfEmpty) {
                PacketDistributor.sendToPlayer(player, ActiveMissionHudPayload.empty());
            }
            return;
        }

        ChunkPos currentChunk = player.chunkPosition();
        SubRegionPos subPos = SubRegionPos.fromChunk(currentChunk.x, currentChunk.z);
        int rx = subPos.regionX();
        int rz = subPos.regionZ();
        int sx = subPos.subX();
        int sz = subPos.subZ();

        RegionData regions = RegionData.get(level);
        if (regions != null) {
            RegionData.SiegeCampaign currentSiege = regions.getSiege(rx, rz);
            if (currentSiege != null && currentSiege.isFieldBattle()) {
                PLAYER_IN_ACTIVE_MISSION.put(playerUUID, false);
                return;
            }
        }

        ActiveSubRegionProgress progress = ActiveCampaignMissionManager.getActiveProgress(rx, rz, sx, sz);
        if (progress == null || progress.isCompleted()) {
            progress = findNearestMissionIn3x3Range(player, rx, rz);
        }

        if (progress != null && !progress.isCompleted()) {
            RegionData.SiegeCampaign siege = (regions != null) ? regions.getSiege(progress.regionX(), progress.regionZ()) : null;
            long remainingTicks = 0L;
            if (siege != null) {
                long elapsed = level.getGameTime() - siege.startTick();
                remainingTicks = Math.max(0L, siege.durationTicks() - elapsed);
            }
            boolean isDefense = (siege != null && siege.attacker() != Faction.HUMANITY);

            PacketDistributor.sendToPlayer(player, ActiveMissionHudPayload.fromProgress(progress, remainingTicks, isDefense));
            PLAYER_IN_ACTIVE_MISSION.put(playerUUID, true);
        } else {
            Boolean prev = PLAYER_IN_ACTIVE_MISSION.put(playerUUID, false);
            if (Boolean.TRUE.equals(prev) || forceFlushIfEmpty) {
                PacketDistributor.sendToPlayer(player, ActiveMissionHudPayload.empty());
            }
        }
    }

    private static ActiveSubRegionProgress findNearestMissionIn3x3Range(ServerPlayer player, int playerRX, int playerRZ) {
        ActiveSubRegionProgress best = null;
        double bestDistSq = Double.MAX_VALUE;
        double px = player.getX();
        double pz = player.getZ();

        for (Map.Entry<Long, Map<Integer, ActiveSubRegionProgress>> regEntry :
                ActiveCampaignMissionManager.getAllActiveMissions().entrySet()) {
            int cRx = ChunkPos.getX(regEntry.getKey());
            int cRz = ChunkPos.getZ(regEntry.getKey());
            if (Math.abs(cRx - playerRX) > 1 || Math.abs(cRz - playerRZ) > 1) {
                continue;
            }
            for (ActiveSubRegionProgress candidate : regEntry.getValue().values()) {
                if (candidate == null || candidate.isCompleted()) {
                    continue;
                }
                if (!ActiveCampaignMissionManager.isPlayerIn3x3SubRegionRange(
                        player, candidate.regionX(), candidate.regionZ(), candidate.subX(), candidate.subZ())) {
                    continue;
                }
                double centerX;
                double centerZ;
                if (candidate.missionType() == MissionType.FIELD_BATTLE || candidate.subX() < 0 || candidate.subZ() < 0) {
                    centerX = candidate.regionX() * 128.0D + 64.0D;
                    centerZ = candidate.regionZ() * 128.0D + 64.0D;
                } else {
                    centerX = candidate.regionX() * 128.0D + candidate.subX() * 64.0D + 32.0D;
                    centerZ = candidate.regionZ() * 128.0D + candidate.subZ() * 64.0D + 32.0D;
                }
                double dx = px - centerX;
                double dz = pz - centerZ;
                double distSq = dx * dx + dz * dz;
                if (best == null || distSq < bestDistSq || (distSq == bestDistSq && isEarlierCoord(candidate, best))) {
                    best = candidate;
                    bestDistSq = distSq;
                }
            }
        }
        return best;
    }

    private static boolean isEarlierCoord(ActiveSubRegionProgress a, ActiveSubRegionProgress b) {
        if (a.regionX() != b.regionX()) return a.regionX() < b.regionX();
        if (a.regionZ() != b.regionZ()) return a.regionZ() < b.regionZ();
        if (a.subX() != b.subX()) return a.subX() < b.subX();
        return a.subZ() < b.subZ();
    }

    public static void onEntityJoin(net.neoforged.neoforge.event.entity.EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) {
            return;
        }
        if (event.getEntity() instanceof net.minecraft.world.entity.Mob mob) {
            if (mob.getPersistentData().getBoolean("warfront_garrison")) {
                if (com.warfront.region.base.garrison.BaseGarrisonManager.onGarrisonMobJoin(mob, event.getLevel())) {
                    event.setCanceled(true);
                    return;
                }
            } else if (mob.getPersistentData().getBoolean("isMissionMob")) {
                if (!mob.getPersistentData().hasUUID("missionInstanceId")) {
                    event.setCanceled(true);
                    mob.discard();
                    return;
                }
                java.util.UUID missionId = mob.getPersistentData().getUUID("missionInstanceId");
                int rx = mob.getPersistentData().getInt("originRegionX");
                int rz = mob.getPersistentData().getInt("originRegionZ");
                int sx = mob.getPersistentData().getInt("originSubX");
                int sz = mob.getPersistentData().getInt("originSubZ");
                if (!com.warfront.mission.ActiveCampaignMissionManager.isMissionInstanceActive(missionId, rx, rz, sx, sz)) {
                    int factionId = mob.getPersistentData().getInt("faction");
                    com.warfront.region.Faction faction = com.warfront.region.Faction.byId(factionId);
                    com.warfront.spawn.MissionEntityTracker.registerMissionEntity(mob, missionId, rx, rz, sx, sz, faction);
                } else if (mob instanceof com.warfront.entity.PillagerRiflemanEntity rifleman
                        && rifleman.isArcticHuntSniper()
                        && !rifleman.hasArcticSniperGoal()) {
                    com.warfront.mission.biome.TundraSniperHuntMissionHandler.configureArcticSniper(rifleman, rx, rz, sx, sz);
                }
            } else if (event.getLevel() instanceof net.minecraft.server.level.ServerLevel serverLevel) {
                net.minecraft.nbt.CompoundTag mobData = mob.getPersistentData();
                boolean rejectMob;
                if (mobData.getBoolean("isHQSquadMob") || mob.getTags().contains("warfront_hq_patrol")) {
                    rejectMob = com.warfront.region.base.hq.HQSquadPatrolManager.onManagedMobJoin(mob, serverLevel);
                } else if (mobData.getBoolean("isAttackRoamer") || mob.getTags().contains("warfront_attack_roamer")) {
                    rejectMob = com.warfront.spawn.AttackRoamerManager.onManagedMobJoin(mob, serverLevel);
                } else {
                    rejectMob = com.warfront.spawn.SubregionPatrolManager.onManagedMobJoin(mob, serverLevel);
                }
                if (rejectMob) {
                    event.setCanceled(true);
                    mob.discard();
                    return;
                }
            }
            if (event.getLevel() instanceof net.minecraft.server.level.ServerLevel serverLevel) {
                com.warfront.spawn.WinterHazardHelper.onMobJoin(mob, serverLevel);
            }
        }

        if (!event.getLevel().isClientSide() && event.getEntity() instanceof net.minecraft.world.entity.projectile.Projectile projectile) {
            if (projectile.getOwner() instanceof net.minecraft.world.entity.player.Player player) {
                long gameTime = event.getLevel().getGameTime();
                Long lastAlert = LAST_PROJECTILE_ALERT_TICK.get(player.getUUID());
                if (lastAlert == null || gameTime - lastAlert >= 10L) {
                    LAST_PROJECTILE_ALERT_TICK.put(player.getUUID(), gameTime);
                    java.util.List<com.warfront.entity.PillagerWarriorEntity> warriors = event.getLevel().getEntitiesOfClass(
                            com.warfront.entity.PillagerWarriorEntity.class,
                            projectile.getBoundingBox().inflate(24.0D),
                            w -> w.isAlive()
                    );
                    for (com.warfront.entity.PillagerWarriorEntity warrior : warriors) {
                        warrior.raiseShield(80);
                        if (warrior.getTarget() == null) {
                            warrior.setTarget(player);
                        }
                        warrior.getLookControl().setLookAt(player, 60.0F, 60.0F);
                    }
                }
            }
        }
    }

    public static void onLivingIncomingDamage(net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent event) {
        if (event.getEntity().getTags().contains("warfront_convoy_horse")
                || event.getEntity() instanceof com.warfront.entity.SupplyWagonCartEntity
                || event.getEntity() instanceof com.warfront.entity.SupplyWagonExtensionEntity) {
            net.minecraft.world.damagesource.DamageSource source = event.getSource();
            if (source.is(net.minecraft.world.damagesource.DamageTypes.FALL)
                    || source.is(net.minecraft.world.damagesource.DamageTypes.IN_WALL)
                    || source.is(net.minecraft.world.damagesource.DamageTypes.CRAMMING)
                    || source.is(net.minecraft.world.damagesource.DamageTypes.FLY_INTO_WALL)
                    || source.is(net.minecraft.world.damagesource.DamageTypes.FALLING_BLOCK)) {
                event.setCanceled(true);
            }
        }
    }
}
