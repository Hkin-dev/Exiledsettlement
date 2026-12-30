package com.hkin.exiledsettlement.building;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.fortification.WallJunctions;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.*;
import java.util.*;

/** Authoritative construction accounting. Preview and commit use the same finite public stores. */
public final class ConstructionOrder {
    private ConstructionOrder() {}

    public static Map<Item,Integer> bill(ServerLevel level, BuildingBlueprintTemplate template) {
        return bill(level,template,false);
    }

    public static Map<Item,Integer> bill(ServerLevel level, BuildingBlueprintTemplate template, boolean loadedOnly) {
        var bill = new LinkedHashMap<Item,Integer>();
        for (var p:template.placements()) {
            if (p.mode()==BlueprintPlacementMode.CLEARANCE || p.material()==null && !FarmConstructionSequence.applies(template)) continue;
            if (loadedOnly && (!level.hasChunkAt(p.position()) || BlueprintPlacementGroups.isPaired(p.state())
                    && !level.hasChunkAt(BlueprintPlacementGroups.partnerPosition(p)))) continue;
            if (!BlueprintPlacementGroups.isPrimary(p.state())
                    || WallJunctions.reference(template,p.position())
                    || (BlueprintPlacementGroups.isPaired(p.state()) ? BlueprintPlacementGroups.satisfied(level,template,p)
                    : BlueprintService.placementSatisfied(level,template,p))) continue;
            if (IrrigationConstructionService.applies(template,p)) {
                for (var item:IrrigationConstructionService.remainingMaterials(level,template,p))
                    bill.merge(item,1,Integer::sum);
                continue;
            }
            var step = FarmConstructionSequence.stage(level,template,p);
            if (step.material()!=null && step.material()!=Items.AIR && step.materialCount()>0)
                bill.merge(step.material(),step.materialCount(),Integer::sum);
        }
        return bill;
    }

    private static final class Source {
        final Container box;
        final net.minecraft.core.BlockPos position;
        final java.util.UUID warehouse;
        final WarehouseStock bulk;
        final long revision;
        final List<ItemStack> before=new ArrayList<>();
        List<ItemStack> after=new ArrayList<>();
        boolean changed;
        Map<Item,Integer> reserved=Map.of();
        Map<Item,Integer> free=Map.of();
        void reserve(Map<Item,Integer> held) {
            if (held.isEmpty()) return;
            reserved=held;
            free=new IdentityHashMap<>();
            held.forEach((item,n)->free.put(item,-n));
            for (var stack:before)
                if (held.containsKey(stack.getItem()) && AutonomyBudget.reservable(stack))
                    free.merge(stack.getItem(),stack.getCount(),Integer::sum);
        }
        int allowed(ItemStack stack,int requested) {
            int count=Math.min(requested,stack.getCount());
            if (free.containsKey(stack.getItem()) && AutonomyBudget.reservable(stack)) {
                int left=Math.max(0,free.get(stack.getItem()));
                count=Math.min(left,count);
                free.put(stack.getItem(),left-count);
            }
            return count;
        }
        Source(PublicStores.Bin bin) {
            warehouse=bin.building().id();
            position=bin.at();
            var box=bin.box();
            this.box=box;
            bulk=box instanceof WarehouseStock b ? b : null;
            revision=bulk==null ? 0 : bulk.revision();
            for(int slot=0;slot<box.getContainerSize();slot++) {
                var stack=box.getItem(slot);
                if (bulk!=null && stack.isEmpty()) continue;
                before.add(stack.copy());
                after.add(stack.copy());
            }
        }
        boolean current() {
            if (!changed) return true;
            if (bulk!=null) return bulk.revision()==revision
                    && after.stream().mapToLong(ItemStack::getCount).sum()<=WarehouseStock.CAPACITY
                    && after.stream().allMatch(s->s.isEmpty() || s.getCount()<=s.getMaxStackSize());
            if (box.getContainerSize()!=before.size()) return false;
            for (int i=0;i<before.size();i++) if (!ItemStack.matches(before.get(i),box.getItem(i))) return false;
            return true;
        }
        void write(boolean undo) {
            if (!changed) return;
            var list=undo ? before : after;
            if (bulk!=null) {
                if (!bulk.commitCraft(undo ? bulk.revision() : revision,list.stream().filter(s->!s.isEmpty()).toList()))
                    throw new IllegalStateException("Construction stock changed during commit");
            } else {
                for (int i=0;i<list.size();i++) if (!ItemStack.matches(before.get(i),after.get(i)))
                    box.setItem(i,list.get(i).copy());
                box.setChanged();
            }
        }
    }

    /** A null destination is a dry run. Physical legacy wagons support direct withdrawal only. */
    public static Map<Item,Integer> withdraw(ServerLevel level, SettlementRecord town,
                                             Map<Item,Integer> bill, SiteStock destination) {
        return withdraw(level,town,bill,destination,null);
    }

