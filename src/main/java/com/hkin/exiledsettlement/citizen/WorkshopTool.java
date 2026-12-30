package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.building.SettlementInventoryService;
import com.hkin.exiledsettlement.building.WarehouseInventoryService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import org.jetbrains.annotations.Nullable;

/** One product chosen when an autonomous smith accepts a job. World time,
 * changing stock and a restart cannot switch a batch halfway through. */
enum WorkshopTool {
    SHOVEL(2, Items.WOODEN_SHOVEL), PICKAXE(1, Items.WOODEN_PICKAXE), AXE(0, Items.WOODEN_AXE),
    HOE(3, Items.WOODEN_HOE), SWORD(4, Items.WOODEN_SWORD);

    final int recipe;
    final Item example;

    WorkshopTool(int recipe, Item example) {
        this.recipe = recipe;
        this.example = example;
    }

    boolean usedBy(CitizenRecord c) {
        return switch (c.profession()) {
            case WORKER -> this == SHOVEL || this == PICKAXE || this == AXE;
            case LUMBERJACK, SAWYER -> this == AXE;
            case MINER, TOOLSMITH -> this == PICKAXE;
            case FARMER, MELON_FARMER -> this == HOE;
            case HUNTER -> this == SWORD;
            default -> false;
        };
    }

    boolean matches(Item item) {
        return CitizenEquipmentService.interchangeableTool(example, item);
    }

    static @Nullable WorkshopTool load(String key) {
        for (var tool : values()) if (tool.name().equals(key)) return tool;
        return null;
    }

    /**
     * A production request belongs to the consumer. WORKER is also the
     * default profession for any adult between shifts. Counting that label
     * as a permanent user makes the last worker ask for a shovel, become
     * the smith, cancel their own job and ask again every planning pass.
     * A commissioned site needs a shared kit even before workers arrive.
     * Only committed jobs and actual users add personal vacancies.
     */
    private boolean projectTool(){
        return this==SHOVEL || this==PICKAXE || this==AXE;
    }
    private boolean customer(CitizenRecord c){
        if(!usedBy(c))return false;
        if(c.hasManualAssignment() || c.preferredWorksiteId()!=null)return true;
        return switch(c.profession()) {
            case WORKER -> c.constructionTool()!=null ? matches(c.constructionTool()) : switch(c.workState()){
                case TO_BLUEPRINT, TO_REPAIR, TO_DEMOLITION, TO_GATHER -> true;
                case TO_ROAD_TOOL, TO_ROAD -> this==SHOVEL;
                default -> false;
            };
            case TOOLSMITH -> c.workState()==CitizenWorkState.TO_TOOL_WORKSHOP;
            default -> c.workBuildingId()!=null;
        };
    }
    static @Nullable WorkshopTool choose(ServerLevel level, SettlementRecord s, CitizenRecord smith) {
        return choose(level,s,smith,WorkTaskService.engineeringPending(level,s),true);
    }
    static boolean needed(ServerLevel level,SettlementRecord s,boolean engineering,boolean requireInputs) {
        return choose(level,s,null,engineering,requireInputs)!=null;
    }
    private static @Nullable WorkshopTool choose(ServerLevel level,SettlementRecord s,CitizenRecord smith,
                                                  boolean engineering,boolean requireInputs) {
        WorkshopTool choice = null;
        int best = 0;
        var stores = SettlementInventoryService.warehouses(s);
        for (var tool : values()) {
            boolean demand = engineering && tool.projectTool();
            int gap = 0, stock = 0;
            for (var c : s.citizens()) {
                if (!c.canWork()) continue;
                if (tool.customer(c)) {
                    demand=true;
                    if (!c.hasInventoryItem(item -> tool.matches(item.getItem()))) gap++;
                }
                if (c.workState() == CitizenWorkState.TO_TOOL_WORKSHOP && c.workshopTool == tool) stock++;
                for (int slot=0; slot<CitizenRecord.INVENTORY_SIZE; slot++) {
                    var item = c.inventoryItem(slot);
                    if (!item.isEmpty() && tool.matches(item.getItem())
                            && !CitizenEquipmentService.isReservedEquipment(c,slot)) stock += item.getCount();
                }
            }
            if (!demand) continue;
            for (var store : stores) {
                for (var entry : WarehouseInventoryService.summarize(level,store).entrySet()) {
                    if (tool.matches(entry.getKey())) stock += entry.getValue();
                }
            }
            int priority = gap + 1 - stock;
            if (priority > best && (!requireInputs || ArtisanRecipes.select(level,s,smith,tool) != null)) {
                best = priority;
                choice = tool;
            }
        }
        return choice;
    }
}
