package com.hkin.exiledsettlement.citizen;

import net.minecraft.world.level.Level;
import java.util.*;

/** Shared ordinary navigation search admission, independent of resident scheduling. */
public final class NavigationSearchBudget {
    private static final Map<Level,Slice> LEVELS=new WeakHashMap<>();
    private static final Map<SettlementCitizenEntity,Long> WATCHERS=new WeakHashMap<>();
    static void watch(SettlementCitizenEntity entity){WATCHERS.putIfAbsent(entity,Long.MIN_VALUE/2);}
    public static void blockChanged(Level level,net.minecraft.core.BlockPos p){
        long now=level.getGameTime();
        for(var e:WATCHERS.entrySet()){
            var mob=e.getKey();if(mob.level()!=level || !mob.isAlive() || now-e.getValue()<20)continue;
            var at=mob.navigationFeetPosition();
            if(Math.abs(p.getX()-at.getX())<=32 && Math.abs(p.getZ()-at.getZ())<=32 && Math.abs(p.getY()-at.getY())<=8){
                if(mob.navigationGeometryChanged(now))e.setValue(now);
            }
        }
    }
    static final long NANOS_PER_TICK=4_000_000L;
    private static final class Slice {
        long tick=Long.MIN_VALUE,nanos;int searches;
        final Set<UUID> served=new HashSet<>();
        final Map<SettlementCitizenEntity,Long> waiting=new WeakHashMap<>();
    }
    private static Slice slice(Level level){
        var slice=LEVELS.computeIfAbsent(level,k->new Slice());long now=level.getGameTime();
        if(slice.tick!=now){
            slice.tick=now;slice.searches=0;slice.nanos=0;
            slice.waiting.entrySet().removeIf(e->!e.getKey().isAlive() || e.getKey().isRemoved() || now-e.getValue()>40);
            if(slice.waiting.isEmpty())slice.served.clear();
        }
        return slice;
    }
    /** Already running native searches finish normally; only later ordinary requests yield. */
    static void charge(Level level,long nanos){slice(level).nanos+=Math.max(0,nanos);}
    static <T> T search(Level level,java.util.function.Supplier<T> calculation){
        long started=System.nanoTime();
        try{return calculation.get();}finally{charge(level,System.nanoTime()-started);}
    }
    static boolean acquire(SettlementCitizenEntity entity){
        var slice=slice(entity.level());long now=entity.level().getGameTime();
        // A resident that already got a turn cannot repeatedly overtake interested
        // residents. There is no queue head: staggered work schedules never idle
        // an otherwise available slice waiting for one absent resident.
        if(slice.served.contains(entity.getUUID()) && !slice.waiting.isEmpty())return false;
        if(slice.waiting.isEmpty())slice.served.clear();
        if(slice.searches>=32 || slice.nanos>=NANOS_PER_TICK){
            slice.waiting.put(entity,now);return false;
        }
        slice.waiting.remove(entity);slice.served.add(entity.getUUID());
        slice.searches++;return true;
    }
    static boolean acquire(Level level){
        var slice=slice(level);
        if(slice.searches>=32 || slice.nanos>=NANOS_PER_TICK)return false;
        slice.searches++;return true;
    }
    private NavigationSearchBudget(){ }
}
