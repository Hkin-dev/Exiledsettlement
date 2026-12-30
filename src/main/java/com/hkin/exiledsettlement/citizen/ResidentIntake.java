package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.TownLedger;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;

/**
 * Boundary between untracked world items and the resident's inventory.
 * Neither unowned drops nor material salvage certify a working food source.
 */
public final class ResidentIntake {
    private ResidentIntake() {}
    private static final Map<ItemEntity, Boolean> UNCLAIMED = new WeakHashMap<>();

    private static boolean ownerAbsent(ItemEntity drop) {
        // getOwner() can be null when the thrower has left this dimension.
        var data = new CompoundTag();
        drop.addAdditionalSaveData(data);
        return !data.hasUUID("Thrower");
    }

    public static boolean available(ItemEntity drop) {
        return drop.isAlive() && !drop.getItem().isEmpty() && !drop.hasPickUpDelay()
                && drop.getTarget() == null && drop.getOwner() == null
                && UNCLAIMED.computeIfAbsent(drop, ResidentIntake::ownerAbsent);
    }

    /** Callers select visible candidates in range. Revalidate the actual
     * owner and stack when moving a partial or complete stack. */
    public static int take(SettlementRecord town, CitizenRecord worker, SettlementCitizenEntity entity,
                           ItemEntity drop, int limit) {
        if (limit < 1 || !available(drop) || !CitizenInteractionRange.contains(entity, drop.blockPosition())
                || !entity.hasLineOfSight(drop)) return 0;
        if (!ownerAbsent(drop)) {
            UNCLAIMED.put(drop,false);
            return 0;
        }
        var stack = drop.getItem();
        var offered = stack.copyWithCount(Math.min(limit,stack.getCount()));
        int taken = offered.getCount() - receive(town,worker,drop,offered,TownLedger.Flow.PICKUP).getCount();
        if (taken > 0) {
            if (taken == stack.getCount()) drop.discard();
            else drop.setItem(stack.copyWithCount(stack.getCount() - taken));
        }
        return taken;
    }

    /** Captured block loot has not been spawned. Return any real overflow
     * to the block operation so it can spawn exactly that remainder. */
    static ItemStack salvage(SettlementRecord town, CitizenRecord worker, ItemEntity drop) {
        if (drop.getTarget()!=null || !ownerAbsent(drop)) return drop.getItem();
        return receive(town,worker,drop,drop.getItem(),TownLedger.Flow.SALVAGE);
    }

    /** Direct drops have no ItemEntity. Account only for the part which
     * entered this inventory. Any overflow remains unowned in the world. */
    public static ItemStack salvage(SettlementRecord town,CitizenRecord worker,java.util.UUID site,
                                    net.minecraft.core.BlockPos block,ItemStack stack) {
        var left=worker.insertIntoInventory(stack);
        town.ledger().salvage(worker.id(),site,block,stack.getItem(),stack.getCount()-left.getCount());
        return left;
    }

    private static ItemStack receive(SettlementRecord town,CitizenRecord worker,ItemEntity drop,
                                     ItemStack stack,TownLedger.Flow flow) {
        int count = stack.getCount();
        var left = worker.insertIntoInventory(stack);
        town.ledger().record(flow,worker.id(),drop.getUUID(),stack.getItem(),count - left.getCount());
        return left;
    }
}
