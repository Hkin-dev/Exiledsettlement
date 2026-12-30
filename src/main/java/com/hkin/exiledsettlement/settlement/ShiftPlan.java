package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.citizen.*;
import net.minecraft.server.level.ServerLevel;

import java.util.*;

/**
 * Maximum matching of actual work to adults. A vacancy is evidence only if an
 * additional ordinary adult improves that matching. A worker in transit is
 * never displaced to implement tomorrow's shift.
 */
final class ShiftPlan {
    private record Seat(String name, BuildingRecord station, boolean productive, boolean recurring) {
        Seat(String name, BuildingRecord station, boolean productive){
            this(name,station,productive,station!=null);
        }
        UUID site(){return station==null?null:station.id();}
        boolean same(CitizenRecord c){
            return station==null? c.profession()==CitizenProfession.WORKER:station.id().equals(c.workBuildingId());
        }
        boolean accepts(CitizenRecord c,boolean now){
            if(c.hasManualAssignment())return station==null?c.manualProfession()==CitizenProfession.WORKER
                    :station.id().equals(c.manualWorkBuildingId());
            if(c.preferredWorksiteId()!=null)return c.preferredWorksiteId().equals(site());
            if(c.worksiteReleasePending() || c.manualReleasePending()
                    || now && (c.life().brewing!=null || c.life().task.startsWith("cook:")
                    || c.life().task.startsWith("kiln:") || c.workState()!=CitizenWorkState.IDLE))return same(c);
            return true;
        }
    }
    private final SettlementRecord town;
    private final List<Seat> jobs=new ArrayList<>();
    private final List<CitizenRecord> adults;
    private final Set<BuildingRecord> managed=new LinkedHashSet<>();
    private final Map<BuildingRecord,Integer> requested=new LinkedHashMap<>();
    private boolean allPresent=true;
    ShiftPlan(ServerLevel level,SettlementRecord town){
        this.town=town;
        adults=new ArrayList<>();
        // A funded post and a person who can start the shift are
        // different things. In a food emergency the able worker must
        // not wait for a sick or warming colleague to vacate the field.
        long day=CommunityLifeService.day(level);
        boolean triage=town.citizens().stream().anyMatch(c->c.alive() && c.nutrition()<=20
                && CommunityLifeService.carriedFood(c)==0);
        for(var c:town.citizens()){
            if(!c.canWork())continue;
            if(c.arrivalPositionPending() || CitizenProjectionService.findTickingProjection(level,c)==null
                    || c.warmth()<=20) {allPresent=false;continue;}
            // A person awaiting a meal does not prove spare capacity.
            // When the larder is empty the same adult can still reap a
            // crop. Life tasks (an actual meal, warming, sleep or illness)
            // retain first use of the worker on every simulation tick.
            if(c.nutrition()<=20 || c.thermal().warming)allPresent=false;
            if(triage && (c.thermal().warming || c.life().sickUntil>day)) {
                allPresent=false;
                continue;
            }
            adults.add(c);
        }
        for(var b:town.buildings()){
            if(!b.active() || b.demolitionQueued() || !b.operational() || b.workerCapacity()<1)continue;
            if(!b.allowsAutomaticTarget() || !level.hasChunkAt(b.position()) || town.community().danger(b.position())){
                for(int i=0;i<Math.min(b.workerCapacity(),b.workerTarget());i++)jobs.add(new Seat("指定岗位",b,false));
            }else {
                int locked=town.lockedWorkers(b.id());
                for(int i=0;i<locked;i++)jobs.add(new Seat("指定岗位",b,false));
                managed.add(b);
            }
        }
    }
    void general(String purpose, boolean needed) {if (needed) jobs.add(new Seat(purpose,null,true));}
    void staff(BuildingRecord b,String purpose,int count,boolean ready) {
        staff(b,purpose,count,ready,true);
    }
    /** A finite batch has a physical worksite. It can take today's shift but
     * cannot make permanent hiring look necessary. */
    void batch(BuildingRecord b,String purpose,boolean ready) {
        staff(b,purpose,1,ready,false);
    }
    void staff(BuildingRecord b,String purpose,int count,boolean ready,boolean recurring) {
        if(!managed.contains(b))return;
        int target=ready ? Math.min(b.workerCapacity(),count) : 0;
        int previous=requested.getOrDefault(b,town.lockedWorkers(b.id()));
        for(int i=previous;i<target;i++)jobs.add(new Seat(purpose,b,true,recurring));
        requested.put(b,Math.max(previous,target));
    }
    private boolean augment(int idx,Map<CitizenRecord,Integer> used,Set<CitizenRecord> seen,boolean now) {
        Seat seat=jobs.get(idx);
        // Prefer the incumbent, then an unused eligible worker, then move
        // somebody only if their own seat can also be kept filled.
        for(int pass=0;pass<3;pass++)for(var worker:adults) {
            var assigned=used.get(worker);
            if((assigned!=null?2:seat.same(worker)?0:1)!=pass || !seat.accepts(worker,now) || !seen.add(worker))continue;
            if(assigned==null || augment(assigned,used,seen,now)) {
                used.put(worker,idx);return true;
            }
        }
        return false;
    }
    private Map<CitizenRecord,Integer> schedule(boolean now) {
        var used=new LinkedHashMap<CitizenRecord,Integer>();
        // A finite haul, construction order or repair can change today's
        // assignment but cannot consume a permanent seat in the hiring proof.
        for(int i=0;i<jobs.size();i++)if(now || jobs.get(i).recurring())
            augment(i,used,new HashSet<>(),now);
        return used;
    }
    /** Only surplus, genuinely reassignable adults can open a new service.
     * Test the existing assignments without disturbing work in progress. */
    boolean spare() {
        if(!observed())return false;
        var coverage=schedule(false);
        return coverage.size()==jobs.stream().filter(Seat::recurring).count()
                && adults.stream().anyMatch(c->!coverage.containsKey(c) && !c.hasManualAssignment()
                    && c.preferredWorksiteId()==null && !c.manualReleasePending() && !c.worksiteReleasePending());
    }
    boolean observed(){return allPresent && !adults.isEmpty();}
    private record Gap(Seat open, Map<CitizenRecord,Integer> covered){
        String key(){return open.name()+"/"+open.site();}
    }
    private Gap gap(){
        if(!observed())return null;
        var assignment=schedule(false);
        var done=new HashSet<>(assignment.values());
        for(int i=0;i<jobs.size();i++)if(!done.contains(i)){
            var slot=jobs.get(i);
            if(!slot.recurring() || !slot.productive() || !slot.station().allowsAutomaticTarget()
                    || CitizenProfession.forWorkplace(slot.station().type())==null)continue;
            return new Gap(slot,assignment);
        }
        return null;
    }
    String shortage(){
        var g=gap();
        return g==null?"":g.key();
    }

