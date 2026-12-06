package com.warfront.mission;

import com.warfront.block.WarfrontBlocks;
import com.warfront.faction.PlayerFaction;
import com.warfront.faction.PlayerFactionData;
import com.warfront.network.SyncQuickRespawnPayload;
import com.warfront.region.Faction;
import com.warfront.region.RegionData;
import com.warfront.region.SubRegionPos;
import com.warfront.spawn.EnemyEncounterSpawner;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Grants participating faction players who die within the 3x3 subregion range of an active
 * campaign mission a "Quick Nearby Respawn" option into a random friendly bordering subregion,
 * choosing the valid spot furthest from enemy-controlled or active-combat borders.
 */
public final class QuickRespawnManager {

    private record FriendlySubRegion(int regionX, int regionZ, int subX, int subZ) {
    }

    private record QuickRespawnOffer(
            UUID playerFactionId,
            int missionRegionX,
            int missionRegionZ,
            int missionSubX,
            int missionSubZ,
            long createdGameTime
    ) {
    }

    private static final int SPOT_SAMPLE_COUNT = 48;
    private static final double MIN_SAFE_HOSTILE_DIST_SQ = 16.0D * 16.0D;

    private static final Map<UUID, QuickRespawnOffer> OFFERS = new ConcurrentHashMap<>();
    private static final Set<UUID> PENDING = ConcurrentHashMap.newKeySet();

    private QuickRespawnManager() {
    }

    public static void clearSessionState() {
        OFFERS.clear();
        PENDING.clear();
    }

    public static void removePlayer(UUID playerId) {
        if (playerId != null) {
            OFFERS.remove(playerId);
            PENDING.remove(playerId);
        }
    }

    public static void onPlayerDeath(LivingDeathEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        UUID playerId = player.getUUID();
        OFFERS.remove(playerId);
        PENDING.remove(playerId);

        if (!(player.level() instanceof ServerLevel level)
                || level.dimension() != Level.OVERWORLD
                || level.getLevelData().isHardcore()) {
            PacketDistributor.sendToPlayer(player, new SyncQuickRespawnPayload(false));
            return;
        }

        PlayerFactionData factionData = PlayerFactionData.get(level);
        PlayerFaction pf = (factionData != null) ? factionData.getFactionByPlayer(playerId) : null;
        if (pf == null) {
            PacketDistributor.sendToPlayer(player, new SyncQuickRespawnPayload(false));
            return;
        }
        UUID playerFactionId = pf.getId();

        RegionData regions = RegionData.get(level);
        if (regions == null) {
            PacketDistributor.sendToPlayer(player, new SyncQuickRespawnPayload(false));
            return;
        }

        for (ActiveSubRegionProgress progress : ActiveCampaignMissionManager.getAllActiveUncompletedMissions()) {
            if (progress.subX() < 0 || progress.subZ() < 0) {
                continue;
            }
            RegionData.SiegeCampaign siege = regions.getSiege(progress.regionX(), progress.regionZ());
            if (siege == null) {
                continue;
            }
            UUID participantFactionId = CampaignPresenceTracker.resolveCampaignPlayerFactionId(
                    regions, progress.regionX(), progress.regionZ(), siege);
            if (!playerFactionId.equals(participantFactionId)) {
                continue;
            }
            if (!CampaignPresenceTracker.isPlayerIn3x3SubRegionRange(
                    player, progress.regionX(), progress.regionZ(), progress.subX(), progress.subZ())) {
                continue;
            }

            List<FriendlySubRegion> candidates = findFriendlySubRegionsIn3x3(
                    regions, playerFactionId,
                    progress.regionX(), progress.regionZ(), progress.subX(), progress.subZ());
            if (!candidates.isEmpty()) {
                OFFERS.put(playerId, new QuickRespawnOffer(
                        playerFactionId,
                        progress.regionX(), progress.regionZ(),
                        progress.subX(), progress.subZ(),
                        level.getGameTime()));
                PacketDistributor.sendToPlayer(player, new SyncQuickRespawnPayload(true));
                return;
            }
        }

        PacketDistributor.sendToPlayer(player, new SyncQuickRespawnPayload(false));
    }

    public static void markPendingQuickRespawn(ServerPlayer player) {
        if (player == null) {
            return;
        }
        if (OFFERS.containsKey(player.getUUID())) {
            PENDING.add(player.getUUID());
        }
    }

    public static void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        UUID playerId = player.getUUID();
        QuickRespawnOffer offer = OFFERS.remove(playerId);
        boolean requested = PENDING.remove(playerId);
        PacketDistributor.sendToPlayer(player, new SyncQuickRespawnPayload(false));

        if (!requested || offer == null || event.isEndConquered() || player.getServer() == null) {
            return;
        }

        ServerLevel overworld = player.getServer().overworld();
        if (overworld == null) {
            return;
        }
        RegionData regions = RegionData.get(overworld);
        if (regions == null) {
            return;
        }

