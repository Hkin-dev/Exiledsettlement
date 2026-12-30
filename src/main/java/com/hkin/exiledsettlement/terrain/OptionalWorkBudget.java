package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.citizen.WorkTaskService;
import com.hkin.exiledsettlement.road.AutoRoadState;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import java.util.*;

/** Admission only. Neither progress, targets, inventory nor world blocks are modified. */
public final class OptionalWorkBudget {
    private final Set<BlockPos> pending=new HashSet<>();
    private final int limit;
    private final SettlementRecord town;
    /** A shared budget has two different consumers: indivisible columns
     * and single positions. Save the next released slots for a waiting
     * column instead of letting one-cell work take each slot immediately.
     * A request is transient and only repeated legal surveys renew it. */
    private record Request(UUID route,BlockPos cell,int seats,long until) {}
    private static final Map<SettlementRecord,Request> waiting=new WeakHashMap<>();
    public static void expire(SettlementRecord town,long now){
        var request=waiting.get(town);
        if(request!=null && (request.until()<now || !com.hkin.exiledsettlement.road.AutoRoadService.allowed(town)))
            waiting.remove(town);
    }
    private int reserved(){
        var request=waiting.get(town);
        return request==null?0:request.seats();
    }
    private final boolean hasBridge;
    private boolean readyBridgeCell;
    private boolean denied;
    private OptionalWorkBudget(SettlementRecord s,int limit){
        this.limit=limit;
        this.town=s;
        hasBridge=s.terrain().playerBridges().stream().anyMatch(p->!p.cancelled && !p.completed
                && !p.playerBridge.paused && !p.done());
        for(var p:s.terrain().unfinishedProjects())if((!p.bridge || p.playerBridge!=null) && !p.areaClearance && (p.publicGround || p.road || p.roadReclaim || p.playerBridge!=null)){
            var site=s.blueprint(p.id);
            if(p.playerBridge!=null && !p.playerBridge.paused && !readyBridgeCell)
                for(int i:p.playerBridge.activeIndices(p))
                    if(p.playerBridge.admitted.get(i) && !p.finished.get(i) && !p.abandoned.get(i)){
                        readyBridgeCell=true;
                        break;
                    }
            for(int i=p.cursor;i<p.steps.size();i++)if(!p.finished.get(i) && !p.abandoned.get(i) && (p.playerBridge==null || p.playerBridge.admitted.get(i))){
                var at=p.steps.get(i).position();
                // Expedition priority must never exempt a bridge cell or
                // unconnected approach from the publication cap.
                if(p.playerBridge!=null || p.road || site==null || WorkTaskService.priorityAt(s,site,at)!=0)
                    pending.add(at);
            }
        }
        for(var r:s.autoRoads().routes.values())if(!r.suppressed && !r.p0Invalidated && !r.manualBridge)
            for(int i=r.admitted.nextSetBit(r.progress);i>=0 && i<r.cells.size();i=r.admitted.nextSetBit(i+1))
                if(!r.completed.get(i))pending.add(r.cells.get(i));
    }
    public static OptionalWorkBudget snapshot(SettlementRecord s){return new OptionalWorkBudget(s,TerrainConfig.OPTIONAL_PENDING_BLOCKS.get());}
    public static OptionalWorkBudget snapshot(SettlementRecord s,int limit){return new OptionalWorkBudget(s,limit);}
    public int pending(){return pending.size();}
    public int limit(){return limit;}
    public String status(){return "待办规划额度不足："+pending.size()+"/"+limit+"格；先施工，完成后继续规划";}
    public boolean denied(){return denied;}
    public boolean full(){return pending.size()>=limit;}
    private int additional(Collection<TerrainProject.Step> steps,BlockPos paving){
        var extra=new HashSet<BlockPos>();
        for(var step:steps)if(!pending.contains(step.position()))extra.add(step.position());
        if(paving!=null && !pending.contains(paving))extra.add(paving);
        return extra.size();
    }
    public boolean fits(Collection<TerrainProject.Step> steps,BlockPos paving){
        int needed=additional(steps,paving);
        // There must be a handover from the last installed component
        // to the next one. Do not let smoothing consume that released
        // position between worker execution and the next survey pulse.
        denied=needed>0 && pending.size()+needed+reserved()+(hasBridge?1:0)>limit;
        return !denied;
    }
    public boolean admitBridge(TerrainProject.Step step){
        int needed=pending.contains(step.position())?0:1;
        // A road column is indivisible. Its soft reservation may not
        // strand the last worker on the bridge that makes it reachable.
        // One real active bridge cell can use the handover slot.
        if(needed>0 && pending.size()+needed+(readyBridgeCell?reserved():0)>limit)return false;
        pending.add(step.position());readyBridgeCell=true;return true;
    }
    public boolean column(long tick,AutoRoadState.Route route,BlockPos at,Collection<TerrainProject.Step> steps){
        // Any access on which an actual worksite depends is an
        // indivisible request. Optional one-cell landscaping yields
        // until the complete column fits inside the same hard cap.
        boolean required=com.hkin.exiledsettlement.road.AutoRoadService.necessaryPlan(town,route.building)
                || com.hkin.exiledsettlement.road.BridgeRoadConnections.crossing(town,route);
        if(!required || route.suppressed || route.accessConnected)return fits(steps,null);
        int needed=additional(steps,null);
        var request=waiting.get(town);
        boolean ours=request!=null && route.id.equals(request.route()) && at.equals(request.cell());
        if(request!=null && !ours)return fits(steps,null);
        // The approach and general grading must leave the same
        // handover room. A live bridge action already owns its seat.
        int handover=hasBridge && !readyBridgeCell && needed<limit ? 1 : 0;
        denied=needed>0 && pending.size()+needed+handover>limit;
        if(denied && needed<=limit)
            waiting.put(town,new Request(route.id,at.immutable(),needed,tick+40));
        else if(ours)waiting.remove(town);
        return !denied;
    }
    public void reserve(Collection<TerrainProject.Step> steps,BlockPos paving){
        for(var step:steps)pending.add(step.position());if(paving!=null)pending.add(paving);
    }
    /** Surface work enters the queue only when a paver actually takes
     * the job. Terrain publication owns its excavation/fill cells only.
     * Old unclaimed paving forecasts hold no material or completed work. */
    public static boolean releaseForecasts(SettlementRecord town){
        var assigned=new HashSet<BlockPos>();
        for(var c:town.citizens())if(c.alive() && c.workState()==com.hkin.exiledsettlement.citizen.CitizenWorkState.TO_ROAD)
            assigned.add(c.targetPosition());
        boolean changed=false;
        for(var route:town.autoRoads().routes.values()){
            if(route.manualBridge)continue;
            for(int i=route.admitted.nextSetBit(0);i>=0 && i<route.cells.size();i=route.admitted.nextSetBit(i+1)){
                var at=route.cells.get(i);
                if(!assigned.contains(at) && route.effort.fraction(at)==0){
                    route.admitted.clear(i);
                    changed=true;
                }
            }
        }
        return changed;
    }
    public boolean admitPaving(AutoRoadState.Route route,BlockPos at){
        int i=route.cellIndex(at);if(i<0)return false;
        if(route.manualBridge || route.admitted.get(i))return true;
        if(!fits(List.of(),at))return false;
        route.admitted.set(i);pending.add(at);return true;
    }
}
