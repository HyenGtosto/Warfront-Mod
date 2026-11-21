package com.warfront.spawn;

import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.region.Faction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Authoritative lifecycle manager for mission-specific wave enemies.
 *
 * Distinct from roaming/wandering exploration mobs:
 * - Governed strictly by their specific mission instance (missionInstanceId).
 * - When active: Stays active within 64 blocks of a player; despawns if distance > 64 blocks.
 * - When terminal (cleared, abandoned, cancelled, expired):
 *     - If distance > 64 blocks: despawns immediately.
 *     - If distance <= 64 blocks: despawns one-by-one at a staggered rate (~1.5s interval) with POOF particles.
 */
public final class MissionEntityTracker {

    /** How often (in server ticks) mission mob lifecycle evaluation runs (30 ticks = 1.5 seconds). */
    private static final int EVAL_INTERVAL_TICKS = 30;

    /** Leash radius in blocks beyond which active mission mobs despawn. */
    public static final double ACTIVE_MISSION_DESPAWN_RADIUS_SQ = 64.0D * 64.0D;

    public record TrackedMissionMob(
            UUID entityUuid,
            UUID missionInstanceId,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            Faction faction,
            long registeredTick,
            boolean terminal
    ) {}

    private static final Map<UUID, TrackedMissionMob> TRACKED_MISSION_MOBS = new ConcurrentHashMap<>();

    private MissionEntityTracker() {
    }

    public static void clearAll() {
        TRACKED_MISSION_MOBS.clear();
    }

    /**
     * Registers a newly spawned mission entity with its authoritative mission instance metadata.
     */
    public static void registerMissionEntity(
            Entity entity,
            UUID missionInstanceId,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            Faction faction
    ) {
        registerMissionEntityInternal(entity, missionInstanceId, regionX, regionZ, subX, subZ, faction, false);
    }

    /**
     * Marks a mission entity for staggered one-by-one POOF terminal dispersal on mission end.
     */
    public static void markTerminal(
            Entity entity,
            UUID missionInstanceId,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            Faction faction
    ) {
        if (entity != null) {
            entity.getPersistentData().remove("preventActiveDespawn");
        }
        registerMissionEntityInternal(entity, missionInstanceId, regionX, regionZ, subX, subZ, faction, true);
    }

    private static void registerMissionEntityInternal(
            Entity entity,
            UUID missionInstanceId,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            Faction faction,
            boolean terminal
    ) {
        if (entity == null || missionInstanceId == null) {
            return;
        }
        // Persistent base garrison mobs are managed exclusively by BaseGarrisonManager, never wave-culling
        if (entity.getPersistentData().getBoolean("warfront_garrison") || entity.getTags().contains("warfront_garrison")) {
            return;
        }
        if (entity instanceof Mob mob) {
            mob.setNoAi(false);
        }
        TRACKED_MISSION_MOBS.put(entity.getUUID(), new TrackedMissionMob(
                entity.getUUID(),
                missionInstanceId,
                regionX,
                regionZ,
                subX,
                subZ,
                faction,
                entity.level().getGameTime(),
                terminal
        ));
    }

    /**
     * Registers a newly spawned mission mob with its authoritative mission instance metadata.
     */
    public static void registerMissionMob(
            Mob mob,
            UUID missionInstanceId,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            Faction faction
    ) {
        registerMissionEntity(mob, missionInstanceId, regionX, regionZ, subX, subZ, faction);
    }

    /**
     * Unregisters a tracked entity UUID from tracking.
     */
    public static void unregisterMissionMob(UUID entityUuid) {
        if (entityUuid != null) {
            TRACKED_MISSION_MOBS.remove(entityUuid);
        }
    }

    /**
     * Registers a tracked entity UUID even if its entity object is currently unloaded.
     */
    public static void registerMissionEntityUuid(
            UUID entityUuid,
            UUID missionInstanceId,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            Faction faction,
            long gameTime
    ) {
        if (entityUuid == null || missionInstanceId == null) {
            return;
        }
        TRACKED_MISSION_MOBS.compute(entityUuid, (id, prev) -> new TrackedMissionMob(
                entityUuid,
                missionInstanceId,
                regionX,
                regionZ,
                subX,
                subZ,
                faction,
                gameTime,
                prev != null && prev.terminal()
        ));
    }

