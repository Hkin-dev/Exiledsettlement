package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.settlement.*;
import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.FenceGateBlock;
import java.util.*;

/** Stage an enclosed field exit before a distant road segment; never teleport or remove a fence. */
public final class FarmAccessService {
    record Exit(UUID farm,BlockPos gate,Direction outward,BlockPos inside,BlockPos outside,BlockPos target,long expires) { }
    private record GateOption(Exit exit, double distance) {}
    private static final Map<SettlementCitizenEntity,Exit> EXITS=new WeakHashMap<>();
    private static final Set<SettlementCitizenEntity> CROSSING=Collections.newSetFromMap(new WeakHashMap<>());
    private static final Map<SettlementCitizenEntity,Map<BlockPos,Long>> FAILED_GATES=new WeakHashMap<>();
    private record Shore(BlockPos position,BlockPos target,long expires) { }
    private record BlockedField(UUID farm,BlockPos feet,long expires) { }
    private static final Map<CitizenRecord,BlockedField> BLOCKED=new WeakHashMap<>();
    private static final int FIELD_RETRY_TICKS=60;

    /** A failed entrance affects this resident's approach to the whole field.
     * It says nothing about a specific crop, or another resident's route. */
    static void deferEntry(ServerLevel level,CitizenRecord citizen,SettlementCitizenEntity actor,BuildingRecord field) {
        BLOCKED.put(citizen,new BlockedField(field.id(),actor.navigationFeetPosition().immutable(),
                level.getGameTime()+FIELD_RETRY_TICKS));
        if (field.productionSite()==null && field.region()!=null) {
            field.region().nextReview=Math.min(field.region().nextReview,level.getGameTime()+200);
            field.region().reviewStatus="田地不可达，已请求田面与入口复查";
        }
    }

