package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.building.BuildingRecord;
import com.hkin.exiledsettlement.building.SettlementInventoryService;
import com.hkin.exiledsettlement.building.WarehouseInventoryService;
import com.hkin.exiledsettlement.settlement.CommunityLifeService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.FishingRodItem;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

final class SpecialistToolSupply {
    private static final Map<CitizenRecord, Long> NEXT_RETURN_SEARCH = new WeakHashMap<>();

    private SpecialistToolSupply() {}

    private static final WorkshopTool[] CONSTRUCTION = {WorkshopTool.SHOVEL, WorkshopTool.PICKAXE, WorkshopTool.AXE};

    private static WorkshopTool constructionTool(Item item) {
        for (var kind : CONSTRUCTION) if (kind.matches(item)) return kind;
        return null;
    }

    private static boolean sharedTool(SettlementRecord s, Item item) {
        return s.autonomous() && constructionTool(item) != null
                || item == Items.SHEARS || item == Items.LEAD || item instanceof HoeItem || item instanceof FishingRodItem;
    }

    private static boolean sameTool(Item wanted, Item actual) {
        var kind = constructionTool(wanted);
        return wanted == actual || kind != null && kind.matches(actual) || wanted instanceof HoeItem && actual instanceof HoeItem
                || wanted instanceof FishingRodItem && actual instanceof FishingRodItem;
    }

    private static boolean professionUses(CitizenRecord c, Item tool) {
        var kind = constructionTool(tool);
        if (kind != null) return kind.usedBy(c);
        return switch (c.profession()) {
            case FARMER, MELON_FARMER -> tool instanceof HoeItem;
            case HERDSMAN -> tool == Items.SHEARS || tool == Items.LEAD;
            case FISHER -> tool instanceof FishingRodItem;
            default -> false;
        };
    }

    private static int unmet(SettlementRecord s, Item tool) {
        int needed = 0;
        for (var other : s.citizens()) {
            if (!other.canWork() || !professionUses(other, tool)) continue;
            if (other.profession() == CitizenProfession.WORKER) {
                if (!s.blueprints().isEmpty() && !other.hasInventoryItem(stack -> sameTool(tool,stack.getItem()))) needed++;
                continue;
            }
            var site = s.building(other.workBuildingId());
            if (site != null && site.active() && site.operational() && site.type() == other.profession().workplaceType()
                    && !other.hasInventoryItem(stack -> sameTool(tool, stack.getItem()))) needed++;
        }
        return needed;
    }

    private static int available(ServerLevel level, SettlementRecord s, Item tool, int limit) {
        if (s.creativeCoreInstalled()) return limit;
        int found = 0;
        for (var warehouse : SettlementInventoryService.warehouses(s)) {
            if (WarehouseInventoryService.hasCreativeSupply(level, warehouse)) return limit;
            if (tool instanceof HoeItem || tool instanceof FishingRodItem || constructionTool(tool) != null) {
                for (var entry : WarehouseInventoryService.summarize(level, warehouse).entrySet()) {
                    if (sameTool(tool, entry.getKey())) found += Math.min(limit - found, entry.getValue());
                }
            } else {
                found += Math.min(limit - found, WarehouseInventoryService.countItem(level, warehouse, tool));
            }
            if (found >= limit) break;
        }
        return found;
    }

    // Evaluate actual stock before the normal physical extraction. A coworker
    // who just collected the last pair of shears changes this result immediately.
    static boolean mayTakeSpare(ServerLevel level, SettlementRecord s, CitizenRecord c, Item tool) {
        if (!sharedTool(s,tool) || professionUses(c, tool)) return true;
        int needed = unmet(s, tool);
        return needed == 0 || available(level, s, tool, needed + 1) > needed;
    }

    private static boolean canRelease(CitizenRecord donor, Item tool) {
        return !professionUses(donor, tool) && (constructionTool(tool) == null || !donor.hasManualAssignment())
                && !(tool == Items.LEAD &&
                (donor.profession() == CitizenProfession.HUNTER || donor.pastureJob.active()))
                && (donor.constructionTool() == null || !sameTool(tool, donor.constructionTool()));
    }

