package com.warfront;

import com.mojang.logging.LogUtils;
import com.warfront.block.WarfrontBlocks;
import com.warfront.claim.ClaimCoreEvents;
import com.warfront.event.RegionTriggerEvents;
import com.warfront.map.BiomeMapColorReloadListener;
import com.warfront.network.WarfrontPayloads;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

@Mod(Warfront.MOD_ID)
public final class Warfront {
    public static final String MOD_ID = "warfront";
    public static final Logger LOGGER = LogUtils.getLogger();

    public Warfront(IEventBus modEventBus, net.neoforged.fml.ModContainer modContainer) {
        modEventBus.addListener(WarfrontPayloads::register);
        WarfrontBlocks.BLOCKS.register(modEventBus);
        WarfrontBlocks.ITEMS.register(modEventBus);
        WarfrontBlocks.CREATIVE_MODE_TABS.register(modEventBus);
        com.warfront.block.entity.WarfrontBlockEntities.BLOCK_ENTITIES.register(modEventBus);
        com.warfront.menu.WarfrontMenus.MENUS.register(modEventBus);
        com.warfront.entity.ModEntities.register(modEventBus);
        com.warfront.effect.WarfrontMobEffects.MOB_EFFECTS.register(modEventBus);
        com.warfront.stim.WarfrontAttachments.ATTACHMENT_TYPES.register(modEventBus);
        com.warfront.sound.WarfrontSounds.SOUND_EVENTS.register(modEventBus);
        NeoForge.EVENT_BUS.addListener(ClaimCoreEvents::onBlockPlaced);
        NeoForge.EVENT_BUS.addListener(com.warfront.stim.StimServerEvents::onPlayerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.stim.StimServerEvents::onPlayerLoggedIn);
        NeoForge.EVENT_BUS.addListener(com.warfront.stim.StimServerEvents::onPlayerChangedDimension);
        NeoForge.EVENT_BUS.addListener(com.warfront.stim.StimServerEvents::onPlayerRespawn);
        NeoForge.EVENT_BUS.addListener(com.warfront.stim.StimServerEvents::onPlayerClone);
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) {
                com.warfront.faction.PlayerFactionData.get(player.serverLevel()).syncToPlayer(player);
                if (player.serverLevel().dimension() == net.minecraft.world.level.Level.OVERWORLD) {
                    com.warfront.region.RegionData.get(player.serverLevel()).updateOwnerLocation(player);
                }
                com.warfront.event.RegionTriggerEvents.syncPlayerHud(player.serverLevel(), player, true);
            }
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent event) -> {
            if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) {
                WarfrontSessionLifecycle.onPlayerLoggedOut(player);
            }
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent event) -> {
            if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) {
                com.warfront.map.MapViewType activeType = com.warfront.network.RequestRegionMapPayload.getActiveSession(player);
                if (activeType != null) {
                    com.warfront.network.RequestRegionMapPayload.sendSnapshot(player, activeType, false);
                }
                com.warfront.event.RegionTriggerEvents.syncPlayerHud(player.serverLevel(), player, true);
            }
        });
        NeoForge.EVENT_BUS.addListener(BiomeMapColorReloadListener::register);
        NeoForge.EVENT_BUS.addListener(RegionTriggerEvents::onPlayerTick);
        NeoForge.EVENT_BUS.addListener(RegionTriggerEvents::onEntityJoin);
        NeoForge.EVENT_BUS.addListener(RegionTriggerEvents::onLivingIncomingDamage);
        NeoForge.EVENT_BUS.addListener(com.warfront.region.base.BasePlacementManager::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.claim.PlayerConstructionTracker::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.region.base.PersistentBaseProtectionManager::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.event.MissionDeathEventHandler::onLivingDeath);
        NeoForge.EVENT_BUS.addListener(com.warfront.mission.QuickRespawnManager::onPlayerDeath);
        NeoForge.EVENT_BUS.addListener(com.warfront.mission.QuickRespawnManager::onPlayerRespawn);
        NeoForge.EVENT_BUS.addListener(com.warfront.mission.QuickRespawnManager::onPlayerLoggedOut);
        NeoForge.EVENT_BUS.addListener(com.warfront.event.MissionBlockEventHandler::onBlockBreak);
        NeoForge.EVENT_BUS.addListener(com.warfront.event.MissionBlockEventHandler::onExplosionDetonate);
        NeoForge.EVENT_BUS.addListener(com.warfront.event.MissionBlockEventHandler::onPistonPre);
        NeoForge.EVENT_BUS.addListener(com.warfront.mission.site.PendingSalvageManager::onContainerClose);
        NeoForge.EVENT_BUS.addListener(com.warfront.ai.AIAttackManager::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.ai.WallBreakerDistressManager::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.mission.FieldBattleManager::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.mission.ActiveCampaignMissionManager::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.spawn.RoamingEntityTracker::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.spawn.MissionEntityTracker::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.mission.site.MissionSiteSnapshotManager::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.spawn.AttackRoamerManager::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.spawn.AttackRoamerManager::onLivingChangeTarget);
        NeoForge.EVENT_BUS.addListener(com.warfront.spawn.AttackRoamerManager::onMobDespawn);
        NeoForge.EVENT_BUS.addListener(com.warfront.spawn.AttackRoamerManager::onEntityLeaveLevel);
        NeoForge.EVENT_BUS.addListener(com.warfront.spawn.SubregionPatrolManager::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.spawn.SubregionPatrolManager::onLivingChangeTarget);
        NeoForge.EVENT_BUS.addListener(com.warfront.spawn.SubregionPatrolManager::onMobDespawn);
        NeoForge.EVENT_BUS.addListener(com.warfront.spawn.SubregionPatrolManager::onEntityLeaveLevel);
        NeoForge.EVENT_BUS.addListener(com.warfront.region.base.hq.HQSquadPatrolManager::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.region.base.hq.HQSquadPatrolManager::onLivingChangeTarget);
        NeoForge.EVENT_BUS.addListener(com.warfront.region.base.hq.HQSquadPatrolManager::onMobDespawn);
        NeoForge.EVENT_BUS.addListener(com.warfront.region.base.hq.HQSquadPatrolManager::onEntityLeaveLevel);
        NeoForge.EVENT_BUS.addListener(com.warfront.region.bridge.SubregionBridgeManager::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.spawn.WinterHazardHelper::onEntityTick);
        NeoForge.EVENT_BUS.addListener(com.warfront.entity.AlliedFactionHelper::onLivingChangeTarget);
        NeoForge.EVENT_BUS.addListener(com.warfront.entity.AlliedFactionHelper::onProjectileImpact);
        NeoForge.EVENT_BUS.addListener(com.warfront.entity.AlliedFactionHelper::onLivingIncomingDamage);
        NeoForge.EVENT_BUS.addListener(com.warfront.entity.AlliedFactionHelper::onLivingKnockBack);
        com.warfront.mission.biome.SupplyConvoyMissionHandler.registerCartCallbacks();
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.AttackEntityEvent event) -> {
            net.minecraft.world.entity.Entity target = event.getTarget();
            if (target instanceof com.warfront.entity.PillagerLegionnaireEntity legionnaire) {
                legionnaire.recordPlayerAttackAttempt(event.getEntity());
            } else if (target instanceof com.warfront.entity.part.LegionnaireShieldPart shieldPart) {
                shieldPart.getParent().recordPlayerAttackAttempt(event.getEntity());
            }
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.level.LevelEvent.Load event) -> {
            if (event.getLevel() instanceof net.minecraft.server.level.ServerLevel serverLevel
                    && serverLevel.dimension() == net.minecraft.world.level.Level.OVERWORLD) {
                WarfrontSessionLifecycle.onOverworldLoad();
            }
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.level.LevelEvent.Unload event) -> {
            if (event.getLevel() instanceof net.minecraft.server.level.ServerLevel serverLevel
                    && serverLevel.dimension() == net.minecraft.world.level.Level.OVERWORLD) {
                WarfrontSessionLifecycle.onServerStoppingOrUnload();
            }
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.server.ServerStartedEvent event) -> {
            WarfrontSessionLifecycle.onServerStarted();

            net.minecraft.server.level.ServerLevel overworld = event.getServer().overworld();
            if (overworld != null) {
                long startNs = System.nanoTime();
                com.warfront.region.RegionData regionData = com.warfront.region.RegionData.get(overworld);
                net.minecraft.world.level.ChunkPos ownerCenter = regionData.resolveOwnerCenterChunk(overworld);
                int centerRegionX = Math.floorDiv(ownerCenter.x, 8);
                int centerRegionZ = Math.floorDiv(ownerCenter.z, 8);
                int regionRadius = 12; // 25x25 regions (200x200 chunks) centered on world owner's last location

                // Pass 0: Parallel lock-free pre-bake of 4x4 quart biome & elevation tiles across the 25x25 strategic theatre
                com.warfront.region.terrain.RegionBiomeCache.preBakeRegions(
                        overworld,
                        centerRegionX - regionRadius, centerRegionX + regionRadius,
                        centerRegionZ - regionRadius, centerRegionZ + regionRadius);

                // Pass 1: Pre-bake raw procedural region states, initialize HQ armies, and warm terrain classification
                for (int rx = centerRegionX - regionRadius; rx <= centerRegionX + regionRadius; rx++) {
                    for (int rz = centerRegionZ - regionRadius; rz <= centerRegionZ + regionRadius; rz++) {
                        com.warfront.region.RegionData.RegionState rawState = regionData.getRawOrSavedRegionState(rx, rz);
                        if (rawState.baseTier() == com.warfront.region.BaseTier.BASE_TIER_2
                                && rawState.owner() != null && rawState.owner().isAI()) {
                            com.warfront.region.army.ClusterArmyManager.ensureBaseTier2ArmyInitialized(overworld, regionData, rx, rz, rawState);
                        }
                        com.warfront.region.terrain.TerrainClassifier.getRegionTerrainName(overworld, rx, rz);
                    }
                }

                // Pass 2: Pre-bake full region states (including regional strength & bordering boosts)
                for (int rx = centerRegionX - regionRadius; rx <= centerRegionX + regionRadius; rx++) {
                    for (int rz = centerRegionZ - regionRadius; rz <= centerRegionZ + regionRadius; rz++) {
                        regionData.regionAt(rx, rz);
                    }
                }

                long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
                LOGGER.info("[Warfront] Pre-baked 25x25 region theatre (200x200 chunks) around owner chunk ({}, {}) in {} ms.",
                        ownerCenter.x, ownerCenter.z, elapsedMs);
            }
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.server.ServerStoppingEvent event) -> {
            WarfrontSessionLifecycle.onServerStoppingOrUnload();
        });
    }
}
