package com.hkin.exiledsettlement.fortification;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.*;
import net.minecraft.world.level.block.*;
import java.util.*;

/** Frozen wall-foot grades, never a sample of grass or a parapet's current world height. */
public final class FortificationGroundContract {
    public static final int VERSION=1, SHOULDER=3;
    private FortificationGroundContract(){}
    private static final Map<BuildingBlueprintTemplate,Map<Long,Integer>> CACHE=Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<BuildingBlueprintTemplate,Map<Long,Integer>> SHOULDER_BASIS=Collections.synchronizedMap(new WeakHashMap<>());
    private static long key(BlockPos p){return BlockPos.asLong(p.getX(),0,p.getZ());}
    public static Map<Long,Integer> feet(BuildingBlueprintTemplate t){return CACHE.computeIfAbsent(t,FortificationGroundContract::derive);}
    private static Map<Long,Integer> derive(BuildingBlueprintTemplate t){
        if(!FortificationService.type(t.type()))return Map.of();
        var out=new TreeMap<Long,Integer>();var occupied=FortificationService.columns(t);
        var metadata=CustomTemplateSnapshot.fortificationData(t);
        long[] explicit=metadata.getLongArray("GroundProfiles");
        if(explicit.length>0){
            for(long packed:explicit){var p=BlockPos.of(packed);if(occupied.contains(key(p)))out.merge(key(p),p.getY(),Math::min);}
            return Collections.unmodifiableMap(out);
        }
        // v1 route and first-phase saves have no foot profile. Derive only from
        // their immutable geometry; surrounding soil and snow cannot move it.
        var walk=new ArrayList<BlockPos>();
        for(long packed:metadata.getLongArray("WalkFloors")){
            var p=BlockPos.of(packed);var goal=t.placementAt(p);
            if(goal==null || !nearLine(metadata.getLongArray("Nodes"),p))continue;
            walk.add(p.below(goal.state().getBlock() instanceof StairBlock?1:0));
        }
        if(walk.isEmpty())for(var cell:t.placements()){
            var p=cell.position();if(!cell.mode().isFinalStructure() || !cell.state().is(Blocks.STONE_BRICKS))continue;
            if(solid(t,p.above()) || solid(t,p.above(2)))continue;
            int neighbors=0;for(var d:Direction.Plane.HORIZONTAL)if(solid(t,p.relative(d)))neighbors++;
            if(neighbors<3)continue;
            for(var d:Direction.Plane.HORIZONTAL)if(solid(t,p.relative(d).above())){walk.add(p);break;}
        }
        var tops=new HashMap<Long,Integer>();
        for(var cell:t.placements())if(cell.mode().isFinalStructure() && cell.state().is(Blocks.SPRUCE_LOG))
            tops.merge(key(cell.position()),cell.position().getY(),Math::max);
        tops.forEach((k,y)->out.put(k,y-4));
        for(long k:occupied)if(!out.containsKey(k)){
            var at=BlockPos.of(k);BlockPos nearest=null;double best=10;
            for(var p:walk){double d=Math.pow(p.getX()-at.getX(),2)+Math.pow(p.getZ()-at.getZ(),2);if(d<best || d==best && nearest!=null && p.getY()<nearest.getY()){best=d;nearest=p;}}
            if(nearest!=null)out.put(k,nearest.getY()-4);
        }
        // Exact gate platforms supersede inferred wall feet at the opening.
        for(var p:FortificationService.passageFloors(t))out.put(key(p),p.getY());
        return Collections.unmodifiableMap(out);
    }
    private static boolean solid(BuildingBlueprintTemplate t,BlockPos p){var v=t.placementAt(p);return v!=null&&v.mode().isFinalStructure()&&!v.state().isAir();}
    private static boolean nearLine(long[] nodes,BlockPos p){
        if(nodes.length<2)return true;
        for(int i=1;i<nodes.length;i++){
            var a=BlockPos.of(nodes[i-1]);var b=BlockPos.of(nodes[i]);double dx=b.getX()-a.getX(),dz=b.getZ()-a.getZ(),length=dx*dx+dz*dz;
            if(length==0)continue;double f=Math.clamp(((p.getX()-a.getX())*dx+(p.getZ()-a.getZ())*dz)/length,0,1);
            if(Math.pow(p.getX()-a.getX()-f*dx,2)+Math.pow(p.getZ()-a.getZ()-f*dz,2)<=9)return true;
        }return false;
    }
    public static Map<Long,Integer> around(SettlementRecord s){
        var targets=new HashMap<Long,Integer>();var occupied=new HashSet<Long>();
        for(var b:s.buildings())if(b.active()&&!b.demolitionQueued()&&FortificationService.type(b.type()))add(BlueprintTemplates.createForBuilding(b),targets,occupied);
        for(var b:s.formalBlueprints())if(!b.cancellationQueued()&&FortificationService.type(b.type()))add(BlueprintTemplates.create(b),targets,occupied);
        occupied.forEach(targets::remove);return Map.copyOf(targets);
    }
    public static Map<Long,Integer> shoulders(BuildingBlueprintTemplate t){
        var targets=new HashMap<Long,Integer>();var occupied=new HashSet<Long>();add(t,targets,occupied);
        occupied.forEach(targets::remove);return Map.copyOf(targets);
    }
    /** Existing registered facilities keep their geometry. A new wall must make
     * these conflicts reviewable rather than promise an impossible low shoulder. */
    public static Map<BlockPos,String> conflicts(net.minecraft.server.level.ServerLevel level,SettlementRecord s,BuildingBlueprintTemplate t){
        var otherFeet=new HashMap<Long,Integer>();
        for(var b:s.buildings())if(b.active()&&!b.demolitionQueued()&&FortificationService.type(b.type()))otherFeet.putAll(feet(BlueprintTemplates.createForBuilding(b)));
        for(var b:s.formalBlueprints())if(!b.cancellationQueued()&&FortificationService.type(b.type()))otherFeet.putAll(feet(BlueprintTemplates.create(b)));
        var result=new LinkedHashMap<BlockPos,String>();
        for(var e:shoulders(t).entrySet()){
            var at=BlockPos.of(e.getKey()).atY(e.getValue());
            if(com.hkin.exiledsettlement.terrain.InstantTerrainService.reserved(s,at)&&!Objects.equals(otherFeet.get(e.getKey()),e.getValue()))
                result.put(at,"墙脚过渡与登记设施重合，请移动墙线或城门");
            var road=com.hkin.exiledsettlement.road.RoadSpaceData.get(level).columnHeight(at);
            if(road!=null&&road!=at.getY()&&com.hkin.exiledsettlement.terrain.PublicGroundService.fixedRoad(level,s,at.atY(road)))
                result.put(at,"墙脚与固定道路高度不同，请移动接头或城门");
        }return Map.copyOf(result);
    }
    private static void add(BuildingBlueprintTemplate t,Map<Long,Integer> targets,Set<Long> occupied){
        occupied.addAll(FortificationService.columns(t));
        // The optional eaves and braces belong to the building, but their
        // shadows must not move the three-cell shoulder beyond its old boundary.
        var basis=SHOULDER_BASIS.computeIfAbsent(t,template->{
            var core=CustomTemplateSnapshot.fortificationData(template).getLongArray("CoreGroundProfiles");
            if(core.length==0)return feet(template);
            var map=new HashMap<Long,Integer>();for(long packed:core){var p=BlockPos.of(packed);map.put(key(p),p.getY());}
            return Map.copyOf(map);
        });
        basis.forEach((k,y)->{var p=BlockPos.of(k);
            for(int dx=-SHOULDER;dx<=SHOULDER;dx++)for(int dz=-SHOULDER;dz<=SHOULDER;dz++)if(Math.abs(dx)+Math.abs(dz)<=SHOULDER)
                targets.merge(key(p.offset(dx,0,dz)),y,Math::min);
        });
    }
}