    /**
     * Marks an unloaded mission entity UUID for staggered one-by-one POOF terminal dispersal once reloaded.
     */
    public static void markTerminalUuid(
            UUID entityUuid,
            UUID missionInstanceId,
            int regionX,
            int regionZ,
            int subX,
            int subZ,
            Faction faction,
            long gameTime
    ) {
        if (entityUuid == null || missionInstanceId == null) {
            return;
        }
        TRACKED_MISSION_MOBS.put(entityUuid, new TrackedMissionMob(
                entityUuid,
                missionInstanceId,
                regionX,
                regionZ,
                subX,
                subZ,
                faction,
                gameTime,
                true
        ));
    }

    /**
     * Counts how many mobs belonging to a specific mission instance are currently alive in the level.
     */
    public static int getLivingMissionMobCount(UUID missionInstanceId, ServerLevel level) {
        if (missionInstanceId == null || level == null || TRACKED_MISSION_MOBS.isEmpty()) {
            return 0;
        }
        int living = 0;
        for (TrackedMissionMob item : TRACKED_MISSION_MOBS.values()) {
            if (missionInstanceId.equals(item.missionInstanceId())) {
                Entity entity = level.getEntity(item.entityUuid());
                if (entity != null && entity.isAlive()) {
                    living++;
                }
            }
        }
        return living;
    }

