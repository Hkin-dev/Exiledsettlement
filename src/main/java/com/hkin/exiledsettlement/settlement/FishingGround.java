package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.citizen.TerrainWorkSafety;
import com.hkin.exiledsettlement.building.BuildingType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import java.util.*;

/** The same actual shore must support a proposal, shift and completed catch.
 * A remembered assignment is not evidence that a pond still exists. */
public final class FishingGround {
    private FishingGround(){}
    private static final int RADIUS=10, VERTICAL=3;
    // A flat bank or a single step above open water. Being close to a
    // pond through a wall, on a cliff, or in the pond is not a cast.
    private static final int BANK_RISE=1;

    private static boolean near(BlockPos hut,BlockPos p){
        return Math.abs(hut.getY()-p.getY())<=VERTICAL && Math.abs(hut.getX()-p.getX())<=RADIUS
                && Math.abs(hut.getZ()-p.getZ())<=RADIUS;
    }
    private static boolean inside(ServerLevel level,SettlementRecord town,BlockPos p) {
        return level.hasChunkAt(p) && !level.isOutsideBuildHeight(p) && level.getWorldBorder().isWithinBounds(p)
                && town.contains(p) && !town.community().danger(p);
    }
    private static boolean clear(ServerLevel level,BlockPos p) {
        return !level.isOutsideBuildHeight(p) && level.getFluidState(p).isEmpty()
                && level.getBlockState(p).getCollisionShape(level,p).isEmpty();
    }
    private static boolean water(ServerLevel level,SettlementRecord town,BlockPos p){
        if(!level.hasChunkAt(p) || !level.getFluidState(p).is(FluidTags.WATER) || !inside(level,town,p))return false;
        var surface=level.getBlockState(p);
        return surface.getCollisionShape(level,p).isEmpty() && !surface.hasBlockEntity() && clear(level,p.above());
    }
    private static boolean dry(ServerLevel level,SettlementRecord town,BlockPos feet){
        if(!inside(level,town,feet) || !TerrainWorkSafety.safeStation(level,feet))return false;
        var ground=feet.below();
        var base=level.getBlockState(ground);
        if(!base.isFaceSturdy(level,ground,Direction.UP) || !base.getFluidState().isEmpty()
                || base.is(Blocks.SCAFFOLDING))return false;
        return clear(level,feet) && clear(level,feet.above());
    }

    /** For one real water face there is at most one dry standing height.
     * Survey, dispatch, production, and the terrain planner share this edge. */
    private static BlockPos bank(ServerLevel level,SettlementRecord town,BlockPos water,Direction side){
        for(int rise=0;rise<=BANK_RISE;rise++){
            if(rise>0 && !clear(level,water.above(rise+1)))break;
            var feet=water.relative(side).above(rise+1);
            if(dry(level,town,feet))return feet;
        }
        return null;
    }
    public static boolean valid(ServerLevel level,SettlementRecord town,BlockPos hut,BlockPos feet){
        for(var d:Direction.Plane.HORIZONTAL)for(int rise=0;rise<=BANK_RISE;rise++){
            var p=feet.relative(d).below(rise+1);
            if(near(hut,p) && water(level,town,p) && feet.equals(bank(level,town,p,d.getOpposite())))return true;
        }
        return false;
    }
    public static List<BlockPos> stations(ServerLevel level,SettlementRecord town,BlockPos hut,int limit){
        if(limit<=0)return List.of();
        var candidates=new LinkedHashSet<BlockPos>();
        for(var p:BlockPos.withinManhattan(hut,RADIUS,VERTICAL,RADIUS)){
            if(!water(level,town,p))continue;
            for(var dir:Direction.Plane.HORIZONTAL){
                var station=bank(level,town,p,dir);
                if(station!=null)candidates.add(station.immutable());
                if(candidates.size()>=limit)return List.copyOf(candidates);
            }
        }
        return List.copyOf(candidates);
    }

    /** The casting space lies outside the structure. Protect both ends
     * from optional public grading, even if no fisher is on duty today.
     * Re-evaluate the local column, never load a chunk or reserve a lake
     * merely because it falls in a bounding box. */
    public static boolean inUse(ServerLevel level,SettlementRecord town,BlockPos column){
        for(var b:town.buildings())if(b.active() && !b.demolitionQueued()
                && b.type()==BuildingType.FISHING_HUT && uses(level,town,b.position(),column))return true;
        for(var b:town.formalBlueprints())if(!b.cancellationQueued()
                && b.type()==BuildingType.FISHING_HUT && uses(level,town,b.anchor(),column))return true;
        return false;
    }
    private static boolean uses(ServerLevel level,SettlementRecord town,BlockPos hut,BlockPos column){
        if(Math.abs(hut.getX()-column.getX())>RADIUS+1 || Math.abs(hut.getZ()-column.getZ())>RADIUS+1)return false;
        for(int y=hut.getY()-VERTICAL;y<=hut.getY()+VERTICAL;y++){
            var at=column.atY(y);
            if(near(hut,at) && water(level,town,at)){
                for(var d:Direction.Plane.HORIZONTAL)if(bank(level,town,at,d)!=null)return true;
            }
            for(var d:Direction.Plane.HORIZONTAL){
                var p=at.relative(d);
                if(near(hut,p) && water(level,town,p) && bank(level,town,p,d.getOpposite())!=null)return true;
            }
        }
        return false;
    }

    public static boolean available(ServerLevel level,SettlementRecord town,BlockPos hut){
        return !stations(level,town,hut,1).isEmpty();
    }

    static boolean proposal(ServerLevel level,SettlementRecord town,BlockPos hut,BlockPos min,BlockPos max,int height){
        for(var station:stations(level,town,hut,12)){
            // No point on the planned floor or in its margin can prove a future pond.
            int gap=Math.max(Math.max(min.getX()-station.getX(),station.getX()-max.getX()),
                    Math.max(min.getZ()-station.getZ(),station.getZ()-max.getZ()));
            if(gap<2 || Math.abs(station.getY()-height-1)>2)continue;
            if(SurveyAccess.from(level,town,station.below(),min,max,height))return true;
        }
        return false;
    }
}
