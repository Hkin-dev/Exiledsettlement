package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.WorksiteAssignmentMode;
import com.hkin.exiledsettlement.road.AutoRoadService;
import com.hkin.exiledsettlement.decoration.DecorationService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.terrain.TerrainProject;
import net.minecraft.core.BlockPos;
import java.util.*;

/** Stable work goals over the existing real action state machines. No synthetic progress. */
public final class WorkTaskService {
    private WorkTaskService() {}
    public record Task(UUID mother, UUID child, int priority, String phase) {}
    public static boolean building(SettlementRecord s, BlueprintRecord b) {
        return b!=null && b.terrainProject()==null && !b.cancellationQueued() && !DecorationService.owned(s,b.id());
    }
    /** A real commission can need both a builder and a tool even while
     * neither seat is occupied. Idle fallback professions prove neither. */
    public static boolean engineeringPending(net.minecraft.server.level.ServerLevel level,SettlementRecord town) {
        if(town.community().constructionPaused())return false;
        if(AutoRoadService.needsCrossingCrew(level,town))return true;
        for(var b:town.blueprints()){
            if(!b.cancellationQueued()){
                if(committed(level,town,b))return true;
            }else if(b.assignmentMode()==WorksiteAssignmentMode.AUTO && level.hasChunkAt(b.anchor())
                    && (b.terrainProject()==null || b.hasTemporaryFootings()))return true;
        }
        return town.repairs.needsWorker(level,town) || town.buildings().stream().anyMatch(b->b.active()
                && level.hasChunkAt(b.position()) && b.demolitionQueued() && b.worksiteAssignmentMode()==WorksiteAssignmentMode.AUTO);
    }
    /** Reasons that park this commission without relinquishing it.
     * Loading and ordinary prerequisites are not evidence of a hold. */
    public static String hold(net.minecraft.server.level.ServerLevel level,SettlementRecord town,BlueprintRecord site) {
        if(site.region()!=null && site.region().groundPaused)return "等待恢复整地";
        if(waitingForAssignment(town,site))return "等待指定工人";
        return site.permission.notice(level);
    }
    private static boolean waitingForAssignment(SettlementRecord town, BlueprintRecord site) {
        return site.assignmentMode()==WorksiteAssignmentMode.MANUAL && town.citizens().stream()
                .noneMatch(c->c.canWork() && site.id().equals(c.preferredWorksiteId()));
    }

