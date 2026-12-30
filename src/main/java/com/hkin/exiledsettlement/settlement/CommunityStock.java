package com.hkin.exiledsettlement.settlement;
import com.hkin.exiledsettlement.building.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import java.util.*;
/** Reuse only a view backed by the same public bins and immutable stock
 * summaries. No time-based stale data, including two transfers in a tick. */
public final class CommunityStock {
    private record Snapshot(Map<UUID, Map<Item,Integer>> buildings) {
        boolean current(List<PublicStores.Bin> bins){
            if(bins.size()!=buildings.size())return false;
            for(var b:bins)if(!(b.box() instanceof WarehouseStock store)
                    || buildings.get(b.building().id())!=store.summary())return false;
            return true;
        }
    }
    private static final Map<ServerLevel, Map<UUID,Snapshot>> CACHE = new WeakHashMap<>();
    private CommunityStock() { }
    public static Map<Item,Integer> items(ServerLevel level, SettlementRecord settlement, BuildingRecord building) {
        if(building.type().isHouse())return WarehouseInventoryService.summarize(level,building);
        return snapshot(level, settlement).getOrDefault(building.id(), Map.of());
    }
    public static int count(ServerLevel level, SettlementRecord settlement, Item item) {
        if(settlement.creativeCoreInstalled())return 1_000_000;
        return snapshot(level, settlement).values().stream().mapToInt(m -> m.getOrDefault(item, 0)).sum();
    }
    /** Food here answers a decision about surplus. Stored goods alone
     * cannot tell whether the village still needs them for planting. */
    public static int food(ServerLevel level, SettlementRecord settlement) {
        return FoodSupply.read(level,settlement).units();
    }
    public static void invalidate(ServerLevel level, SettlementRecord settlement) {
        var entries = CACHE.get(level); if (entries != null) entries.remove(settlement.id());
    }
    private static Map<UUID, Map<Item,Integer>> snapshot(ServerLevel level, SettlementRecord settlement) {
        var entries = CACHE.computeIfAbsent(level, ignored -> new HashMap<>());
        var old=entries.get(settlement.id());
        var bins=PublicStores.open(level,settlement);
        if(old!=null && old.current(bins))return old.buildings;
        Map<UUID, Map<Item,Integer>> stock=new LinkedHashMap<>();
        for(var bin:bins)stock.merge(bin.building().id(),bin.units(false),(a,b)->{
            var both=new LinkedHashMap<>(a);
            b.forEach((item,n)->both.merge(item,n,Integer::sum));
            return Map.copyOf(both);
        });
        var result=new Snapshot(Map.copyOf(stock));
        entries.put(settlement.id(),result);
        return result.buildings;
    }
}
