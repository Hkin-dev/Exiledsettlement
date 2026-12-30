package com.hkin.exiledsettlement.road;
import com.hkin.exiledsettlement.terrain.*;
import com.hkin.exiledsettlement.citizen.TerrainWorkSafety;
import com.hkin.exiledsettlement.blueprint.FarmEarthworkPlan;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import java.util.*;

/** Physical bridge frontier, shared by candidate selection and actual block actions. */
public final class PlayerBridgeWork {
    private PlayerBridgeWork(){}
    public static boolean arrived(ServerLevel level,TerrainProject project,BlockPos feet,BlockPos target){
        return project.playerBridge.inWorkArea(feet) && !BridgeAccess.pendingCut(project,feet)
                && BridgeConstructionSequence.dryStand(level,feet)
                && TerrainWorkSafety.safeStation(level,feet);
    }
    private record Probe(UUID project,BlockPos origin,long until,BlockPos face){}
    private static final Map<com.hkin.exiledsettlement.citizen.SettlementCitizenEntity,Probe> probes=new WeakHashMap<>();
    private static final Map<com.hkin.exiledsettlement.citizen.SettlementCitizenEntity,Probe> dispatch=new WeakHashMap<>();
    public static boolean canDispatch(ServerLevel level,SettlementRecord town,TerrainProject project,
                                      com.hkin.exiledsettlement.citizen.CitizenRecord worker,BlockPos target){
        if(project==null)return true;
        if(project.playerBridge==null)return BridgeSupplyApron.allowed(level,town,project,worker);
        if(!project.playerBridge.buildingModel)return true;
        var actor=com.hkin.exiledsettlement.citizen.CitizenProjectionService.findTickingProjection(level,worker);
        if(actor==null || project.playerBridge.paused || project.cancelled)return false;
        var feet=actor.navigationFeetPosition();
        if(project.id.equals(worker.targetBlueprintId()) && arrived(level,project,feet,target))return true;
        var checked=dispatch.get(actor);
        long now=level.getGameTime();
        if(checked!=null && checked.project.equals(project.id) && checked.origin.equals(feet)
                && checked.until>=now)return checked.face!=null;
        // Reaching a work face from a stranded resident is insufficient.
        // The same face must be reachable from a real supply station and
        // have a dry return to that station before a new assignment.
        var face=arrived(level,project,feet,target)?feet:approach(level,project,actor,target);
        if(face!=null){
            var access=new com.hkin.exiledsettlement.citizen.SupplyPassage(level,town,1280).bridgeAccess(actor);
            if(new com.hkin.exiledsettlement.citizen.SupplyPassage(level,town,1280)
                    .fromStations(actor,access.stations(),face)!=com.hkin.exiledsettlement.citizen.SupplyPassage.Result.REACHED)
                face=null;
        }
        dispatch.put(actor,new Probe(project.id,feet,face==null?now+20:now,face));
        return face!=null;
    }
    public static BlockPos approach(ServerLevel level,TerrainProject project,com.hkin.exiledsettlement.citizen.SettlementCitizenEntity actor,BlockPos target){
        if(project.playerBridge.buildingModel){
            var plan=project.playerBridge;
            var feet=actor.navigationFeetPosition();
            var recent=probes.get(actor);
            if(recent!=null && recent.project.equals(project.id) && recent.until>=level.getGameTime()
                    && recent.origin.equals(feet))return recent.face;
            var choices=new LinkedHashSet<BlockPos>();
            // Each three-wide approach has its own centre, independent
            // of the lane in which the worker arrived. Use ready ground
            // even when the last row of decorative road is not paved.
            for(var base:perimeter(plan,feet)){
                if(!level.hasChunkAt(base))continue;
                int floor=level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                        base.getX(),base.getZ());
                for(int y:new int[]{plan.surface,floor,feet.getY(),plan.surface-1,plan.surface+1}){
                    var p=base.atY(y);
                    if(!choices.contains(p) && !BridgeAccess.risingSupport(project,p) && arrived(level,project,p,target) && actor.canStandAtPosition(p)){
                        choices.add(p);
                        break;
                    }
                }
            }
            var ordered=choices.stream().sorted(Comparator.comparingDouble(p->p.distSqr(feet))).toList();
            var town=SettlementSavedData.get(level).findContaining(project.anchor).orElse(null);
            if(town==null || town.terrain().projects.get(project.id)!=project)return null;
            var reachable=new com.hkin.exiledsettlement.citizen.SupplyPassage(level,town,1280).bridgeStation(actor,ordered);
            // Reuse only within this tick on success. An inaccessible
            // bridge releases the worker to prepare the approach.
            probes.put(actor,new Probe(project.id,feet,level.getGameTime()+(reachable==null?20:0),reachable));
            return reachable;
        }
        var options=project.playerBridge.workArea(project,target).stream()
                .filter(p->arrived(level,project,p,target) && actor.canStandAtPosition(p))
                .sorted(Comparator.comparingDouble(p->p.distSqr(actor.blockPosition()))).limit(24).toList();
        var reachable=actor.findReachableBedStation(options);
        return reachable!=null?reachable:options.isEmpty()?null:options.getFirst();
    }
    /** Enumerate both landings and the sides nearest to this worker.
     * Size is independent of length and depth. An actor can keep working
     * at any valid location in the area, including between two batches. */
    private static Set<BlockPos> perimeter(PlayerBridgePlan plan,BlockPos feet){
        var columns=new LinkedHashSet<BlockPos>();
        int row=Math.clamp(plan.longitudinal(feet),plan.start,plan.end);
        int lane=Math.clamp(plan.alongX?feet.getZ():feet.getX(),plan.sideMin,plan.sideMin+plan.width-1);
        int centre=plan.sideMin+plan.width/2;
        for(int d=1;d<=PlayerBridgePlan.WORK_MARGIN;d++){
            for(int side:new int[]{centre,centre-1,centre+1,lane,plan.sideMin,plan.sideMin+plan.width-1}){
                columns.add(plan.at(plan.start-d,side,plan.surface));
                columns.add(plan.at(plan.end+d,side,plan.surface));
            }
            for(int i:new int[]{row,plan.start,plan.end}){
                columns.add(plan.at(i,plan.sideMin-d,plan.surface));
                columns.add(plan.at(i,plan.sideMin+plan.width-1+d,plan.surface));
            }
        }
        // A selected terrace may itself be the only ground on this side.
        columns.add(plan.at(row,lane,plan.surface));
        return columns;
    }

    public static PlayerBridgePlan assignment(SettlementRecord s,com.hkin.exiledsettlement.citizen.CitizenRecord c){
        var id=c.targetBlueprintId()!=null?c.targetBlueprintId():c.constructionResumeId();
        var p=id==null?null:s.terrain().projects.get(id);return p==null?null:p.playerBridge;
    }
    public static com.hkin.exiledsettlement.building.BuildingRecord supplier(ServerLevel l,SettlementRecord s,
            com.hkin.exiledsettlement.citizen.CitizenRecord c,BlockPos from,net.minecraft.world.item.Item item){
        var plan=assignment(s,c);if(plan==null)return null;
        return com.hkin.exiledsettlement.building.SettlementInventoryService.warehouses(s).stream()
                .filter(w->plan.supplyingBank(w.position()))
                .filter(w->com.hkin.exiledsettlement.building.WarehouseConstructionSupply.available(l,s,w,item,1)
                        || com.hkin.exiledsettlement.building.WarehouseInventoryService.hasCreativeSupply(l,w))
                .min(Comparator.comparingDouble(w->w.position().distSqr(from))).orElse(null);
    }
    public static String cancelNear(ServerLevel l,SettlementRecord s,BlockPos at){
        var p=s.terrain().projects.values().stream().filter(v->v.playerBridge!=null && !v.cancelled && !v.completed)
                .filter(v->v.bridgeDeck.stream().anyMatch(b->b.distSqr(at)<=32*32))
                .min(Comparator.comparingDouble(v->v.anchor.distSqr(at))).orElse(null);
        if(p==null)return "32格内没有未完工的玩家桥梁";
        p.cancelled=true;var site=s.blueprint(p.id);if(site!=null)site.queueCancellation();
        com.hkin.exiledsettlement.terrain.PublicGroundService.requestReview(s);
        SettlementSavedData.get(l).touch();return "已撤销桥梁施工，保留已建结构、实际材料和记录";
    }
    public static String guard(ServerLevel l,TerrainProject p,TerrainProject.Step step){
        if(p==null)return "";var b=p.playerBridge;if(b==null)return "";if(b.paused)return "BRIDGE_PAUSED";
        int index=-1;for(int i:p.indices(step.position()))if(p.steps.get(i).equals(step)){index=i;break;}
        if(index<0 || !b.admitted.get(index) || !b.current(p,index))return "BRIDGE_FRONTIER_WAIT";
        return workface(l,p,step);
    }
    /** A multi-block removal is one action. Each part still needs an unoccupied workface. */
    public static String workface(ServerLevel l,TerrainProject p,TerrainProject.Step step){
        if(!step.fill() && !l.getEntities((net.minecraft.world.entity.Entity)null,new net.minecraft.world.phys.AABB(step.position()).inflate(.01,.05,.01),
                e->e instanceof net.minecraft.world.entity.LivingEntity && e.isAlive() && !e.isSpectator() && e.getY()>=step.position().getY()+.95).isEmpty())return "BRIDGE_WORKFACE_OCCUPIED";
        if(step.fill()){
            if(!supported(l,p,step))return "BRIDGE_SUPPORT_WAIT";
            var shape=step.target().getCollisionShape(l,step.position());
            if(!shape.isEmpty() && !l.getEntities((net.minecraft.world.entity.Entity)null,
                    shape.bounds().move(step.position()),e->e instanceof net.minecraft.world.entity.LivingEntity
                            && e.isAlive() && !e.isSpectator()).isEmpty() && !BridgeAccess.canRaise(l,p,step))
                return "BRIDGE_WORKFACE_OCCUPIED";
        }
        return "";
    }
    public static boolean supported(ServerLevel l,TerrainProject p,TerrainProject.Step step){
        if(p.playerBridge!=null && p.playerBridge.buildingModel){
            if(!step.fill())return true;
            var at=step.position();
            var below=at.below();
            if(p.bridgeDeck.contains(at) || p.bridgeRails.contains(at) || p.bridgeAnchors.contains(below))
                return l.hasChunkAt(below) && BridgeService.matches(l,p,below);
            if(p.playerBridge.onPier(at))return PlayerBridgePlan.soundBearing(l,below);
            return true;
        }
        var at=step.position();if(!step.fill())return true;
        if(p.bridgeAnchors.contains(at))return FarmEarthworkPlan.support(l,at.below());
        if(p.bridgeBeams.contains(at)){
            for(var d:Direction.values()){var n=at.relative(d);if(p.bridgeBeams.contains(n) && BridgeService.matches(l,p,n))return true;}
            return false;
        }
        if(p.bridgeRails.contains(at))return BridgeService.readyDeck(l,p,at.below());
        return FarmEarthworkPlan.support(l,at.below());
    }
    public static String pauseNear(ServerLevel l,SettlementRecord s,BlockPos at,boolean pause){
        var p=s.terrain().projects.values().stream().filter(v->v.playerBridge!=null && !v.cancelled && !v.completed)
                .filter(v->v.bridgeDeck.stream().anyMatch(b->b.distSqr(at)<=32*32)).min(Comparator.comparingDouble(v->v.anchor.distSqr(at))).orElse(null);
        if(p==null)return "32格内没有未完工的玩家桥梁";p.playerBridge.paused=pause;p.connectionWarning=pause?"桥梁已暂停，保留实物和材料":"桥梁已恢复，继续原有进度";
        SettlementSavedData.get(l).touch();return p.connectionWarning;
    }
    public static void tick(ServerLevel l,SettlementRecord s,TerrainProject p){
        if(p.playerBridge==null || p.cancelled || p.completed || p.playerBridge.paused)return;
        var b=p.playerBridge;b.refresh(p);if(b.frontier>=p.steps.size())return;
        if(Math.floorMod(l.getGameTime()+p.id.hashCode(),10)!=0)return;
        if(b.buildingModel)BridgeAccess.clearPassage(l,s,p);
        var cap=OptionalWorkBudget.snapshot(s);int positions=0;var newPositions=new HashSet<BlockPos>();
        for(int i:b.activeIndices(p))if(!p.finished.get(i) && !b.admitted.get(i)){
            var step=p.steps.get(i);if(!newPositions.contains(step.position()) && positions>=16)break;
            if(!cap.admitBridge(step))break;
            b.admitted.set(i);if(newPositions.add(step.position()))positions++;
        }
        p.connectionWarning="玩家桥梁："+(b.buildingModel?List.of("支撑柱与梁层","铺设桥面","护栏收尾","完成"):List.of("逐排岸基和梁层","逐排铺桥面","护栏收尾","完成")).get(b.phase)
                +"；已完成 "+p.finished.cardinality()+"/"+p.steps.size()+"；"+(cap.full()?cap.status():b.buildingModel?"工地附近计时施工":"桥头工作区计时施工");
        for(int i:b.activeIndices(p)){
            if(p.finished.get(i))continue;
            var step=p.steps.get(i);
            if(step.fill() && b.onPier(step.position()) && !supported(l,p,step)){
                p.connectionWarning="桥墩下方缺少承重面，请检查 "+step.position().below().toShortString();
                break;
            }
        }
        SettlementSavedData.get(l).touch();
    }
}
