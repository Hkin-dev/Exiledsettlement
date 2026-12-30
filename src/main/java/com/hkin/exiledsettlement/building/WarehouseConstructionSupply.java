package com.hkin.exiledsettlement.building;

import com.hkin.exiledsettlement.citizen.*;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.*;
import java.util.*;

/** Construction-only supply facade: ordinary stock counts remain real, not hypothetical. */
public final class WarehouseConstructionSupply {
    private record Key(UUID building,Item item,int count,long revision,Object recipes,int fuel,int food,Map<Item,Integer> budget) { }
    private record Answer(long tick,boolean available) { }
    private static final Map<ServerLevel,LinkedHashMap<Key,Answer>> CACHE=new WeakHashMap<>();
    public static void invalidate(){CACHE.clear();}
    private static List<ItemStack> snapshot(WarehouseStock stock) {
        List<ItemStack> result=new ArrayList<>();
        for(int i=0;i<stock.getContainerSize();i++)if(!stock.getItem(i).isEmpty())result.add(stock.getItem(i).copy());
        return result;
    }
    private static Map<Item,Integer> budget(ServerLevel level,SettlementRecord settlement,WarehouseStock stock) {
        if(settlement==null || stock==null)return Map.of();
        return AutonomyBudget.allocate(settlement,null,PublicStores.open(level,settlement)).getOrDefault(stock,Map.of());
    }
    private static int plainCount(WarehouseStock stock,Item item) {
        int count=0;
        for(int i=0;i<stock.getContainerSize();i++) {
            var stack=stock.getItem(i);
            if (stack.is(item) && WarehouseCrafting.plain(stack)) count+=stack.getCount();
        }
        return count;
    }
    public static boolean available(ServerLevel level,SettlementRecord settlement,Item item,int amount) {
        return SettlementInventoryService.warehouses(settlement).stream().anyMatch(b->available(level,settlement,b,item,amount));
    }
    public static boolean available(ServerLevel level,SettlementRecord settlement,BuildingRecord building,Item item,int amount) {
        if(item==null || amount<=0)return true;
        if(!PublicStores.eligible(level,settlement,building))return false;
        if(WarehouseInventoryService.hasCreativeSupply(level,building))return true;
        int ready=WarehouseInventoryService.countItem(level,building,item);
        var held=budget(level,settlement,building.warehouseStock());
        ready-=held.getOrDefault(item,0);
        if(ready>=amount)return true;
        if(!building.active() || !building.operational() || !building.type().isStorage() || !WarehouseStock.applies(building))return false;
        var stock=WarehouseInventoryService.stock(level,building);var generation=WarehouseCrafting.generation(level);
        var key=new Key(building.id(),item,amount,stock.revision(),generation,settlement.community().fuelReserve,settlement.community().foodReserve,held);
        var cache=CACHE.computeIfAbsent(level,k->new LinkedHashMap<>());var old=cache.get(key);
        if(old!=null && level.getGameTime()-old.tick()<20 && level.getGameTime()>=old.tick())return old.available();
        boolean available=WarehouseCrafting.plan(level,snapshot(stock),item,amount,held)!=null;
        if(cache.size()>=256)cache.remove(cache.keySet().iterator().next());
        cache.put(key,new Answer(level.getGameTime(),available));return available;
    }
    public static BuildingRecord warehouse(ServerLevel level,SettlementRecord settlement,BlockPos from,Item item) {
        // Existing goods anywhere in the settlement take precedence over manufacturing more.
        var ready=SettlementInventoryService.supplyWarehouse(level,settlement,from,item);
        if(ready!=null && PublicStores.eligible(level,settlement,ready) && WarehouseInventoryService.countItem(level,ready,item)>budget(level,settlement,ready.warehouseStock()).getOrDefault(item,0))return ready;
        return SettlementInventoryService.warehouses(settlement).stream()
                .sorted(Comparator.comparingDouble(b->b.position().distSqr(from)))
                .filter(b->available(level,settlement,b,item,1)).findFirst().orElse(null);
    }
    public static ItemStack extract(ServerLevel level,BuildingRecord building,LivingEntity entity,Item item,int requested) {
        if(building==null || requested<=0 || !WarehouseInventoryService.canInteract(level,building,entity))return ItemStack.EMPTY;
        var settlement=SettlementSavedData.get(level).settlements().stream()
                .filter(s->s.building(building.id())==building).findFirst().orElse(null);
        if(settlement!=null && !PublicStores.eligible(level,settlement,building))return ItemStack.EMPTY;
        var stock=WarehouseStock.applies(building) ? WarehouseInventoryService.stock(level,building) : null;
        var held=budget(level,settlement,stock);
        int floor=held.getOrDefault(item,0);
        ItemStack ready;
        if (floor>0 && !WarehouseInventoryService.hasCreativeSupply(level,building)) {
            int allowed=Math.max(0,plainCount(stock,item)-floor);
            ready=WarehouseInventoryService.extractItemForResident(level,building,entity,item,requested,
                    stack->WarehouseCrafting.plain(stack) ? allowed : requested);
        } else ready=WarehouseInventoryService.extractItemOrCreativeForResident(level,building,entity,item,requested);
        if(!ready.isEmpty())return ready;
        if(stock==null || !building.active() || !building.operational() || !building.type().isStorage())return ItemStack.EMPTY;
        long revision=stock.revision();
        var source=snapshot(stock);var reserves=held;
        int count=Math.min(Math.min(64,new ItemStack(item).getMaxStackSize()),requested);
        // A short supply batch is useful: lack of 64 units must not block one craftable item.
        WarehouseCrafting.Plan plan=null;
        while (count > 0) {
            plan = WarehouseCrafting.plan(level, source, item, count, reserves);
            if (plan != null) break;
            count = count == 1 ? 0 : Math.max(1, count / 2);
        }
        if(plan==null || !stock.commitCraft(revision,plan.remaining()))return ItemStack.EMPTY;
        if(settlement!=null)CommunityStock.invalidate(level,settlement);
        return plan.output();
    }
    /** Simulate one shared stock budget across all materials without committing any inventory changes. */
    public static Map<Item,Integer> shortages(ServerLevel level,SettlementRecord settlement,Map<Item,Integer> needed) {
        return ConstructionOrder.withdraw(level,settlement,needed,null);
    }
    private WarehouseConstructionSupply() { }
}
