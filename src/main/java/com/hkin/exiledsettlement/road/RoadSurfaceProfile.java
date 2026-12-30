package com.hkin.exiledsettlement.road;

import net.minecraft.core.*;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;

/** Actual collision-surface heights, including stair facing/shape and slab half. No world edits. */
public final class RoadSurfaceProfile {
    private RoadSurfaceProfile(){ }
    public static double edgeHeight(ServerLevel level,BlockPos p,BlockState state,Direction side){
        double x=.5+side.getStepX()*.49,z=.5+side.getStepZ()*.49,top=0;
        for(var box:state.getCollisionShape(level,p).toAabbs())
            if(x>=box.minX && x<=box.maxX && z>=box.minZ && z<=box.maxZ)top=Math.max(top,box.maxY);
        return p.getY()+top;
    }
    public static int landingGround(ServerLevel level,BlockPos p,Direction side){
        return (int)Math.floor(edgeHeight(level,p,level.getBlockState(p),side)+.125)-1;
    }
    public static boolean equivalent(ServerLevel level,BlockPos p,BlockState actual,BlockState expected){
        for(var d:Direction.Plane.HORIZONTAL)
            if(Math.abs(edgeHeight(level,p,actual,d)-edgeHeight(level,p,expected,d))>.0626)return false;
        return actual.getCollisionShape(level,p).toAabbs().equals(expected.getCollisionShape(level,p).toAabbs());
    }
    /** A level road needs one solid walking surface. The earthworks and
     * paving phases must agree on whether an existing roadbed is usable. */
    public static boolean flatBase(ServerLevel level,BlockPos p,BlockState state){
        if (!level.hasChunkAt(p) || state.hasBlockEntity() || !state.getFluidState().isEmpty()
                || state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock)return false;
        if (state.is(net.minecraft.world.level.block.Blocks.DIRT_PATH))return true;
        return (com.hkin.exiledsettlement.blueprint.FarmEarthworkPlan.soil(state)
                || com.hkin.exiledsettlement.blueprint.CivilMaterials.stone(state.getBlock().asItem()))
                && net.minecraft.world.level.block.Block.isShapeFullBlock(state.getCollisionShape(level,p))
                && state.isFaceSturdy(level,p,Direction.UP);
    }

    public static boolean usable(ServerLevel level,BlockPos p){
        var state=level.getBlockState(p);
        if(state.hasBlockEntity() || !state.getFluidState().isEmpty() || state.isAir())return false;
        // Vanilla paths have a real 15/16-high walking surface but their upper
        // face is not a full sturdy cube. Keep its measured edge height below.
        if(state.is(Blocks.DIRT_PATH))return true;
        if(state.getBlock() instanceof StairBlock || state.getBlock() instanceof SlabBlock)return true;
        return state.isFaceSturdy(level,p,Direction.UP) && state.getCollisionShape(level,p).max(Direction.Axis.Y)<=1;
    }
    /** Measured interface for an existing stair/slab at a short entrance.
     * A diagonal contact alone cannot carry a walking route. */
    static boolean crosses(ServerLevel level,BlockPos center,BlockPos side){
        var dir=Direction.fromDelta(side.getX()-center.getX(),0,side.getZ()-center.getZ());
        return dir!=null && dir.getAxis().isHorizontal() && level.hasChunkAt(center)
                && level.hasChunkAt(side) && usable(level,center) && usable(level,side)
                && joins(level,center,level.getBlockState(center),side,level.getBlockState(side),dir);
    }
    /** Check the design, not temporary gaps in a layer still being built.
     * Only the short, variable-width ends admitted off-grade shoulders.
     * Leave paid player edits, shared decks and longitudinal steps alone. */
    record Shoulder(BlockPos current,BlockPos aligned) {}
    static Shoulder brokenShoulder(ServerLevel level,SettlementRecord town,AutoRoadState.Route route){
        var line=route.centerline;
        if(route.manualBridge || route.width!=3 || line.size()<2)return null;
        // Inspect the stored footprint. The diagonals of a corner are
        // not necessarily a cardinal neighbour of any straight row.
        for(var edge:route.cells)if(BridgeService.column(town,edge)
                && town.terrain().bridgeSurface(edge)==null && !line.contains(edge)
                && !PlayerRoadEdits.retained(level,edge)
                && BridgeRoadConnections.throat(town,edge,line.getFirst(),line.getLast()))
            return new Shoulder(edge,edge);
        for(int end=0;end<2;end++)for(int offset=0;offset<=2 && offset<line.size();offset++){
            int index=end==0?offset:line.size()-1-offset;
            var center=line.get(index);
            if(!route.containsCell(center) || BridgeService.owner(town,center)!=null
                    || AdaptiveRoadService.fixedPassage(level,town,center))continue;
            var prev=line.get(Math.max(0,index-1));
            var next=line.get(Math.min(line.size()-1,index+1));
            for(var d:Direction.Plane.HORIZONTAL){
                if(d.getAxis()==Direction.Axis.X?(next.getX()!=center.getX() || prev.getX()!=center.getX())
                        :(next.getZ()!=center.getZ() || prev.getZ()!=center.getZ()))continue;
                var side=route.cellInColumn(center.relative(d));
                if(side==null || side.getY()==center.getY() || line.contains(side)
                        || PlayerRoadEdits.retained(level,side) || BridgeService.owner(town,side)!=null
                        || AdaptiveRoadService.fixedPassage(level,town,side))continue;
                if(!crosses(level,center,side))return new Shoulder(side,side.atY(center.getY()));
            }
        }
        return null;
    }
    public static boolean connected(ServerLevel level,AutoRoadState.Route route,BlockPos p){
        for(var d:Direction.Plane.HORIZONTAL){var n=p.relative(d);
            var q=route.cellInColumn(n);
            if(q==null || !route.requiresJoin(p,q))continue;
            if(!level.hasChunkAt(q) || !usable(level,q))return false;
            if(!joins(level,p,level.getBlockState(p),q,level.getBlockState(q),d))return false;
        }
        return true;
    }
    public static boolean joins(ServerLevel level,BlockPos p,BlockState a,BlockPos q,BlockState b,Direction d){
        return Math.abs(edgeHeight(level,p,a,d)-edgeHeight(level,q,b,d.getOpposite()))<=.5626;
    }
    /** Aim into actual solid faces: a stair's block center can be empty. */
    public static boolean visibleSurface(ServerLevel level,net.minecraft.world.entity.LivingEntity worker,BlockPos p){
        if(!com.hkin.exiledsettlement.citizen.CitizenInteractionRange.contains(worker,p))return false;
        for(var box:level.getBlockState(p).getCollisionShape(level,p).toAabbs()){
            var point=new net.minecraft.world.phys.Vec3(p.getX()+(box.minX+box.maxX)*.5,
                    p.getY()+box.maxY-.01,p.getZ()+(box.minZ+box.maxZ)*.5);
            var hit=level.clip(new net.minecraft.world.level.ClipContext(worker.getEyePosition(),point,
                    net.minecraft.world.level.ClipContext.Block.COLLIDER,net.minecraft.world.level.ClipContext.Fluid.ANY,worker));
            if(hit.getType()==net.minecraft.world.phys.HitResult.Type.BLOCK && hit.getBlockPos().equals(p))return true;
        }
        return false;
    }
}