    public static Map<Item,Integer> withdraw(ServerLevel level, SettlementRecord town,
                                             Map<Item,Integer> bill, SiteStock destination, BuildingType project) {
        return transfer(level,town,bill,Map.of(),destination,project,null,false);
    }

    /** Exact units are a subset of the total. A selected terrain block is physical
     * stock. It must not acquire the wider family of a building's price token. */
    public static Map<Item,Integer> shortages(ServerLevel level, SettlementRecord town,
                                               Map<Item,Integer> bill, Map<Item,Integer> exact) {
        return transfer(level,town,bill,exact,null,null,null,false);
    }

    /** A surveyed earthwork may start with less than the full price. Every acquired
     * unit is owned by this project, including unused units saved across a restart. */
    public static Map<Item,Integer> supplyAvailable(ServerLevel level, SettlementRecord town,
                                                    BlueprintRecord site, Map<Item,Integer> unpaid, Map<Item,Integer> exact) {
        if (town.blueprint(site.id())!=site || site.cancellationQueued() || site.terrainProject()==null)
            return unpaid;
        return transfer(level,town,unpaid,exact,site.materials(),null,site.terrainProject(),true);
    }

    private static Map<Item,Integer> transfer(ServerLevel level, SettlementRecord town,
                                               Map<Item,Integer> bill, Map<Item,Integer> exact, SiteStock destination,
                                               BuildingType project, com.hkin.exiledsettlement.terrain.TerrainProject spender, boolean partial) {
        if (bill.isEmpty()) return Map.of();
        if (!town.construction.clear() && destination!=null) return bill;
        var bins=PublicStores.open(level,town);
        if(PublicStores.creative(town,bins))return Map.of();
        var budget=AutonomyBudget.allocate(town,project,bins,spender);
        var sources=new ArrayList<Source>();
        for(var bin:bins){
            var source=new Source(bin);
            source.reserve(budget.getOrDefault(bin.box(),Map.of()));
            sources.add(source);
        }
        var remaining=new LinkedHashMap<>(bill);
        var paid=new SiteStock();
        var unavailable=new LinkedHashMap<Item,Integer>();
        // Exact goods first, then plain variants. Keep the real goods for refunds.
        for (boolean variants:new boolean[]{false,true}) {
            for(var entry:remaining.entrySet()) {
                Item item=entry.getKey();
                if (variants && item!=Items.OAK_LOG && item!=Items.COBBLESTONE) continue;
                int missing=entry.getValue();
                for (var source:sources) {
                    if (missing<=0) break;
                    for (var stack:source.after) {
                        if (missing<=0) break;
                        if (stack.isEmpty() || !(variants ? PrimaryMaterials.matches(item,stack.getItem())
                                && WarehouseCrafting.plain(stack) : stack.is(item))) continue;
                        int allowed=source.allowed(stack,missing);
                        if (allowed<=0) continue;
                        var part=stack.split(allowed);
                        missing-=part.getCount();
                        paid.add(level,item,part,source.warehouse);
                        source.changed=true;
                    }
                }
                if (!variants && missing>0) {
                    int delivered=entry.getValue()-missing;
                    int physical=Math.max(0,exact.getOrDefault(item,0)-delivered);
                    if (physical>0) {
                        unavailable.put(item,physical);
                        missing-=physical;
                    }
                }
                entry.setValue(missing);
            }
        }
        // Each recipe spends the remainder of the same simulation, including its byproducts.
        for (var entry:remaining.entrySet()) {
            var item=entry.getKey();
            int missing=entry.getValue();
            for (var source:sources) {
                if (missing<=0) break;
                if (source.bulk==null) continue;
                var protectedItems=source.reserved;
                source.after=source.after.stream().filter(s->!s.isEmpty()).toList();
                while (missing>0) {
                    int high=Math.min(missing,item.getDefaultMaxStackSize()),low=0;
                    var best=WarehouseCrafting.plan(level,source.after,item,high,protectedItems);
                    if (best!=null) low=high;
                    else high--;
                    while (low<high) {
                        int n=(low+high+1)/2;
                        var plan=WarehouseCrafting.plan(level,source.after,item,n,protectedItems);
                        if (plan==null) high=n-1;
                        else {low=n;best=plan;}
                    }
                    if (best==null || low==0) break;
                    source.after=best.remaining();
                    paid.add(level,item,best.output(),source.warehouse);
                    source.changed=true;
                    missing-=low;
                }
            }
            entry.setValue(missing);
        }
        unavailable.forEach((item,n)->remaining.merge(item,n,Integer::sum));
        remaining.values().removeIf(n->n<=0);
        if (destination==null || paid.empty() || !partial && !remaining.isEmpty()) return remaining;
        if (!sources.stream().allMatch(Source::current)) return bill;
        for(var bin:bins)bin.observeTransfer(level);
        var physical=sources.stream().filter(s->s.changed && s.bulk==null).map(s->s.position).toList();
        try(var stores=town.construction.storage(level,town,destination.owner(),physical)){
            if(!stores.ready())return bill;
            var touched=new ArrayList<Source>();
            try {
                for(var source:sources){
                    if(!source.changed)continue;
                    if(!source.current())throw new IllegalStateException("Construction inventory changed during payment");
                    touched.add(source);
                    source.write(false);
                }
            }catch(RuntimeException ex){
                // A physical box can notify neighbours on the first slot write.
                // Include that box, even if the remaining writes never ran.
                for(var source:touched.reversed()){
                    try{source.write(true);}
                    catch(RuntimeException rollback){stores.commit();ex.addSuppressed(rollback);}
                }
                throw ex;
            }
            stores.commit();
        }
        // Log the real outflow, including log-to-board conversions, only
        // after all stores have committed. Site spending is a separate event.
        var debit=new IdentityHashMap<Item,Integer>();
        for(var source:sources) if(source.changed){
            for(var stack:source.before)if(!stack.isEmpty())debit.merge(stack.getItem(),stack.getCount(),Integer::sum);
            for(var stack:source.after)if(!stack.isEmpty())debit.merge(stack.getItem(),-stack.getCount(),Integer::sum);
        }
        debit.forEach((item,n)->town.ledger().record(n>0?TownLedger.Flow.ALLOCATE:TownLedger.Flow.BYPRODUCT,
                null,destination.owner(),item,Math.abs(n)));
        paid.transfer(level,destination);
        CommunityStock.invalidate(level,town);
        SettlementSavedData.get(level).touch();
        return remaining;
    }

