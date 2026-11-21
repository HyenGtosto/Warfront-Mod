package com.warfront.event;

import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.ActiveSubRegionProgress;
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

    // Tracks if player currently has the active mission HUD open
    private static final Map<UUID, Boolean> PLAYER_IN_ACTIVE_MISSION = new ConcurrentHashMap<>();

    // Throttles projectile shield-raise AABB scan to at most once every 10 ticks per player
    private static final Map<UUID, Long> LAST_PROJECTILE_ALERT_TICK = new ConcurrentHashMap<>();

    private RegionTriggerEvents() {
    }

    public static void clearAll() {
        LAST_PLAYER_CHUNK.clear();
        PLAYER_IN_ACTIVE_MISSION.clear();
        LAST_PROJECTILE_ALERT_TICK.clear();
    }

    public static void removePlayer(UUID uuid) {
        if (uuid == null) return;
        LAST_PLAYER_CHUNK.remove(uuid);
        PLAYER_IN_ACTIVE_MISSION.remove(uuid);
        LAST_PROJECTILE_ALERT_TICK.remove(uuid);
    }

    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !(player.level() instanceof ServerLevel level)) {
            return;
        }

        UUID playerUUID = player.getUUID();
        if (level.dimension() != net.minecraft.world.level.Level.OVERWORLD) {
            if (Boolean.TRUE.equals(PLAYER_IN_ACTIVE_MISSION.put(playerUUID, false))) {
                PacketDistributor.sendToPlayer(player, ActiveMissionHudPayload.empty());
            }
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
        int sx = subPos.subX();
        int sz = subPos.subZ();

        // 1. Chunk entry trigger for unlocking map regions & tracking world owner's last location
        if (previousChunkLong == null || !previousChunkLong.equals(currentChunkLong)) {
            RegionData regions = RegionData.get(level);
            regions.updateOwnerLocation(player);
            regions.unlock3x3AroundForPlayer(playerUUID, rx, rz);
        }

        // 2. Periodic in-war mission HUD synchronization (every 20 ticks / 1 second)
        if (player.tickCount % 20 == 0) {
            ActiveSubRegionProgress progress =
                    ActiveCampaignMissionManager.getActiveProgress(rx, rz, sx, sz);

            // Proximity check: If current subregion has no active mission, check 3x3 subregion footprint of active missions
            if (progress == null || progress.isCompleted()) {
                for (Map.Entry<Long, Map<Integer, ActiveSubRegionProgress>> regEntry :
                        ActiveCampaignMissionManager.getAllActiveMissions().entrySet()) {
                    int cRx = ChunkPos.getX(regEntry.getKey());
                    int cRz = ChunkPos.getZ(regEntry.getKey());
                    if (Math.abs(cRx - rx) <= 1 && Math.abs(cRz - rz) <= 1) {
                        for (ActiveSubRegionProgress candidate : regEntry.getValue().values()) {
                            if (candidate != null && !candidate.isCompleted()) {
                                if (ActiveCampaignMissionManager.isPlayerIn3x3SubRegionRange(player, candidate.regionX(), candidate.regionZ(), candidate.subX(), candidate.subZ())) {
                                    progress = candidate;
                                    rx = candidate.regionX();
                                    rz = candidate.regionZ();
                                    sx = candidate.subX();
                                    sz = candidate.subZ();
                                    break;
                                }
                            }
                        }
                        if (progress != null && !progress.isCompleted()) break;
                    }
                }
            }

            if (progress != null && !progress.isCompleted()) {
                // Send HUD synchronization packet
                RegionData regions = RegionData.get(level);
                RegionData.SiegeCampaign siege = regions.getSiege(rx, rz);
                long remainingTicks = 0L;
                if (siege != null) {
                    long elapsed = level.getGameTime() - siege.startTick();
                    remainingTicks = Math.max(0L, siege.durationTicks() - elapsed);
                }
                boolean isDefense = (siege != null && siege.attacker() != Faction.HUMANITY);

                PacketDistributor.sendToPlayer(player, ActiveMissionHudPayload.fromProgress(progress, remainingTicks, isDefense));
                PLAYER_IN_ACTIVE_MISSION.put(playerUUID, true);
            } else {
                // If player was previously inside an active mission, hide the HUD
                if (Boolean.TRUE.equals(PLAYER_IN_ACTIVE_MISSION.put(playerUUID, false))) {
                    PacketDistributor.sendToPlayer(player, ActiveMissionHudPayload.empty());
                }
            }
        }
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
                }
            } else if (event.getLevel() instanceof net.minecraft.server.level.ServerLevel serverLevel) {
                if (com.warfront.region.base.hq.HQSquadPatrolManager.onManagedMobJoin(mob, serverLevel)
                        || com.warfront.spawn.AttackRoamerManager.onManagedMobJoin(mob, serverLevel)
                        || com.warfront.spawn.SubregionPatrolManager.onManagedMobJoin(mob, serverLevel)) {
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
