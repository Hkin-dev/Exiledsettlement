package com.hkin.exiledsettlement.road;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.Blocks;
import com.hkin.exiledsettlement.terrain.*;
import com.hkin.exiledsettlement.region.ProductionRegionService;
import java.util.*;

/** Planned doorway elevation and actual final landing; never changes blocks. */
public final class RoadEntranceService {
    private RoadEntranceService() { }
    public static BlockPos outside(BuildingBlueprintTemplate t,BlueprintEntrance e) {
        if(t.type()==com.hkin.exiledsettlement.building.BuildingType.CITY_GATE)return e.position().below();
        var p=e.position();
        while(p.getX()>=t.minCorner().getX() && p.getX()<=t.maxCorner().getX()
                && p.getZ()>=t.minCorner().getZ() && p.getZ()<=t.maxCorner().getZ())p=p.relative(e.outward());
        return p.below();
    }
    /** The only cells a road job may touch between the outer landing and
     * the threshold. The threshold and all permanent template blocks belong
     * to the building. A missing tread requires a physical, paid fill. */
    public static boolean porch(BuildingBlueprintTemplate t,BlueprintEntrance e,BlockPos at,boolean tread){
        var door=e.position();int h=at.getY()-door.getY();
        if(tread?h!=-1:h<0 || h>1)return false;
        var outward=e.outward();
        int distance=(at.getX()-door.getX())*outward.getStepX()+(at.getZ()-door.getZ())*outward.getStepZ();
        int length=outside(t,e).above().distManhattan(door);
        if(distance<=0 || distance>length || tread && distance==length
                || !door.relative(outward,distance).above(h).equals(at))return false;
        var goal=t.placementAt(at);
        if(tread)return goal==null;
        return goal==null || goal.state().isAir() || !goal.mode().isFinalStructure();
    }
    /** The template's porch may still contain original terrain after construction. */
    public static TerrainProject prepare(ServerLevel level,SettlementRecord s,AutoRoadState.Route route,OptionalWorkBudget capacity){
        var building=s.building(route.building);
        if(building==null || !BlueprintTemplates.hasTemplate(building))return null;
        var t=BlueprintTemplates.createForBuilding(building);
        var e=t.entrances().stream().filter(a->outside(t,a).equals(route.entrance)).findFirst().orElse(null);
        if(e==null)return null;
        var steps=new ArrayList<TerrainProject.Step>();
        for(var feet=route.entrance.above();!feet.equals(e.position());feet=feet.relative(e.outward().getOpposite())){
            for(int h=1;h>=0;h--){
                var at=feet.above(h);if(!level.hasChunkAt(at))return null;
                var state=level.getBlockState(at);
                if(state.isAir() || !porch(t,e,at,false))continue;
                if(state.getBlock() instanceof DoorBlock || state.hasBlockEntity() || !state.getFluidState().isEmpty()
                        || !TerrainService.natural(state) || state.getDestroySpeed(level,at)<0
                        || s.community().danger(at) || s.decorations().forbidden(at) || s.terrain().suppressed.contains(at.asLong()))continue;
                steps.add(new TerrainProject.Step(at,Blocks.AIR.defaultBlockState(),state));
            }
            var floor=feet.below();
            if(!porch(t,e,floor,true))continue;
            var state=level.getBlockState(floor);
            if(!(state.isAir() || state.is(Blocks.SHORT_GRASS) || state.is(Blocks.FERN) || state.is(Blocks.SNOW))
                    || s.community().danger(floor) || s.decorations().forbidden(floor)
                    || s.terrain().suppressed.contains(floor.asLong())
                    || !TerrainSurface.ground(level,floor.below()))continue;
            if(!state.isAir())steps.add(new TerrainProject.Step(floor,Blocks.AIR.defaultBlockState(),state));
            steps.add(new TerrainProject.Step(floor,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState()));
        }
        if(steps.isEmpty() || !capacity.fits(steps,null))return null;
        var project=ProductionRegionService.publish(level,s,building.id(),"建筑入口净空与落脚面",e.position(),steps);
        if(project!=null){project.road=true;project.entranceAccess=true;project.explicit=false;project.dependencies.add(route.id);s.terrain().index(project);capacity.reserve(steps,null);}
        return project;
    }
    public static String blocker(ServerLevel level,SettlementRecord s,AutoRoadState.Route route) {
        if(route.manualBridge)return "";
        if(BridgeRoadConnections.bridge(s,route.building)!=null)return BridgeRoadConnections.blocker(level,s,route);
        var building=s.building(route.building);var site=s.blueprint(route.building);
        if(building!=null && !BlueprintTemplates.hasTemplate(building))return "";
        if(building==null && site==null)return "入口母建筑不存在";
        var t=building!=null?BlueprintTemplates.createForBuilding(building):BlueprintTemplates.create(site);
        var e=t.entrances().stream().filter(a->outside(t,a).equals(route.entrance)).findFirst().orElse(null);
        if(e==null)return "道路终点未对齐门槛标高";
        if(!route.containsCell(route.entrance))return "道路尚未延伸到门前";
        var previous=route.entrance;
        var stop=e.position().below();var inward=e.outward().getOpposite();
        while(!previous.equals(stop)) {
            var next=previous.relative(inward);
            if(!level.hasChunkAt(previous) || !level.hasChunkAt(next))return "门前落脚面尚未加载";
            var a=level.getBlockState(previous);var b=level.getBlockState(next);
            // A pending building may still lack its indoor floor: compare its
            // planned floor, while requiring actual ground outside its shell.
            if(building==null){var from=t.placementAt(previous);
                if(!previous.equals(route.entrance) && from!=null && !from.state().isAir())a=from.state();
                var goal=t.placementAt(next);
                if(goal!=null && !goal.state().isAir())b=goal.state();}
            if((previous.equals(route.entrance) || building!=null) && !RoadSurfaceProfile.usable(level,previous) || a.isAir() || b.isAir()
                    || !RoadSurfaceProfile.joins(level,previous,a,next,b,inward))return "门前落脚面不连续 @ "+next.toShortString();
            if(building!=null)for(int h=1;h<=2;h++){
                var at=next.above(h);var cover=level.getBlockState(at);
                boolean gate=cover.getBlock() instanceof net.minecraft.world.level.block.FenceGateBlock;
                    boolean registered=gate && at.equals(e.position())
                            && com.hkin.exiledsettlement.citizen.FarmAccessService.registeredGate(level,building,e);
                    if(!cover.getFluidState().isEmpty() || gate && !registered
                            || !gate && !cover.getCollisionShape(level,at).isEmpty() && !(cover.getBlock() instanceof DoorBlock)
                            && !com.hkin.exiledsettlement.fortification.FortificationService.panel(cover))
                        return "门口净空受阻 @ "+at.toShortString();
            }
            previous=next;
        }
        return "";
    }
}
