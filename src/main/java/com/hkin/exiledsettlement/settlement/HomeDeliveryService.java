package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.citizen.*;
import com.hkin.exiledsettlement.debug.SaveAcceptanceService;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.*;
import java.util.*;

/** Saved two-leg delivery: warehouse -> carried stacks -> occupied home. */
public final class HomeDeliveryService {
    private HomeDeliveryService() {}
    private static final String TASK="steward:home";
    public static boolean handles(CitizenRecord c){return TASK.equals(c.life().task);}

    private enum Supply {
        MEAL, FUEL, CLOTHING;
        boolean matches(ItemStack stack){
            if(stack.isEmpty())return false;
            return switch(this){
                case MEAL -> CommunityLifeService.food(stack);
                case FUEL -> CitizenClothingService.heatingFuel(stack);
                case CLOTHING -> CitizenClothingService.isGarment(stack);
            };
        }
        int target(){
            return switch(this){
                case MEAL -> CommunityContent.carriedFoodTarget;
                case FUEL -> CommunityContent.homeFuelTarget;
                case CLOTHING -> CommunityContent.homeGarmentTarget;
            };
        }
        int missing(ServerLevel level,SettlementRecord town,BuildingRecord home){
            int residents=(int)town.citizens().stream().filter(c->c.alive() && home.id().equals(c.homeBuildingId())).count();
            var stock=WarehouseInventoryService.stock(level,home);
            int need=residents*target();
            for(int i=0;i<stock.getContainerSize() && need>0;i++){
                var stack=stock.getItem(i);
                if(matches(stack))need-=stack.getCount();
            }
            return Math.clamp(need,0,stock.room());
        }
    }

    /** Never infer a load from a matching item id. Select one real stack of
     * surplus and remember its slot until the immediately following transfer. */
    private record Load(int slot,ItemStack stack) {}
    private static Load carried(CitizenRecord c,Supply kind,Item item,int limit){
        for(int i=0;i<CitizenRecord.INVENTORY_SIZE && limit>0;i++){
            var stack=c.inventoryItem(i);
            if(!kind.matches(stack))continue;
            if(handles(c) && c.life().deliverySlots!=0){
                if(!c.life().deliverySlot(i))continue;
            }else if(item!=null && !stack.is(item))continue;
            int amount=Math.min(limit,CitizenEquipmentService.deliverableCount(c,i));
            if(amount>0)return new Load(i,stack.copyWithCount(amount));
        }
        return null;
    }

    /** Plan one warehouse visit. The house owns only the quantity remaining
     * after the courier's allowance. A trip with no deliverable cargo cannot
     * reserve a house. Existing replenishment handles personal needs alone. */
    private record Visit(List<ItemStack> pickup,int freight) {
        Item item(){return pickup.getFirst().getItem();}
    }
    private static Visit visit(ServerLevel level,SettlementRecord town,BuildingRecord source,CitizenRecord c,
                               Supply kind,int needed){
        if(needed<=0)return null;
        int personal=switch(kind){
            case MEAL -> CommunityLifeService.missingRations(c);
            case FUEL -> CitizenClothingService.missingHeatingFuel(c);
            case CLOTHING -> 0;
        };
        var lots=new it.unimi.dsi.fastutil.objects.Object2IntLinkedOpenCustomHashMap<ItemStack>(ItemStackLinkedSet.TYPE_AND_TAG);
        int limit=needed+personal;
        if(kind==Supply.MEAL){
            limit=Math.min(limit,FoodSupply.read(level,town).forTravel(source,c,lots::addTo));
        }else{
            var stock=WarehouseInventoryService.stock(level,source);
            for(int i=0;i<stock.getContainerSize();i++){
                var stack=stock.getItem(i);
                if(kind.matches(stack) && !CitizenClothingService.isWornGarment(stack))lots.addTo(stack,stack.getCount());
            }
        }
        if(limit<=personal)return null;
        var choices=new ArrayList<>(lots.keySet());
        choices.sort(Comparator.<ItemStack>comparingInt(lots::getInt).reversed()
                .thenComparing(stack->BuiltInRegistries.ITEM.getKey(stack.getItem())));
        int empty=0;
        for(int i=0;i<CitizenRecord.INVENTORY_SIZE;i++)if(!c.pitReserveSlot(i) && c.inventoryItem(i).isEmpty())empty++;
        int total=0,availableSlots=empty;
        var loading=new ArrayList<ItemStack>();
        for(var sample:choices){
            int max=sample.getMaxStackSize();
            int shared=c.inventoryCapacityFor(sample)-empty*max;
            int count=Math.min(limit-total,Math.min(lots.getInt(sample),shared+availableSlots*max));
            if(count<=0)continue;
            availableSlots-=Math.ceilDiv(Math.max(0,count-shared),max);
            loading.add(sample.copyWithCount(count));
            total+=count;
            if(total==limit)break;
        }
        return total>personal?new Visit(loading,total-personal):null;
    }