    static void requestReturn(ServerLevel level, SettlementSavedData data, SettlementRecord s, CitizenRecord recipient) {
        if (recipient.profession() == CitizenProfession.WORKER && s.autonomous() && !s.blueprints().isEmpty()) {
            if (level.getGameTime() < NEXT_RETURN_SEARCH.getOrDefault(recipient, Long.MIN_VALUE)) return;
            NEXT_RETURN_SEARCH.put(recipient, level.getGameTime() + 40);
            for (var kind : CONSTRUCTION) {
                if (recipient.hasInventoryItem(stack -> kind.matches(stack.getItem()))) continue;
                if (available(level,s,kind.example,1) == 0 && requestTool(level,data,s,kind.example)) return;
            }
            return;
        }
        Item tool = CitizenEquipmentService.preferredEquipment(recipient);
        if (tool == null || !sharedTool(s,tool) || !professionUses(recipient, tool)
                || level.getGameTime() < NEXT_RETURN_SEARCH.getOrDefault(recipient, Long.MIN_VALUE)) return;
        NEXT_RETURN_SEARCH.put(recipient, level.getGameTime() + 40);
        var workplace = s.building(recipient.workBuildingId());
        if (workplace == null || !workplace.active() || !workplace.operational()) return;
        if (available(level, s, tool, 1) > 0) return;
        requestTool(level,data,s,tool);
    }

    private static boolean requestTool(ServerLevel level, SettlementSavedData data, SettlementRecord s, Item tool) {
        int demand = unmet(s, tool);
        if (demand == 0) return false;
        CitizenRecord donor = null;
        BuildingRecord destination = null;
        int donorSlot = -1;
        double nearest = Double.POSITIVE_INFINITY;
        for (var other : s.citizens()) {
            if (!other.canWork() || !canRelease(other, tool)) continue;
            if (other.workState() == CitizenWorkState.TO_WAREHOUSE) {
                var cargo = other.inventoryItem(other.activeSlot());
                var store = s.building(other.targetBuildingId());
                if (!cargo.isEmpty() && sameTool(tool, cargo.getItem()) && store != null
                        && WarehouseInventoryService.canAccept(level, store, cargo) && --demand <= 0) return false;
                continue;
            }
            if (other.workState() != CitizenWorkState.IDLE || CommunityLifeService.handles(other)) continue;
            int slot = other.findInventorySlot(stack -> sameTool(tool, stack.getItem()));
            if (slot < 0) continue;
            var entity = CitizenProjectionService.findProjection(level, other);
            if (entity == null || !entity.isAlive() || entity.isDefending() || CitizenInteractionService.held(entity)) continue;
            if (constructionTool(tool) != null && !level.isPositionEntityTicking(entity.blockPosition())) continue;
            var stack = other.inventoryItem(slot);
            for (var store : SettlementInventoryService.warehouses(s)) {
                double distance = entity.blockPosition().distSqr(store.position());
                if (distance < nearest && WarehouseInventoryService.canAccept(level, store, stack)) {
                    donor = other; donorSlot = slot; destination = store; nearest = distance;
                }
            }
        }
        if (donor == null || !donor.startInventoryDelivery(destination.id(), donorSlot)) return false;
        data.touch();
        return true;
    }

    // The standard saved warehouse job and active inventory slot carry the item
    // through a restart. Recheck demand on arrival before touching the stock.
    static int returnCount(ServerLevel level, SettlementRecord s, CitizenRecord c, int slot) {
        if (c.workState() != CitizenWorkState.TO_WAREHOUSE || slot < 0 || slot != c.activeSlot()) return 0;
        var stack = c.inventoryItem(slot);
        var tool = stack.getItem();
        if (stack.isEmpty() || !sharedTool(s,tool) || !canRelease(c, tool)) return 0;
        int needed = unmet(s, tool);
        return needed > 0 && available(level, s, tool, needed) < needed ? 1 : 0;
    }
}