    static boolean entryDeferred(ServerLevel level,CitizenRecord citizen,BuildingRecord field) {
        var last=BLOCKED.get(citizen);
        if (last==null) return false;
        if (last.expires()>level.getGameTime() && last.farm().equals(field.id())) {
            var actor=CitizenProjectionService.findProjection(level,citizen);
            if (actor!=null && last.feet().equals(actor.navigationFeetPosition())) return true;
        }
        BLOCKED.remove(citizen);
        return false;
    }
    private static final Map<SettlementCitizenEntity,Shore> SHORES=new WeakHashMap<>();
    private static final Map<SettlementCitizenEntity,Map<BlockPos,Long>> FAILED_SHORES=new WeakHashMap<>();
    public static void failedWaypoint(SettlementCitizenEntity entity) {
        var exit=EXITS.remove(entity);CROSSING.remove(entity);
        if(exit!=null)FAILED_GATES.computeIfAbsent(entity,e->new HashMap<>()).put(exit.gate(),entity.level().getGameTime()+1200);
        var shore=SHORES.remove(entity);
        if(shore!=null && shore.position()!=null)FAILED_SHORES.computeIfAbsent(entity,e->new HashMap<>())
                .put(shore.position(),entity.level().getGameTime()+1200);
    }
    private static final Map<SettlementCitizenEntity,Long> REQUESTED = new WeakHashMap<>();
    private FarmAccessService(){ }
    static boolean enclosure(BuildingRecord b) {
        return b.type()==BuildingType.FARM_FIELD || b.type()==BuildingType.MELON_FIELD
                || b.type()==BuildingType.TREE_FARM || b.type()==BuildingType.PASTURE_AREA;
    }
    /** A gate in its registered crossing can be opened locally by the actor.
     * A sideways, substituted or unrelated gate conveys no such authority. */
    public static boolean registeredGate(ServerLevel level,BuildingRecord farm,BlueprintEntrance entry){
        var at=entry.position();
        if(!enclosure(farm) || !farm.active() || farm.demolitionQueued() || !level.hasChunkAt(at))return false;
        var state=level.getBlockState(at);
        if(!(state.getBlock() instanceof FenceGateBlock) || !state.getFluidState().isEmpty()
                || state.getValue(FenceGateBlock.FACING).getAxis()!=entry.outward().getAxis())return false;
        var t=BlueprintTemplates.createForBuilding(farm);
        return t.entrances().contains(entry) && t.gatePlacements().stream()
                .anyMatch(p->p.position().equals(at) && p.state().is(state.getBlock())
                        && p.state().getValue(FenceGateBlock.FACING).getAxis()==entry.outward().getAxis());
    }
    static boolean inside(BuildingRecord b,BlockPos p) {
        // A claim spans the column. Its gate only divides the walkable field level.
        if (b.productionSite()!=null) return b.productionSite().contains(p);
        if (b.region()!=null) return b.region().contains(p);
        return p.getX()>b.minCorner().getX() && p.getX()<b.maxCorner().getX()
                && p.getZ()>b.minCorner().getZ() && p.getZ()<b.maxCorner().getZ()
                && p.getY()>=b.minCorner().getY()-1 && p.getY()<=b.maxCorner().getY()+3;
    }
    private static boolean needsGate(BuildingRecord farm,BlockPos feet,BlockPos target,boolean onGate) {
        boolean targetInside=inside(farm,target);
        if(inside(farm,feet)!=targetInside)return true;
        // A worker saved in the gate itself can still walk back through the field to another exit.
        return onGate && !targetInside && !feet.equals(target)
                && BlueprintTemplates.entrancesForBuilding(farm).stream().anyMatch(door->door.position().equals(feet));
    }
    /** A short-lived request exists only while a real resident approaches/crosses this entrance. */
    public static SettlementCitizenEntity requestingActor(ServerLevel level,BuildingRecord b,BlockPos gate) {
        for(var entry:EXITS.entrySet()) {
            var e=entry.getKey();var exit=entry.getValue();
            if(e.isAlive() && e.level()==level && exit.farm().equals(b.id())
                    && REQUESTED.getOrDefault(e,0L)>=level.getGameTime()
                    && gate.distManhattan(exit.gate())<=1
                    && e.distanceToSqr(exit.gate().getX()+.5,exit.gate().getY(),exit.gate().getZ()+.5)<=9)
                return e;
        }
        return null;
    }
    public static void updateGates(ServerLevel level,SettlementRecord settlement) {
        for(var b:settlement.buildings()) {
            if(!enclosure(b) || b.type()==BuildingType.PASTURE_AREA)continue;
            for(var p:BlueprintTemplates.createForBuilding(b).gatePlacements()) {
                var actor=requestingActor(level,b,p.position());
                FenceGateAccessService.change(level,settlement,p.position(),actor!=null,actor);
            }
        }
    }
    /** All work cells inside the same field share the approach to its fence.
     * Never run the gate/shore selection once per individual crop. */
    static BlockPos entryStation(SettlementCitizenEntity actor,List<BlockPos> stations) {
        if (stations.isEmpty()) return null;
        var first=stations.getFirst();
        var approach=waypoint(actor, first);
        // A gate or bank has its own validated route. navigateTo will keep
        // resolving that route against this same final destination.
        return first.equals(approach) ? actor.findReachableStation(stations) : first;
    }

