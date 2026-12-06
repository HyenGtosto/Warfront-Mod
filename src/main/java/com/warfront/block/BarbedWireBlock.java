package com.warfront.block;

import com.mojang.serialization.MapCodec;
import com.warfront.Warfront;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Passable defensive barbed wire block with rail-like neighbor auto-connection
 * (single, end, straight, and 90-degree corner variants).
 */
public class BarbedWireBlock extends Block {

    public static final MapCodec<BarbedWireBlock> CODEC = simpleCodec(BarbedWireBlock::new);
    public static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;
    public static final EnumProperty<WireShape> SHAPE = EnumProperty.create("shape", WireShape.class);

    private static final VoxelShape OUTLINE_SHAPE = Block.box(0.0D, 0.0D, 0.0D, 16.0D, 12.0D, 16.0D);
    private static final Vec3 SLOW_MULTIPLIER = new Vec3(0.50D, 0.50D, 0.50D);
    private static final float DAMAGE_AMOUNT = 1.0F;
    private static final int DAMAGE_INTERVAL_TICKS = 10;

    public static final ResourceKey<DamageType> BARBED_WIRE_DAMAGE = ResourceKey.create(
            Registries.DAMAGE_TYPE,
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "barbed_wire")
    );

    public enum WireShape implements StringRepresentable {
        SINGLE,
        END,
        STRAIGHT,
        CORNER;

        @Override
        public String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public BarbedWireBlock(BlockBehaviour.Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any()
                .setValue(FACING, Direction.NORTH)
                .setValue(SHAPE, WireShape.SINGLE));
    }

    public BarbedWireBlock() {
        this(BlockBehaviour.Properties.of()
                .mapColor(MapColor.METAL)
                .strength(2.5F, 3.0F)
                .sound(SoundType.CHAIN)
                .noCollission()
                .noOcclusion()
                .forceSolidOff());
    }

    @Override
    protected MapCodec<? extends Block> codec() {
        return CODEC;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, SHAPE);
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return OUTLINE_SHAPE;
    }

    @Override
    protected float getShadeBrightness(BlockState state, BlockGetter level, BlockPos pos) {
        return 1.0F;
    }

    @Override
    protected boolean propagatesSkylightDown(BlockState state, BlockGetter level, BlockPos pos) {
        return true;
    }

    @Nullable
    @Override
    public PathType getBlockPathType(BlockState state, BlockGetter level, BlockPos pos, @Nullable Mob mob) {
        return PathType.DAMAGE_OTHER;
    }

    private static boolean isWire(BlockState state) {
        return state.getBlock() instanceof BarbedWireBlock;
    }

    /**
     * Resolves the connected barbed wire state at {@code pos} from its horizontal neighbors.
     */
    public static BlockState computeConnectedState(BlockGetter level, BlockPos pos, BlockState baseState) {
        return resolveConnectionState(
                baseState,
                isWire(level.getBlockState(pos.north())),
                isWire(level.getBlockState(pos.east())),
                isWire(level.getBlockState(pos.south())),
                isWire(level.getBlockState(pos.west()))
        );
    }

    private static BlockState resolveConnectionState(
            BlockState baseState,
            boolean north,
            boolean east,
            boolean south,
            boolean west
    ) {
        int count = (north ? 1 : 0) + (east ? 1 : 0) + (south ? 1 : 0) + (west ? 1 : 0);

        if (count == 0) {
            return baseState.setValue(SHAPE, WireShape.SINGLE);
        }
        if (count == 1) {
            Direction openDir = north ? Direction.NORTH
                    : east ? Direction.EAST
                    : south ? Direction.SOUTH
                    : Direction.WEST;
            return baseState.setValue(SHAPE, WireShape.END).setValue(FACING, openDir);
        }
        if (count == 2) {
            if (north && south) {
                return baseState.setValue(SHAPE, WireShape.STRAIGHT).setValue(FACING, Direction.EAST);
            }
            if (east && west) {
                return baseState.setValue(SHAPE, WireShape.STRAIGHT).setValue(FACING, Direction.NORTH);
            }
            if (north && east) {
                return baseState.setValue(SHAPE, WireShape.CORNER).setValue(FACING, Direction.NORTH);
            }
            if (east && south) {
                return baseState.setValue(SHAPE, WireShape.CORNER).setValue(FACING, Direction.EAST);
            }
            if (south && west) {
                return baseState.setValue(SHAPE, WireShape.CORNER).setValue(FACING, Direction.SOUTH);
            }
            return baseState.setValue(SHAPE, WireShape.CORNER).setValue(FACING, Direction.WEST);
        }

        Direction currentFacing = baseState.getValue(FACING);
        if (baseState.getValue(SHAPE) == WireShape.STRAIGHT) {
            if (currentFacing.getAxis() == Direction.Axis.Z && east && west) {
                return baseState;
            }
            if (currentFacing.getAxis() == Direction.Axis.X && north && south) {
                return baseState;
            }
        }
        return baseState.setValue(SHAPE, WireShape.STRAIGHT)
                .setValue(FACING, (east && west) ? Direction.NORTH : Direction.EAST);
    }

    @Nullable
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Level level = context.getLevel();
        BlockPos pos = context.getClickedPos();
        BlockState base = this.defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
        return resolveConnectionState(
                base,
                isWire(level.getBlockState(pos.north())),
                isWire(level.getBlockState(pos.east())),
                isWire(level.getBlockState(pos.south())),
                isWire(level.getBlockState(pos.west()))
        );
    }

    @Override
    protected BlockState updateShape(
            BlockState state,
            Direction direction,
            BlockState neighborState,
            LevelAccessor level,
            BlockPos pos,
            BlockPos neighborPos
    ) {
        if (!direction.getAxis().isHorizontal()) {
            return state;
        }
        boolean north = (direction == Direction.NORTH) ? isWire(neighborState) : isWire(level.getBlockState(pos.north()));
        boolean east = (direction == Direction.EAST) ? isWire(neighborState) : isWire(level.getBlockState(pos.east()));
        boolean south = (direction == Direction.SOUTH) ? isWire(neighborState) : isWire(level.getBlockState(pos.south()));
        boolean west = (direction == Direction.WEST) ? isWire(neighborState) : isWire(level.getBlockState(pos.west()));
        return resolveConnectionState(state, north, east, south, west);
    }

    @Override
    protected void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
        entity.makeStuckInBlock(state, SLOW_MULTIPLIER);
        if (!level.isClientSide() && entity instanceof LivingEntity living && living.isAlive()
                && (living.tickCount % DAMAGE_INTERVAL_TICKS == 0)) {
            DamageSource source = level.registryAccess()
                    .registryOrThrow(Registries.DAMAGE_TYPE)
                    .getHolder(BARBED_WIRE_DAMAGE)
                    .<DamageSource>map(DamageSource::new)
                    .orElseGet(() -> level.damageSources().sweetBerryBush());
            living.hurt(source, DAMAGE_AMOUNT);
        }
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        Direction facing = state.getValue(FACING);
        if (state.getValue(SHAPE) == WireShape.CORNER) {
            Direction d1 = mirror.mirror(facing);
            Direction d2 = mirror.mirror(facing.getClockWise());
            Direction newFacing = (d1.getClockWise() == d2) ? d1 : d2;
            return state.setValue(FACING, newFacing);
        }
        return state.rotate(mirror.getRotation(facing));
    }
}
