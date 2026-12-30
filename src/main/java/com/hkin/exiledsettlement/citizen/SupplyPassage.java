package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.blueprint.BlueprintTemplates;
import com.hkin.exiledsettlement.blueprint.MineBlueprint;
import com.hkin.exiledsettlement.road.RoadEntranceService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.pathfinder.*;

/**
 * Read-only admission and meal routing. A distant waypoint is not evidence
 * that a person can get to the last step. Reuse the resident's actual node
 * rules on loaded terrain. No navigation reservations or movement commands.
 */
public final class SupplyPassage {
    public enum Result { REACHED, BLOCKED, UNKNOWN }
    private final ServerLevel level;
    private final SettlementRecord town;
    private final Map<UUID,List<BlockPos>> stations=new HashMap<>();
    private int remaining;
    private BlockPos reached;
    private java.util.function.Predicate<BlockPos> removed;
    BlockPos reached(){return reached;}
    private record Visit(BlockPos position,int distance,double rank,BlockPos source) {}
    private BlockPos source;

    public SupplyPassage(ServerLevel level,SettlementRecord town,int budget){
        this.level=level;
        this.town=town;
        remaining=budget;
    }
    public List<BlockPos> stations(BuildingRecord store,SettlementCitizenEntity body){
        return stations.computeIfAbsent(store.id(),key->{
            if(!store.active() || !store.operational() || store.demolitionQueued()
                    || !loaded(store.position()))return List.of();
            if(CampStorageAccess.applies(store)){
                var center=store.position();
                if(!level.hasChunksAt(center.offset(-6,-3,-6),center.offset(6,3,6)))return List.of();
                return CampStorageAccess.stations(level,store,body).stream().filter(this::loaded).toList();
            }
            if(WarehouseInventoryService.requiresStorageInterior(store))return WarehouseInventoryService.interiorPositions(level,store)
                    .stream().filter(this::loaded).toList();
            // A legacy outdoor stock point needs a visible physical box.
            var exact=new LinkedHashSet<BlockPos>();
            for(var box:WarehouseInventoryService.loadedContainers(level,store)){
                for(var d:Direction.Plane.HORIZONTAL){
                    var at=box.position().relative(d);
                    for(int dy=0;dy>=-2;dy--){
                        var feet=at.above(dy);
                        if(loaded(feet) && WarehouseInventoryService.canStand(level,feet)
                                && CitizenInteractionRange.visibleAt(level,body,feet,box.position()))exact.add(feet);
                    }
                }
            }
            return List.copyOf(exact);
        });
    }
    private boolean loaded(BlockPos p){
        return town.contains(p) && !town.community().danger(p)
                && level.hasChunksAt(p.offset(-2,-2,-2),p.offset(2,2,2))
                && level.isPositionEntityTicking(p);
    }
    public BlockPos arrival(SettlementCitizenEntity body){
        return CitizenArrivalService.arrivalGround(level,town,body).stream()
                .filter(this::loaded).filter(p->body.canStandAtPosition(p))
                .min(Comparator.comparingDouble(town.corePosition()::distSqr)).orElse(null);
    }
    private boolean dry(BlockPos at){
        return (removed==null || !removed.test(at.below()))
                && loaded(at) && level.getFluidState(at).isEmpty() && level.getFluidState(at.above()).isEmpty()
                && level.getFluidState(at.below()).isEmpty();
    }
    /** Pick an actual work station on a dry two-way route. Exclude
     * the support being cut from both legs before dispatch. */
    BlockPos roundTrip(SettlementCitizenEntity body,BuildingRecord store,
                       List<BlockPos> faces,BlockPos cut){
        if(faces.isEmpty() || remaining<=0)return null;
        removed=cut::equals;
        try{
            var start=stations(store,body).stream().filter(this::dry)
                    .min(Comparator.comparingDouble(p->p.distSqr(cut))).orElse(null);
            if(start==null || search(body,start,faces)!=Result.REACHED)return null;
            return reached;
        }finally{removed=null;}
    }