    private static String itemId(Item item){return BuiltInRegistries.ITEM.getKey(item).toString();}
    private static boolean collect(ServerLevel level,SettlementRecord town,CitizenRecord c,
                                   SettlementCitizenEntity body,BuildingRecord source,Visit visit){
        var l=c.life();
        long cells=0;
        int[] before=new int[CitizenRecord.INVENTORY_SIZE];
        for(int i=0;i<before.length;i++)before[i]=c.inventoryItem(i).getCount();
        int obtained=0,expected=0;
        for(var part:visit.pickup){
            expected+=part.getCount();
            var taken=WarehouseInventoryService.extractItemForResident(level,source,body,part.getItem(),
                    part.getCount(),stack->ItemStack.isSameItemSameComponents(stack,part)?c.inventoryCapacityFor(stack):0);
            if(taken.isEmpty())continue;
            var remainder=c.insertIntoInventory(taken);
            if(!remainder.isEmpty())throw new IllegalStateException("Preflighted home delivery did not fit");
            obtained+=taken.getCount();
            SaveAcceptanceService.action(level,c,"home_delivery_fetch",body.blockPosition(),itemId(taken.getItem()),taken.getCount());
        }
        if(obtained>0)CommunityStock.invalidate(level,town);
        for(int i=0;i<before.length;i++)if(c.inventoryItem(i).getCount()>before[i])cells|=1L<<i;
        l.cookingOutputCount=Math.max(0,visit.freight-(expected-obtained));
        l.cookingInput=itemId(visit.item());
        l.deliverySlots=cells;
        l.cookingStage=1;
        return l.cookingOutputCount>0;
    }

    private static boolean residence(SettlementRecord town,BuildingRecord home){
        return home!=null && home.type().isHouse() && home.active() && home.operational() && !home.demolitionQueued()
                && !town.community().danger(home.position());
    }

