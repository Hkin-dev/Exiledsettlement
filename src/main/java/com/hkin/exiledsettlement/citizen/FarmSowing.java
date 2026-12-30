package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.BlockPos;
import com.hkin.exiledsettlement.blueprint.IrrigationConstructionService;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.AttachedStemBlock;

import java.util.*;

/** A seed obligation belongs to a growing cell, not to every farmer. The
 * unplanted cells and one small shared margin are split across real carriers.
 * A resident's own ration is never promised to a second mouth. */
public final class FarmSowing {
    private FarmSowing() {}
    public record Plot(int planted,int cells,int mature,boolean loaded) {}
    public record Budget(Map<Item,Integer> publicNeed, Map<UUID,Map<Item,Integer>> onHand,
                         Map<UUID,Map<Item,Integer>> stillNeeded, int planted,int cells,int mature,boolean known,Map<UUID,Plot> plots,
                         Map<UUID,Map<Item,Integer>> openings,Set<Item> requests, BlockPos dryPoint) {
        public int keep(CitizenRecord farmer,Item seed) {
            return onHand.getOrDefault(farmer.id(),Map.of()).getOrDefault(seed,0);
        }
        public int fetch(BuildingRecord field,Item seed) {
            return Math.clamp(stillNeeded.getOrDefault(field.id(),Map.of()).getOrDefault(seed,0),1,16);
        }
    }
    private static final Map<SettlementRecord,Budget> assignments=new WeakHashMap<>();