    /** The walk back cannot use a support this same job will remove. */
    Result afterCut(SettlementCitizenEntity body,BlockPos start,BuildingRecord store,
                    java.util.function.Predicate<BlockPos> footprint){
        removed=footprint;
        try{return reachable(body,start,store);}
        finally{removed=null;}
    }
    public Result reachable(SettlementCitizenEntity body,BlockPos start,BuildingRecord store){
        if(start==null || !loaded(start) || !level.hasChunkAt(store.position()))return Result.UNKNOWN;
        var destinations=stations(store,body);
        for(var b:town.buildings())if(b.active() && FarmAccessService.enclosure(b)
                && FarmAccessService.inside(b,start)
                && !com.hkin.exiledsettlement.blueprint.BlueprintTemplates.entrancesForBuilding(b).isEmpty()){
            return passGate(body,start,b,destinations,true);
        }
        if(destinations.isEmpty())return Result.BLOCKED;
        for(var mine:town.buildings())if(mine.type()==BuildingType.MINE && mine.active() && mine.contains(start)
                && start.getY()<=mine.position().getY()-3 && !mine.id().equals(store.id())){
            var exit=search(body,start,MineBlueprint.accessLandings(mine.position(),mine.facing()));
            if(exit!=Result.REACHED)return exit;
            exit=search(body,reached,entrances(mine));
            if(exit!=Result.REACHED)return exit;
            start=reached;
            break;
        }
        return workplace(body,start,store,destinations);
    }

    /** Use an actual outward-facing threshold, never the centre of a
     * storage template. A closed-off warehouse may still fund an order,
     * but cannot supply a pedestrian origin. */
    List<BlockPos> publicThresholds(BuildingRecord store, SettlementCitizenEntity body) {
        var inside = stations(store, body);
        if (inside.isEmpty()) return List.of();
        if (!WarehouseInventoryService.requiresStorageInterior(store)) return inside;
        return entrances(store).stream().filter(body::canStandAtPosition)
                .filter(at -> search(body, at, inside) == Result.REACHED).toList();
    }

    private List<BlockPos> entrances(BuildingRecord b){
        if(!BlueprintTemplates.hasTemplate(b))return List.of();
        var template=BlueprintTemplates.createForBuilding(b);
        return template.entrances().stream().map(e->RoadEntranceService.outside(template,e).above())
                .filter(this::dry).toList();
    }