    /** Use exactly the same unpaid amount and public sources at dispatch and installation.
     * An ordered cell never charges a worker or another order, even after a world change. */
    public static boolean canFund(ServerLevel level, SettlementRecord town, BlueprintRecord site, Item item, int count) {
        return supply(level,town,site,item,count,null);
    }

    public static boolean fund(ServerLevel level, SettlementRecord town, BlueprintRecord site, Item item, int count) {
        return supply(level,town,site,item,count,site.materials());
    }

    private static boolean supply(ServerLevel level, SettlementRecord town, BlueprintRecord site,
                                  Item item, int count, SiteStock destination) {
        if(!town.construction.clear())return false;
        int missing=site.materials().shortfall(level,item,count);
        return missing==0 || transfer(level,town,Map.of(item,missing),Map.of(),destination,null,
                site.terrainProject(),false).isEmpty();
    }

    /** A complete, indivisible repair or mine action. The temporary receipt retains
     * the exact goods until the world edit succeeds, including named stacks. */
    public static final class Charge implements AutoCloseable {
        private final ServerLevel level;
        private final SettlementRecord town;
        private final SiteStock receipt;
        private final UUID worker;
        private final boolean ready;
        private boolean closed;

        private Charge(ServerLevel level, SettlementRecord town, UUID worksite, UUID worker, Item item, int count) {
            this.receipt = new SiteStock().forSite(worksite);
            this.worker = worker;
            this.level=level;
            this.town=town;
            ready=town.construction.clear() && (item==null || item==Items.AIR || count<=0
                    || withdraw(level,town,Map.of(item,count),receipt).isEmpty());
        }

        public boolean ready() { return ready && !closed; }
        public void commit() {
            if (!ready()) throw new IllegalStateException("No payment reserved");
            receipt.recordSpent(level,town,worker);
            closed=true;
        }
        @Override public void close() {
            if (closed) return;
            closed=true;
            if (!receipt.empty()) town.refundConstruction(level,receipt);
        }
    }

    public static Charge reserve(ServerLevel level, SettlementRecord town, UUID worksite, UUID worker, Item item, int count) {
        return new Charge(level,town,worksite,worker,item,count);
    }

    public static boolean available(ServerLevel level, SettlementRecord town, Item item, int count) {
        return item==null || item==Items.AIR || count<=0 ||
                withdraw(level,town,Map.of(item,count),null).isEmpty();
    }

    /** Extra access is never a prerequisite for ordering the building. Reuse returned scaffolds first. */
    public static boolean ensureAccess(ServerLevel level, SettlementRecord town, BlueprintRecord site, Item item) {
        if(!town.construction.clear())return false;
        var stock=site.accessStock();
        if (stock.count(level,item)>0 || SettlementInventoryService.hasCreativeSupply(level,town)) return true;
        if (withdraw(level,town,Map.of(item,1),stock).isEmpty()) return true;
        if (item!=Items.SCAFFOLDING) return false;
        // Same project recipe as WorkerScaffoldCrafting. No personal inventory or trip to storage.
        var ingredients = new SiteStock().forSite(site.id());
        if (!withdraw(level,town,Map.of(Items.STICK,6),ingredients).isEmpty()) return false;
        ingredients.recordSpent(level,town,null);
        stock.add(level,item,new ItemStack(item));
        return true;
    }
}
