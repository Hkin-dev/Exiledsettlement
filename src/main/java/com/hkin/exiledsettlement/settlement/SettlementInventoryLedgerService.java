package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.blueprint.SiteStock;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.citizen.CampSmelter;
import com.hkin.exiledsettlement.citizen.CitizenRecord;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.*;

/**
 * On-demand physical inventory, grouped by custodian. A movement changes
 * custody, not production. DailyWarehouseLedger records real warehouse
 * changes and TownLedger records source and use of economic goods. Old
 * sampled totals are retained as historical data only.
 */
public final class SettlementInventoryLedgerService {
    public enum Place {
        PUBLIC, RESERVED, OFFLINE, BAG, EQUIPMENT, HOME, WORKSHOP, MINE, ORDER, REFUND;
        public String key(){return "gui.exiledsettlement.town_hall."+name().toLowerCase(Locale.ROOT);}
    }

    private final Map<ResourceLocation,Map<Place,Integer>> items=new TreeMap<>(Comparator.comparing(ResourceLocation::toString));
    private final Set<Container> counted=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<SiteStock> committed=Collections.newSetFromMap(new IdentityHashMap<>());
    private SettlementInventoryLedgerService() {}

    /** Import delivered boxes in a scheduled server phase, independent of
     * whether a player or a planner happens to be looking at the ledger. */
    public static final int RECEPTION_INTERVAL = 20;
    public static void tickLevel(ServerLevel level) {
        for (var town : SettlementSavedData.get(level).settlements()) {
            WarehouseInventoryService.receiveDeliveries(level, town);
        }
    }

    private void add(Place place,Item item,int count){
        if(count<=0)return;
        var key=BuiltInRegistries.ITEM.getKey(item);
        items.computeIfAbsent(key,k->new EnumMap<>(Place.class))
                .merge(place,count,(a,b)->(int)Math.min(Integer.MAX_VALUE,(long)a+b));
    }
    private void add(Place place,ItemStack stack){
        if(!stack.isEmpty())add(place,stack.getItem(),stack.getCount());
    }
    private void record(Place location,Container box){
        if(!counted.add(box))return;
        if(box instanceof WarehouseStock bulk)bulk.summary().forEach((item,n)->add(location,item,n));
        else for(int i=0;i<box.getContainerSize();i++)add(location,box.getItem(i));
    }
    private void record(ServerLevel level,SiteStock bin){
        if(committed.add(bin) && !bin.empty())
            bin.goods(level).forEach((item,n)->add(Place.ORDER,item,n));
    }
    private void collect(ServerLevel level,SettlementRecord town){
        var publicBins=PublicStores.open(level,town);
        var holds=AutonomyBudget.allocate(town,null,publicBins);
        for(var bin:publicBins)if(counted.add(bin.box())){
            var held=holds.getOrDefault(bin.box(),Map.of());
            bin.units(false).forEach((item,n)->{
                int reserved=Math.min(n,held.getOrDefault(item,0));
                add(Place.PUBLIC,item,n-reserved);
                add(Place.RESERVED,item,reserved);
            });
        }

        for(var b:town.buildings()){
            if(!b.active())continue;
            Place place=b.type().isStorage()?Place.OFFLINE:b.type().isHouse()?Place.HOME
                    :b.type()==BuildingType.MINE?Place.MINE:Place.WORKSHOP;
            if(WarehouseStock.applies(b))record(place,b.warehouseStock().bind(level));
            for(var pair:WarehouseInventoryService.physicalContainers(level,b))
                record(place,pair.container());
            for(var batch:CampSmelter.batches(level,town,b))record(Place.WORKSHOP,batch);
        }
        for(var c:town.citizens())if(c.alive()){
            // Main hand, pit reserve and goods in transit are bag slots.
            for(var stack:c.inventory())add(Place.BAG,stack);
            add(Place.EQUIPMENT,c.thermal().garment);
            for(var slot:CitizenRecord.EQUIPMENT_SLOTS)add(Place.EQUIPMENT,c.equipmentItem(slot));
        }
        for(var order:town.blueprints()){
            record(level,order.materials());
            record(level,order.accessStock());
        }
        town.countRefunds(level,(item,n)->add(Place.REFUND,item,n));
    }

    public static Map<ResourceLocation,Map<Place,Integer>> census(ServerLevel level,SettlementRecord town){
        var view=new SettlementInventoryLedgerService();
        view.collect(level,town);
        view.items.replaceAll((item,row)->Map.copyOf(row));
        return Collections.unmodifiableMap(view.items);
    }
}
