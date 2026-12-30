package com.hkin.exiledsettlement.region;

import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.phys.AABB;
import java.util.*;

/** The saved owner outlives the transient movement controller and its navigation. */
@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement")
public final class PastureResidentService {
    private PastureResidentService() {}
    private static final String SETTLEMENT="exiledsettlement.pastureSettlement", BUILDING="exiledsettlement.pastureBuilding";
    private static final Map<Animal, StayGoal> CONTROLLED=new IdentityHashMap<>();
    public static long pathRequests;

    public static boolean hasOwnership(Animal animal) {
        var tag=animal.getPersistentData();
        return tag.hasUUID(SETTLEMENT) || tag.hasUUID(BUILDING);
    }

    public static boolean ownedBy(SettlementRecord settlement,BuildingRecord building,Animal animal) {
        var tag=animal.getPersistentData();
        return tag.hasUUID(SETTLEMENT) && tag.hasUUID(BUILDING)
                && settlement.id().equals(tag.getUUID(SETTLEMENT)) && building.id().equals(tag.getUUID(BUILDING));
    }

    /** An unmarked animal is not automatically public when a player is keeping or leading it. */
    public static boolean eligibleForClaim(Animal animal) {
        return animal.isAlive() && !animal.isRemoved() && !hasOwnership(animal)
                && !animal.hasCustomName() && !animal.isLeashed() && !animal.isPassenger() && !animal.isVehicle()
                && !animal.isNoAi() && (!(animal instanceof TamableAnimal tame) || !tame.isTame());
    }

    public static void capture(ServerLevel level,SettlementRecord s,BuildingRecord b,Animal a) {
        if(b.type()!=BuildingType.PASTURE_AREA || !ProductionRegionService.matchesAnimal(b,a))return;
        if(!ownedBy(s,b,a)) {
            if(!eligibleForClaim(a) || !inside(b,a.blockPosition()))return;
            a.getPersistentData().putUUID(SETTLEMENT,s.id());
            a.getPersistentData().putUUID(BUILDING,b.id());
        }
        attach(level,s,b,a);
    }
    private static void attach(ServerLevel level,SettlementRecord s,BuildingRecord b,Animal a) {
        var old=CONTROLLED.get(a);
        if(old!=null && old.settlement==s && old.building==b)return;
        release(a);
        var goal=new StayGoal(level,s,b,a);
        CONTROLLED.put(a,goal);
        if(goal.canUse())a.getNavigation().stop();
        a.goalSelector.addGoal(-1,goal);
    }
    public static void reconcile(ServerLevel level,SettlementRecord s,BuildingRecord b) {
        if(!s.active() || !b.active() || !b.operational() || b.demolitionQueued()
                || Math.floorMod(level.getGameTime()/10+b.id().hashCode(),20)!=0
                || PastureGroundSafety.active(b.region()))return;
        var area=new AABB(b.minCorner()).minmax(new AABB(b.maxCorner())).inflate(0,3,0);
        for(var a:level.getEntitiesOfClass(Animal.class,area,a->a.isAlive() && inside(b,a.blockPosition())
                && ProductionRegionService.matchesAnimal(b,a))) {
            if(eligibleForClaim(a) || ownedBy(s,b,a))capture(level,s,b,a);
        }
    }
    @net.neoforged.bus.api.SubscribeEvent
    public static void firstTick(net.neoforged.neoforge.event.tick.EntityTickEvent.Pre event) {
        if(event.getEntity() instanceof Animal a && a.tickCount<=1 && a.level() instanceof ServerLevel level
                && hasOwnership(a) && !CONTROLLED.containsKey(a))restore(level,a);
    }

    @net.neoforged.bus.api.SubscribeEvent
    public static void newborn(net.neoforged.neoforge.event.entity.living.BabyEntitySpawnEvent event) {
        if(!(event.getParentA() instanceof Animal a) || !(event.getParentB() instanceof Animal b)
                || !(event.getChild() instanceof Animal child) || !eligibleForClaim(child))return;
        var home=CONTROLLED.get(a);
        if(home!=null && ownedBy(home.settlement,home.building,b) && inside(home.building,a.blockPosition())
                && inside(home.building,b.blockPosition()) && ProductionRegionService.matchesAnimal(home.building,child)){
            child.getPersistentData().putUUID(SETTLEMENT,home.settlement.id());
            child.getPersistentData().putUUID(BUILDING,home.building.id());
        }
    }

    public static void tick(Animal a) {
        com.hkin.exiledsettlement.citizen.PastureCaptureService.reconcile(a);
        if(a.level() instanceof ServerLevel level && (a.tickCount+a.getId())%40==0)restore(level,a);
    }
    private static void restore(ServerLevel level,Animal a){
        var tag=a.getPersistentData();
        if(!tag.hasUUID(SETTLEMENT)||!tag.hasUUID(BUILDING)){release(a);return;}
        var s=SettlementSavedData.get(level).findById(tag.getUUID(SETTLEMENT)).orElse(null);
        var b=s==null?null:s.building(tag.getUUID(BUILDING));
        // Demolished buildings remain in the registry, marked inactive.
        // A paused settlement or a pasture awaiting repair still owns its herd.
        if(s==null || b==null || !b.active() || b.type()!=BuildingType.PASTURE_AREA) {
            release(a);
            tag.remove(SETTLEMENT);tag.remove(BUILDING);
            return;
        }
        attach(level,s,b,a);
    }

    public static boolean controls(Animal a){
        var goal=CONTROLLED.get(a);
        return goal!=null && goal.running && goal.canUse();
    }

    public static net.minecraft.world.phys.Vec3 constrain(Animal animal,net.minecraft.world.phys.Vec3 step){
        var goal=CONTROLLED.get(animal);
        return goal==null || !goal.canUse() ? step : goal.constrain(step);
    }

    /** Entity unload and server stop remove only transient goals, never the saved owner. */
    public static void release(Animal a){
        var goal=CONTROLLED.remove(a);
        if(goal!=null){
            boolean wasRunning=goal.running;
            a.goalSelector.removeGoal(goal);
            if(wasRunning)goal.stop();
        }
    }
    public static void releaseAll(){for(var a:List.copyOf(CONTROLLED.keySet()))release(a);}
    public static boolean inside(BuildingRecord b,BlockPos p) {
        if(b.productionSite()!=null){
            var cell=b.productionSite().cell(p);
            return cell!=null && (cell.use()==ProductionRegion.Use.PASTURE || cell.use()==ProductionRegion.Use.PATH)
                    && Math.abs(p.getY()-cell.ground().getY()-1)<2;
        }
        if(b.region()!=null) {
            var cell=b.region().cell(p);
            return cell!=null && (cell.use()==ProductionRegion.Use.PATH
                    || cell.use()==ProductionRegion.Use.PASTURE && b.region().readyPasture.contains(cell.ground().asLong()))
                    && Math.abs(p.getY()-cell.ground().getY()-1)<2;
        }
        return b.workingLand().inside(p)
                && p.getY()>=b.minCorner().getY() && p.getY()<=b.maxCorner().getY()+2;
    }
}
