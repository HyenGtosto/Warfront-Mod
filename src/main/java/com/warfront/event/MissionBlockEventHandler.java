package com.warfront.event;

import com.warfront.mission.ActiveCampaignMissionManager;
import com.warfront.mission.biome.MountainBeaconBastionMissionHandler;
import com.warfront.region.SubRegionPos;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.PistonStructureResolver;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.level.PistonEvent;

import java.util.Iterator;

/**
 * Event listener intercepting block break, explosion, and piston events to attribute
 * destruction of mission objective blocks and suppress invalid drops or bypasses.
 */
public final class MissionBlockEventHandler {

    private MissionBlockEventHandler() {
    }

    public static void onBlockBreak(BlockEvent.BreakEvent event) {
        if (event.getLevel().isClientSide()) {
            return;
        }

        if (!(event.getPlayer() instanceof ServerPlayer player) || !(event.getLevel() instanceof ServerLevel level)) {
            return;
        }

        if (level.dimension() != Level.OVERWORLD) {
            return;
        }

        BlockPos pos = event.getPos();
        BlockState state = event.getState();

        int chunkX = pos.getX() >> 4;
        int chunkZ = pos.getZ() >> 4;
        SubRegionPos subPos = SubRegionPos.fromChunk(chunkX, chunkZ);

        int rx = subPos.regionX();
        int rz = subPos.regionZ();
        int sx = subPos.subX();
        int sz = subPos.subZ();

        com.warfront.region.base.PersistentBaseProtectionManager.markBasePotentiallyDamaged(rx, rz);
        if (state.is(Blocks.IRON_BARS)) {
            com.warfront.region.base.hq.HQGatePortcullisController.onBlockBroken(level, pos);
        }

        // Signal Beacon redstone cores must never drop actual redstone blocks
        if (state.is(Blocks.REDSTONE_BLOCK)
                && MountainBeaconBastionMissionHandler.isTrackedBeaconCore(level, rx, rz, sx, sz, pos)) {
            event.setCanceled(true);
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
            level.levelEvent(null, 2001, pos, Block.getId(state));
            if (!player.isCreative()) {
                player.getMainHandItem().mineBlock(level, state, pos, player);
            }
            ActiveCampaignMissionManager.onBlockBroken(level, rx, rz, sx, sz, pos, state, player);
            com.warfront.mission.site.PendingSalvageManager.onBlockBroken(level, pos, player);
            com.warfront.claim.PlayerConstructionTracker.getInstance().onBlockBroken(level, pos, state);
            return;
        }

        if (ActiveCampaignMissionManager.hasActiveMission(rx, rz, sx, sz)) {
            ActiveCampaignMissionManager.onBlockBroken(level, rx, rz, sx, sz, pos, state, player);
        }

        // Post-war salvage tracking (Scenario 3)
        com.warfront.mission.site.PendingSalvageManager.onBlockBroken(level, pos, player);

        // Tracked player construction cleanup
        com.warfront.claim.PlayerConstructionTracker.getInstance().onBlockBroken(level, pos, state);
    }

    public static void onExplosionDetonate(ExplosionEvent.Detonate event) {
        if (event.getLevel().isClientSide() || !(event.getLevel() instanceof ServerLevel level)) {
            return;
        }

        if (level.dimension() != Level.OVERWORLD) {
            return;
        }

        com.warfront.region.base.hq.HQGatePortcullisController.onBlocksDestroyed(level, event.getAffectedBlocks());

        Iterator<BlockPos> it = event.getAffectedBlocks().iterator();
        while (it.hasNext()) {
            BlockPos pos = it.next();
            int chunkX = pos.getX() >> 4;
            int chunkZ = pos.getZ() >> 4;
            SubRegionPos subPos = SubRegionPos.fromChunk(chunkX, chunkZ);

            int rx = subPos.regionX();
            int rz = subPos.regionZ();
            int sx = subPos.subX();
            int sz = subPos.subZ();

            com.warfront.region.base.PersistentBaseProtectionManager.markBasePotentiallyDamaged(rx, rz);

            BlockState state = level.getBlockState(pos);
            if (state.is(Blocks.REDSTONE_BLOCK)
                    && MountainBeaconBastionMissionHandler.isTrackedBeaconCore(level, rx, rz, sx, sz, pos)) {
                it.remove();
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                level.levelEvent(null, 2001, pos, Block.getId(state));
                ActiveCampaignMissionManager.onBlockBroken(level, rx, rz, sx, sz, pos, state, null);
                com.warfront.mission.site.PendingSalvageManager.onBlockBroken(level, pos, null);
                com.warfront.claim.PlayerConstructionTracker.getInstance().onBlockBroken(level, pos, state);
                continue;
            }

            if (ActiveCampaignMissionManager.hasActiveMission(rx, rz, sx, sz)) {
                ActiveCampaignMissionManager.onBlockBroken(level, rx, rz, sx, sz, pos, state, null);
            }

            com.warfront.mission.site.PendingSalvageManager.onBlockBroken(level, pos, null);
            com.warfront.claim.PlayerConstructionTracker.getInstance().onBlockBroken(level, pos, state);
        }
    }

    public static void onPistonPre(PistonEvent.Pre event) {
        if (event.getLevel().isClientSide() || !(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        if (level.dimension() != Level.OVERWORLD) {
            return;
        }

        PistonStructureResolver resolver = event.getStructureHelper();
        if (resolver == null || !resolver.resolve()) {
            return;
        }

        for (BlockPos pos : resolver.getToPush()) {
            if (isTrackedBeaconRedstone(level, pos)) {
                event.setCanceled(true);
                return;
            }
        }
        for (BlockPos pos : resolver.getToDestroy()) {
            if (isTrackedBeaconRedstone(level, pos)) {
                event.setCanceled(true);
                return;
            }
        }
    }

    private static boolean isTrackedBeaconRedstone(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos) || !level.getBlockState(pos).is(Blocks.REDSTONE_BLOCK)) {
            return false;
        }
        SubRegionPos subPos = SubRegionPos.fromChunk(pos.getX() >> 4, pos.getZ() >> 4);
        return MountainBeaconBastionMissionHandler.isTrackedBeaconCore(
                level, subPos.regionX(), subPos.regionZ(), subPos.subX(), subPos.subZ(), pos);
    }
}
