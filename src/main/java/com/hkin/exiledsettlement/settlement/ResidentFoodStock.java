package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.building.BuildingRecord;
import com.hkin.exiledsettlement.building.WarehouseInventoryService;
import com.hkin.exiledsettlement.building.WarehouseStock;
import it.unimi.dsi.fastutil.objects.ObjectOpenCustomHashSet;
import java.util.ArrayList;
import com.hkin.exiledsettlement.building.PublicStores;
import com.hkin.exiledsettlement.citizen.CitizenRecord;
import com.hkin.exiledsettlement.citizen.FarmSowing;
import com.hkin.exiledsettlement.citizen.SettlementCitizenEntity;
import com.hkin.exiledsettlement.citizen.SupplyPassage;
import java.util.Comparator;
import java.util.HashSet;
import java.util.UUID;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackLinkedSet;

/** Edibility, nutrition and free stack space can differ between stacks of the same item. */
public final class ResidentFoodStock {
    private record Foods(long revision, List<ItemStack> samples, Set<Item> items, int units) {}
    private static final Map<WarehouseStock,Foods> CACHE = new WeakHashMap<>();
    private ResidentFoodStock() {}

    public static boolean has(ServerLevel level, BuildingRecord source, Item item) {
        return foods(level,source).items().contains(item);
    }

    /** A trip remembers a destination, never permission to take the food.
     * Recheck the real stock and safety at every visit. Prefer the household
     * supply only if it can actually be reached when there is another source. */
    private record Trip(UUID destination,long expires) {}
    private static final Map<CitizenRecord,Trip> TRIPS=new WeakHashMap<>();
    static UUID destination(ServerLevel level,CitizenRecord diner){
        var trip=TRIPS.get(diner);
        return trip!=null && level.getGameTime()<trip.expires()?trip.destination():null;
    }
    /** Keep the next public seed in one outlet only. Other food at the
     * same counter remains available. Life takes priority in an emergency. */
    static List<ItemStack> meals(ServerLevel level,SettlementRecord town,CitizenRecord c,BuildingRecord b){
        var result=samples(level,b);
        if(!town.autonomous() || c.nutrition()<=20 || b.type().isHouse() || result.isEmpty())return result;
        return result.stream().filter(stack->{
            var seed=stack.getItem();
            if(!FarmSowing.awaitingSeed(town,seed))return true;
            for(var outlet:town.buildings()){
                if(outlet==b)break;
                if(PublicStores.eligible(level,town,outlet) && has(level,outlet,seed))return true;
            }
            int seen=0;
            for(var bin:WarehouseInventoryService.loadedContainers(level,b)){
                var box=bin.container();
                for(int i=0;i<box.getContainerSize();i++){
                    var lot=box.getItem(i);
                    if(lot.is(seed) && CommunityLifeService.food(lot) && (seen+=lot.getCount())>1)return true;
                }
            }
            return false;
        }).toList();
    }
    static void finished(CitizenRecord citizen){TRIPS.remove(citizen);}
    static BuildingRecord source(ServerLevel level, SettlementRecord town, CitizenRecord c,
                                 SettlementCitizenEntity body, boolean carry) {
        var options=new ArrayList<BuildingRecord>();
        var home=town.building(c.homeBuildingId());
        for(var b:town.buildings()){
            if(b==home && b.type().isHouse()) {
                if(!b.active() || !b.operational() || b.demolitionQueued() || !level.hasChunkAt(b.position())
                        || town.community().danger(b.position()))continue;
            }else if(!PublicStores.eligible(level,town,b))continue;
            var goods=carry?samples(level,b):meals(level,town,c,b);
            if(goods.isEmpty() || carry && goods.stream().noneMatch(stack->c.inventoryCapacityFor(stack)>0))continue;
            options.add(b);
        }
        if(!carry)FirstMeals.priority(level,town,c,options);
        if(options.isEmpty()){finished(c);return null;}
        if(options.size()==1){finished(c);return options.getFirst();}
        long now=level.getGameTime();
        var trip=TRIPS.get(c);
        if(trip!=null && now<trip.expires())
            for(var b:options)if(trip.destination().equals(b.id()))return b;
        var feet=body.navigationFeetPosition();
        options.sort(Comparator.comparingDouble(b->b==home?-1:b.position().distSqr(feet)));
        var walk=new SupplyPassage(level,town,1920);
        BuildingRecord fallback=null;
        for(var b:options) {
            var result=walk.reachable(body,feet,b);
            if(result==SupplyPassage.Result.REACHED){
                TRIPS.put(c,new Trip(b.id(),now+100));
                return b;
            }
            if(fallback==null && result==SupplyPassage.Result.UNKNOWN)fallback=b;
        }
        // No proven dry path. Keep ordinary navigation and the emergency
        // surface route available for a wet, deep or newly obstructed path.
        if(fallback==null)fallback=options.getFirst();
        TRIPS.put(c,new Trip(fallback.id(),now+60));
        return fallback;
    }
    static int units(ServerLevel level,BuildingRecord source) {
        return foods(level,source).units();
    }
    static List<ItemStack> samples(ServerLevel level, BuildingRecord source) {
        return foods(level,source).samples();
    }

    private static Foods foods(ServerLevel level, BuildingRecord source) {
        var containers = WarehouseInventoryService.loadedContainers(level,source);
        WarehouseStock stock = containers.size() == 1 && containers.getFirst().container() instanceof WarehouseStock s ? s : null;
        if (stock != null) {
            var cached = CACHE.get(stock);
            if (cached != null && cached.revision() == stock.revision()) return cached;
        }
        var unique = new ObjectOpenCustomHashSet<ItemStack>(ItemStackLinkedSet.TYPE_AND_TAG);
        var samples = new ArrayList<ItemStack>();
        var items = new HashSet<Item>();
        int units=0;
        for (var entry : containers) {
            var container = entry.container();
            for (int slot = 0; slot < container.getContainerSize(); slot++) {
                var stack = container.getItem(slot);
                if (!CommunityLifeService.food(stack))continue;
                units+=stack.getCount();
                if (unique.add(stack)) {
                    samples.add(stack.copyWithCount(1));
                    items.add(stack.getItem());
                }
            }
        }
        var result = new Foods(stock == null ? -1 : stock.revision(),List.copyOf(samples),Set.copyOf(items),units);
        if (stock != null) CACHE.put(stock,result);
        return result;
    }
}
