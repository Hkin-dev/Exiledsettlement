package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.blueprint.BlueprintRecord;
import com.hkin.exiledsettlement.citizen.WorkTaskService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import java.util.*;

/** Stable local public work fronts; building and bridge dependencies keep their own ordering. */
public final class PublicWorkAreas {
    public static final int SIZE=16;
    private PublicWorkAreas() {}
    public static long area(BlockPos at){return BlockPos.asLong(Math.floorDiv(at.getX(),SIZE),0,Math.floorDiv(at.getZ(),SIZE));}
    /** A column supporting a road is still earthwork. The road flag
     * controls its grade, ownership and dispatch order, not the worker's
     * ability to stand on the bank or to return safely from a cut. */
    public static boolean embankment(TerrainProject p) {
        return p!=null && p.publicGround && !p.explicit && !p.pitFill && !p.bridge
                && !p.areaClearance && !p.roadReclaim && p.escapeFor==null;
    }
    /** Bridge approach construction already has a surveyed grade per
     * column. Use that same grade for dispatch and for arrival. */
    public static BlockPos approach(SettlementRecord town,TerrainProject p,BlockPos at) {
        if(p==null || at==null)return null;
        if(!p.road)return BridgeBankGrading.shoulder(town,p,at);
        var route=com.hkin.exiledsettlement.road.BridgeRoadConnections.approach(town,p,at);
        return route==null?null:route.cellInColumn(at);
    }
    public static boolean unattended(SettlementRecord town,BlueprintRecord site) {
        return town.autonomous() && site!=null && embankment(site.terrainProject())
                && site.assignmentMode()==com.hkin.exiledsettlement.building.WorksiteAssignmentMode.AUTO
                && applies(town,site);
    }
    public static boolean applies(SettlementRecord s,BlueprintRecord b){
        var p=b==null?null:b.terrainProject();
        return p!=null && (p.publicGround || p.road) && !p.bridge && p.escapeFor==null
                && (p.dependencies.stream().noneMatch(id->WorkTaskService.building(s,s.blueprint(id)))
                    || WorkTaskService.priority(s,b)==2);
    }
    /** One column per area per round, retaining nearby column order inside each area. */
    public static List<Long> interleave(List<Long> columns){
        var areas=new LinkedHashMap<Long,ArrayDeque<Long>>();
        for(long k:columns)areas.computeIfAbsent(area(BlockPos.of(k)),v->new ArrayDeque<>()).add(k);
        var active=new ArrayDeque<>(areas.values());var result=new ArrayList<Long>(columns.size());
        while(!active.isEmpty()){var a=active.remove();result.add(a.remove());if(!a.isEmpty())active.add(a);}
        return result;
    }
    public static Map<Long,Integer> assigned(SettlementRecord s){
        var result=new HashMap<Long,Integer>();
        for(var c:s.citizens())if(c.alive()){
            if((c.workState()==com.hkin.exiledsettlement.citizen.CitizenWorkState.TO_ROAD
                    || c.workState()==com.hkin.exiledsettlement.citizen.CitizenWorkState.TO_ROAD_TOOL) && c.targetPosition()!=null){
                result.merge(area(c.targetPosition()),1,Integer::sum);continue;
            }
            var task=WorkTaskService.task(s,c);var b=task==null?null:s.blueprint(task.child());
            if(applies(s,b))result.merge(area(b.anchor()),1,Integer::sum);
        }
        return result;
    }
}
