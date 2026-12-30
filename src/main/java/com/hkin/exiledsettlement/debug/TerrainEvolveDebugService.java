package com.hkin.exiledsettlement.debug;

import com.hkin.exiledsettlement.blueprint.BlueprintRecord;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.terrain.InstantTerrainService;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import java.util.*;

/** Runtime-only construction queue, isolated from general construction_force. */
public final class TerrainEvolveDebugService {
    private record Key(ResourceKey<Level> dimension, UUID settlement) {}
    private static final class State { int multiplier, cursor, idle; long steps; final Map<UUID,String> blocked=new LinkedHashMap<>(); }
    private static final Map<MinecraftServer,Map<Key,State>> VALUES=new WeakHashMap<>();
    private TerrainEvolveDebugService() {}
    private static synchronized State state(ServerLevel level,SettlementRecord s) {
        return VALUES.getOrDefault(level.getServer(),Map.of()).get(new Key(level.dimension(),s.id()));
    }
    public static int multiplier(ServerLevel level,SettlementRecord s) { var value=state(level,s);return value==null?0:value.multiplier; }
    public static long steps(ServerLevel level,SettlementRecord s) { var value=state(level,s);return value==null?0:value.steps; }
    private static synchronized State ensureState(ServerLevel level,SettlementRecord s) {
        return VALUES.computeIfAbsent(level.getServer(),ignored->new HashMap<>())
                .computeIfAbsent(new Key(level.dimension(),s.id()),ignored->new State());
    }
    public static net.minecraft.network.chat.Component instantStatus(ServerLevel level,SettlementRecord s) {
        var value=state(level,s);
        var reasons=new LinkedHashSet<String>();if(value!=null)reasons.addAll(value.blocked.values());
        int remaining=s.blueprints().size()+s.roadRepairPositions().size();
        for(var b:s.buildings())if(b.active()){
            if(b.demolitionQueued() || !b.repairPositions().isEmpty())remaining++;
            if(com.hkin.exiledsettlement.building.MineExpansionService.enabled(b)
                    && com.hkin.exiledsettlement.building.MineExpansionService.next(b)!=null){
                remaining++;if(!b.mineExpansion().reason.isEmpty())reasons.add(b.mineExpansion().reason);
            }
        }
        for(var route:s.autoRoads().routes.values())if(!route.suppressed
                && (route.completed.cardinality()<route.cells.size() || !route.repairs.isEmpty()))remaining++;
        return net.minecraft.network.chat.Component.translatable("message.exiledsettlement.debug.terrain_evolve.construction",
                steps(level,s),remaining,String.join("; ",reasons));
    }
    public static synchronized void set(ServerLevel level,SettlementRecord s,int multiplier) {
        if(multiplier<0 || multiplier>8)throw new IllegalArgumentException("Terrain evolution multiplier must be 0..8");
        var values=VALUES.computeIfAbsent(level.getServer(),ignored->new HashMap<>());var key=new Key(level.dimension(),s.id());
        if(multiplier==0)values.remove(key);else values.computeIfAbsent(key,ignored->new State()).multiplier=multiplier;
        if(values.isEmpty())VALUES.remove(level.getServer());
    }
    public static boolean handles(ServerLevel level,SettlementRecord s,BlueprintRecord site) {
        return site!=null && (multiplier(level,s)>0 || InstantTerrainService.enabled(level,s));
    }
    public static boolean authorizes(ServerLevel level,SettlementRecord s,BlueprintRecord site) {
        // Each engineering service retains its own pause, phase and safety guards.
        return running(level,s) && handles(level,s,site);
    }
    public static boolean terrainRunning(ServerLevel level,SettlementRecord s) {
        return running(level,s) && s.terrain().enabled && !s.terrain().publicPaused;
    }
    public static boolean running(ServerLevel level,SettlementRecord s) {
        return (multiplier(level,s)>0 || InstantTerrainService.enabled(level,s)) && s.active()
                && !s.community().evacuation && level.hasChunkAt(s.corePosition());
    }
    /** Round-robin bounded real-order execution; blocked columns never hide all later columns. */
    public static void tick(ServerLevel level,SettlementRecord s,long deadline) {
        if(!running(level,s))return;
        if(InstantTerrainService.enabled(level,s)){advanceBatch(level,s,deadline);return;}
        var state=state(level,s);
        var jobs=jobs(level,s,state);
        if(jobs.isEmpty())return;
        int idle=0;
        for(int n=0;n<32*state.multiplier && (n==0 || System.nanoTime()<deadline);n++) {
            var job=jobs.get(Math.floorMod(state.cursor++,jobs.size()));
            if(job.getAsBoolean()){state.steps++;idle=0;}else if(++idle>=jobs.size())break;
        }
    }
    /** Finish finite, submitted work, including children published during foundation survey.
     * A full pass with no progress ends the drain; blocked work stays available for the next tick. */
    public static boolean advanceBatch(ServerLevel level,SettlementRecord s,long deadline) {
        if(!running(level,s))return true;
        var state=ensureState(level,s);
        state.blocked.keySet().removeIf(id->s.blueprint(id)==null);
        var initialSites=Set.copyOf(s.blueprints());
        var jobs=jobs(level,s,state);
        if(jobs.isEmpty())return true;
        for(int n=0;n<256 && System.nanoTime()<deadline;n++){
            var job=jobs.get(Math.floorMod(state.cursor++,jobs.size()));
            if(job.getAsBoolean()){state.steps++;state.idle=0;}
            else if(++state.idle>=jobs.size()){
                state.idle=0;
                return s.terrain().surveys.isEmpty() && initialSites.containsAll(s.blueprints());
            }
        }
        return false;
    }
    private static List<java.util.function.BooleanSupplier> jobs(ServerLevel level,SettlementRecord s,State state) {
        var jobs=new ArrayList<java.util.function.BooleanSupplier>();
        for(var site:List.copyOf(s.blueprints()))jobs.add(()->{
            if(s.blueprint(site.id())!=site)return false;
            if(site.cancellationQueued())return ConstructionForceWork.cleanup(level,s,site);
            var result=com.hkin.exiledsettlement.blueprint.BlueprintService.debugAdvanceOne(level,
                    com.hkin.exiledsettlement.settlement.SettlementSavedData.get(level),s,site);
            if(!result.advanced() && !result.completed())state.blocked.put(site.id(),site.type()+" @ "+site.anchor().toShortString()+": "+result.reason());
            else state.blocked.remove(site.id());
            return result.advanced() || result.completed();
        });
        jobs.addAll(ConstructionForceWork.otherJobs(level,s));
        return jobs;
    }
}
