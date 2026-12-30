package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.BuildingRecord;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import java.util.*;

/** A work assignment may end before a worker can hand movement back to ground
 * navigation. Keep that responsibility across handoffs, rest and saving. */
public final class WorksiteReturn {
    private WorksiteReturn() {}
    private static final Map<CitizenRecord,Trip> TRIPS=new WeakHashMap<>();
    private static final Map<SettlementCitizenEntity,Boolean> SEEN=new WeakHashMap<>();
    private static final class Trip {
        final WorksiteDescent.Place place;
        WorksiteDescent.Path path;
        WorksiteDescent.Search search;
        long checked=Long.MIN_VALUE;
        boolean moving;
        int examinedSupports=-1;
        long nextReview;
        Trip(WorksiteDescent.Place p){place=p;}
        void arm(SettlementSavedData data, CitizenRecord worker) {
            if(!worker.leavingWorksite){
                worker.leavingWorksite=true;
                data.touch();
            }
        }
    }
    private static boolean building(BlueprintRecord site,BlockPos at){
        return WorksiteDescent.ordinary(site) && (at.getY()>site.anchor().getY()+1
                || site.hasTemporaryFooting(at) || site.hasTemporaryFooting(at.below()));
    }
    private static WorksiteDescent.Place identify(ServerLevel l,SettlementRecord town,CitizenRecord c,
                                                   SettlementCitizenEntity worker,BlockPos feet) {
        var site=town.blueprint(c.targetBlueprintId());
        if(building(site,feet)){
            var p=new WorksiteDescent.Place(site);
            if(p.elevated(l,feet))return p;
        }
        boolean fresh=SEEN.put(worker,Boolean.TRUE)==null;
        boolean edge=DryEgress.edgeStanding(l,worker,feet);
        if(c.upperWorksite==null&&!fresh && !edge && !"BED_UNREACHABLE".equals(c.workFailure())
                && !"NO_PATH".equals(c.workFailure()))return null;
        for(var b:town.blueprints())if(building(b,feet)){
            var p=new WorksiteDescent.Place(b);
            if(p.elevated(l,feet) && (c.upperWorksite!=null || p.occupied(l,feet) || p.roof(l,feet)))return p;
        }
        for(BuildingRecord b:town.buildings()){
            boolean recorded=b.position().equals(c.upperWorksite);
            if(!b.active() || !recorded && (!edge && feet.getY()<=b.position().getY()+1 || !b.contains(feet.below()))
                    ||!WorksiteDescent.ordinary(b.type())||!BlueprintTemplates.hasTemplate(b))continue;
            var p=new WorksiteDescent.Place(b.id(),BlueprintTemplates.createForBuilding(b),null);
            if(recorded || edge || p.roof(l,feet))return p;
        }
        return null;
    }
    private static Trip enter(SettlementSavedData data,CitizenRecord c,WorksiteDescent.Place p) {
        var trip=new Trip(p);
        TRIPS.put(c,trip);
        c.upperWorksite=p.shape().anchor().immutable();
        data.touch();
        return trip;
    }
    private static void release(SettlementSavedData data,CitizenRecord c){
        var old=TRIPS.remove(c);
        if(old!=null && old.place.site()!=null)DescentScaffold.release(old.place.site(),c);
        if(c.upperWorksite!=null||c.leavingWorksite){
            c.upperWorksite=null;
            c.leavingWorksite=false;
            data.touch();
        }
    }
    static boolean inTransit(CitizenRecord c){
        var trip=TRIPS.get(c);
        return trip!=null && trip.moving;
    }
    private static boolean continuing(ServerLevel l,SettlementRecord town,CitizenRecord c,Trip t){
        var site=t.place.site();
        return site!=null && town.blueprint(site.id())==site && !site.cancellationQueued()
                && c.workState()==CitizenWorkState.TO_BLUEPRINT && site.id().equals(c.targetBlueprintId())
                && !c.worksiteReleasePending() && !c.manualReleasePending()
                && CitizenWorkService.schedulePhase(l.getDayTime(),c)==CitizenWorkService.SchedulePhase.WORK
                && CitizenWorkService.builderWithinCap(town,c,site.id())
                && !com.hkin.exiledsettlement.settlement.CommunityLifeService.pausesConstruction(town,c);
    }

