package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.settlement.CommunityLifeService;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Newly gathered edible cargo not yet credited to the settlement. This is a
 * classification of the existing inventory, never a second stock of items.
 * No markers on player items. Taking, sowing, losing or giving away food
 * retires the corresponding quantity before any subsequent return to storage.
 */
public final class ResidentCargo {
    // Finished batches awaiting delivery follow the same physical item
    // through a shift change. They carry no nutrition or spending credit.
    // Unloaded production is not public stock. This origin survives a
    // change of role, and is retired by any use of the physical stack.
    private final Map<Item,Integer> raw=new IdentityHashMap<>();
    private final Map<Item,Integer> delivery = new IdentityHashMap<>();
    private final Map<Item,Integer> pending=new IdentityHashMap<>();

    private static boolean plain(ItemStack stack) {
        return !stack.isEmpty() && (CommunityLifeService.food(stack) || stack.is(net.minecraft.world.item.Items.WHEAT))
                && ItemStack.isSameItemSameComponents(stack,new ItemStack(stack.getItem()));
    }

    public void produced(ItemStack stack, int accepted) {
        if (accepted>0 && plain(stack)) pending.merge(stack.getItem(),Math.min(accepted,stack.getCount()),Integer::sum);
    }

    public boolean hasHarvest(){return !pending.isEmpty();}
    public int fresh(ItemStack stack, int moving) {
        if (pending.isEmpty() || moving<=0 || !plain(stack)) return 0;
        return Math.min(moving,pending.getOrDefault(stack.getItem(),0));
    }

    private static boolean material(Item item){
        return com.hkin.exiledsettlement.blueprint.PrimaryMaterials.matches(net.minecraft.world.item.Items.OAK_LOG,item)
                || com.hkin.exiledsettlement.blueprint.PrimaryMaterials.matches(net.minecraft.world.item.Items.COBBLESTONE,item);
    }
    public void gatheredMaterial(ItemStack stack,int count) {
        if(count>0 && material(stack.getItem()) && com.hkin.exiledsettlement.building.WarehouseCrafting.plain(stack))
            raw.merge(stack.getItem(),Math.min(count,stack.getCount()),Integer::sum);
    }
    public int newMaterial(ItemStack stack,int moving) {
        if(raw.isEmpty() || moving<=0 || !com.hkin.exiledsettlement.building.WarehouseCrafting.plain(stack))return 0;
        return Math.min(moving,raw.getOrDefault(stack.getItem(),0));
    }
    public boolean carryingOutput(Item material){
        return raw.keySet().stream().anyMatch(item->com.hkin.exiledsettlement.blueprint.PrimaryMaterials.matches(material,item));
    }
    public void dispatch(ItemStack stack,int count) {
        if(count>0 && com.hkin.exiledsettlement.building.WarehouseCrafting.plain(stack))
            delivery.merge(stack.getItem(),Math.min(stack.getCount(),count),Integer::sum);
    }
    public boolean pendingDelivery(){return !delivery.isEmpty();}
    public boolean delivering(Item item){return delivery.containsKey(item);}
    void departed(ItemStack stack,int quantity) {
        if(quantity<=0 || pending.isEmpty() && delivery.isEmpty() && raw.isEmpty()
                || !com.hkin.exiledsettlement.building.WarehouseCrafting.plain(stack))return;
        pending.computeIfPresent(stack.getItem(),(id,count)->count>quantity?count-quantity:null);
        raw.computeIfPresent(stack.getItem(),(id,count)->count>quantity?count-quantity:null);
        delivery.computeIfPresent(stack.getItem(),(id,count)->count>quantity?count-quantity:null);
    }
    private static void save(CompoundTag tag,String key,Map<Item,Integer> bucket) {
        if (bucket.isEmpty())return;
        var lots=new CompoundTag();
        bucket.forEach((item,count)->lots.putInt(BuiltInRegistries.ITEM.getKey(item).toString(),count));
        tag.put(key,lots);
    }
    void saveInto(CompoundTag tag) {
        save(tag,"GatheredMaterials",raw);
        save(tag,"GatheredFood",pending);
        save(tag,"OutputForDelivery",delivery);
    }
    void restore(CompoundTag tag,CitizenRecord citizen) {
        pending.clear();
        delivery.clear();
        var fresh=tag.getCompound("GatheredFood");
        var output=tag.getCompound("OutputForDelivery");
        raw.clear();
        var materials=tag.getCompound("GatheredMaterials");
        if (fresh.isEmpty() && output.isEmpty() && materials.isEmpty()) return;
        var found=new IdentityHashMap<Item,Integer>();
        for (int slot = 0; slot < CitizenRecord.INVENTORY_SIZE; slot++) {
            if (citizen.pitReserveSlot(slot)) continue;
            var stack = citizen.inventoryItem(slot);
            if (com.hkin.exiledsettlement.building.WarehouseCrafting.plain(stack))
                found.merge(stack.getItem(),stack.getCount(),Integer::sum);
        }
        found.forEach((item,count)->{
            String id=BuiltInRegistries.ITEM.getKey(item).toString();
            int n=materials.getInt(id);
            if(n>0 && n<=count && material(item))raw.put(item,n);
            n=fresh.getInt(id);
            if(n>0 && n<=count && plain(new ItemStack(item)))pending.put(item,n);
            n=output.getInt(id);
            if(n>0 && n<=count)delivery.put(item,n);
        });
    }
}
