package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.building.SettlementInventoryService;
import com.hkin.exiledsettlement.building.PublicStores;
import net.minecraft.world.item.Items;
import com.hkin.exiledsettlement.blueprint.BlueprintRecord;
import com.hkin.exiledsettlement.blueprint.ConstructionPlanService;
import com.hkin.exiledsettlement.building.ConstructionOrder;
import com.hkin.exiledsettlement.settlement.AutonomyBudget;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.state.BlockState;

import java.util.*;

/**
 * A read-only view of real materials, valid for one decision on the server thread.
 * A placement, a work order and a shortage report use the same public budget.
 * Only the local reservation counts change. TerrainFill still spends the real stack.
 */
public final class FillSupply {
    public enum Source { SITE, WAREHOUSE, MISSING }
    public record Selection(BlockState state, Item item, Source source) {}

    private final ServerLevel level;
    private final SettlementRecord town;
    private final Map<Item,Integer> withdrawals = new IdentityHashMap<>();
    private final Map<TerrainProject,Map<Item,Integer>> sites = new IdentityHashMap<>();
    private record Store(Map<Item,Integer> totals, Map<Item,Integer> plain, Map<Item,Integer> reserved) {}
    private List<Store> stores;

    private FillSupply(ServerLevel level, SettlementRecord town) {
        this.level = level;
        this.town = town;
    }

    /** Public orders use only the project's own credit and physically deposited public goods.
     * No collection of resident inventories ever becomes a withdrawable store. */
    public static FillSupply publicStock(ServerLevel level, SettlementRecord town) {
        return new FillSupply(level, town);
    }

    /** Plan at most one work package without touching the world. The current
     * step gets first claim, then unfinished steps in the same order. The
     * geometry can be much larger than the loaded window. Never survey new
     * chunks or reserve another project's stock. */
    public static Map<Item,Integer> bill(ServerLevel level, SettlementRecord town, TerrainProject project,
                                         int current) {
        return bill(level,town,project,current,new LinkedHashMap<>());
    }

    private static Map<Item,Integer> bill(ServerLevel level, SettlementRecord town, TerrainProject project,
                                          int current, Map<Item,Integer> exact) {
        if (project.cancelled || project.completed || project.heightSuperseded) return Map.of();
        var order = town.blueprint(project.id);
        if (order == null || order.cancellationQueued() || order.terrainProject() != project) return Map.of();
        var supply = publicStock(level,town);
        var need = new LinkedHashMap<Item,Integer>();
        var seen = new HashSet<net.minecraft.core.BlockPos>();
        int end = Math.min(project.steps.size(), project.cursor + ConstructionPlanService.MAX_SUPPLY_PLACEMENTS);
        // Include the selected cell even when its work face is beyond the first window.
        for (int i = project.cursor - 1; i < end; i++) {
            int index = i < project.cursor ? current : i;
            if (index < project.cursor || index >= project.steps.size()) continue;
            var step = project.steps.get(index);
            var pos = step.position();
            if (!step.fill() || !level.hasChunkAt(pos) || !BuriedFillMaterials.outstanding(level,town,project,index)
                    || !seen.add(pos)) continue;
            if (index != current && TerrainService.satisfied(level.getBlockState(pos),step.target())) continue;
            var unit = supply.assign(project,step);
            if (unit.source()==Source.SITE) continue;
            need.merge(unit.item(),1,Integer::sum);
            if (!project.categoryPrice() && BuriedFillMaterials.flexible(level,town,project,step)) exact.merge(unit.item(),1,Integer::sum);
        }
        return need;
    }