    /** Called before the personal or job dispatcher can issue a new navigation order. */
    public static boolean tick(ServerLevel l, SettlementSavedData data,SettlementRecord town,
                               CitizenRecord c, SettlementCitizenEntity e){
        var trip=TRIPS.get(c);
        if(trip!=null)trip.moving=false;
        if(!c.canWork() || e.isSleeping() || e.isDefending() || e.isInWater() || e.isPassenger()
                || town.community().evacuation || town.community().danger(e.navigationFeetPosition()))return false;
        if((trip!=null || DescentScaffold.assisting(town,c)) && !e.hasActiveConstructionMovement()
                && c.nutrition()<=70 && com.hkin.exiledsettlement.settlement.CommunityLifeService.mealInReach(
                l,data,town,c,e,com.hkin.exiledsettlement.settlement.CommunityLifeService.day(l)))return true;
        if(DescentScaffold.assist(l,data,town,c,e))return true;
        var feet=e.navigationFeetPosition();
        if(trip==null) {
            if(!e.onGround()&&!e.onClimbable())return false;
            var place=identify(l,town,c,e,feet);
            if(place==null){release(data,c);return false;}
            trip=enter(data,c,place);
        }
        var place=trip.place;
        if(!continuing(l,town,c,trip) || DescentScaffold.waiting(place.site(),c))trip.arm(data,c);
        if(c.leavingWorksite && place.id().equals(c.targetBlueprintId()) && !e.hasActiveConstructionMovement()
                && (e.onGround()||e.onClimbable()))CitizenWorkService.clear(data,c,e);
        if(e.hasActiveConstructionMovement()){
            trip.moving=c.leavingWorksite;
            return trip.moving;
        }
        if(!e.onGround()&&!e.onClimbable())return false;
        if(place.ground(l,town,e,feet)){
            release(data,c);
            return false;
        }
        var now=l.getGameTime();
        if(trip.path!=null && !trip.path.from(feet) && !c.leavingWorksite)trip.path=null;
        if(trip.path!=null && now-trip.checked>=40) {
            if(!trip.path.valid(l,town,e,place))trip.path=null;
            trip.checked=now;
        }
        if(trip.path==null){
            int supports=place.site()==null?0:place.site().temporaryFootings().size();
            if(trip.search==null || !trip.search.from.equals(feet)
                    || trip.examinedSupports!=supports || now>=trip.nextReview){
                trip.search=new WorksiteDescent.Search(feet,Set.of());
                trip.examinedSupports=supports;
                trip.nextReview=Long.MAX_VALUE;
                e.stopSettlementNavigation();
            }
            if (!trip.search.advance(l,town,e,place)){
                trip.moving=true;return true;
            }
            trip.path=trip.search.path();
            if(trip.path!=null && place.site()!=null)DescentScaffold.release(place.site(),c);
            trip.checked=now;
            if(trip.path==null) {
                var reason=DescentScaffold.request(l,town,c,e,place,trip.search.reached());
                // A placed or removed support invalidates the search immediately.
                // Also notice changed world blocks, even without an active order.
                if(trip.nextReview==Long.MAX_VALUE)trip.nextReview=now+80;
                if(reason==null && place.site()==null) {
                    release(data,c);
                    return false;
                }
                CitizenWorkService.setActivity(data,c,e,CitizenActivity.BLOCKED,
                        reason==null?"SCAFFOLDING_EGRESS_BLOCKED":reason);
                trip.moving=true;
                return true;
            }
            trip.search=null;
        }
        if(!c.leavingWorksite)return false;
        if(c.workState()!=CitizenWorkState.IDLE && place.id().equals(c.targetBlueprintId()))
            CitizenWorkService.clear(data,c,e);
        else if(!e.getNavigation().isDone())e.stopSettlementNavigation();
        var result=trip.path.follow(l,town,e,place);
        if(result==WorksiteDescent.Result.LANDED){
            release(data,c);return false;
        }
        if(result==WorksiteDescent.Result.CHANGED)trip.path=null;
        trip.moving=true;
        CitizenWorkService.setActivity(data,c,e,CitizenActivity.RETURNING_TO_SETTLEMENT,"");
        return true;
    }

    /** Both normal assignment and moving out of a colleague's way use the
     * same safety test. Try reachable low stations if a high one has no exit. */
    public static BlockPos station(ServerLevel l,BlueprintRecord site,SettlementCitizenEntity e,
                                   List<BlockPos> options,BlockPos edit,boolean fallback){
        if(options.isEmpty())return null;
        var first=e.findReachableBedStation(options);
        if(first==null && fallback)first=options.getFirst();
        if(first==null || !building(site,first))return first;
        var p=new WorksiteDescent.Place(site);
        if(!p.elevated(l,first))return first;
        var id=CitizenProjectionService.settlementId(e);
        var town=id==null?null:SettlementSavedData.get(l).findById(id).orElse(null);
        if(town==null || town.blueprint(site.id())!=site)return null;
        var candidates=new ArrayList<>(options);
        var chosen=first;
        for(int i=0;i<3 && chosen!=null;i++){
            if(!p.elevated(l,chosen))return chosen;
            var search=new WorksiteDescent.Search(chosen,edit==null?Set.of():Set.of(edit));
            if(search.advance(l,town,e,p) && search.path()!=null)return chosen;
            candidates.remove(chosen);
            if(i==1)candidates.removeIf(at->p.elevated(l,at));
            chosen=candidates.isEmpty()?null:e.findReachableBedStation(candidates);
        }
        return null;
    }