    public static boolean assign(ServerLevel level,SettlementRecord s,CitizenRecord c,BuildingRecord source) {
        if(!PublicStores.eligible(level,s,source) || !WarehouseStock.applies(source))return false;
        var choices=new EnumMap<Supply,Optional<Visit>>(Supply.class);
        var homes=s.buildings().stream().filter(b->residence(s,b))
                .sorted(Comparator.comparingDouble(b->b.position().distSqr(source.position()))).toList();
        for(var home:homes) {
            if(s.citizens().stream().anyMatch(r->r.alive() && handles(r) && home.id().equals(r.life().deliveryHome)))continue;
            for(var kind:Supply.values()) {
                int missing=Math.min(64,kind.missing(level,s,home));
                if(missing<=0)continue;
                var load=carried(c,kind,null,missing);
                Item item;
                int amount;
                if(load!=null){
                    item=load.stack.getItem();
                    amount=load.stack.getCount();
                }else{
                    var trip=choices.computeIfAbsent(kind,k->Optional.ofNullable(visit(level,s,source,c,k,64)));
                    if(trip.isEmpty())continue;
                    item=trip.get().item();
                    amount=Math.min(missing,trip.get().freight());
                }
                var l=c.life();
                l.task=TASK;l.destination=source.id();l.deliveryHome=home.id();l.taskStarted=level.getGameTime();
                l.cookingInput=itemId(item);l.cookingInputCount=amount;
                l.deliverySlots=load==null?0L:1L<<load.slot;
                l.cookingOutputCount=load==null?0:amount;l.cookingStage=load==null?0:1;
                SettlementSavedData.get(level).touch();return true;
            }
        }
        return false;
    }
    public static boolean work(ServerLevel level,SettlementSavedData data,SettlementRecord s,CitizenRecord c,SettlementCitizenEntity e) {
        var l=c.life();var source=s.building(l.destination);var home=s.building(l.deliveryHome);
        var key=ResourceLocation.tryParse(l.cookingInput);Item item=key==null?Items.AIR:BuiltInRegistries.ITEM.get(key);
        var kind=Arrays.stream(Supply.values()).filter(k->k.matches(new ItemStack(item))).findFirst().orElse(null);
        if(!handles(c) || c.profession()!=CitizenProfession.WAREHOUSE_KEEPER || !s.community().stewardEnabled
                || source==null || !PublicStores.eligible(level,s,source) || !WarehouseStock.applies(source)
                || !Objects.equals(c.workBuildingId(),source.id()) || !residence(s,home)
                || kind==null || level.getGameTime()<l.taskStarted || level.getGameTime()-l.taskStarted>2400
                || s.citizens().stream().noneMatch(r->r.alive() && home.id().equals(r.homeBuildingId()))) {
            finish(level,data,c,e);return false;
        }
        if(l.cookingStage==0) {
            s.community().stewardStatus="仓管进入仓库领取家庭补给";
            if(!CommunityLifeService.atStorage(level,c,e,source,item,CitizenActivity.TO_WAREHOUSE))return true;
            int requested=Math.min(l.cookingInputCount,kind.missing(level,s,home));
            var trip=visit(level,s,source,c,kind,requested);
            if(trip==null || !collect(level,s,c,e,source,trip)){finish(level,data,c,e);return false;}
            WarehouseInventoryService.releaseInteractionPosition(level,e);
        } else {
            s.community().stewardStatus="仓管送货到住宅";
            int gap=kind.missing(level,s,home);
            var load=carried(c,kind,item,Math.min(gap,l.cookingOutputCount));
            if(load==null){finish(level,data,c,e);return false;}
            var station=WarehouseInventoryService.approachPosition(level,home,e);
            if(station==null)station=WarehouseInventoryService.reserveInsertionPosition(level,home,e,load.stack);
            if(station==null){CommunityLifeService.blocked(c,e,"送货暂停，住宅内部不可达，补给保留在背包");return true;}
            CommunityLifeService.move(c,e,station,CitizenActivity.TO_WAREHOUSE,"正在向住宅送货");
            if(WarehouseInventoryService.canInteract(level,home,e)) {
                int requested=load.stack.getCount();
                if(requested<=0){finish(level,data,c,e);return false;}
                var offered=load.stack.copyWithCount(requested);
                int moved=requested-WarehouseInventoryService.insertForResident(level,home,e,offered).getCount();
                if(moved>0) {
                    c.extractInventorySlot(load.slot,moved);
                    l.cookingOutputCount-=moved;
                    SaveAcceptanceService.action(level,c,"home_delivery_arrive",e.blockPosition(),itemId(load.stack.getItem()),moved);
                }
                if(l.cookingOutputCount<=0 || moved==0 || moved==gap)finish(level,data,c,e);
            }
        }
        data.touch();return true;
    }
    private static void finish(ServerLevel level,SettlementSavedData data,CitizenRecord c,SettlementCitizenEntity e) {
        c.life().clearTask();WarehouseInventoryService.releaseInteractionPosition(level,e);e.stopSettlementNavigation();data.touch();
    }
}
