package com.hkin.exiledsettlement.blueprint;

import com.hkin.exiledsettlement.building.BuildingType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;

/** The three-block service strip belongs to the player's selection. The enclosed working land
 * keeps the same gate, road, irrigation and planting rules as the previous revision. */
public final class FieldShelters {
    private FieldShelters() { }

    public static boolean applies(BuildingType type, int version) {
        return type == BuildingType.TREE_FARM ? version == 5 :
                (type == BuildingType.FARM_FIELD || type == BuildingType.MELON_FIELD
                        || type == BuildingType.PASTURE_AREA) && version == 7;
    }

    public record WorkingLand(BlockPos min, BlockPos max) {
        public boolean inside(BlockPos pos) {
            return pos.getX() > min.getX() && pos.getX() < max.getX()
                    && pos.getZ() > min.getZ() && pos.getZ() < max.getZ();
        }
    }

    private static Direction shelterSide(BuildingType type, Direction facing) {
        Direction front = facing.getAxis().isHorizontal() ? facing : Direction.NORTH;
        return switch (type) {
            case TREE_FARM -> front.getOpposite();
            case PASTURE_AREA -> front.getCounterClockWise();
            default -> front;
        };
    }

    public static WorkingLand workingLand(BuildingType type, int version, Direction facing, BlockPos min, BlockPos max) {
        if (!applies(type, version)) return new WorkingLand(min, max);
        Direction side = shelterSide(type, facing);
        int width = max.getX() - min.getX() + 1, depth = max.getZ() - min.getZ() + 1;
        int across = side.getAxis() == Direction.Axis.X ? depth : width;
        int length = side.getAxis() == Direction.Axis.X ? width : depth;
        if (across < 13 || length < 13) return new WorkingLand(min, max);
        return switch (side) {
            case NORTH -> new WorkingLand(min.south(3), max);
            case SOUTH -> new WorkingLand(min, max.north(3));
            case WEST -> new WorkingLand(min.east(3), max);
            case EAST -> new WorkingLand(min, max.west(3));
            default -> throw new IllegalStateException();
        };
    }

    static BuildingBlueprintTemplate create(BuildingType type, BlockPos first, BlockPos second, Direction facing, int version) {
        int y = first.getY();
        BlockPos min = new BlockPos(Math.min(first.getX(), second.getX()), y, Math.min(first.getZ(), second.getZ()));
        BlockPos max = new BlockPos(Math.max(first.getX(), second.getX()), y, Math.max(first.getZ(), second.getZ()));
        WorkingLand land = workingLand(type, version, facing, min, max);
        var field = BlueprintTemplates.createArea(type, land.min(), land.max(), facing, version - 1);
        var parts = new LinkedHashMap<BlockPos, BlueprintPlacement>();
        field.placements().forEach(p -> parts.put(p.position(), p));
        Direction side = shelterSide(type, facing);
        Block timber = type == BuildingType.FARM_FIELD ? Blocks.OAK_LOG : Blocks.SPRUCE_LOG;
        Block cap = type == BuildingType.PASTURE_AREA ? Blocks.STONE_BRICK_SLAB : Blocks.SPRUCE_SLAB;
        for (int x : new int[]{land.min().getX(), land.max().getX()}) {
            for (int z : new int[]{land.min().getZ(), land.max().getZ()}) {
                BlockPos corner = new BlockPos(x, y, z);
                put(parts, corner.above(), timber.defaultBlockState());
                put(parts, corner.above(2), cap.defaultBlockState());
            }
        }
        var front = facing.getAxis().isHorizontal() ? facing : Direction.NORTH;
        for (var gate : field.entrances()) {
            if (gate.outward() != front) continue;
            for (Direction shoulder : new Direction[]{front.getClockWise(), front.getCounterClockWise()}) {
                var post = gate.position().relative(shoulder);
                var base = field.placementAt(post);
                if (base == null || !base.state().is(Blocks.OAK_FENCE)) continue;
                put(parts, post.above(), timber.defaultBlockState());
                put(parts, post.above(2), type == BuildingType.TREE_FARM ? timber.defaultBlockState() : cap.defaultBlockState());
                if (type == BuildingType.TREE_FARM) put(parts, post.above(3), cap.defaultBlockState());
            }
            if (type == BuildingType.TREE_FARM) {
                put(parts, gate.position().above(2), timber.defaultBlockState().setValue(RotatedPillarBlock.AXIS, front.getClockWise().getAxis()));
                put(parts, gate.position().above(3), cap.defaultBlockState());
            }
        }
        if (!min.equals(land.min()) || !max.equals(land.max())) {
            Direction along = side.getClockWise();
            var origin = new BlockPos(along.getStepX() < 0 || side == Direction.EAST ? max.getX() : min.getX(), y,
                    along.getStepZ() < 0 || side == Direction.SOUTH ? max.getZ() : min.getZ());
            int across = along.getAxis() == Direction.Axis.X ? max.getX() - min.getX() + 1 : max.getZ() - min.getZ() + 1;
            // End the eave before the gate lane, including multi-gate long plots.
            boolean farEnd = type == BuildingType.MELON_FIELD || type == BuildingType.PASTURE_AREA || type == BuildingType.TREE_FARM;
            if (farEnd) { origin = origin.relative(along, across - 1); along = along.getOpposite(); }
            int roofWidth = 7;
            for (var gate : field.entrances()) {
                if (gate.outward() != side) continue;
                int offset = (gate.position().getX() - origin.getX()) * along.getStepX()
                        + (gate.position().getZ() - origin.getZ()) * along.getStepZ();
                roofWidth = Math.min(roofWidth, offset);
            }
            new Shed(parts, origin, along, side.getOpposite(), roofWidth).build(type);
        }
        var ordered = new ArrayList<>(parts.values());
        ordered.sort(Comparator.comparingInt((BlueprintPlacement p) -> BlueprintTemplates.areaPlacementOrder(type, version, p))
                .thenComparingInt(p -> p.position().getY()).thenComparingInt(p -> p.position().getX())
                .thenComparingInt(p -> p.position().getZ()));
        int top = ordered.stream().mapToInt(p -> p.position().getY()).max().orElse(y);
        return new BuildingBlueprintTemplate(type, field.anchor(), facing, max.getX()-min.getX()+1, max.getZ()-min.getZ()+1,
                top-y+2, min.below(), max.atY(top), field.transitionMargin(), ordered, field.entrances());
    }

