package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.citizen.CitizenRecord;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import java.util.IdentityHashMap;

/** A packing decision for one live inventory. Counted units are actual items.
 * Regular provisions cover the allowance first, uncredited harvest next, and
 * household freight last. Only interchangeable units within a class use slot
 * order. No cached decision survives a meal, seed use or transfer. */
final class TravelRations {
    private TravelRations() {}
    private static int edible(CitizenRecord c,int slot) {
        var stack=c.inventoryItem(slot);
        return !CommunityLifeService.food(stack)?0:
                Math.max(0,stack.getCount()-PriestProductionService.reservedCount(c,slot));
    }
    static int carried(CitizenRecord c) {
        int count=0;
        for(int i=0;i<CitizenRecord.INVENTORY_SIZE;i++)count+=edible(c,i);
        return count;
    }
    static int reserved(CitizenRecord c,int slot) {
        int usable=edible(c,slot),goal=c.rationTarget();
        if(usable==0 || goal<=0)return 0;
        if(!c.cargo().hasHarvest() && c.life().deliverySlots==0){
            for(int i=0;i<slot && goal>0;i++)goal-=edible(c,i);
            return Math.clamp(goal,0,usable);
        }
        // Freshness belongs to a quantity of plain goods. A split stack or
        // two identical partial stacks must never claim the same receipt twice.
        var remaining=new IdentityHashMap<Item,Integer>();
        int before=0,oldTotal=0,newBefore=0,newTotal=0,freightBefore=0;
        int oldHere=0,newHere=0,freightHere=0;
        for(int i=0;i<CitizenRecord.INVENTORY_SIZE;i++){
            int count=i==slot?usable:edible(c,i);
            if(count==0)continue;
            if(c.life().deliverySlot(i)){
                if(i<slot)freightBefore+=count;
                if(i==slot)freightHere=count;
                continue;
            }
            var stack=c.inventoryItem(i);
            int receipt=c.cargo().fresh(stack,Integer.MAX_VALUE);
            int fresh=0;
            if(receipt>0){
                int left=remaining.getOrDefault(stack.getItem(),receipt);
                fresh=Math.min(count,left);
                remaining.put(stack.getItem(),left-fresh);
            }
            int old=count-fresh;
            if(i<slot){before+=old;newBefore+=fresh;}
            if(i==slot){oldHere=old;newHere=fresh;}
            oldTotal+=old;
            newTotal+=fresh;
        }
        return Math.clamp(goal-before,0,oldHere)
                + Math.clamp(goal-oldTotal-newBefore,0,newHere)
                + Math.clamp(goal-oldTotal-newTotal-freightBefore,0,freightHere);
    }

    static int meal(SettlementRecord town,CitizenRecord c){
        int spare=-1;
        for(int slot=0;slot<CitizenRecord.INVENTORY_SIZE;slot++){
            if(c.pitReserveSlot(slot) || edible(c,slot)==0)continue;
            ItemStack stack=c.inventoryItem(slot);
            if(FirstMeals.toShare(town,c,stack)>0 || c.nutrition()>20 &&
                    com.hkin.exiledsettlement.citizen.FarmSowing.planting(town,c,stack.getItem()))continue;
            if(reserved(c,slot)>0)return slot;
            if(spare<0)spare=slot;
        }
        return spare;
    }
}
