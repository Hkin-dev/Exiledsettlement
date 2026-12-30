package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.citizen.CitizenWorkService;
import net.minecraft.nbt.CompoundTag;

/** Service history, never income. A sample costs twenty real world ticks.
 * Daylight and total service have separate balances so that round-robin
 * groups cannot be paid with a succession of sleeping shifts. */
public final class SimulationShare {
    private static final int SAMPLE=20;
    private long work,rest,sleep,waiting,warmup,external;
    private double serviceDebt,workDebt;
    private long lastVisit=Long.MIN_VALUE,retryAt,observed=-1;
    private int stalled,failures;
    private boolean outside;
    private long lastAllocation=Long.MIN_VALUE;

    public long work() {return work;}
    public long rest() {return rest;}
    public long sleep() {return sleep;}
    public long waiting() {return waiting;}
    public long warmup() {return warmup;}
    public long external() {return external;}
    boolean eligible(long time) {return !outside && time>=retryAt;}
    boolean recentlyHeld(long time) {return lastAllocation!=Long.MIN_VALUE && time-lastAllocation<=100;}
    static boolean daylight(long time) {
        return CitizenWorkService.schedulePhase(time)==CitizenWorkService.SchedulePhase.WORK;
    }
    // Scheduling priority is fixed for each turn. Accrued debt affects only
    // the next choice, never any simulated work or the food in a warehouse.
    double priority(boolean working) {
        return serviceDebt+(working?1.5:-.75)*workDebt;
    }

    boolean inspect(long time,long day,boolean selected,boolean ready,boolean covered,long progress,int turn) {
        if(lastVisit==time)return false;
        boolean active=observed>=0 && progress>observed;
        observed=progress;
        lastVisit=time;
        outside=covered;
        if(selected)lastAllocation=time;
        if(covered){
            external+=SAMPLE;
            stalled=failures=0;
            retryAt=0;
            return false;
        }
        if(!selected) {
            waiting+=SAMPLE;
            stalled=0;
            return false;
        }
        if(!ready || !active) {
            warmup+=SAMPLE;
            stalled+=SAMPLE;
            if(stalled>=Math.min(turn,800)) {
                failures=Math.min(failures+1,5);
                retryAt=time+Math.min(turn,200L<<failures);
                stalled=0;
            }
            return false;
        }
        stalled=failures=0;
        serviceDebt-=SAMPLE;
        switch(CitizenWorkService.schedulePhase(day)){
            case WORK -> {work+=SAMPLE;workDebt-=SAMPLE;}
            case SLEEP -> sleep+=SAMPLE;
            default -> rest+=SAMPLE;
        }
        return true;
    }
    void share(double ratio,boolean working,int turn) {
        // Discard unbounded arrears of permanently inaccessible settlements.
        double cap=turn*3D;
        serviceDebt=Math.clamp(serviceDebt+ratio*SAMPLE,-cap,cap);
        workDebt=Math.clamp(workDebt+(working?ratio*SAMPLE:0),-cap,cap);
    }

    void saveInto(CompoundTag tag) {
        var s=new CompoundTag();
        s.putLong("Work",work);s.putLong("Rest",rest);s.putLong("Sleep",sleep);
        s.putLong("Waiting",waiting);s.putLong("Warmup",warmup);s.putLong("External",external);
        s.putDouble("Debt",serviceDebt);s.putDouble("WorkDebt",workDebt);
        tag.put("Background",s);
    }
    void load(CompoundTag tag) {
        var s=tag.getCompound("Background");
        work=Math.max(0,s.getLong("Work"));rest=Math.max(0,s.getLong("Rest"));sleep=Math.max(0,s.getLong("Sleep"));
        waiting=Math.max(0,s.getLong("Waiting"));warmup=Math.max(0,s.getLong("Warmup"));external=Math.max(0,s.getLong("External"));
        serviceDebt=balance(s,"Debt");workDebt=balance(s,"WorkDebt");
        // A restart must confirm real coverage and loaded entities again.
    }
    private static double balance(CompoundTag tag,String k){
        double n=tag.getDouble(k);
        return Double.isFinite(n)?Math.clamp(n,-144000D,144000D):0;
    }
}
