package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.BlueprintRecord;
import com.hkin.exiledsettlement.building.PublicStores;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.terrain.PublicWorkAreas;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import java.util.*;

/** An optional public cut must leave a usable way to deliver its drops.
 * A surface height alone proves neither a standing place nor a way back. */
public final class PublicWorkPassage {
    private PublicWorkPassage() {}
    private record Face(UUID project, BlockPos block) {}
    private record Visit(Face task, BlockPos station, long until) {}
    private static final Map<SettlementRecord, Map<Face,Long>> WAIT = new WeakHashMap<>();
    private static final Map<SettlementCitizenEntity,Visit> VISITS = new WeakHashMap<>();
    private static final Map<SettlementCitizenEntity,Visit> REJECTED_STANDS = new WeakHashMap<>();

    static boolean excavation(SettlementRecord town,BlueprintRecord site,BlockPos at) {
        var p=site.terrainProject();
        if(at==null || !PublicWorkAreas.unattended(town,site))return false;
        for(int i:p.indices(at))if(i>=p.cursor && !p.finished.get(i) && !p.abandoned.get(i))
            return !p.steps.get(i).fill();
        return false;
    }

    public static boolean pending(ServerLevel level,SettlementRecord town,BlueprintRecord site,BlockPos at) {
        var tasks=WAIT.get(town);
        return tasks==null || tasks.getOrDefault(new Face(site.id(),at),0L)<=level.getGameTime();
    }

    static BlockPos station(ServerLevel level,SettlementRecord town,SettlementCitizenEntity actor,
                            BlueprintRecord site,BlockPos cut,List<BlockPos> candidates) {
        long now=level.getGameTime();
        var face=new Face(site.id(),cut.immutable());
        var visit=VISITS.get(actor);
        if(visit!=null && face.equals(visit.task()) && now<visit.until()
                && candidates.contains(visit.station()))return visit.station();
        var result=connected(level,town,actor,cut,candidates);
        if(result!=null){
            VISITS.put(actor,new Visit(face,result,now+80));
            return result;
        }
        // Defer this face only after the complete set of stations has failed.
        var tasks=WAIT.computeIfAbsent(town,k->new HashMap<>());
        tasks.values().removeIf(until->until<=now);
        tasks.put(face,now+200);
        VISITS.remove(actor);
        return null;
    }

    /** A failed preference is not a failed route. Other stations may still work. */
    static boolean preferHere(ServerLevel level,SettlementRecord town,SettlementCitizenEntity actor,
                              BlueprintRecord site,BlockPos cut,BlockPos feet) {
        var face=new Face(site.id(),cut.immutable());
        long now=level.getGameTime();
        var visit=VISITS.get(actor);
        if(visit!=null && face.equals(visit.task()) && feet.equals(visit.station()) && now<visit.until())return true;
        var rejected=REJECTED_STANDS.get(actor);
        if(rejected!=null && face.equals(rejected.task()) && feet.equals(rejected.station()) && now<rejected.until())return false;
        if(connected(level,town,actor,cut,List.of(feet))==null){
            // Only suppress repeat probes at these exact feet for one second.
            REJECTED_STANDS.put(actor,new Visit(face,feet.immutable(),now+20));
            return false;
        }
        VISITS.put(actor,new Visit(face,feet.immutable(),now+80));
        return true;
    }

    private static BlockPos connected(ServerLevel level,SettlementRecord town,SettlementCitizenEntity actor,
                                      BlockPos cut,List<BlockPos> candidates) {
        var passage=new SupplyPassage(level,town,2048);
        var stores=town.buildings().stream().filter(b->PublicStores.eligible(level,town,b))
                .sorted(Comparator.comparingDouble(b->b.position().distSqr(cut))).toList();
        for(var store:stores) {
            var result=passage.roundTrip(actor,store,candidates,cut);
            if(result!=null)return result;
        }
        return null;
    }
}