    /** Recheck the real pose at work time. A worker already up must secure
     * the descent before another installation, even after reloading. */
    static boolean ready(ServerLevel l,SettlementSavedData data,SettlementRecord town,
                         BlueprintRecord b,CitizenRecord c,SettlementCitizenEntity e){
        if(!WorksiteDescent.ordinary(b))return true;
        if(DescentScaffold.building(b,c))return false;
        var trip=TRIPS.get(c);
        if(trip==null){
            var feet=e.navigationFeetPosition();
            if(!building(b,feet))return true;
            var place=new WorksiteDescent.Place(b);
            if(!place.elevated(l,feet))return true;
            trip=enter(data,c,place);
        }
        return !trip.moving && !c.leavingWorksite && trip.place.site()==b && trip.path!=null
                && trip.path.from(e.navigationFeetPosition());
    }

    /** A different worker may change the precise route after the last search.
     * Pending work must leave the proven corridor open until the last user exits. */
    static boolean permits(ServerLevel l,SettlementSavedData data,SettlementRecord town,
                           BlueprintRecord site,BlueprintPlacement placement){
        if(!WorksiteDescent.ordinary(site) || TRIPS.isEmpty())return true;
        Set<BlockPos> edits=null;
        boolean ok=true;
        for(var person:town.citizens()){
            var trip=TRIPS.get(person);
            if(trip==null || trip.place.site()!=site || !person.alive())continue;
            if(trip.path==null)continue;
            if(edits==null){
                edits=new HashSet<>();
                for(var p:BlueprintPlacementGroups.parts(trip.place.shape(),placement))edits.add(p.position());
            }
            if(trip.path.affected(edits)){
                var e=CitizenProjectionService.findTickingProjection(l,person);
                if(e!=null && !e.hasActiveConstructionMovement() && e.onGround()){
                    var other=new WorksiteDescent.Search(e.navigationFeetPosition(),edits);
                    if(other.advance(l,town,e,trip.place)&&other.path()!=null){
                        trip.path=other.path();
                        trip.checked=l.getGameTime();
                        continue;
                    }
                }
                trip.arm(data,person);
                ok=false;
            }
        }
        return ok;
    }
    public static boolean readyToFinish(ServerLevel l, SettlementRecord town,BlueprintRecord site){
        if(!WorksiteDescent.ordinary(site))return true;
        for(var c:town.citizens()){
            var t=TRIPS.get(c);
            if(c.alive()&&t!=null&&t.place.site()==site&&t.path==null)return false;
        }
        return true;
    }

    static boolean workingAbove(ServerLevel l,SettlementRecord town,BlueprintRecord site){
        if(!WorksiteDescent.ordinary(site))return false;
        var place=new WorksiteDescent.Place(site);
        for(var c:town.citizens()){
            if(!c.alive())continue;
            var e=CitizenProjectionService.findProjection(l,c);
            var at=e==null?c.lastPosition():e.navigationFeetPosition();
            if(site.anchor().equals(c.upperWorksite) && (e==null || e.hasActiveConstructionMovement()
                    || !place.ground(l,town,e,at)))return true;
            if(at!=null && (place.occupied(l,at) || place.roof(l,at)
                    || site.id().equals(c.targetBlueprintId()) && place.elevated(l,at)))return true;
        }
        return false;
    }

    static boolean canRecover(ServerLevel l,SettlementRecord town,BlueprintRecord site,Collection<BlockPos> cells){
        if(!WorksiteDescent.ordinary(site))return true;
        if(DescentScaffold.outstanding(town,site))return false;
        for(var at:cells){
            if(!l.hasChunkAt(at) || !l.areEntitiesLoaded(net.minecraft.world.level.ChunkPos.asLong(at))
                    || !l.getEntitiesOfClass(LivingEntity.class,new AABB(at).expandTowards(0,1,0).deflate(.0001),
                        a->a.isAlive()&&!a.isSpectator()).isEmpty())return false;
            if(site.hasTemporaryFootingChild(at))for(var part:site.temporaryFootings().keySet())
                if(at.equals(site.temporaryFootingParent(part))&&!cells.contains(part))return false;
        }
        return !workingAbove(l,town,site);
    }
}