    public static boolean committed(net.minecraft.server.level.ServerLevel level,SettlementRecord town,BlueprintRecord b) {
        if(town.community().constructionPaused())return false;
        if(b.permission.waiting(level) || waitingForAssignment(town,b))return false;
        if (b.cancellationQueued() || !level.hasChunkAt(b.anchor())
                || !com.hkin.exiledsettlement.terrain.TerrainService.allowed(town,b)) return false;
        var project=b.terrainProject();
        if (project==null) return building(town,b);
        // Optional, paused and historical public projects do not justify a
        // permanent appointment. Idle workers can still perform those jobs.
        return !project.completed && !project.done() && !project.heightSuperseded
                && (project.explicit || project.playerBridge!=null || project.escapeFor!=null
                || project.dependencies.stream().anyMatch(id->town.blueprint(id)!=null));
    }
    private static boolean bridgeBuilding(BlueprintRecord b){
        return b!=null && !b.cancellationQueued() && b.terrainProject()!=null
                && b.terrainProject().playerBridge!=null && b.terrainProject().playerBridge.buildingModel;
    }
    public static boolean essential(SettlementRecord s, TerrainProject p, BlueprintRecord parent, BlockPos at) {
        if(!canHaveEssentialCells(p) || !building(s,parent) || !p.dependencies.contains(parent.id()))return false;
        if(parent.region()!=null && parent.region().levelled() && (parent.region().cell(at)!=null
                || p.name.equals(com.hkin.exiledsettlement.region.FarmEntranceService.NAME)
                || p.name.startsWith("牧场安全")))return true;
        // A shared public order may include unrelated surroundings. Only the actual foundation is a P0 child.
        return com.hkin.exiledsettlement.terrain.TerrainService.foundationAt(parent,at);
    }
    private static boolean canHaveEssentialCells(TerrainProject project) {
        return !(project.bridge || project.road || project.areaClearance || project.roadReclaim);
    }
    public static UUID mother(SettlementRecord s, BlueprintRecord b, BlockPos at) {
        if(b==null)return null;
        var p=b.terrainProject();if(p==null || !canHaveEssentialCells(p))return b.id();
        UUID first=null;
        for(var id:p.dependencies) {var parent=s.blueprint(id);
            if(essential(s,p,parent,at) && (first==null || id.compareTo(first)<0))first=id;}
        return first==null?b.id():first;
    }
    public static List<BlueprintRecord> parents(SettlementRecord s,BlueprintRecord b,BlockPos at){
        if(building(s,b) || bridgeBuilding(b))return List.of(b);
        var p=b.terrainProject();return p==null || !canHaveEssentialCells(p)?List.of():p.dependencies.stream().map(s::blueprint)
                .filter(parent->parent!=null && essential(s,p,parent,at)).toList();
    }
    public static int priorityAt(SettlementRecord s, BlueprintRecord b, BlockPos at) {
        if(b!=null && com.hkin.exiledsettlement.road.BridgeRoadConnections.opensCrossing(s,b.terrainProject(),at))return 0;
        if(b!=null && b.terrainProject()!=null && b.terrainProject().playerBridge!=null
                && b.terrainProject().playerBridge.buildingModel)return 0;
        if(building(s,b))return b.region()!=null && b.region().groundMaintenance?2:0;
        if(b.terrainProject()!=null) {var parent=mother(s,b,at);if(!parent.equals(b.id()))return priorityAt(s,s.blueprint(parent),at);}
        return 2;
    }
    public static int priority(SettlementRecord s,BlueprintRecord b) {
        if(bridgeBuilding(b) || com.hkin.exiledsettlement.road.BridgeRoadConnections.opensCrossing(s,b.terrainProject(),b.anchor()))return 0;
        if(building(s,b))return b.region()!=null && b.region().groundMaintenance?2:0;
        var p=b.terrainProject();if(p==null)return 2;
        // These orders cannot own an essential foundation cell. Avoid walking
        // every historical step just to rediscover the same absent parent.
        if(!(p.playerBridge!=null && p.playerBridge.buildingModel)
                && (!canHaveEssentialCells(p)
                || p.dependencies.stream().map(s::blueprint).noneMatch(parent->building(s,parent))))return 2;
        for(int i=p.cursor;i<p.steps.size();i++)if(!p.finished.get(i) && priorityAt(s,b,p.steps.get(i).position())==0)return 0;
        return 2;
    }
    public static int defaultWorkers(BlueprintRecord b) {
        int beds=b.type().isHouse()?b.type().housingLimit():0;
        return beds>=2 && beds<=4?beds:2;
    }
    public static Task task(SettlementRecord s,CitizenRecord c) {
        if(c.workState()==CitizenWorkState.IDLE)return null;
        var recovery=com.hkin.exiledsettlement.building.MobRecoveryService.task(s,c);
        if(recovery!=null)return new Task(recovery.id,recovery.id,1,"生物破坏恢复：施工");
        if(c.workState()==CitizenWorkState.TO_ROAD || c.workState()==CitizenWorkState.TO_ROAD_TOOL){
            var route=s.autoRoads().routes.values().stream().filter(r->!r.suppressed && (r.id.equals(c.roadTaskId()) || c.roadTaskId()==null && c.targetPosition()!=null && r.containsCell(c.targetPosition()))).findFirst().orElse(null);
            if(route!=null)return new Task(route.id,route.id,2,c.workState()==CitizenWorkState.TO_ROAD_TOOL?"道路领铲":"道路铺设");
        }
        var b=s.blueprint(c.targetBlueprintId()!=null?c.targetBlueprintId():c.constructionResumeId());
        var at=c.constructionResumeId()!=null?c.constructionResumePosition():c.targetPosition();
        if(b!=null && at!=null) {
            String phase=switch(c.workState()) {
                case TO_EQUIPMENT -> "领取工具";
                default -> b.terrainProject()!=null?"地基与通路":b.hasClearanceTarget(at)?"清理场地":"放置建筑";
            };
            UUID owner=mother(s,b,at);
            if(c.motherTaskId()!=null && (b.id().equals(c.motherTaskId()) || parents(s,b,at).stream().anyMatch(p->p.id().equals(c.motherTaskId()))))owner=c.motherTaskId();
            return new Task(owner,b.id(),priorityAt(s,b,at),c.workerAccess.block!=null?"受阻通路清理":phase);
        }
        UUID owner=c.sourceBuildingId()!=null?c.sourceBuildingId():c.targetBuildingId();
        if(owner==null)owner=c.personalWorkId();
        if (c.workState() == CitizenWorkState.TO_FOREST || c.workState() == CitizenWorkState.TO_CAPTURE) {
            for (var site : s.blueprints()) {
                if (site.region() != null && !site.cancellationQueued() && owner.equals(site.region().workingBuilding))
                    return new Task(site.id(), owner, priority(s, site), c.workState().serializedName());
            }
        }
        return c.ordinaryTask(owner);
    }
    public static void bind(SettlementRecord s,CitizenRecord c) {
        var t=task(s,c);c.setMotherTask(t==null?null:t.mother());
    }
    public static void reserve(SettlementRecord s,CitizenRecord c){
        if(c.motherTaskId()!=null){bind(s,c);return;}
        var b=s.blueprint(c.targetBlueprintId()!=null?c.targetBlueprintId():c.constructionResumeId());
        var at=c.constructionResumeId()!=null?c.constructionResumePosition():c.targetPosition();
        if(b==null || at==null){bind(s,c);return;}
        var old=task(s,c);var parents=parents(s,b,at);
        var preferred=parents.stream().filter(p->p.id().equals(c.preferredWorksiteId())).findFirst();
        var chosen=preferred.orElseGet(()->parents.stream().min(Comparator.comparingDouble((BlueprintRecord p)->
                (double)(assigned(s,p.id())-(old!=null && p.id().equals(old.mother())?1:0))/defaultWorkers(p)).thenComparing(BlueprintRecord::id)).orElse(null));
        c.setMotherTask(chosen==null?b.id():chosen.id());
    }
    public static int assigned(SettlementRecord s,UUID mother) {
        if(mother==null)return 0;
        var roads=activeRoadIds(s);
        int count=0;for(var c:s.citizens())if(c.alive() && mother.equals(assignedMother(s,c,roads)))count++;return count;
    }
    /** One live snapshot per pure query, never reused after dispatch changes the world/tasks. */
    private static Set<UUID> activeRoadIds(SettlementRecord s) {
        var ids=new HashSet<UUID>();
        for(var route:s.autoRoads().routes.values())if(!route.suppressed)ids.add(route.id);
        return ids;
    }
    /** Dispatch counts only need ownership; do not construct phases, priorities or child IDs per candidate. */
    private static UUID assignedMother(SettlementRecord s,CitizenRecord c) {
        return assignedMother(s,c,activeRoadIds(s));
    }
    private static UUID assignedMother(SettlementRecord s,CitizenRecord c,Set<UUID> roads) {
        if(c.workState()==CitizenWorkState.IDLE)return null;
        if(c.workState()==CitizenWorkState.TO_ROAD || c.workState()==CitizenWorkState.TO_ROAD_TOOL) {
            if(c.roadTaskId()!=null) {if(roads.contains(c.roadTaskId()))return c.roadTaskId();}
            else if(c.targetPosition()!=null)
                for(var r:s.autoRoads().routes.values())if(!r.suppressed && r.containsCell(c.targetPosition()))return r.id;
        }
        var b=s.blueprint(c.targetBlueprintId()!=null?c.targetBlueprintId():c.constructionResumeId());
        var at=c.constructionResumeId()!=null?c.constructionResumePosition():c.targetPosition();
        if(b!=null && at!=null) {
            var reserved=c.motherTaskId();
            if(reserved!=null && (b.id().equals(reserved) || !bridgeBuilding(b) && b.terrainProject()!=null && essential(s,b.terrainProject(),s.blueprint(reserved),at)))return reserved;
            return mother(s,b,at);
        }
        UUID owner=c.sourceBuildingId()!=null?c.sourceBuildingId():c.targetBuildingId();
        if(owner==null)owner=c.personalWorkId();
        if(c.workState()==CitizenWorkState.TO_FOREST || c.workState()==CitizenWorkState.TO_CAPTURE)
            for(var site:s.blueprints())if(site.region()!=null && !site.cancellationQueued() && owner.equals(site.region().workingBuilding))return site.id();
        return owner;
    }
    public static boolean underfilled(SettlementRecord s,BlueprintRecord site,BlockPos at) {
        if(building(s,site))return assigned(s,site.id())<defaultWorkers(site);
        return parents(s,site,at).stream().anyMatch(parent->assigned(s,parent.id())<defaultWorkers(parent));
    }
    /** All automatic entry points share the parent building's seats, including supplies and preparation. */
    public static boolean automaticSlotAvailable(SettlementRecord s,BlueprintRecord site,BlockPos at) {
        return automaticSlotAvailable(s,site,at,counts(s));
    }
    public static boolean automaticSlotAvailable(SettlementRecord s,BlueprintRecord site,BlockPos at,Map<UUID,Integer> counts) {
        var owners=parents(s,site,at);
        return owners.isEmpty() || owners.stream().anyMatch(p->counts.getOrDefault(p.id(),0)<defaultWorkers(p));
    }
    /** Stable selection also drains assignments made by older versions without cancelling their orders. */
    public static boolean withinBuildingCapacity(SettlementRecord s,CitizenRecord c) {
        var roads=activeRoadIds(s);var owner=assignedMother(s,c,roads);var site=s.blueprint(owner);
        if(!(building(s,site) || bridgeBuilding(site)) || owner.equals(c.preferredWorksiteId()))return true;
        int capacity = defaultWorkers(site);
        int ahead = 0;
        boolean found = false;
        for (var resident : s.citizens()) {
            if (!resident.alive() || !owner.equals(assignedMother(s, resident, roads))) continue;
            // Manual assignments take their seats first, then automatic workers in UUID order.
            if (owner.equals(resident.preferredWorksiteId()) || resident.id().compareTo(c.id()) < 0) {
                if (++ahead >= capacity) return false;
            } else if (resident.id().equals(c.id())) {
                found = true;
            }
        }
        return found;
    }
    public static Map<UUID,Integer> counts(SettlementRecord s){
        var roads=activeRoadIds(s);
        var counts=new HashMap<UUID,Integer>();for(var c:s.citizens())if(c.alive()){var mother=assignedMother(s,c,roads);if(mother!=null)counts.merge(mother,1,Integer::sum);}return counts;
    }
}
