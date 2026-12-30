package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.citizen.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import java.util.*;

/**
 * Immediate food triage. A claim is not a withdrawal. Each serving and
 * each handoff still requires a visit, physical food and live consent.
 */
public final class FirstMeals {
    private FirstMeals() {}

    private static int waiting(SettlementRecord town,CitizenRecord visitor,BuildingRecord household) {
        if(!town.autonomous() || town.creativeCoreInstalled() || visitor.nutrition()<=20)return 0;
        int count=0;
        for(var c:town.citizens())if(c!=visitor && c.alive() && c.nutrition()<=20
                && (household==null || household.id().equals(c.homeBuildingId()))
                && CommunityLifeService.carriedFood(c)==0)count++;
        return count;
    }

    /** Each resident waiting for food can claim at most one portion
     * across all outlets. A claim follows a trip already in progress.
     * No route, stock or physical transfer is implied by this priority. */
    static void priority(ServerLevel level,SettlementRecord town,CitizenRecord visitor,List<BuildingRecord> options) {
        if(!town.autonomous() || visitor.nutrition()<=20 || town.creativeCoreInstalled()
                || options.isEmpty() || options.stream().allMatch(b->ResidentFoodStock.units(level,b)>town.citizens().size()))return;
        var held=new HashMap<UUID,Integer>();
        for(var c:town.citizens()){
            if(c==visitor || !c.alive() || c.nutrition()>20 || CommunityLifeService.carriedFood(c)>0)continue;
            var at=c.lastPosition();
            var trip=ResidentFoodStock.destination(level,c);
            var outlet=options.stream()
                    .filter(b->!b.type().isHouse() || b.id().equals(c.homeBuildingId()))
                    .filter(b->ResidentFoodStock.units(level,b)>held.getOrDefault(b.id(),0))
                    .min(Comparator.comparingDouble((BuildingRecord b)->b.id().equals(trip)?-2
                            :b.id().equals(c.homeBuildingId())?-1:b.position().distSqr(at))
                            .thenComparing(BuildingRecord::id)).orElse(null);
            if(outlet!=null)held.merge(outlet.id(),1,Integer::sum);
        }
        options.removeIf(b->ResidentFoodStock.units(level,b)<=held.getOrDefault(b.id(),0));
    }
    /**
     * A call for delivery does not transfer a meal or certify a path.
     * Count empty diners once each, not everyone who is below full health.
     * Reserved personal rations and the active seed allowance stay in place
     * when the carrier selects the actual slot.
     */
    public static boolean shortOfServings(ServerLevel level,SettlementRecord town,CitizenRecord carrier) {
        int need=0;
        for(var c:town.citizens())if(c.alive() && c!=carrier && c.nutrition()<=70
                && CommunityLifeService.carriedFood(c)==0)need++;
        if(need==0 || town.creativeCoreInstalled())return false;
        // Preserve the existing hand-managed farm delivery schedule.
        if(!town.autonomous())return true;
        for(var b:town.buildings())if(PublicStores.eligible(level,town,b)){
            need-=ResidentFoodStock.units(level,b);
            if(need<=0)return false;
        }
        return true;
    }

    private record Wait(long start,long day) {}
    private static final Map<SettlementRecord,Wait> arrivals=new WeakHashMap<>();
    /** Reserve time only for a harvest that can actually start. Two
     * planning passes allow a relief worker to change jobs. A staffed
     * but blocked field gets at most a quarter of this work shift. */
    private static boolean expectHarvest(ServerLevel level,SettlementRecord town){
        var ready=FarmSowing.readyFields(town);
        if(ready.isEmpty()){arrivals.remove(town);return false;}
        var ledger=town.ledger();
        long now=ledger.ticks(),day=CommunityLifeService.day(level);
        var wait=arrivals.get(town);
        if(wait==null || wait.day()!=day || ledger.deliveryAge()<now-wait.start()){
            wait=new Wait(now,day);
            arrivals.put(town,wait);
        }
        long age=now-wait.start();
        if(age<2L*AutonomyService.PLANNING_INTERVAL)return true;
        return age<CitizenWorkService.ordinaryShiftTicks()/4 && town.citizens().stream().anyMatch(c->
                c.workBuildingId()!=null && ready.contains(c.workBuildingId())
                && c.canWork() && !c.thermal().warming && c.life().sickUntil<=day
                && CitizenProjectionService.findTickingProjection(level,c)!=null);
    }
    /** Offer newly harvested surplus, including a producer's optional
     * travel allowance. Do not appropriate personal stores or seeds. */
    public static int toShare(SettlementRecord town,CitizenRecord c,ItemStack stack) {
        int fresh=c.cargo().fresh(stack,stack.getCount());
        return fresh>0 && c.nutrition()>20 && CommunityLifeService.food(stack) && (FarmSowing.awaitingSeed(town,stack.getItem()) || waiting(town,c,null)>0)?fresh:0;
    }

    /** When the first crop is ready and staffed, do not send starving
     * adults down the mine or out on optional earthwork. Wait near the
     * receiving store, leaving its interaction spaces free. A failed
     * path never takes ownership of the next shift. */
    static boolean gather(ServerLevel level,SettlementRecord town,CitizenRecord c,SettlementCitizenEntity body) {
        if(!town.autonomous() || town.creativeCoreInstalled() || c.nutrition()>20
                || !c.canWork() || !c.life().task.isEmpty() || c.life().brewing!=null
                || c.cargo().pendingDelivery() || c.hasManualAssignment() || c.preferredWorksiteId()!=null
                || CitizenWorkService.schedulePhase(level.getDayTime(),c)!=CitizenWorkService.SchedulePhase.WORK
                || CommunityLifeService.winter(town,CommunityLifeService.day(level)) || !expectHarvest(level,town))
            return false;
        switch(c.profession()){
            case WORKER, MINER, LUMBERJACK -> { }
            default -> {return false;}
        }
        switch(c.workState()){
            case IDLE, TO_BLUEPRINT, TO_MINE, TO_FOREST, TO_ROAD -> { }
            default -> {return false;}
        }
        var wagon=town.buildings().stream().filter(b->CampStorageAccess.applies(b)
                && PublicStores.eligible(level,town,b)).findFirst().orElse(null);
        if(wagon==null)return false;
        if(body.blockPosition().distSqr(wagon.position())<=49){
            c.clearWork();
            WarehouseInventoryService.releaseInteractionPosition(level,body);
            body.stopSettlementNavigation();
            c.setActivity(CitizenActivity.FETCHING_MEAL,"等候首批粮食入仓");
            body.setActivity(c.activity());
            return true;
        }
        var at=body.findReachableStation(CampStorageAccess.stations(level,wagon,body));
        if(at==null)return false;
        c.clearWork();
        WarehouseInventoryService.releaseInteractionPosition(level,body);
        CommunityLifeService.move(c,body,at,CitizenActivity.FETCHING_MEAL,"作物已熟，返回仓库附近等候口粮");
        return c.activity()!=CitizenActivity.BLOCKED;
    }
}