    /** Split only at concrete walkable thresholds. A waypoint must be the
     * exact end of one leg and the start of the next, in both directions. */
    Result workplace(SettlementCitizenEntity body,BlockPos start,BuildingRecord site,List<BlockPos> goals){
        if(site.type()==BuildingType.MINE){
            if(!site.contains(start)){
                var porch=search(body,start,entrances(site));
                if(porch!=Result.REACHED)return porch;
                start=reached;
            }
            if(start.getY()>site.position().getY()-3){
                var down=search(body,start,MineBlueprint.accessLandings(site.position(),site.facing()));
                if(down!=Result.REACHED)return down;
                start=reached;
            }
        }else if(!site.contains(start) && (site.type()==BuildingType.TOOL_WORKSHOP
                || site.type()==BuildingType.SAWMILL || WarehouseInventoryService.requiresStorageInterior(site))){
            var doors=entrances(site);
            if(!doors.isEmpty() && search(body,start,doors)==Result.REACHED) start=reached;
        }
        return search(body,start,goals);
    }
    /** The walker opens a real gate after reaching the near landing.
     * Survey the two dry segments without opening any gate. Check the
     * opposite crossing as well so a one-way pen cannot justify a hire. */
    Result passGate(SettlementCitizenEntity body,BlockPos start,BuildingRecord field,
                    List<BlockPos> destinations,boolean out){
        if(start==null || destinations.isEmpty())return Result.UNKNOWN;
        var target=destinations.stream().min(Comparator.comparingDouble(start::distSqr)).orElseThrow();
        var ways=FarmAccessService.crossings(level,body,field,out,target);
        var reverse=FarmAccessService.crossings(level,body,field,!out,start);
        var uncertain=false;
        for(var way:ways){
            var gate=way.gate();
            var near=way.inside();var far=way.outside();
            if(!dry(near) || !dry(far) || !dry(gate)
                    || !level.getBlockState(gate.above()).getCollisionShape(level,gate.above()).isEmpty()
                    || !level.getBlockState(gate.below()).isFaceSturdy(level,gate.below(),Direction.UP)
                    || reverse.stream().noneMatch(v->v.gate().equals(gate)))continue;
            var enter=search(body,start,List.of(near));
            if(enter==Result.UNKNOWN)uncertain=true;
            if(enter!=Result.REACHED)continue;
            var leave=search(body,far,destinations);
            if(leave==Result.REACHED)return Result.REACHED;
            if(leave==Result.UNKNOWN)uncertain=true;
        }
        return uncertain?Result.UNKNOWN:Result.BLOCKED;
    }
    public Result bedside(SettlementCitizenEntity body,BlockPos origin,BlockPos bed){
        if(bed==null || !loaded(bed) || !level.getBlockState(bed).is(net.minecraft.tags.BlockTags.BEDS))return Result.UNKNOWN;
        var approaches=new ArrayList<BlockPos>();
        for(var side:Direction.Plane.HORIZONTAL)for(int dy:new int[]{0,1,-1}){
            var p=bed.relative(side).above(dy);
            if(loaded(p) && body.canUseBedStation(p))approaches.add(p);
        }
        return search(body,origin,approaches);
    }
    /** Allow an unloaded edge to delay migration, never to prove a route. */
    public Result search(SettlementCitizenEntity body,BlockPos origin,Collection<BlockPos> options){
        var forward=leg(body,origin,options);
        if(forward!=Result.REACHED || reached.equals(origin))return forward;
        var destination=reached;
        // A one-way drop cannot prove access. The return can legitimately
        // take another stair or a different turn on the same walkable road.
        var back=leg(body,destination,List.of(origin));
        if(back==Result.REACHED)reached=destination;
        return back;
    }
    /** A core interaction tile in an older warehouse-only town can be
     * down a cliff from every store. Prefer a real loading entrance.
     * Keep a single connected source, with the wagon first if present. */
    public CitizenArrivalService.Access bridgeAccess(SettlementCitizenEntity body){
        if(town.buildings().stream().noneMatch(b->b.active() && b.operational()
                && !b.demolitionQueued() && CampStorageAccess.applies(b))){
            var stores=SettlementInventoryService.warehouses(town).stream()
                    .filter(b->PublicStores.eligible(level,town,b))
                    .sorted(Comparator.comparingDouble(b->b.position().distSqr(town.corePosition()))).toList();
            for(var store:stores){
                var doors=publicThresholds(store,body);
                // A single dry tile surrounded by water is a dead end.
                // Survey from the working side inside this same warehouse
                // until a doorway actually opens onto walkable ground.
                if(!doors.isEmpty()){
                    var access=new CitizenArrivalService.Access(doors.getFirst(),doors);
                    if(!WarehouseInventoryService.requiresStorageInterior(store)
                            || doors.stream().anyMatch(at->Direction.Plane.HORIZONTAL.stream()
                            .allMatch(d->level.getFluidState(at.relative(d).below()).isEmpty())))return access;
                }
                // The next cell beyond a warehouse threshold may itself
                // be the first missing fill. Start *inside* this store;
                // only actual stations can seed the two-way flood.
                var inside=stations(store,body).stream().filter(this::dry)
                        .filter(body::canStandAtPosition).toList();
                if(!inside.isEmpty())return new CitizenArrivalService.Access(inside.getFirst(),inside);
            }
        }
        return CitizenArrivalService.access(level,town,body);
    }
    /** Begin at the loading stations, not at a possibly unbounded beach
     * cut off from the town. All doors of this one store share the same
     * search budget. The return walk has to reach the actual starting
     * door, even when a different one looks closer to the destination. */
    public Result fromStations(SettlementCitizenEntity body,Collection<BlockPos> doors,BlockPos landing){
        if(landing==null || !loaded(landing))return Result.UNKNOWN;
        if(!dry(landing))return Result.BLOCKED;
        var starts=doors.stream().filter(this::dry).filter(body::canStandAtPosition)
                .sorted(Comparator.comparingDouble((BlockPos p)->p.distSqr(landing))
                        .thenComparing(BlockPos::compareTo)).toList();
        if(starts.isEmpty())return Result.UNKNOWN;
        var forward=leg(body,starts.getFirst(),List.of(landing),640,starts,256);
        if(forward!=Result.REACHED || landing.equals(source))return forward;
        var back=leg(body,landing,List.of(source),640,List.of(landing),256);
        if(back==Result.REACHED)reached=landing;
        return back;
    }

    /** No forecast in either leg. Start from the worker's actual floor. */
    public BlockPos bridgeStation(SettlementCitizenEntity body, List<BlockPos> faces){
        var start=body.navigationFeetPosition();
        if(faces.isEmpty() || leg(body,start,faces,640,List.of(start),256)!=Result.REACHED)return null;
        var station=reached;
        return leg(body,station,List.of(start),640,List.of(station),256)==Result.REACHED ? station : null;
    }

