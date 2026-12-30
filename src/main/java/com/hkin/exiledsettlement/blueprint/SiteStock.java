package com.hkin.exiledsettlement.blueprint;

import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import java.util.*;

/** Items held exclusively by one order. The price key may differ from the actual log/stone variant. */
public final class SiteStock {
    /** A lot never changes payer when variants merge, a step is vetoed or a save is reloaded. */
    public record Portion(UUID warehouse,ItemStack stack) {}
    public enum ReturnStatus {
        PENDING("尚未尝试"), FULL("可用仓储已满"), UNLOADED("仓储所在区块未加载"),
        MISSING("原仓已拆除或没有公共仓储"), BLOCKED("仓储停用或处在危险区"),
        REFUSED("仓储规则拒收"), REVIEW("工程存档待核对");
        public final String message;
        ReturnStatus(String message){this.message=message;}
    }
    private ReturnStatus status=ReturnStatus.PENDING;
    public ReturnStatus returnStatus(){return status;}
    private final Map<Item,Deque<Portion>> bins = new LinkedHashMap<>();
    private final Map<Item,Integer> counts = new IdentityHashMap<>();
    private HolderLookup.Provider registry;
    private CompoundTag pending;
    private boolean ordered;
    private UUID owner;
    public SiteStock forSite(UUID id) { owner=id;return this; }
    public UUID owner(){return owner;}
    public void recordSpent(ServerLevel level,SettlementRecord town,UUID worker){
        bind(level);
        for(var list:bins.values())for(var part:list)
            town.ledger().record(TownLedger.Flow.BUILD,worker,owner,part.stack.getItem(),part.stack.getCount());
    }

    public boolean ordered() { return ordered; }
    public void markOrdered() { ordered = true; }
    public boolean empty() { return pending == null && bins.isEmpty(); }

    public void add(ServerLevel level, Item key, ItemStack goods) {
        add(level,key,goods,null);
    }

    public void add(ServerLevel level, Item key, ItemStack goods, UUID warehouse) {
        if (goods.isEmpty()) return;
        bind(level);
        var queue=bins.computeIfAbsent(key,k->new ArrayDeque<>());
        var last=queue.peekLast();
        if (last!=null && Objects.equals(warehouse,last.warehouse)
                && ItemStack.isSameItemSameComponents(last.stack,goods)
                && last.stack.getCount()+goods.getCount()<=last.stack.getMaxStackSize())
            last.stack.grow(goods.getCount());
        else queue.addLast(new Portion(warehouse,goods.copy()));
        counts.merge(key,goods.getCount(),Integer::sum);
    }

    /** The unpaid part of this order only. Surplus stays here until an actual refund. */
    public int shortfall(ServerLevel level, Item key, int price) {
        return key == null || price <= 0 ? 0 : Math.max(0,price - count(level,key));
    }

    /** Count physical variants, never the price keys used to install them. */
    public Map<Item,Integer> goods(ServerLevel level) {
        bind(level);
        var result=new LinkedHashMap<Item,Integer>();
        for(var bin:bins.values())for(var part:bin)
            if(!part.stack.isEmpty())result.merge(part.stack.getItem(),part.stack.getCount(),Integer::sum);
        return Collections.unmodifiableMap(result);
    }
    public Map<Item,Integer> balance(ServerLevel level) {
        bind(level);
        return Map.copyOf(counts);
    }

    public int count(ServerLevel level, Item key) {
        bind(level);
        return counts.getOrDefault(key,0);
    }

    /** One placement can cost several pieces, possibly from different stacks. */
    public List<ItemStack> take(ServerLevel level, Item key, int amount) {
        return takeLots(level,key,amount).stream().map(Portion::stack).toList();
    }

    public List<Portion> takeLots(ServerLevel level,Item key,int amount) {
        if (key == null || amount <= 0 || count(level,key) < amount) return List.of();
        var result = new ArrayList<Portion>();
        var queue = bins.get(key);
        counts.merge(key,-amount,Integer::sum);
        while (amount > 0) {
            var first = queue.getFirst();
            var part = first.stack.split(amount);
            amount -= part.getCount();
            result.add(new Portion(first.warehouse,part));
            if (first.stack.isEmpty()) queue.removeFirst();
        }
        if (queue.isEmpty()) { bins.remove(key); counts.remove(key); }
        return result;
    }

    /** Restore the previous spending order as well as the physical goods. */
    public void restore(ServerLevel level, Item key, List<Portion> taken) {
        if(taken.isEmpty())return;
        bind(level);
        var queue=bins.computeIfAbsent(key,k->new ArrayDeque<>());
        for(var part:taken.reversed()) {
            if(part.stack.isEmpty())continue;
            var next=queue.peekFirst();
            if(next!=null && Objects.equals(part.warehouse,next.warehouse)
                    && ItemStack.isSameItemSameComponents(part.stack,next.stack)
                    && next.stack.getCount()+part.stack.getCount()<=next.stack.getMaxStackSize())
                next.stack.grow(part.stack.getCount());
            else queue.addFirst(new Portion(part.warehouse,part.stack.copy()));
            counts.merge(key,part.stack.getCount(),Integer::sum);
        }
    }

    public void transfer(ServerLevel level, SiteStock target) {
        bind(level);
        bins.forEach((key,queue)->queue.forEach(part->target.add(level,key,part.stack,part.warehouse)));
        bins.clear();
        counts.clear();
    }