    public static BlockPos waypoint(SettlementCitizenEntity entity,BlockPos target){
        return waypoint(entity,target,false);
    }
    /** During actual movement, a deferred gate probe leaves the current job in progress. */
    static BlockPos waypoint(SettlementCitizenEntity entity,BlockPos target,boolean moving){
        if(!(entity.level() instanceof ServerLevel level))return target;
        var id=CitizenProjectionService.settlementId(entity);if(id==null)return target;
        var s=SettlementSavedData.get(level).findById(id).orElse(null);if(s==null)return target;
        var feet=entity.navigationFeetPosition();
        if((entity.isInWater() || SHORES.containsKey(entity) && !entity.onGround()) && level.getFluidState(target).isEmpty()) {
            var shore=SHORES.get(entity);
            if(shore==null || !shore.target().equals(target) || shore.expires()<=level.getGameTime() || shore.position()!=null && !entity.canStandAtPosition(shore.position())) {
                // A reachable dry destination is already a valid shore. Do not replace a
                // deliberate crossing with the closest bank behind the resident.
                if(entity.canStandAtPosition(target) && level.getFluidState(target).isEmpty()
                        && level.getFluidState(target.below()).isEmpty() && entity.hasReachablePathTo(target)) {
                    SHORES.put(entity,new Shore(target.immutable(),target.immutable(),level.getGameTime()+1200));return target;
                }
                var candidates=new ArrayList<BlockPos>();
                for(int dx=-12;dx<=12;dx++)for(int dz=-12;dz<=12;dz++)if(dx*dx+dz*dz<=144) {
                    int x=feet.getX()+dx,z=feet.getZ()+dz;
                    if(!level.hasChunk(x >> 4,z >> 4))continue;
                    var at=new BlockPos(x,level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z),z);
                    if(at.getY()<=feet.getY()+1 && entity.canStandAtPosition(at) && level.getFluidState(at).isEmpty()
                            && level.getFluidState(at.below()).isEmpty())candidates.add(at);
                }
                var failed=FAILED_SHORES.computeIfAbsent(entity,e->new HashMap<>());
                failed.entrySet().removeIf(e->e.getValue()<=level.getGameTime());
                // Respect the forward crossing first. Each side of the water is one search.
                var banks=candidates.stream().filter(p->!failed.containsKey(p))
                        .sorted(Comparator.<BlockPos>comparingDouble(p->p.distSqr(target))
                                .thenComparingDouble(p->p.distSqr(feet))).toList();
                double distance=feet.distSqr(target);
                var at=entity.findReachableStation(banks.stream().filter(p->p.distSqr(target)<distance).toList());
                if(at==null)at=entity.findReachableStation(banks.stream().filter(p->p.distSqr(target)>=distance).toList());
                shore=new Shore(at,target.immutable(),level.getGameTime()+1200);SHORES.put(entity,shore);
            }
            if(shore.position()!=null)return shore.position();
        }else SHORES.remove(entity);
        var exit=EXITS.get(entity);
        if(exit!=null && (!exit.target().equals(target) || level.getGameTime()>exit.expires()
                || !(level.getBlockState(exit.gate()).getBlock() instanceof FenceGateBlock))) {
            EXITS.remove(entity);CROSSING.remove(entity);exit=null;
        }
        if(exit!=null && CROSSING.contains(entity)
                && entity.distanceToSqr(exit.outside().getX()+.5,exit.outside().getY(),exit.outside().getZ()+.5)<=0.64) {
            EXITS.remove(entity);CROSSING.remove(entity);REQUESTED.remove(entity);return target;
        }
        boolean onGate=exit==null && level.getBlockState(feet).getBlock() instanceof FenceGateBlock;
        var farm=exit==null?s.buildings().stream().filter(b->enclosure(b)
                && needsGate(b,feet,target,onGate)).findFirst().orElse(null):s.building(exit.farm());
        if(farm==null) {EXITS.remove(entity);CROSSING.remove(entity);REQUESTED.remove(entity);return target;}
        // Only the return trip has a joint landing. A shepherd still needs an
        // ordinary exit to fetch a lead or walk out for the next animal.
        var record=s.citizen(CitizenProjectionService.citizenId(entity));
        if(farm.type()==BuildingType.PASTURE_AREA && record!=null && record.workState()==CitizenWorkState.TO_CAPTURE
                && farm.id().equals(record.targetBuildingId()) && record.targetItemEntityId()!=null
                && level.getEntity(record.targetItemEntityId()) instanceof net.minecraft.world.entity.animal.Animal animal
                && animal.isLeashed() && animal.getLeashHolder()==entity)
            return target;
        if(exit==null) {
            var options=new ArrayList<GateOption>();
            boolean leaving=!inside(farm,target);
            var failed=FAILED_GATES.computeIfAbsent(entity,e->new HashMap<>());
            failed.entrySet().removeIf(e->e.getValue()<=level.getGameTime());
            var destination=target.immutable();
            for(var way:crossings(level,entity,farm,leaving,destination)){
                if(failed.containsKey(way.gate()))continue;
                double distance=Math.sqrt(way.inside().distSqr(feet))+Math.sqrt(way.outside().distSqr(target));
                options.add(new GateOption(way,distance));
            }
            // Probe in travel-cost order. Equal-cost entrances keep the template's original order.
            options.sort(Comparator.comparingDouble(GateOption::distance));
            for(var option:options) {
                if(entity.hasReachablePathTo(option.exit().inside(),moving)) {exit=option.exit();break;}
                if(moving && entity.waitingForNavigationSearch())return null;
            }
            if(exit==null)return target;
            EXITS.put(entity,exit);CROSSING.remove(entity);
        }
        if(entity.distanceToSqr(exit.gate().getX()+.5,exit.gate().getY(),exit.gate().getZ()+.5)<=9) {
            REQUESTED.put(entity,level.getGameTime()+20);
            boolean opened=false;
            for(var p:BlueprintTemplates.createForBuilding(farm).gatePlacements())
                if(p.position().distManhattan(exit.gate())<=1) {
                    boolean ok=FenceGateAccessService.change(level,s,p.position(),true,entity);
                    if(p.position().equals(exit.gate()))opened=ok;
                }
            if(opened)CROSSING.add(entity);
        }
        return CROSSING.contains(entity)?exit.outside():exit.inside();
    }
    /** Both the active walker and the recruitment survey use these
     * landings. Do not pretend a closed gate is a solid wall or open it
     * from a distance to run a survey. */
    static List<Exit> crossings(ServerLevel level,SettlementCitizenEntity entity,BuildingRecord farm,
                                boolean leaving,BlockPos destination) {
        var result=new ArrayList<Exit>();
        for(var entry:BlueprintTemplates.entrancesForBuilding(farm)){
            var gate=entry.position();
            if(!registeredGate(level,farm,entry))continue;
            var travel=leaving?entry.outward():entry.outward().getOpposite();
            var near=standing(entity,gate.relative(travel.getOpposite()));
            var first=standing(entity,gate.relative(travel));
            if(near==null || first==null || Math.abs(first.getY()-gate.getY())>1
                    || Math.abs(near.getY()-gate.getY())>1)continue;
            var far=standing(entity,first.relative(travel));
            if(far==null){
                if(leaving && !canLeaveGateSide(entity,first,travel,destination))continue;
                far=first;
            }
            if(Math.abs(far.getY()-gate.getY())>1)continue;
            // inside/outside here refer to the near/far side of travel.
            result.add(new Exit(farm.id(),gate,travel,near,far,destination,level.getGameTime()+1200));
        }
        return result;
    }
    // A single landing beside the gate may be a closed pen of its own. A turn
    // along the fence works when it leads beyond the double gate or to the target.
    private static boolean canLeaveGateSide(SettlementCitizenEntity entity,BlockPos first,Direction travel,BlockPos target){
        if(first.equals(target))return true;
        for(var side:List.of(travel.getClockWise(),travel.getCounterClockWise())){
            var turn=standing(entity,first.relative(side));
            if(turn!=null && (turn.equals(target) || standing(entity,turn.relative(travel))!=null
                    || standing(entity,turn.relative(side))!=null))return true;
        }
        return false;
    }
    private static BlockPos standing(SettlementCitizenEntity e,BlockPos hint){
        for(int dy:new int[]{0,-1,1}){var p=hint.offset(0,dy,0);if(e.level().hasChunkAt(p) && e.canStandAtPosition(p))return p;}
        return null;
    }
}
