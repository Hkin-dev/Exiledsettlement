package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.citizen.CitizenRecord;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeType;

import java.util.ArrayList;

/** A single physical conversion. The stored work stage is the commit marker.
 * Cooked items, including a meal eaten at the counter, are never another harvest. */
final class FoodBatch {
    private final CitizenRecord worker;
    private final int[] take = new int[CitizenRecord.INVENTORY_SIZE];

    private FoodBatch(CitizenRecord worker) {
        this.worker = worker;
    }

    /** Select actual stacks once. Ingredients and fuel may come from the same stack. */
    private boolean reserve(Item input, int quantity) {
        if (input == Items.AIR || quantity < 1 || quantity > 64) return false;
        for (int slot = 0; slot < take.length && quantity > 0; slot++) {
            if (worker.pitReserveSlot(slot)) continue;
            ItemStack stack = worker.inventoryItem(slot);
            if (!stack.is(input)) continue;
            int amount = Math.min(stack.getCount() - take[slot], quantity);
            take[slot] += amount;
            quantity -= amount;
        }
        return quantity == 0;
    }

    private boolean fitsAfterPayment(ItemStack product) {
        int needed = product.getCount();
        for (int slot = 0; slot < take.length && needed > 0; slot++) {
            if (worker.pitReserveSlot(slot)) continue;
            ItemStack stack = worker.inventoryItem(slot);
            if (stack.isEmpty() || stack.getCount() == take[slot]) needed -= product.getMaxStackSize();
            else if (ItemStack.isSameItemSameComponents(stack, product)) {
                needed -= Math.max(0, stack.getMaxStackSize() - stack.getCount() + take[slot]);
            }
        }
        return needed <= 0;
    }

    static ItemStack pantry(ServerLevel level, SettlementRecord town, CitizenRecord worker,
                            Item input, Item output, boolean eatHere) {
        var task = worker.life();
        if (task.cookingStage != 1) return ItemStack.EMPTY;
        boolean bread = input == Items.WHEAT && output == Items.BREAD;
        boolean pack = input == Items.WHEAT && output == Items.HAY_BLOCK;
        boolean unpack = input == Items.HAY_BLOCK && output == Items.WHEAT;
        if (eatHere ? !bread : !bread && !pack && !unpack) return ItemStack.EMPTY;
        int width = unpack ? 1 : 3, height = pack ? 3 : 1;
        if (task.cookingInputCount != width * height || task.cookingOutputCount != (unpack ? 9 : 1)) {
            return ItemStack.EMPTY;
        }

        FoodBatch batch = new FoodBatch(worker);
        if (!batch.reserve(input, task.cookingInputCount)) return ItemStack.EMPTY;
        var slots = new ArrayList<ItemStack>(width * height);
        for (int i = 0; i < batch.take.length; i++) {
            for (int j = 0; j < batch.take[i]; j++) slots.add(worker.inventoryItem(i).copyWithCount(1));
        }
        var grid = CraftingInput.of(width, height, slots);
        var recipe = level.getRecipeManager().getRecipeFor(RecipeType.CRAFTING, grid, level).orElse(null);
        if (recipe == null) return ItemStack.EMPTY;
        ItemStack made = recipe.value().assemble(grid, level.registryAccess());
        if (!made.is(output) || made.getCount() != task.cookingOutputCount
                || recipe.value().getRemainingItems(grid).stream().anyMatch(i -> !i.isEmpty())) return ItemStack.EMPTY;
        return batch.commit(town, input, Items.AIR, made, bread, eatHere) ? made : ItemStack.EMPTY;
    }

    static boolean kitchen(SettlementRecord town, CitizenRecord cook, Item input, Item fuel, Item output) {
        var task = cook.life();
        if (task.cookingStage != 2 || task.cookingOutputCount < 1 || task.cookingOutputCount > 64
                || output == Items.AIR || (fuel != Items.COAL && fuel != Items.CHARCOAL)) return false;
        ItemStack made = new ItemStack(output, task.cookingOutputCount);
        FoodBatch batch = new FoodBatch(cook);
        return CommunityLifeService.food(made) && batch.reserve(input, task.cookingInputCount)
                && batch.reserve(fuel, 1) && batch.commit(town, input, fuel, made, true, false);
    }

    private boolean commit(SettlementRecord town, Item input, Item fuel, ItemStack made,
                           boolean meal, boolean eatHere) {
        if (!eatHere && !fitsAfterPayment(made)) return false;
        for (int slot = 0; slot < take.length; slot++) {
            if (take[slot] > 0 && worker.extractInventorySlot(slot, take[slot]).getCount() != take[slot]) {
                throw new IllegalStateException("Selected food ingredients changed during settlement tick");
            }
        }
        if (!eatHere && !worker.insertIntoInventory(made).isEmpty()) {
            throw new IllegalStateException("Preflighted food batch did not fit");
        }
        var task = worker.life();
        var ledger = town.ledger();
        ledger.record(meal ? TownLedger.Flow.COOK_INPUT : TownLedger.Flow.PACK_INPUT,
                worker.id(), task.destination, input, task.cookingInputCount);
        if (fuel != Items.AIR) ledger.record(TownLedger.Flow.COOK_INPUT, worker.id(), task.destination, fuel, 1);
        ledger.record(meal ? TownLedger.Flow.COOK_OUTPUT : TownLedger.Flow.PACK_OUTPUT,
                worker.id(), task.destination, made.getItem(), made.getCount());
        if (meal) town.community().mealsProduced += made.getCount();
        task.cookingStage++;
        return true;
    }
}
