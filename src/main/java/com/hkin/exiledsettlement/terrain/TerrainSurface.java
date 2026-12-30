package com.hkin.exiledsettlement.terrain;

import net.minecraft.core.*;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import java.util.function.Function;

/** Read-only ground geometry. Recognition never authorizes clearing or changing a block. */
public final class TerrainSurface {
    private TerrainSurface() {}
    /** Unworked geologic stone. Vanilla's base stone tag omits the two
     * common cave deposits even when a river exposes them at the surface.
     * Carved stone, ores and stone bricks are not part of this group. */
    public static boolean rock(BlockState state) {
        return state.is(net.minecraft.tags.BlockTags.BASE_STONE_OVERWORLD)
                || state.is(Blocks.DRIPSTONE_BLOCK) || state.is(Blocks.CALCITE);
    }

    /** Natural banks can have separate soil, clay and gravel strata.
     * This classifies excavatable terrain only. It is not a price group,
     * sowing rule or permission to replace constructed masonry. */
    public static boolean soil(BlockState state) {
        return state.is(net.minecraft.tags.BlockTags.DIRT) || state.is(Blocks.CLAY) || state.is(Blocks.MUD);
    }
    public static boolean sediment(BlockState state) {
        return soil(state) || state.is(Blocks.GRAVEL) || state.is(Blocks.SAND) || state.is(Blocks.RED_SAND);
    }
    /** These can carry a walking resident but cannot bear a permanent
     * foundation. Packed and blue ice do not thaw like ordinary ice. */
    public static boolean temporary(BlockState state) {
        return state.is(Blocks.ICE) || state.is(Blocks.FROSTED_ICE) || state.is(Blocks.SNOW);
    }
    /** Ice is a temporary phase of a water surface. At a shallow
     * shore the bottom can touch the ice itself. Follow an unbroken
     * one-block surface layer over natural sediment back to real water.
     * Never recognise a wall, packed ice or an isolated block this way.
     * A missing chunk is not evidence. The one-chunk shore search is
     * geometric only; excavation still needs a registered approach. */
    public static boolean frozenWater(LevelReader level,BlockPos at) {
        if(!level.hasChunkAt(at) || level.isOutsideBuildHeight(at.below())
                || !thaws(level.getBlockState(at)))return false;
        var under=level.getBlockState(at.below());
        if(TerrainService.replaceableWater(under))return true;
        if(!shallow(level,at,under))return false;
        for(var d:Direction.Plane.HORIZONTAL) {
            for(int distance=1;distance<=16;distance++) {
                var p=at.relative(d,distance);
                if(!level.hasChunkAt(p))break;
                var top=level.getBlockState(p);
                if(TerrainService.replaceableWater(top))return true;
                if(!thaws(top))break;
                var bed=level.getBlockState(p.below());
                if(TerrainService.replaceableWater(bed))return true;
                if(!shallow(level,p,bed))break;
            }
        }
        return false;
    }
    private static boolean thaws(BlockState state){
        return state.is(Blocks.ICE) || state.is(Blocks.FROSTED_ICE);
    }
    private static boolean shallow(LevelReader level,BlockPos p,BlockState bed){
        if(!sediment(bed) && !rock(bed))return false;
        var cover=level.getBlockState(p.above());
        return cover.isAir() || cover.is(Blocks.SNOW);
    }
    /** A dry cut must stay dry after the block disappears. A river can
     * run over an intact ceiling or along a wall of the proposed cut.
     * Look only at exposed faces which can feed the new open cell. */
    public static boolean dryOpening(LevelReader level,BlockPos at){
        if(fluidFace(level,at.above()))return false;
        for(var side:Direction.Plane.HORIZONTAL)
            if(fluidFace(level,at.relative(side)))return false;
        return true;
    }
    private static boolean fluidFace(LevelReader level,BlockPos at) {
        if(level.isOutsideBuildHeight(at))return false;
        if(!level.hasChunkAt(at))return true;
        var state=level.getBlockState(at);
        return !state.getFluidState().isEmpty() || frozenWater(level,at);
    }
    /** A permanent load needs a continuous bearing path through loose
     * sediment. The top of suspended sand is solid until its first neighbour
     * update. Soil on intact rock/sand can be used without excavating it. */
    public static boolean bearing(LevelReader level, BlockPos at) {
        return bearingBase(level,at)!=null;
    }
    public static BlockPos bearingBase(LevelReader level,BlockPos at) {
        return bearingBase(level,at,level::getBlockState);
    }
    private static BlockPos bearingBase(LevelReader level,BlockPos at,Function<BlockPos,BlockState> view) {
        if (!level.hasChunkAt(at)) return null;
        for (var p=at;!level.isOutsideBuildHeight(p);p=p.below()) {
            var state=view.apply(p);
            if (temporary(state) || !state.getFluidState().isEmpty()
                    || !state.isFaceSturdy(level,p,Direction.UP)) return null;
            if (!(state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock)) return p;
        }
        return null;
    }
    /** A loose column presents a full collision box even when its bottom
     * is over a cave. A neighbour update can drop the entire stack. Use the
     * same bearing test for siting, access and a worker's actual foothold.
     * Ordinary non-falling surfaces keep their existing movement rules. */
    public static boolean unstableSediment(LevelReader level, BlockPos at, BlockState surface) {
        return surface.getBlock() instanceof net.minecraft.world.level.block.FallingBlock
                && !bearing(level,at);
    }

    /** When surveying a proposed floor, read the cap and every layer of
     * its supporting column from the same view. No planned state is used
     * for live navigation or a worker's current footing. */
    public static boolean unstableSediment(LevelReader level,BlockPos at,Function<BlockPos,BlockState> view) {
        return view.apply(at).getBlock() instanceof net.minecraft.world.level.block.FallingBlock
                && bearingBase(level,at,view)==null;
    }

    /** Thin upright barriers are obstacles above terrain, never the terrain's elevation. */
    public static boolean barrier(net.minecraft.world.level.block.state.BlockState state){
        var b=state.getBlock();return b instanceof net.minecraft.world.level.block.WallBlock
                || b instanceof net.minecraft.world.level.block.FenceBlock
                || b instanceof net.minecraft.world.level.block.FenceGateBlock
                || b instanceof net.minecraft.world.level.block.IronBarsBlock;
    }
    /** A trunk can carry branches but not a permanent road column. */
    public static boolean columnBase(LevelReader level,BlockPos at,BlockState state) {
        return ground(level,at,state) && !com.hkin.exiledsettlement.citizen.TreeSurvey.candidate(state);
    }
    public static boolean ground(LevelReader level, BlockPos at) {
        if (!level.hasChunkAt(at) || level.isOutsideBuildHeight(at)) return false;
        return ground(level,at,level.getBlockState(at));
    }
    public static boolean ground(LevelReader level, BlockPos at, net.minecraft.world.level.block.state.BlockState state) {
        if (!level.hasChunkAt(at) || level.isOutsideBuildHeight(at)) return false;
        if (barrier(state) || temporary(state) || state.hasBlockEntity() || !state.getFluidState().isEmpty()
                || PitFillSurface.vegetation(state) || state.is(net.minecraft.tags.BlockTags.LEAVES)) return false;
        var shape = state.getCollisionShape(level, at);
        return !shape.isEmpty() && shape.max(Direction.Axis.Y)-shape.min(Direction.Axis.Y)>=0.5
                && (Block.isFaceFull(shape, Direction.DOWN) || Block.isFaceFull(shape, Direction.UP));
    }
}