    /** A full matching of the incumbents and a separate reachable working
     * position for an incoming adult prove at least one extra productive job.
     * If that witness cannot be established we keep looking, never pay a fee. */
    String hiringBlocker(TownPlan plan,String expected){
        var g=gap();
        if(g==null || !g.key().equals(expected))return "等待岗位复核";
        var proof=new WorkPassage(plan.level,town,plan.stock);
        var incoming=proof.check(adults.getFirst(),g.open().station(),true);
        if(incoming!=SupplyPassage.Result.REACHED)return "待核实新居民工位和往返路线 · "+g.open().name();
        for(var e:g.covered().entrySet()){
            var role=jobs.get(e.getValue());
            if(e.getKey().hasManualAssignment() || e.getKey().preferredWorksiteId()!=null)continue;
            if(proof.check(e.getKey(),role.station(),false)!=SupplyPassage.Result.REACHED)
                return "先核实在岗居民的作业条件 · "+role.name();
        }
        return "";
    }

    void apply(SettlementSavedData data) {
        var work=schedule(true);
        var seats=new HashMap<BuildingRecord,Integer>();
        var plan=new HashMap<UUID,UUID>();
        for(var entry:work.entrySet()){
            var job=jobs.get(entry.getValue());
            if(job.station()!=null)seats.merge(job.station(),1,Integer::sum);
            plan.put(entry.getKey().id(),job.site());
        }
        // Work already accepted by a resident must finish at that site. A
        // target change elsewhere must not make refresh interrupt the batch.
        for (var c:adults) if(!c.hasManualAssignment() && c.workState()!=CitizenWorkState.IDLE)
            plan.put(c.id(),c.workBuildingId());
        // A relief worker can replace an unavailable incumbent while
        // the desired number of farmers remains exactly one.
        boolean changed=work.entrySet().stream().anyMatch(e->!e.getKey().hasManualAssignment()
                && e.getKey().preferredWorksiteId()==null && e.getKey().workState()==CitizenWorkState.IDLE
                && !jobs.get(e.getValue()).same(e.getKey()));
        for(var b:requested.keySet()){
            int count=Math.max(town.lockedWorkers(b.id()),seats.getOrDefault(b,0));
            boolean moving=town.citizens().stream().anyMatch(c->b.id().equals(c.workBuildingId())
                    && c.alive() && c.workState()!=CitizenWorkState.IDLE && !b.id().equals(plan.get(c.id())));
            long engaged=plan.values().stream().filter(b.id()::equals).count();
            if(!moving)changed|=b.planWorkers(Math.max(count,(int)engaged));
        }
        if(changed){
            ProfessionAssignmentService.refresh(data,town,plan);
            data.touch();
        }
    }
}