        List<FriendlySubRegion> candidates = findFriendlySubRegionsIn3x3(
                regions,
                offer.playerFactionId(),
                offer.missionRegionX(), offer.missionRegionZ(),
                offer.missionSubX(), offer.missionSubZ());
        if (candidates.isEmpty()) {
            return;
        }

        FriendlySubRegion chosen = candidates.get(overworld.getRandom().nextInt(candidates.size()));
        BlockPos safePos = findComfortableSpot(
                overworld, regions, chosen.regionX(), chosen.regionZ(), chosen.subX(), chosen.subZ());
        if (safePos == null) {
            return;
        }

        player.setDeltaMovement(Vec3.ZERO);
        player.fallDistance = 0.0F;
        player.teleportTo(overworld,
                safePos.getX() + 0.5D,
                safePos.getY(),
                safePos.getZ() + 0.5D,
                player.getYRot(),
                player.getXRot());
    }

    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() != null) {
            removePlayer(event.getEntity().getUUID());
        }
    }

    private static List<FriendlySubRegion> findFriendlySubRegionsIn3x3(
            RegionData regions,
            UUID playerFactionId,
            int missionRX, int missionRZ,
            int missionSX, int missionSZ) {

        List<FriendlySubRegion> results = new ArrayList<>();
        int baseGlobalSX = missionRX * 2 + missionSX;
        int baseGlobalSZ = missionRZ * 2 + missionSZ;

        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                int gsx = baseGlobalSX + dx;
                int gsz = baseGlobalSZ + dz;
                int rx = Math.floorDiv(gsx, 2);
                int rz = Math.floorDiv(gsz, 2);
                int sx = Math.floorMod(gsx, 2);
                int sz = Math.floorMod(gsz, 2);

                if (ActiveCampaignMissionManager.hasActiveMission(rx, rz, sx, sz)) {
                    continue;
                }

                RegionData.Region region = regions.regionAt(rx, rz);
                RegionData.SubRegionState subState = regions.subRegionAt(rx, rz, sx, sz);
                if (subState.owner() != Faction.HUMANITY) {
                    continue;
                }

                UUID ownerFactionId = (subState.playerFactionId() != null)
                        ? subState.playerFactionId()
                        : (region != null ? region.playerFactionId() : null);
                if (!playerFactionId.equals(ownerFactionId)) {
                    continue;
                }

                RegionData.SiegeCampaign siege = regions.getSiege(rx, rz);
                if (siege != null && !siege.isFieldBattle() && siege.attacker() != Faction.HUMANITY) {
                    int bit = sz * 2 + sx;
                    if ((siege.lostSubRegionsMask() & (1 << bit)) != 0) {
                        continue;
                    }
                }

                results.add(new FriendlySubRegion(rx, rz, sx, sz));
            }
        }
        return results;
    }

    private static BlockPos findComfortableSpot(
            ServerLevel level,
            RegionData regions,
            int regionX, int regionZ,
            int subX, int subZ) {

        int subMinX = regionX * RegionData.REGION_SIZE_BLOCKS + subX * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int subMinZ = regionZ * RegionData.REGION_SIZE_BLOCKS + subZ * SubRegionPos.SUBREGION_SIZE_BLOCKS;
        int margin = 4;
        int span = SubRegionPos.SUBREGION_SIZE_BLOCKS - (margin * 2);

        List<int[]> enemyBorderBoxes = collectEnemyBorderBoxes(regions, regionX, regionZ, subX, subZ);

        List<Mob> hostiles = level.getEntitiesOfClass(
                Mob.class,
                new AABB(subMinX - 24, level.getMinBuildHeight(), subMinZ - 24,
                        subMinX + SubRegionPos.SUBREGION_SIZE_BLOCKS + 24, level.getMaxBuildHeight(),
                        subMinZ + SubRegionPos.SUBREGION_SIZE_BLOCKS + 24),
                m -> m.isAlive() && m instanceof Enemy
        );

        BlockPos bestSafePos = null;
        double bestSafeBorderDistSq = -1.0D;
        double bestSafeMobDistSq = -1.0D;

        BlockPos bestFallbackPos = null;
        double bestFallbackBorderDistSq = -1.0D;
        double bestFallbackMobDistSq = -1.0D;

        for (int attempt = 0; attempt < SPOT_SAMPLE_COUNT; attempt++) {
            int x = subMinX + margin + level.getRandom().nextInt(span);
            int z = subMinZ + margin + level.getRandom().nextInt(span);
            int y = EnemyEncounterSpawner.findDryLandSurfaceY(level, x, z);
            if (y == Integer.MIN_VALUE) {
                continue;
            }
            BlockPos pos = new BlockPos(x, y, z);
            if (!isFootprintComfortable(level, pos)) {
                continue;
            }

            double minEnemyMobDistSq = Double.MAX_VALUE;
            for (Mob enemy : hostiles) {
                double dSq = enemy.distanceToSqr(x + 0.5D, y, z + 0.5D);
                if (dSq < minEnemyMobDistSq) {
                    minEnemyMobDistSq = dSq;
                }
            }

            double borderDistSq = computeMinEnemyBorderDistSq(x + 0.5D, z + 0.5D, enemyBorderBoxes);

            if (minEnemyMobDistSq >= MIN_SAFE_HOSTILE_DIST_SQ) {
                if (borderDistSq > bestSafeBorderDistSq
                        || (borderDistSq == bestSafeBorderDistSq && minEnemyMobDistSq > bestSafeMobDistSq)) {
                    bestSafeBorderDistSq = borderDistSq;
                    bestSafeMobDistSq = minEnemyMobDistSq;
                    bestSafePos = pos;
                }
            } else if (borderDistSq > bestFallbackBorderDistSq
                    || (borderDistSq == bestFallbackBorderDistSq && minEnemyMobDistSq > bestFallbackMobDistSq)) {
                bestFallbackBorderDistSq = borderDistSq;
                bestFallbackMobDistSq = minEnemyMobDistSq;
                bestFallbackPos = pos;
            }
        }

        if (bestSafePos != null) {
            return bestSafePos;
        }
        if (bestFallbackPos != null) {
            return bestFallbackPos;
        }

        int centerX = subMinX + SubRegionPos.SUBREGION_SIZE_BLOCKS / 2;
        int centerZ = subMinZ + SubRegionPos.SUBREGION_SIZE_BLOCKS / 2;
        int centerY = EnemyEncounterSpawner.findDryLandSurfaceY(level, centerX, centerZ);
        if (centerY != Integer.MIN_VALUE) {
            return new BlockPos(centerX, centerY, centerZ);
        }
        int groundY = level.getHeight(
                net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, centerX, centerZ);
        return new BlockPos(centerX, Math.max(level.getMinBuildHeight() + 1, groundY), centerZ);
    }

    private static List<int[]> collectEnemyBorderBoxes(
            RegionData regions,
            int regionX, int regionZ,
            int subX, int subZ) {

        List<int[]> boxes = new ArrayList<>();
        int baseGlobalSX = regionX * 2 + subX;
        int baseGlobalSZ = regionZ * 2 + subZ;

        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                int ngsx = baseGlobalSX + dx;
                int ngsz = baseGlobalSZ + dz;
                int nrx = Math.floorDiv(ngsx, 2);
                int nrz = Math.floorDiv(ngsz, 2);
                int nsx = Math.floorMod(ngsx, 2);
                int nsz = Math.floorMod(ngsz, 2);

                RegionData.SubRegionState subState = regions.subRegionAt(nrx, nrz, nsx, nsz);
                RegionData.SiegeCampaign siege = regions.getSiege(nrx, nrz);
                boolean isLostDefense = siege != null && !siege.isFieldBattle() && siege.attacker() != Faction.HUMANITY
                        && (siege.lostSubRegionsMask() & (1 << (nsz * 2 + nsx))) != 0;
                boolean isActiveMission = ActiveCampaignMissionManager.hasActiveMission(nrx, nrz, nsx, nsz);

                if (subState.owner().isAI() || isLostDefense || isActiveMission) {
                    int minX = nrx * RegionData.REGION_SIZE_BLOCKS + nsx * SubRegionPos.SUBREGION_SIZE_BLOCKS;
                    int minZ = nrz * RegionData.REGION_SIZE_BLOCKS + nsz * SubRegionPos.SUBREGION_SIZE_BLOCKS;
                    boxes.add(new int[]{
                            minX, minZ,
                            minX + SubRegionPos.SUBREGION_SIZE_BLOCKS,
                            minZ + SubRegionPos.SUBREGION_SIZE_BLOCKS
                    });
                }
            }
        }
        return boxes;
    }

    private static double computeMinEnemyBorderDistSq(double x, double z, List<int[]> enemyBorderBoxes) {
        if (enemyBorderBoxes.isEmpty()) {
            return 0.0D;
        }
        double minDistSq = Double.MAX_VALUE;
        for (int[] box : enemyBorderBoxes) {
            double dx = Math.max(0.0D, Math.max(box[0] - x, x - box[2]));
            double dz = Math.max(0.0D, Math.max(box[1] - z, z - box[3]));
            double distSq = dx * dx + dz * dz;
            if (distSq < minDistSq) {
                minDistSq = distSq;
            }
        }
        return minDistSq;
    }

    private static boolean isFootprintComfortable(ServerLevel level, BlockPos feet) {
        BlockState below = level.getBlockState(feet.below());
        BlockState atFeet = level.getBlockState(feet);
        BlockState atHead = level.getBlockState(feet.above());
        if (below.is(WarfrontBlocks.BARBED_WIRE.get())
                || atFeet.is(WarfrontBlocks.BARBED_WIRE.get())
                || atFeet.is(Blocks.FIRE)
                || atFeet.is(Blocks.SOUL_FIRE)
                || atFeet.is(Blocks.LAVA)
                || atFeet.is(Blocks.POWDER_SNOW)
                || atFeet.blocksMotion()
                || atHead.blocksMotion()) {
            return false;
        }
        return level.getFluidState(feet).isEmpty() && level.getFluidState(feet.above()).isEmpty();
    }
}
