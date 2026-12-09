package com.warfront.block;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.warfront.block.entity.LandmineBlockEntity;
import com.warfront.block.entity.WarfrontBlockEntities;
import com.warfront.entity.AlliedFactionHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Full-block proximity landmine detecting entities within 2 blocks above it.
 * Deals full blast if unobstructed above, or x0.66 blast if the first block above is full solid.
 */
public class LandmineBlock extends Block implements EntityBlock {

    public static final MapCodec<LandmineBlock> CODEC = RecordCodecBuilder.mapCodec(instance ->
            instance.group(
                    Codec.BOOL.fieldOf("pillager_owned").forGetter(LandmineBlock::isPillagerOwned),
                    propertiesCodec()
            ).apply(instance, LandmineBlock::new));

    private static final float FULL_BLAST_POWER = 1.0F;
    private static final float BURIED_BLAST_MULTIPLIER = 0.66F;
    private static final ThreadLocal<Set<BlockPos>> DETONATING_POSITIONS = ThreadLocal.withInitial(HashSet::new);

    private final boolean pillagerOwned;

    public LandmineBlock(boolean pillagerOwned, BlockBehaviour.Properties properties) {
        super(properties);
        this.pillagerOwned = pillagerOwned;
    }

    public LandmineBlock(boolean pillagerOwned) {
        this(pillagerOwned, BlockBehaviour.Properties.of()
                .mapColor(MapColor.COLOR_GRAY)
                .strength(2.0F, 1.5F)
                .sound(SoundType.METAL)
                .noOcclusion());
    }

    public boolean isPillagerOwned() {
        return pillagerOwned;
    }

    @Override
    protected MapCodec<? extends Block> codec() {
        return CODEC;
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return Shapes.block();
    }

    @Override
    protected VoxelShape getBlockSupportShape(BlockState state, BlockGetter level, BlockPos pos) {
        return Shapes.block();
    }

    @Nullable
    @Override
    public PathType getBlockPathType(BlockState state, BlockGetter level, BlockPos pos, @Nullable Mob mob) {
        if (this.pillagerOwned && mob != null && AlliedFactionHelper.isPillager(mob)) {
            return PathType.DAMAGE_OTHER;
        }
        return null;
    }

    @Override
    protected List<ItemStack> getDrops(BlockState state, LootParams.Builder params) {
        if (this.pillagerOwned) {
            return List.of();
        }
        return super.getDrops(state, params);
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new LandmineBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(
            Level level, BlockState state, BlockEntityType<T> blockEntityType) {
        if (level.isClientSide() || blockEntityType != WarfrontBlockEntities.LANDMINE.get()) {
            return null;
        }
        return (lvl, pos, st, be) -> {
            if (be instanceof LandmineBlockEntity landmine) {
                LandmineBlockEntity.serverTick(lvl, pos, st, landmine);
            }
        };
    }

    @Override
    public void onBlockExploded(BlockState state, Level level, BlockPos pos, Explosion explosion) {
        if (!level.isClientSide() && level instanceof ServerLevel serverLevel) {
            detonate(serverLevel, pos);
            return;
        }
        super.onBlockExploded(state, level, pos, explosion);
    }

    public static void detonate(ServerLevel level, BlockPos pos) {
        BlockPos imm = pos.immutable();
        Set<BlockPos> active = DETONATING_POSITIONS.get();
        if (!active.add(imm)) {
            return;
        }
        try {
            if (!(level.getBlockState(imm).getBlock() instanceof LandmineBlock)) {
                return;
            }
            BlockPos above1 = imm.above();
            boolean obstructed = level.getBlockState(above1).isCollisionShapeFullBlock(level, above1);
            float power = obstructed ? (FULL_BLAST_POWER * BURIED_BLAST_MULTIPLIER) : FULL_BLAST_POWER;
            double blastY = obstructed ? (imm.getY() + 1.15D) : (imm.getY() + 0.60D);

            level.removeBlock(imm, false);
            level.playSound(null, imm, SoundEvents.METAL_PRESSURE_PLATE_CLICK_ON, SoundSource.BLOCKS, 1.0F, 1.3F);
            level.explode(null, imm.getX() + 0.5D, blastY, imm.getZ() + 0.5D, power, Level.ExplosionInteraction.TNT);
        } finally {
            active.remove(imm);
        }
    }
}
