package com.hkin.exiledsettlement.fortification;

import com.hkin.exiledsettlement.blueprint.BuildingBlueprintTemplate;
import com.hkin.exiledsettlement.blueprint.CustomTemplateSnapshot;
import com.hkin.exiledsettlement.road.RoadSurfaceProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import java.util.*;
import java.util.function.Predicate;

/** A closed perimeter must retain a real exit while its ordinary work advances. */
public final class FortificationConstruction {
    private FortificationConstruction(){}
    private static final Predicate<BlockPos> ALL=p->true;
    private static final Map<BuildingBlueprintTemplate,Geometry> CACHE=Collections.synchronizedMap(new WeakHashMap<>());
    private record Exit(BlockPos center,Direction outward,int depth,List<BlockPos> floors){}
    private record Geometry(boolean route,boolean closed,boolean standalone,List<Exit> exits,Map<Long,Integer> foundationCeilings){}
    public record Assessment(Predicate<BlockPos> allowed,String reason){}
    private static long column(BlockPos p){return BlockPos.asLong(p.getX(),0,p.getZ());}
    private static Geometry geometry(BuildingBlueprintTemplate template){
        return CACHE.computeIfAbsent(template,t->{
            var metadata=CustomTemplateSnapshot.fortificationData(t);
            if(metadata.isEmpty()||metadata.getBoolean("LegacySelection"))return new Geometry(false,false,false,List.of(),Map.of());
            long[] nodes=metadata.getLongArray("Nodes");
            boolean closed=nodes.length>=3 && column(BlockPos.of(nodes[0]))==column(BlockPos.of(nodes[nodes.length-1]));
            boolean standalone=metadata.getString("Mode").startsWith("gate_");
            if(!closed&&!standalone)return new Geometry(true,false,false,List.of(),Map.of());
            var exits=new ArrayList<Exit>();var ceilings=new HashMap<Long,Integer>();
            var gates=metadata.getList("ResolvedGates",Tag.TAG_COMPOUND);
            if(gates.size()>FortificationLayout.MAX_GATES)return new Geometry(true,closed,standalone,List.of(),Map.of());
            for(int i=0;i<gates.size();i++){
                var gate=gates.getCompound(i);var facing=Direction.byName(gate.getString("Facing"));int depth=gate.getInt("Depth");
                if(facing==null || !facing.getAxis().isHorizontal() || depth!=1&&depth!=4)continue;
                var center=BlockPos.of(gate.getLong("Center")).atY(gate.getInt("Surface"));var lateral=facing.getClockWise();
                var floors=new ArrayList<BlockPos>();boolean valid=true;
                for(int side=-3;side<depth+3;side++)for(int across=-1;across<=1;across++){
                    var p=center.relative(facing.getOpposite(),side).relative(lateral,across);var goal=t.placementAt(p);
                    if(goal==null || !goal.mode().isFinalStructure() || goal.state().isAir()){valid=false;break;}
                    floors.add(p);
                }
                if(valid){
                    exits.add(new Exit(center,facing,depth,List.copyOf(floors)));
                    for(var p:floors)ceilings.merge(column(p),p.getY(),Math::min);
                }
            }
            return new Geometry(true,closed,standalone,List.copyOf(exits),Map.copyOf(ceilings));
        });
    }
    /** The immutable template classification is cached; this does not inspect the world. */
    public static boolean route(BuildingBlueprintTemplate template){return geometry(template).route();}
    public static boolean closed(BuildingBlueprintTemplate template){return geometry(template).closed();}
    public static Predicate<BlockPos> allowed(ServerLevel level,BuildingBlueprintTemplate template){return inspect(level,template).allowed();}
    public static String reason(ServerLevel level,BuildingBlueprintTemplate template){return inspect(level,template).reason();}
    /** A raised closed perimeter must not depend on an unplanned future approach. */
    public static String planningProblem(ServerLevel level,BuildingBlueprintTemplate template){
        var geometry=geometry(template);if(!geometry.closed()&&!geometry.standalone())return "";
        for(var exit:geometry.exits()){
            var lateral=exit.outward().getClockWise();boolean connected=true;
            for(int across=-1;across<=1;across++){
                var outer=exit.center().relative(exit.outward(),3).relative(lateral,across);
                var inner=exit.center().relative(exit.outward().getOpposite(),exit.depth()+2).relative(lateral,across);
                if(!plannedApproach(level,template,outer,exit.outward())
                        || !plannedApproach(level,template,inner,exit.outward().getOpposite())){connected=false;break;}
            }
            if(connected)return "";
        }
        return geometry.standalone()?"城门两侧平台无法接到实地，请先接坡路、降低门位或移动城门":"闭合墙缺少可接地的施工出口，请先接门内外坡路、降低门位或保留未闭合墙线";
    }
    private static boolean plannedApproach(ServerLevel level,BuildingBlueprintTemplate template,BlockPos landing,Direction outward){
        if(!level.hasChunkAt(landing))return false;
        var goal=template.placementAt(landing);if(goal==null || !goal.mode().isFinalStructure())return false;
        double edge=RoadSurfaceProfile.edgeHeight(level,landing,goal.state(),outward);
        return approach(level,landing,outward,edge);
    }
    /** One bounded live inspection supplies both the filter and the human-readable reason. */
    public static Assessment inspect(ServerLevel level,BuildingBlueprintTemplate template){
        var geometry=geometry(template);if(!geometry.closed()&&!geometry.standalone())return new Assessment(ALL,"");
        String first="闭合城墙缺少有效城门出口";
        for(var exit:geometry.exits()){
            String obstruction=obstruction(level,exit);if(obstruction.isEmpty())return new Assessment(ALL,"");
            if(first.equals("闭合城墙缺少有效城门出口"))first=obstruction;
        }
        var ceilings=geometry.foundationCeilings();
        return new Assessment(p->{Integer ceiling=ceilings.get(column(p));return ceiling!=null && p.getY()<=ceiling;},
                "先保留可用城门出口："+first+"；当前仅推进门口支撑和地坪，其他墙身等待");
    }
    private static String obstruction(ServerLevel level,Exit exit){
        for(var p:exit.floors()){
            if(!level.hasChunkAt(p))return "门口区块尚未加载";
            if(!RoadSurfaceProfile.usable(level,p))return "门口平台或洞内地坪尚未连成实地 @ "+p.toShortString();
            for(int y=1;y<=4;y++)if(!clear(level,p.above(y)))return "门洞/平台被封闭或净空受阻 @ "+p.above(y).toShortString();
        }
        var lateral=exit.outward().getClockWise();
        for(int across=-1;across<=1;across++){
            var outer=exit.center().relative(exit.outward(),3).relative(lateral,across);
            if(!approach(level,outer,exit.outward()))return "城外平台端部尚无相邻可站地面";
            var inner=exit.center().relative(exit.outward().getOpposite(),exit.depth()+2).relative(lateral,across);
            if(!approach(level,inner,exit.outward().getOpposite()))return "城内平台端部尚无相邻可站地面";
        }
        return "";
    }
    private static boolean clear(ServerLevel level,BlockPos p){
        if(!level.hasChunkAt(p) || level.isOutsideBuildHeight(p))return false;
        var state=level.getBlockState(p);if(!state.getFluidState().isEmpty())return false;
        if(FortificationService.panel(state))return state.getValue(CityGateBlock.OPEN);
        return state.getCollisionShape(level,p).isEmpty();
    }
    private static boolean approach(ServerLevel level,BlockPos landing,Direction outward){
        double edge=RoadSurfaceProfile.edgeHeight(level,landing,level.getBlockState(landing),outward);
        return approach(level,landing,outward,edge);
    }
    private static boolean approach(ServerLevel level,BlockPos landing,Direction outward,double edge){
        for(int dy:new int[]{0,-1,1}){
            var p=landing.relative(outward).above(dy);
            if(!level.hasChunkAt(p) || level.isOutsideBuildHeight(p) || !RoadSurfaceProfile.usable(level,p))continue;
            double next=RoadSurfaceProfile.edgeHeight(level,p,level.getBlockState(p),outward.getOpposite());
            if(Math.abs(edge-next)<=1.0626 && clear(level,p.above()) && clear(level,p.above(2)))return true;
        }
        return false;
    }
}