    /** Rigid soil belongs to a particular commissioned plot. The excavation
     * and its replacement are two steps at one position. A layer of sand
     * still in place does not mean that the growing soil is supplied.
     * Count each open surface once, drawing the project's balance first,
     * then sharing one public allowance among all the projects. */
    public record SoilGap(BlueprintRecord order, int count) {}
    public static SoilGap soilGap(ServerLevel level, SettlementRecord town, List<BlueprintRecord> orders) {
        if (orders.isEmpty() || SettlementInventoryService.hasCreativeSupply(level,town)) return null;
        var supply=publicStock(level,town);
        var seen=new HashSet<net.minecraft.core.BlockPos>();
        for (var order:orders) {
            int shortfall=0;
            for (var project:town.terrain().dependingOn(order.id())) {
                if (project.completed || project.cancelled || project.heightSuperseded || project.road
                        || project.publicGround || project.bridge || project.areaClearance || project.pitFill) continue;
                var site=town.blueprint(project.id);
                if (site==null || site.cancellationQueued() || site.terrainProject()!=project) continue;
                for (int i=project.cursor;i<project.steps.size();i++) {
                    var step=project.steps.get(i);
                    var pos=step.position();
                    if (!step.target().is(net.minecraft.world.level.block.Blocks.DIRT)
                            || !level.hasChunkAt(pos) || !BuriedFillMaterials.outstanding(level,town,project,i)
                            || TerrainService.satisfied(level.getBlockState(pos),step.target())
                            || BuriedFillMaterials.flexible(level,town,project,step) || !seen.add(pos)) continue;
                    if (supply.assign(project,step).source()==Source.MISSING) shortfall++;
                }
            }
            if (shortfall>0) return new SoilGap(order,shortfall);
        }
        return null;
    }

    /** Dispatch must use the same material rule as purchasing. Unavailable
     * palette choices cannot fall back to converting an unrelated stone. */
    public static boolean canFund(ServerLevel level, SettlementRecord town, BlueprintRecord site, TerrainProject.Step step) {
        return unfunded(level,town,site,step)==null;
    }
    private static Item unfunded(ServerLevel level, SettlementRecord town, BlueprintRecord site,
                                 TerrainProject.Step step) {
        var project=site.terrainProject();
        var unit=publicStock(level,town).assign(project,step);
        if(unit.source()!=Source.MISSING || SettlementInventoryService.hasCreativeSupply(level,town))return null;
        if(project.categoryPrice() || !BuriedFillMaterials.flexible(level,town,project,step))
            if(ConstructionOrder.canFund(level,town,site,unit.item(),1))return null;
        return unit.item();
    }
    /** For an explicit inspection only. A single cell's real shortage is useful
     * at the bridge end. Never add these independent quotes as a shopping list. */
    public static String firstShortage(ServerLevel level,SettlementRecord town,TerrainProject project){
        if(project.cancelled || project.completed || project.heightSuperseded)return "";
        var site=town.blueprint(project.id);
        if(site==null || site.terrainProject()!=project || site.cancellationQueued())return "";
        int end=Math.min(project.steps.size(),project.cursor+ConstructionPlanService.MAX_SUPPLY_PLACEMENTS);
        for(int i=project.cursor;i<end;i++){
            var step=project.steps.get(i);
            var pos=step.position();
            if(!step.fill() || !level.hasChunkAt(pos) || !BuriedFillMaterials.outstanding(level,town,project,i)
                    || TerrainService.satisfied(level.getBlockState(pos),step.target()))continue;
            var missing=unfunded(level,town,site,step);
            if(missing!=null)return "缺"+BuriedFillMaterials.materialLabel(level,town,project,step,missing)
                    +" @ "+pos.toShortString();
        }
        return "";
    }

    /** Pay actual surveyed fills in batches. A saved balance is used before
     * asking for another batch. Partial transfers leave only the unpaid work
     * outstanding. A failed placement returns the same item to this order. */
    public static boolean fund(ServerLevel level, SettlementRecord town, BlueprintRecord order, int index, Item item) {
        var project=order.terrainProject();
        if (project==null || order.cancellationQueued() || town.blueprint(order.id())!=order
                || project.cancelled || project.completed || project.heightSuperseded
                || index < project.cursor || index>=project.steps.size() || !project.steps.get(index).fill()
                || project.finished.get(index) || project.abandoned.get(index)) return false;
        if (order.materials().count(level,item)>0 || SettlementInventoryService.hasCreativeSupply(level,town)) return true;
        // Prepaid player bridges keep their original surveyed price.
        if (order.materials().ordered()) return ConstructionOrder.fund(level,town,order,item,1);
        var exact=new LinkedHashMap<Item,Integer>();
        var unpaid=bill(level,town,project,index,exact);
        if (!unpaid.containsKey(item)) return false;
        ConstructionOrder.supplyAvailable(level,town,order,unpaid,exact);
        return order.materials().count(level,item)>0;
    }

