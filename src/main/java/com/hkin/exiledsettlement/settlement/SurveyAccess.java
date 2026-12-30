package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.terrain.TerrainSurface;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.Comparator;
import java.util.HashSet;
import java.util.PriorityQueue;

/** A bounded, read-only proof of a dry, reversible walk around a cut in
 * the terrain. Workers still navigate and check each step independently. */
final class SurveyAccess {
    private SurveyAccess() {}
    private static final int MAX_NODES = 384;
    private static final int EXTRA_STEPS = 24;
    private record Step(BlockPos ground, int distance, int rank) {}

    private static int gap(BlockPos p, BlockPos min, BlockPos max) {
        return Math.max(0,Math.max(min.getX()-p.getX(),p.getX()-max.getX()))
             + Math.max(0,Math.max(min.getZ()-p.getZ(),p.getZ()-max.getZ()));
    }

    private static boolean clear(ServerLevel level, BlockPos at) {
        var state=level.getBlockState(at);
        return state.getFluidState().isEmpty() && state.getCollisionShape(level,at).isEmpty()
                && !state.is(BlockTags.FIRE) && !state.is(Blocks.SWEET_BERRY_BUSH)
                && !state.is(Blocks.WITHER_ROSE) && !state.is(Blocks.POWDER_SNOW);
    }

    private static boolean standing(ServerLevel level, SettlementRecord town, BlockPos ground) {
        if (!town.contains(ground) || !level.getWorldBorder().isWithinBounds(ground)
                || town.community().danger(ground)) return false;
        var floor=level.getBlockState(ground);
        if (!floor.isFaceSturdy(level,ground,Direction.UP) || !floor.getFluidState().isEmpty()
                || TerrainSurface.unstableSediment(level,ground,floor)
                || floor.is(Blocks.MAGMA_BLOCK) || floor.is(Blocks.CACTUS) || floor.is(Blocks.POWDER_SNOW)
                || !clear(level,ground.above()) || !clear(level,ground.above(2))) return false;
        // A roof is not a starting point. Use the actual two-block gap at
        // the camp, with the height map only as an extra check for cliffs.
        for (var side:Direction.Plane.HORIZONTAL) {
            var col=ground.relative(side);
            if (!level.hasChunkAt(col)
                    || ground.getY()-level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                                                    col.getX(),col.getZ())+1>3) return false;
        }
        return true;
    }

    static boolean detour(ServerLevel level, SettlementRecord town, BlockPos min, BlockPos max, int height) {
        return from(level,town,town.corePosition().below(),min,max,height);
    }
    static boolean from(ServerLevel level, SettlementRecord town, BlockPos core,BlockPos min, BlockPos max, int height) {
        int budget=Math.min(96,gap(core,min,max)+EXTRA_STEPS);
        int low=Math.min(height,core.getY())-4, high=Math.max(height,core.getY())+4;
        var frontier=new PriorityQueue<>(Comparator.comparingInt(Step::rank).thenComparingInt(Step::distance)
                .thenComparingLong(node->node.ground().asLong()));
        var seen=new HashSet<BlockPos>();
        for (var side:Direction.Plane.HORIZONTAL) {
            var start=core.relative(side);
            if (!level.hasChunkAt(start) || !standing(level,town,start)) continue;
            frontier.add(new Step(start,0,gap(start,min,max)));
            seen.add(start);
        }
        while (!frontier.isEmpty() && seen.size()<MAX_NODES) {
            var step=frontier.remove();
            var at=step.ground();
            if (gap(at,min,max)==1 && Math.abs(at.getY()-height)<=2) return true;
            for (var dir:Direction.Plane.HORIZONTAL) {
                var column=at.relative(dir);
                if (!level.hasChunkAt(column)) continue;
                int remaining=gap(column,min,max);
                if (remaining==0 || step.distance()+remaining>budget) continue;
                for (int rise=-1;rise<=1;rise++) {
                    var next=column.above(rise);
                    if (next.getY()<low || next.getY()>high || seen.contains(next)
                            || !standing(level,town,next)) continue;
                    // A one-block step needs headroom over the lower cell in both directions.
                    if (rise!=0 && !clear(level,(rise>0 ? at : next).above(3))) continue;
                    seen.add(next);
                    int distance=step.distance()+1;
                    frontier.add(new Step(next,distance,distance+2*remaining));
                }
            }
        }
        return false;
    }
}