    /**
     * Server tick evaluation hook for mission-specific entity lifecycle.
     */
    public static void onServerTick(ServerTickEvent.Post event) {
        ServerLevel level = event.getServer().overworld();
        if (level == null || TRACKED_MISSION_MOBS.isEmpty()) {
            return;
        }

        long gameTime = level.getGameTime();
        boolean checkActiveLeash = (gameTime % EVAL_INTERVAL_TICKS == 0);
        boolean checkTerminalDispersal = (gameTime % 50 == 0); // 50 ticks = 2.5s per entity dispersal

        if (!checkActiveLeash && !checkTerminalDispersal) {
            return;
        }

        List<ServerPlayer> players = event.getServer().getPlayerList().getPlayers();
        if (players.isEmpty()) {
            return;
        }

        // Group tracked entities into active vs. terminal batches keyed per mission instance
        Map<UUID, List<TrackedMissionMob>> activeByMission = new HashMap<>();
        Map<UUID, List<TrackedMissionMob>> terminalByMission = new HashMap<>();
        List<UUID> deadOrInvalid = new ArrayList<>();

        for (TrackedMissionMob tracked : TRACKED_MISSION_MOBS.values()) {
            Entity entity = level.getEntity(tracked.entityUuid());
            if (entity != null) {
                if (!entity.isAlive()) {
                    deadOrInvalid.add(tracked.entityUuid());
                    continue;
                }
                boolean isInstanceActive = !tracked.terminal() && ActiveCampaignMissionManager.isMissionInstanceActive(
                        tracked.missionInstanceId(), tracked.regionX(), tracked.regionZ(), tracked.subX(), tracked.subZ());
                if (isInstanceActive) {
                    activeByMission.computeIfAbsent(tracked.missionInstanceId(), k -> new ArrayList<>()).add(tracked);
                } else {
                    terminalByMission.computeIfAbsent(tracked.missionInstanceId(), k -> new ArrayList<>()).add(tracked);
                }
            }
            // Note: If entity == null, its chunk is currently unloaded. Do NOT purge it so it will be cleaned up when loaded!
        }

        for (UUID invalidUuid : deadOrInvalid) {
            TRACKED_MISSION_MOBS.remove(invalidUuid);
        }

        // CASE A: Active mission instances -> 64-block leash
        if (checkActiveLeash) {
            for (List<TrackedMissionMob> group : activeByMission.values()) {
                for (TrackedMissionMob item : group) {
                    Entity entity = level.getEntity(item.entityUuid());
                    if (entity == null || !entity.isAlive()) {
                        TRACKED_MISSION_MOBS.remove(item.entityUuid());
                        continue;
                    }
                    // Persistent base garrison mobs are never culled by mission distance or terminal wave cleanup
                    if (entity.getPersistentData().getBoolean("warfront_garrison") || entity.getTags().contains("warfront_garrison")) {
                        TRACKED_MISSION_MOBS.remove(item.entityUuid());
                        continue;
                    }

                    // Objective/target mobs marked with preventActiveDespawn stay alive at post until mission ends
                    if (entity.getPersistentData().getBoolean("preventActiveDespawn")) {
                        if (entity instanceof Mob mob) {
                            mob.setNoAi(false);
                        }
                        continue;
                    }

                    double minDistSq = getMinDistanceSqToPlayers(entity, players, level);
                    if (minDistSq > ACTIVE_MISSION_DESPAWN_RADIUS_SQ) {
                        // Despawn distant generic active mission mob so new wave can spawn closer to combat
                        entity.discard();
                        TRACKED_MISSION_MOBS.remove(item.entityUuid());
                    } else if (entity instanceof Mob mob) {
                        // Keep mob combat-ready
                        mob.setNoAi(false);
                    }
                }
            }
        }

        // CASE B: Terminal mobs (Cleared, Abandoned, Cancelled, Expired, or Retired on Retry)
        if (checkTerminalDispersal) {
            for (List<TrackedMissionMob> group : terminalByMission.values()) {
                List<Entity> nearbyLeftoverEntities = new ArrayList<>();

                for (TrackedMissionMob item : group) {
                    Entity entity = level.getEntity(item.entityUuid());
                    if (entity == null || !entity.isAlive()) {
                        TRACKED_MISSION_MOBS.remove(item.entityUuid());
                        continue;
                    }
                    if (entity.getPersistentData().getBoolean("warfront_garrison") || entity.getTags().contains("warfront_garrison")) {
                        TRACKED_MISSION_MOBS.remove(item.entityUuid());
                        continue;
                    }

                    double minDistSq = getMinDistanceSqToPlayers(entity, players, level);
                    if (minDistSq > ACTIVE_MISSION_DESPAWN_RADIUS_SQ) {
                        // Despawn distant leftover mob immediately
                        entity.discard();
                        TRACKED_MISSION_MOBS.remove(item.entityUuid());
                    } else {
                        nearbyLeftoverEntities.add(entity);
                    }
                }

                // Staggered Dispersal: Despawn at most 1 nearby leftover entity per evaluation interval with POOF particles
                if (!nearbyLeftoverEntities.isEmpty()) {
                    Entity chosenToDisperse = nearbyLeftoverEntities.get(0);
                    level.sendParticles(
                            ParticleTypes.POOF,
                            chosenToDisperse.getX(),
                            chosenToDisperse.getY() + Math.max(0.5D, chosenToDisperse.getBbHeight() / 2.0D),
                            chosenToDisperse.getZ(),
                            12,
                            0.35D, 0.45D, 0.35D, 0.05D
                    );
                    level.playSound(
                            null,
                            chosenToDisperse.blockPosition(),
                            net.minecraft.sounds.SoundEvents.CHICKEN_EGG,
                            net.minecraft.sounds.SoundSource.HOSTILE,
                            0.8F,
                            1.2F
                    );
                    chosenToDisperse.discard();
                    TRACKED_MISSION_MOBS.remove(chosenToDisperse.getUUID());
                }
            }
        }
    }

    private static double getMinDistanceSqToPlayers(Entity entity, List<ServerPlayer> players, ServerLevel level) {
        double minDistSq = Double.MAX_VALUE;
        for (ServerPlayer player : players) {
            if (player.level() != level) continue;
            double dSq = entity.distanceToSqr(player);
            if (dSq < minDistSq) {
                minDistSq = dSq;
            }
        }
        return minDistSq;
    }
}
