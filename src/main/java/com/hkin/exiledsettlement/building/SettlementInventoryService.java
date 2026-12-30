package com.hkin.exiledsettlement.building;

import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.List;

public final class SettlementInventoryService {
    private SettlementInventoryService() {
    }

    public static List<BuildingRecord> warehouses(SettlementRecord settlement) {
        return settlement.buildings().stream()
                .filter(SettlementInventoryService::operationalStorage)
                .toList();
    }

    public static boolean operationalStorage(@Nullable BuildingRecord building) {
        return building != null && building.active() && building.operational() && building.type().isStorage();
    }

    public static boolean hasCreativeSupply(ServerLevel level, SettlementRecord settlement) {
        return PublicStores.creative(settlement,PublicStores.open(level,settlement));
    }

    public static int countCategory(ServerLevel level, SettlementRecord settlement, WarehouseCategory category) {
        int units=0;
        for(var bin:PublicStores.open(level,settlement)){
            if(bin.box() instanceof WarehouseStock) {
                for(var entry:bin.units(false).entrySet())
                    if(WarehouseCategory.classify(new ItemStack(entry.getKey()))==category)units+=entry.getValue();
            }else for(int i=0;i<bin.box().getContainerSize();i++){
                var stack=bin.box().getItem(i);
                if(!stack.isEmpty() && WarehouseCategory.classify(stack)==category)units+=stack.getCount();
            }
        }
        return units;
    }

    public static int countItem(ServerLevel level, SettlementRecord settlement, Item item) {
        int units=0;
        for(var bin:PublicStores.open(level,settlement))units+=bin.units(false).getOrDefault(item,0);
        return units;
    }

    public static boolean atToolLimit(ServerLevel level, SettlementRecord settlement) {
        return countCategory(level, settlement, WarehouseCategory.TOOLS) >= settlement.toolStockLimit();
    }

    @Nullable
    public static BuildingRecord nearestWarehouse(SettlementRecord settlement, BlockPos from) {
        return warehouses(settlement).stream()
                .min(Comparator.comparingDouble(building -> building.position().distSqr(from)))
                .orElse(null);
    }

    @Nullable
    public static BuildingRecord supplyWarehouse(
            ServerLevel level, SettlementRecord settlement, BlockPos from, Item requested
    ) {
        return warehouses(settlement).stream()
                .filter(b->PublicStores.eligible(level,settlement,b))
                .filter(warehouse -> WarehouseInventoryService.countItem(level, warehouse, requested) > 0
                        || WarehouseInventoryService.hasCreativeSupply(level, warehouse))
                .min(Comparator.comparingDouble(building -> building.position().distSqr(from)))
                .orElse(null);
    }

    public static ItemStack extractRequested(
            ServerLevel level, SettlementRecord settlement, BlockPos from, Item requested, int count
    ) {
        BuildingRecord warehouse = supplyWarehouse(level, settlement, from, requested);
        return warehouse == null ? ItemStack.EMPTY
                : WarehouseInventoryService.extractItemOrCreative(level, warehouse, requested, count);
    }
}