    /** Only loaded, plantable soil creates a live seed claim. The
     * additional reserve used by the growth forecast is not a claim. */
    public static boolean awaitingSeed(SettlementRecord town,Item seed){
        var plan=assignments.get(town);
        return town.autonomous() && plan!=null && plan.requests.contains(seed);
    }
    public static boolean planting(SettlementRecord town,CitizenRecord c,Item item){
        var plan=assignments.get(town);
        if(plan==null || !town.autonomous() || c.workBuildingId()==null
                || c.profession()!=CitizenProfession.FARMER && c.profession()!=CitizenProfession.MELON_FARMER)return false;
        int open=plan.openings.getOrDefault(c.workBuildingId(),Map.of()).getOrDefault(item,0);
        return open>0 && c.availableItemCount(item)<=open;
    }
    public static Set<UUID> readyFields(SettlementRecord town) {
        var plan=assignments.get(town);
        if(plan==null || plan.mature()==0)return Set.of();
        var result=new LinkedHashSet<UUID>();
        // A unique available worker may need to leave a nonessential
        // job before the plan can fill this very seat.
        for(var entry:plan.plots().entrySet()){
            var plot=entry.getValue();
            var farm=town.building(entry.getKey());
            if(plot.loaded() && plot.mature()>0 && farm!=null && farm.active() && farm.operational()
                    && farm.type()==BuildingType.FARM_FIELD && !farm.demolitionQueued()
                    && (farm.workerTarget()>0 || farm.allowsAutomaticTarget())
                    && !town.community().danger(farm.position()))result.add(farm.id());
        }
        return result;
    }
    public static int reserve(SettlementRecord town,Item item) {
        var plan=assignments.get(town);
        return plan==null?0:plan.publicNeed.getOrDefault(item,0);
    }
    public static int keep(SettlementRecord town,CitizenRecord farmer,Item seed) {
        var plan=assignments.get(town);
        if(plan==null)return 1;
        int keep=plan.keep(farmer,seed);
        if(keep==0 || farmer.workBuildingId()==null || !awaitingSeed(town,seed))return keep;
        // A buffer on a fully planted field is the next field's seed.
        return Math.min(keep,plan.openings.getOrDefault(farmer.workBuildingId(),Map.of()).getOrDefault(seed,0));
    }
    public static Budget assess(ServerLevel level,SettlementRecord town) {
        var retained=new HashMap<UUID,Map<Item,Integer>>();
        var held=new IdentityHashMap<Item,Integer>();
        var missing=new HashMap<UUID,Map<Item,Integer>>();
        var openings=new HashMap<UUID,Map<Item,Integer>>();
        var requests=new HashSet<Item>();
        int planted=0,cells=0,mature=0;
        var plots=new HashMap<UUID,Plot>();
        boolean known=true;
        BlockPos dryPoint=null;
        for (var farm:town.buildings()) {
            if(!farm.active() || farm.demolitionQueued()
                    || farm.type()!=BuildingType.FARM_FIELD && farm.type()!=BuildingType.MELON_FIELD) continue;
            var irrigation = IrrigationConstructionService.inspect(level,farm);
            if (!irrigation.observed()) known=false;
            if (dryPoint==null && !irrigation.dry().isEmpty()) dryPoint=irrigation.dry().getFirst();
            if (!farm.operational()) {
                if (dryPoint==null && farm.status()==BuildingStatus.MISSING_WATER) dryPoint=farm.position();
                continue;
            }
            int start=planted,capacity=cells,ripe=mature;
            boolean loaded=true;
            var free=new IdentityHashMap<Item,Integer>();
            var areas=new IdentityHashMap<Item,Integer>();
            var beds=new IdentityHashMap<Item,Integer>();
            for(var ground:CitizenWorkService.farmGroundPositions(farm)) {
                var seed=BuildingProductionService.plantingSeed(farm,ground);
                cells++;
                areas.merge(seed,1,Integer::sum);
                if(!level.hasChunkAt(ground)) {known=false;loaded=false;free.merge(seed,1,Integer::sum);continue;}
                var state=level.getBlockState(ground.above());
                if(state.getBlock() instanceof CropBlock crop) {
                    planted++;
                    if(crop.isMaxAge(state)) mature++;
                } else if(state.getBlock() instanceof StemBlock || state.getBlock() instanceof AttachedStemBlock) {
                    planted++;
                } else if(level.getBlockState(ground).is(Blocks.FARMLAND)
                        || CitizenWorkService.repairableFarmGround(level.getBlockState(ground))) {
                    free.merge(seed,1,Integer::sum);
                    if(state.isAir() || state.is(Blocks.SNOW) || state.is(Blocks.SHORT_GRASS))
                        beds.merge(seed,1,Integer::sum);
                } else known=false;
            }
            plots.put(farm.id(),new Plot(planted-start,cells-capacity,mature-ripe,loaded));
            boolean eligible=loaded && !town.community().danger(farm.position())
                    && (farm.workerTarget()>0 || farm.allowsAutomaticTarget());
            if(eligible)openings.put(farm.id(),Map.copyOf(beds));
            areas.forEach((seed,n)->free.merge(seed,Math.clamp(Math.ceilDiv(n,16),1,4),Integer::sum));
            for(var worker:town.citizens()) {
                if(!worker.alive() || !farm.id().equals(worker.workBuildingId())
                        || worker.profession()!=CitizenProfession.FARMER && worker.profession()!=CitizenProfession.MELON_FARMER
                        || CitizenProjectionService.findTickingProjection(level,worker)==null) continue;
                var keep=new IdentityHashMap<Item,Integer>();
                for(var e:free.entrySet()){
                    var item=e.getKey();
                    int stock=worker.availableItemCount(item);
                    if (stock>0) {
                        int n=Math.min(stock,e.getValue());
                        keep.put(item,n);
                    beds.computeIfPresent(item,(ignored,left)->left>n?left-n:null);
                        e.setValue(e.getValue()-n);
                    }
                }
                retained.put(worker.id(),keep);
            }
            if(eligible)requests.addAll(beds.keySet());
            missing.put(farm.id(),free);
            free.forEach((seed,n)->held.merge(seed,n,Integer::sum));
        }
        var result=new Budget(Map.copyOf(held),retained,missing,planted,cells,mature,known,Map.copyOf(plots),Map.copyOf(openings),Set.copyOf(requests),dryPoint);
        assignments.put(town,result);
        return result;
    }
}