    private static void put(Map<BlockPos, BlueprintPlacement> parts, BlockPos pos, BlockState state) {
        parts.put(pos, new BlueprintPlacement(pos, state, state.getBlock().asItem(), BlueprintPlacementMode.STRUCTURE));
    }

    private record Shed(Map<BlockPos, BlueprintPlacement> parts, BlockPos origin, Direction along, Direction inward, int width) {
        void put(int u, int h, int v, BlockState state) {
            FieldShelters.put(parts, origin.relative(along,u).relative(inward,v).above(h), state);
        }
        void build(BuildingType type) {
            boolean grain = type == BuildingType.FARM_FIELD, fruit = type == BuildingType.MELON_FIELD;
            boolean pasture = type == BuildingType.PASTURE_AREA, wood = type == BuildingType.TREE_FARM;
            var log = (grain ? Blocks.OAK_LOG : Blocks.SPRUCE_LOG).defaultBlockState();
            int depth = pasture ? 6 : wood ? 3 : 4;
            for (int u : new int[]{1,width-2}) {
                for (int v : new int[]{wood ? 0 : 1, pasture ? 4 : wood ? 2 : 3}) {
                    for (int h = 0; h < 3; h++) {
                        // Keep fence bases, including the barrier under a shelter post.
                        if (h > 0 || v != 3) put(u,h,v,log);
                    }
                }
            }
            for (int u=0; u<width; u++) {
                for (int v=0; v<depth; v++) {
                    if (grain) {
                        int height = v == 1 || v == 2 ? 3 : 2;
                        put(u,height,v,Blocks.SPRUCE_STAIRS.defaultBlockState().setValue(StairBlock.FACING,v <= 1 ? inward : inward.getOpposite()));
                    } else if (wood) {
                        if (v==2) put(u,3,v,Blocks.SPRUCE_STAIRS.defaultBlockState().setValue(StairBlock.FACING,inward.getOpposite()));
                        else put(u,3,v,(v==1 ? Blocks.SPRUCE_PLANKS : Blocks.SPRUCE_SLAB).defaultBlockState());
                    } else {
                        int edge = pasture ? Math.min(v, depth-1-v) : Math.min(u, width-1-u);
                        Block plank = fruit ? Blocks.OAK_PLANKS : Blocks.SPRUCE_PLANKS;
                        Block slab = fruit ? Blocks.OAK_SLAB : Blocks.SPRUCE_SLAB;
                        for (int h=3; h<3+edge/2; h++) put(u,h,v,plank.defaultBlockState());
                        put(u,3+edge/2,v,(edge%2==0 ? slab : plank).defaultBlockState());
                    }
                }
            }
            for (int u=1; u<width-1; u++) {
                if (grain) {
                    put(u,1,2,log.setValue(RotatedPillarBlock.AXIS,along.getAxis()));
                    if (u>1 && u<width-2) put(u,0,2,Blocks.HAY_BLOCK.defaultBlockState().setValue(RotatedPillarBlock.AXIS,along.getAxis()));
                    if (u==2 || u==width-3) put(u,0,1,Blocks.HAY_BLOCK.defaultBlockState().setValue(RotatedPillarBlock.AXIS,inward.getAxis()));
                } else if (fruit) {
                    for (int v : new int[]{1,3}) put(u,2,v,log.setValue(RotatedPillarBlock.AXIS,along.getAxis()));
                    put(u,0,2,Blocks.SPRUCE_SLAB.defaultBlockState().setValue(BlockStateProperties.SLAB_TYPE,SlabType.TOP));
                    if (u==width/2) put(u,1,2,Blocks.COMPOSTER.defaultBlockState());
                    else if (u==2 || u==width-3) put(u,1,2,Blocks.MELON.defaultBlockState());
                } else if (pasture) {
                    if (u>=2 && u<=width-3) put(u,0,1,Blocks.HAY_BLOCK.defaultBlockState().setValue(RotatedPillarBlock.AXIS,along.getAxis()));
                } else {
                    var stack = Blocks.OAK_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS,along.getAxis());
                    put(u,0,2,stack); put(u,0,1,stack); put(u,1,1,stack);
                }
            }
        }
    }
}