    private List<Store> stores() {
        if (stores != null) return stores;
        var bins=PublicStores.open(level,town);
        var reserve=AutonomyBudget.allocate(town,null,bins);
        stores=bins.stream().map(b->new Store(b.units(false),b.units(true),
                reserve.getOrDefault(b.box(),Map.of()))).toList();
        return stores;
    }

    /** Exact stacks retain their components. Conversion consumes only
     * ordinary variants, exactly as in ConstructionOrder.transfer. */
    public int availableGravel() {
        int count=0;
        for(var store:stores())count+=Math.max(0,store.totals.getOrDefault(Items.GRAVEL,0)-store.reserved.getOrDefault(Items.GRAVEL,0));
        return Math.max(0,count-withdrawals.getOrDefault(Items.GRAVEL,0));
    }
    public int availableStone() {
        int count=0;
        for(var store:stores())for(var e:store.totals.entrySet()){
            var item=e.getKey();
            if(!com.hkin.exiledsettlement.blueprint.CivilMaterials.stone(item))continue;
            int units=item==Items.COBBLESTONE?e.getValue():store.plain.getOrDefault(item,0);
            count+=Math.max(0,units-store.reserved.getOrDefault(item,0));
        }
        for(var e:withdrawals.entrySet())
            if(com.hkin.exiledsettlement.blueprint.CivilMaterials.stone(e.getKey()))count-=e.getValue();
        return Math.max(0,count);
    }

    boolean available(TerrainProject project,Item item) {
        if(project.categoryPrice() && com.hkin.exiledsettlement.blueprint.CivilMaterials.stone(item))
            return availableStone()>0;
        return available(item,item==Items.DIRT ? AutonomyBudget.growingSoil(town,project) : 0);
    }
    boolean available(Item item){return available(item,0);}
    private boolean available(Item item,int allowance) {
        int needed = withdrawals.getOrDefault(item,0)+allowance;
        for (var store : stores()) {
            needed -= Math.max(0,store.totals.getOrDefault(item,0) - store.reserved.getOrDefault(item,0));
            if (needed < 0) return true;
        }
        return false;
    }

    /** Rigid requirements (for instance farmland) have first claim on their exact materials. */
    public void reserve(Item item, int count) {
        if (count <= 0) return;
        withdrawals.merge(item,count,Integer::sum);
    }

    public Map<Item,Integer> site(TerrainProject project) {
        return sites.computeIfAbsent(project, p -> {
            var blueprint = town.blueprint(p.id);
            if (blueprint == null || blueprint.terrainProject() != p || blueprint.cancellationQueued()
                    || blueprint.materials().empty()) return Map.of();
            return new IdentityHashMap<>(blueprint.materials().balance(level));
        });
    }

    /** Assign one physical unit before computing a purchase by item type.
     * Otherwise a single paid brick could mask all later requests for stone. */
    public Selection assign(TerrainProject project, TerrainProject.Step step) {
        var paid = site(project);
        var state = BuriedFillMaterials.select(level,town,project,step,this,paid);
        var item = project.input(state);
        if (paid.getOrDefault(item,0)>0) {
            paid.merge(item,-1,Integer::sum);
            return new Selection(state,item,Source.SITE);
        }
        if (!available(project,item)) return new Selection(state,item,Source.MISSING);
        reserve(item,1);
        return new Selection(state,item,Source.WAREHOUSE);
    }
}
