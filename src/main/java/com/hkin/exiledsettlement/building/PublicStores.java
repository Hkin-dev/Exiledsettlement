package com.hkin.exiledsettlement.building;

import com.hkin.exiledsettlement.registry.ModItems;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.*;

/**
 * Authority for spending public stock. Captured for one decision, never
 * cached across a movement, an unload or a change to the danger map.
 * A house, a miner's bin, a carried load and an order have other owners.
 * A physical delivery must still find its own route to the elected store.
 */
public final class PublicStores {
    private PublicStores() {}

    public record Bin(BuildingRecord building, BlockPos at, Container box) {
        public Map<Item,Integer> units(boolean plainOnly) {
            if(box instanceof WarehouseStock bulk)return plainOnly?bulk.plainSummary():bulk.summary();
            var counts=new LinkedHashMap<Item,Integer>();
            for(int slot=0;slot<box.getContainerSize();slot++){
                var stack=box.getItem(slot);
                if(!stack.isEmpty() && (!plainOnly || WarehouseCrafting.plain(stack)))
                    counts.merge(stack.getItem(),stack.getCount(),Integer::sum);
            }
            return Collections.unmodifiableMap(counts);
        }
        public void observeTransfer(ServerLevel level){
            if(box instanceof WarehouseStock bulk)bulk.attachLedger(level,building);
        }
    }

    public static boolean eligible(ServerLevel level,SettlementRecord town,BuildingRecord b){
        return town.active() && SettlementInventoryService.operationalStorage(b)
                && town.building(b.id())==b && !b.demolitionQueued()
                && level.hasChunkAt(b.position()) && !town.community().danger(b.position());
    }

    public static List<Bin> open(ServerLevel level,SettlementRecord town) {
        var bins=new ArrayList<Bin>();
        var seen=Collections.newSetFromMap(new IdentityHashMap<Container,Boolean>());
        for(var b:town.buildings()){
            if(!eligible(level,town,b))continue;
            if(WarehouseStock.applies(b)){
                // Merely asking for a quote must not empty a physical box.
                var stock=b.warehouseStock().bind(level);
                if(seen.add(stock))bins.add(new Bin(b,b.position(),stock));
            }else{
                for(var pair:WarehouseInventoryService.physicalContainers(level,b))
                    if(!town.community().danger(pair.position()) && seen.add(pair.container()))
                        bins.add(new Bin(b,pair.position(),pair.container()));
            }
        }
        return List.copyOf(bins);
    }

    public enum Exchange { COMPLETE, SHORT, FULL, CHANGED }
    private record Draw(Bin bin,int slot,ItemStack before,int amount) {}

    /** A visitor exchanges a fixed payment for one receipt. Keep the quote,
     * the payment and the receipt on the same list of usable public bins.
     * The receiving store must be able to take the whole offer before payment. */
    public static Exchange exchange(ServerLevel level,SettlementRecord town,Item payment,int price,ItemStack reward) {
        if(price<=0 || reward.isEmpty() || reward.is(payment))throw new IllegalArgumentException("Invalid exchange");
        var bins=open(level,town);
        var due=new ArrayList<Draw>();
        int need=price;
        for(var bin:bins)for(int i=0;i<bin.box.getContainerSize() && need>0;i++) {
            var stack=bin.box.getItem(i);
            if(stack.isEmpty() || !stack.is(payment))continue;
            int n=Math.min(need,stack.getCount());
            due.add(new Draw(bin,i,stack.copy(),n));
            need-=n;
        }
        if(need!=0)return Exchange.SHORT;

        var stores=new LinkedHashMap<BuildingRecord,List<WarehouseInventoryService.ContainerAt>>();
        for(var bin:bins)stores.computeIfAbsent(bin.building,k->new ArrayList<>())
                .add(new WarehouseInventoryService.ContainerAt(bin.at,bin.box));
        var receiver=stores.entrySet().stream().filter(e->canReceive(level,e.getKey(),e.getValue(),reward))
                .findFirst().orElse(null);
        if(receiver==null)return Exchange.FULL;
        if(!bins.equals(open(level,town))
                || due.stream().anyMatch(d->!ItemStack.matches(d.before,d.bin.box.getItem(d.slot))))return Exchange.CHANGED;
        for(var b:bins)b.observeTransfer(level);

        // A bulk store can append stacks. Legacy chests have a fixed set
        // of real slots and their own insertion constraints.
        var boxes=receiver.getValue();
        if(boxes.getFirst().container() instanceof WarehouseStock stock){
            if(stock.room()<reward.getCount())return Exchange.CHANGED;
            stock.insert(reward);
        }else{
            var previous=new IdentityHashMap<Container,List<ItemStack>>();
            for(var pair:boxes){
                var box=pair.container();
                var snapshot=new ArrayList<ItemStack>();
                for(int i=0;i<box.getContainerSize();i++)snapshot.add(box.getItem(i).copy());
                previous.put(box,snapshot);
            }
            if(!WarehouseInventoryService.insertBoxes(boxes,reward).isEmpty()){
                previous.forEach((box,slots)->{
                    for(int i=0;i<slots.size();i++)box.setItem(i,slots.get(i));
                    box.setChanged();
                });
                return Exchange.CHANGED;
            }
        }
        // No other server action can interleave; output and payment are distinct items.
        var touched=Collections.newSetFromMap(new IdentityHashMap<Container,Boolean>());
        for(var d:due){
            d.bin.box.getItem(d.slot).shrink(d.amount);
            touched.add(d.bin.box);
        }
        touched.forEach(Container::setChanged);
        return Exchange.COMPLETE;
    }

    private static boolean canReceive(ServerLevel level,BuildingRecord store,
            List<WarehouseInventoryService.ContainerAt> boxes,ItemStack stack) {
        if(boxes.getFirst().container() instanceof WarehouseStock bulk)return bulk.room()>=stack.getCount();
        if(!store.accepts(stack) || com.hkin.exiledsettlement.settlement.WarehouseStewardService.admission(
                level,store,stack,boxes)<stack.getCount())return false;
        int need=stack.getCount();
        for(var at:boxes){
            Container box=at.container();
            for(int i=0;i<box.getContainerSize();i++) {
                var existing=box.getItem(i);
                if(!box.canPlaceItem(i,stack) || !existing.isEmpty() && !ItemStack.isSameItemSameComponents(stack,existing))continue;
                need-=Math.max(0,Math.min(stack.getMaxStackSize(),box.getMaxStackSize(stack))-existing.getCount());
                if(need<=0)return true;
            }
        }
        return false;
    }

    public static boolean creative(SettlementRecord town,List<Bin> bins){
        if(town.creativeCoreInstalled())return true;
        var core=ModItems.CREATIVE_SUPPLY_CORE.get();
        for(var bin:bins)if(bin.units(false).getOrDefault(core,0)>0)return true;
        return false;
    }

    public static Map<Item,Integer> totals(List<Bin> bins,boolean plainOnly){
        var counts=new IdentityHashMap<Item,Integer>();
        for(var bin:bins)bin.units(plainOnly).forEach((item,n)->counts.merge(item,n,Integer::sum));
        return counts;
    }
}
