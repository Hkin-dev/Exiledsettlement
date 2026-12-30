package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.road.AutoRoadService;
import com.hkin.exiledsettlement.road.BridgeRoadConnections;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import java.util.*;

/** A bank is part of the public grade solution. Never place blocks here.
 * Stop at existing entrances, roads, the surveyed span and open water. */
final class BridgeBankGrading {
    static final int VERSION=1;
    // Same four-column shoulder as a road's public survey footprint.
    private static final int WIDTH=4;
    private BridgeBankGrading(){}

    private static Map<Long,Integer> grades(SettlementRecord town){
        Map<Long,Integer> result=new LinkedHashMap<>();
        if(town.terrain().playerBridges().isEmpty())return result;
        for(var route:town.autoRoads().routes.values()){
            var project=BridgeRoadConnections.bridge(town,route.building);
            if(project==null || !project.playerBridge.buildingModel || project.playerBridge.paused
                    || route.suppressed || !AutoRoadService.routeAllowed(town,route))continue;
            for(var cell:route.cells)result.put(cell.atY(0).asLong(),cell.getY());
        }
        return result;
    }

    /** Grow from both edges at once. A three-wide row has one grade.
     * Preserve known ground when it is already close to the road. On a
     * cliff leave a one-step shoulder then terrace towards the toe.
     * The inner side may terminate immediately on a fixed building pad. */
    static void join(SettlementRecord town,PublicGroundService.State w){
        var front=grades(town);
        front.keySet().retainAll(w.integratedRoads);
        for(int distance=1;distance<=WIDTH && !front.isEmpty();distance++){
            var next=new LinkedHashMap<Long,Integer>();
            for(var entry:front.entrySet())for(var direction:Direction.Plane.HORIZONTAL){
                long k=BlockPos.offset(entry.getKey(),direction);
                if(!w.goals.containsKey(k) || w.anchors.containsKey(k) || w.openWater.contains(k)
                        || w.wet.contains(k) || w.integratedRoads.contains(k) || !w.baselines.containsKey(k))continue;
                int natural=w.baselines.get(k);
                int grade=entry.getValue(),drop=distance==1?1:2;
                int y=Math.clamp(natural,grade-drop,grade+drop);
                // The higher of two meeting fills carries both shoulders.
                next.merge(k,y,Math::max);
            }
            for(var entry:next.entrySet()){
                w.anchors.put(entry.getKey(),entry.getValue());
                w.roadGeneratedAnchors.add(entry.getKey());
            }
            front=next;
        }
    }

    /** Only a commissioned shoulder or its abutting retaining wall may use its
     * finished grade as the work area. No station is created in the
     * world. The resident still needs real footing and works bottom up. */
    static BlockPos shoulder(SettlementRecord town,TerrainProject work,BlockPos at){
        if(!PublicWorkAreas.embankment(work) || work.cancelled || work.heightSuperseded
                || town.terrain().playerBridges().isEmpty())return null;
        long column=at.atY(0).asLong();
        var w=town.terrain().publicGround;
        if(w.integratedRoads.contains(column) || w.openWater.contains(column))return null;
        // A fixed camp rim is never regraded. Only its adjoining public
        // wall can be finished from the same dry work front as the road.
        boolean rim=!w.roadGeneratedAnchors.contains(column);
        if(rim && (work.dependencies.size()!=1 || !work.dependencies.contains(town.id())))return null;
        int reachLimit=rim?1:WIDTH;
        Integer y=w.anchors.get(column);
        if(y==null || !y.equals(w.goals.get(column)) || !work.groundSurfaces.contains(at.atY(y)))return null;
        for(var route:town.autoRoads().routes.values()){
            var project=BridgeRoadConnections.bridge(town,route.building);
            if(project==null || !project.playerBridge.buildingModel || project.playerBridge.paused
                    || route.suppressed || !AutoRoadService.routeAllowed(town,route))continue;
            for(int dx=-reachLimit;dx<=reachLimit;dx++){
                int reach=reachLimit-Math.abs(dx);
                for(int dz=-reach;dz<=reach;dz++)
                    if(route.cellInColumn(at.offset(dx,0,dz))!=null)return at.atY(y);
            }
        }
        return null;
    }

    /** Work from the road outward, preserving normal interleaving within
     * each band. Publication still uses the shared quota and real bills. */
    static List<Long> publishOrder(SettlementRecord town,List<Long> original){
        var road=grades(town);
        if(road.isEmpty())return original;
        var rank=new HashMap<Long,Integer>();
        var front=new LinkedHashSet<>(road.keySet());
        for(int i=0;i<=WIDTH;i++){
            var next=new LinkedHashSet<Long>();
            for(long p:front)if(rank.putIfAbsent(p,i)==null)
                for(var side:Direction.Plane.HORIZONTAL)next.add(BlockPos.offset(p,side));
            front=next;
        }
        var result=new ArrayList<>(original);
        result.sort(Comparator.comparingInt(k->rank.getOrDefault(k,WIDTH+1)));
        return List.copyOf(result);
    }
}
