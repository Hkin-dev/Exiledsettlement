package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.building.PublicStores;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * A quarry moving on a ledge above a cave can be close on the map and
 * unreachable on foot. A food source needs a route to storage. An actual
 * pursuit also needs a route for this hunter, from where they stand now.
 */
final class HuntingGround {
    private record Observation(BlockPos at, long expires, boolean open) {
        boolean current(BlockPos target,long now){return now<expires && at.equals(target);}
    }
    private static final class Survey {
        long sampled=Long.MIN_VALUE;
        final Map<BlockPos,Observation> sites=new HashMap<>();
    }
    private static final Map<SettlementRecord,Survey> SURVEYS=new WeakHashMap<>();
    private static final Map<CitizenRecord,Observation> TRIPS=new WeakHashMap<>();

    private static boolean legal(ServerLevel level,SettlementRecord town,BlockPos at){
        return town.contains(at) && level.isPositionEntityTicking(at) && !town.community().danger(at)
                && level.getFluidState(at).isEmpty() && level.getFluidState(at.below()).isEmpty();
    }

    /** Sample one new location per town per tick. An entry may rank a
     * site, but is never sufficient to dispatch a hunter. */
    static boolean offers(ServerLevel level,SettlementRecord town,SettlementCitizenEntity body,BlockPos at){
        if(body==null || !legal(level,town,at))return false;
        long now=level.getGameTime();
        var survey=SURVEYS.computeIfAbsent(town,k->new Survey());
        var known=survey.sites.get(at);
        if(known!=null && known.current(at,now))return known.open;
        if(survey.sampled==now || !NavigationSearchBudget.acquire(level))return false;
        survey.sampled=now;
        survey.sites.values().removeIf(e->now>=e.expires);
        boolean open=NavigationSearchBudget.search(level,()->{
            var links=new SupplyPassage(level,town,1280);
            for(var b:town.buildings())if(PublicStores.eligible(level,town,b)
                    && links.reachable(body,at,b)==SupplyPassage.Result.REACHED)return true;
            return false;
        });
        survey.sites.put(at.immutable(),new Observation(at.immutable(),now+(open?100:200),open));
        return open;
    }

    /** Do not follow a changed target on a previous location's evidence.
     * Recheck even stationary targets after a short interval. */
    static boolean pursuit(ServerLevel level,SettlementRecord town,CitizenRecord c,
                            SettlementCitizenEntity actor,BlockPos target){
        if(!town.autonomous())return true;
        if(actor==null || !legal(level,town,target))return false;
        long now=level.getGameTime();
        var known=TRIPS.get(c);
        if(known!=null && known.current(target,now))return known.open;
        if(!offers(level,town,actor,target) || !NavigationSearchBudget.acquire(actor))return false;
        boolean safe=NavigationSearchBudget.search(level,()->{
            var paths=new SupplyPassage(level,town,2560);
            if(paths.search(actor,actor.navigationFeetPosition(),List.of(target))!=SupplyPassage.Result.REACHED)
                return false;
            for(var store:town.buildings())if(PublicStores.eligible(level,town,store)
                    && paths.evacuation(actor,target,store)==SupplyPassage.Result.REACHED)return true;
            return false;
        });
        TRIPS.put(c,new Observation(target.immutable(),now+40,safe));
        return safe;
    }

    private HuntingGround(){}
}