    /** A trapped person needs a one-way walk out of the basin. There is
     * no requirement to return there. Spend this query's remaining budget
     * on the one physical journey. Admissions keep their round-trip test. */
    Result evacuation(SettlementCitizenEntity body,BlockPos origin,BuildingRecord store){
        return leg(body,origin,stations(store,body),remaining);
    }
    private Result leg(SettlementCitizenEntity body,BlockPos origin,Collection<BlockPos> options){
        return leg(body,origin,options,640);
    }
    private Result leg(SettlementCitizenEntity body,BlockPos origin,Collection<BlockPos> options,int limit){
        if(origin==null)return Result.UNKNOWN;
        return leg(body,origin,options,limit,List.of(origin));
    }
    private Result leg(SettlementCitizenEntity body,BlockPos origin,Collection<BlockPos> options,int limit,
                       List<BlockPos> starts){
        return leg(body,origin,options,limit,starts,128);
    }
    private Result leg(SettlementCitizenEntity body,BlockPos origin,Collection<BlockPos> options,int limit,
                       List<BlockPos> starts,int radius){
        if(remaining<=0 || !dry(origin))return Result.UNKNOWN;
        var goals=new HashSet<BlockPos>();
        for(var at:options)if(dry(at))goals.add(at);
        if(goals.isEmpty())return Result.BLOCKED;
        if(goals.contains(origin)){source=reached=origin;return Result.REACHED;}
        var target=goals.stream().min(Comparator.comparingDouble((BlockPos at)->origin.distSqr(at))
                .thenComparing(BlockPos::compareTo)).orElseThrow();
        if(target.distSqr(origin)>radius*radius)return Result.UNKNOWN;
        var nav=new CitizenGroundNavigation(body,level);
        nav.restrictToLoadedRegion();
        nav.destination(town,origin,target);
        var walker=(WalkNodeEvaluator)nav.getNodeEvaluator();
        var live=body.getNavigation().getNodeEvaluator();
        walker.setCanOpenDoors(live.canOpenDoors());
        walker.setCanPassDoors(live.canPassDoors());
        walker.setCanWalkOverFences(live.canWalkOverFences());
        walker.setCanFloat(false);
        var low=BlockPos.min(origin,target);
        var high=BlockPos.max(origin,target);
        for(var start:starts){
            low=BlockPos.min(low,start);
            high=BlockPos.max(high,start);
        }
        low=low.offset(-24,-12,-24);
        high=high.offset(24,12,24);
        var region=new PathNavigationRegion(level,low,high);
        var context=new PathfindingContext(region,body);
        var queue=new PriorityQueue<Visit>(Comparator.comparingDouble(Visit::rank).thenComparing(Visit::position));
        var visited=new HashSet<BlockPos>();
        for(var start:starts)if(visited.add(start))
            queue.add(new Visit(start,0,1.2*Math.sqrt(start.distSqr(target)),start));
        walker.prepare(region,body);
        try{
            var neighbors=new Node[32];
            int used=0;
            while(!queue.isEmpty()){
                if(remaining--<=0 || ++used>limit)return Result.UNKNOWN;
                var here=queue.remove();
                var at=here.position();
                var n=new Node(at.getX(),at.getY(),at.getZ());
                n.type=walker.getPathTypeOfMob(context,n.x,n.y,n.z,body);
                n.costMalus=body.getPathfindingMalus(n.type);
                if(n.costMalus<0 || !safe(n.type))continue;
                if(goals.contains(at)){
                    source=here.source();
                    reached=at;
                    return Result.REACHED;
                }
                int count=walker.getNeighbors(neighbors,n);
                for(int i=0;i<count;i++){
                    var next=neighbors[i];
                    if(!safe(next.type) || Math.abs(next.y-at.getY())>1)continue;
                    var p=next.asBlockPos();
                    if(visited.contains(p) || p.getX()<=low.getX()+1 || p.getX()>=high.getX()-1
                            || p.getZ()<=low.getZ()+1 || p.getZ()>=high.getZ()-1 || p.getY()<low.getY()
                            || p.getY()>high.getY() || !dry(p))continue;
                    visited.add(p);
                    int cost=here.distance()+1;
                    queue.add(new Visit(p,cost,cost+1.2*Math.sqrt(p.distSqr(target)),here.source()));
                }
            }
            return Result.BLOCKED;
        } finally {walker.done();}
    }
    private static boolean safe(PathType type){
        return type==PathType.WALKABLE || type==PathType.WALKABLE_DOOR || type==PathType.DOOR_OPEN
                || type==PathType.WATER_BORDER || type==PathType.OPEN;
    }
}