    public void load(CompoundTag tag) {
        if (tag.isEmpty()) return;
        if (tag.getInt("Version") != 1) throw new IllegalArgumentException("Unsupported construction stock");
        ordered = tag.getBoolean("Ordered");
        if(tag.hasUUID("Order"))owner=tag.getUUID("Order");
        if(tag.contains("ReturnStatus"))try{status=ReturnStatus.valueOf(tag.getString("ReturnStatus"));}
        catch(IllegalArgumentException ignored){status=ReturnStatus.PENDING;}
        if (!tag.getList("Items",Tag.TAG_COMPOUND).isEmpty()) pending = tag.copy();
    }

    private void bind(ServerLevel level) {
        registry = level.registryAccess();
        if (pending == null) return;
        var saved = pending.getList("Items",Tag.TAG_COMPOUND);
        var restored = new SiteStock();
        for (int i=0;i<saved.size();i++) {
            var row=saved.getCompound(i);
            var key=BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(row.getString("Price"))).orElseThrow();
            var goods=ItemStack.parse(registry,row.getCompound("Goods")).orElseThrow();
            restored.add(level,key,goods,row.hasUUID("Warehouse")?row.getUUID("Warehouse"):null);
        }
        pending=null;
        bins.putAll(restored.bins);
        counts.putAll(restored.counts);
    }

    public CompoundTag save() {
        if (pending != null) return pending.copy();
        var tag=new CompoundTag();
        tag.putInt("Version",1);
        tag.putBoolean("Ordered",ordered);
        if(owner!=null)tag.putUUID("Order",owner);
        if(status!=ReturnStatus.PENDING)tag.putString("ReturnStatus",status.name());
        var list=new ListTag();
        bins.forEach((key,queue)->queue.forEach(part->{
            var row=new CompoundTag();
            row.putString("Price",BuiltInRegistries.ITEM.getKey(key).toString());
            if(part.warehouse!=null)row.putUUID("Warehouse",part.warehouse);
            row.put("Goods",part.stack.save(registry));
            list.add(row);
        }));
        tag.put("Items",list);
        return tag;
    }

    /** Never discard a pending refund because the originating store has filled or disappeared. */
    public boolean refund(ServerLevel level, SettlementRecord settlement) {
        if (empty()) return true;
        if (!settlement.construction.clear()) {
            status=ReturnStatus.REVIEW;
            return false;
        }
        bind(level);
        var stores=settlement.buildings().stream().filter(b->b.type().isStorage()).toList();
        boolean changed=false;
        var prior=status;
        status=ReturnStatus.PENDING;
        for (var key : List.copyOf(bins.keySet())) {
            var queue=bins.get(key);
            for(var cursor=queue.iterator();cursor.hasNext();) {
                var part=cursor.next();
                var stack=part.stack;
                var original=part.warehouse==null?null:settlement.building(part.warehouse);
                var obstacle=ReturnStatus.MISSING;
                // Try the store of origin before offering the remainder to
                // the rest of this town. A blocked lot never hides another.
                for(int pass=0;pass<=stores.size() && !stack.isEmpty();pass++){
                    var store=pass==0?original:stores.get(pass-1);
                    if(store==null || pass>0 && store==original || !store.type().isStorage())continue;
                    if(!PublicStores.eligible(level,settlement,store)){
                        if(store==original || obstacle==ReturnStatus.MISSING && store.active())
                            obstacle=!store.active() || store.demolitionQueued()?ReturnStatus.MISSING
                                    :!level.hasChunkAt(store.position())?ReturnStatus.UNLOADED:ReturnStatus.BLOCKED;
                        continue;
                    }
                    ItemStack remaining;
                if(WarehouseStock.applies(store)){
                    var bulk=store.warehouseStock().bind(level);
                    bulk.attachLedger(level,store);
                    remaining=bulk.insert(stack);
                }else{
                    var boxes=WarehouseInventoryService.physicalContainers(level,store).stream()
                            .filter(b->!settlement.community().danger(b.position())).toList();
                    try(var receipt=settlement.construction.storage(level,settlement,owner,
                            boxes.stream().map(WarehouseInventoryService.ContainerAt::position).toList())){
                        if(!receipt.ready()){
                            status=ReturnStatus.REVIEW;
                            SettlementSavedData.get(level).touch();
                            return false;
                        }
                        remaining=store.accepts(stack)?WarehouseInventoryService.insertBoxes(boxes,stack):stack.copy();
                        if(remaining.getCount()!=stack.getCount())receipt.commit();
                    }
                }
                    int moved=stack.getCount()-remaining.getCount();
                    if (moved>0) {
                        changed=true;
                        settlement.ledger().record(TownLedger.Flow.REFUND,null,owner,stack.getItem(),moved);
                        counts.merge(key,-moved,Integer::sum);
                        stack.shrink(moved);
                    }
                    if(!stack.isEmpty() && (store==original || original==null))
                        obstacle=WarehouseStock.applies(store)
                                ? (store.warehouseStock().room()==0?ReturnStatus.FULL:ReturnStatus.REFUSED)
                                : !store.accepts(stack)?ReturnStatus.REFUSED
                                : WarehouseInventoryService.loadedContainers(level,store).isEmpty()
                                ? ReturnStatus.UNLOADED:ReturnStatus.FULL;
                }
                if(stack.isEmpty())cursor.remove();
                else if(status==ReturnStatus.PENDING)status=obstacle;
            }
            if(queue.isEmpty()){bins.remove(key);counts.remove(key);}
        }
        if(changed)CommunityStock.invalidate(level,settlement);
        if(changed || prior!=status)SettlementSavedData.get(level).touch();
        return empty();
    }
}
