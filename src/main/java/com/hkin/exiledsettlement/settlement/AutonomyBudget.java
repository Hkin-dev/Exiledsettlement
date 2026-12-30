package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.blueprint.BlueprintTemplates;
import com.hkin.exiledsettlement.blueprint.PrimaryMaterials;
import com.hkin.exiledsettlement.building.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import java.util.*;

import static com.hkin.exiledsettlement.building.BuildingType.*;

/**
 * The pioneer economy must be able to commission its own sources of supply.
 * A reserve is a read-only view of real, interchangeable goods across stores.
 * It is recomputed after a payment, cancellation or reload. Nothing is minted
 * and no persistent escrow competes with the material ledger of a paid site.
 */
public final class AutonomyBudget {
    private AutonomyBudget() {}

    static final List<BuildingType> SOURCES=List.of(FARM_FIELD,TREE_FARM,MINE);

    static int preferredSide(BuildingType type) {
        return type==TREE_FARM ? 12 : 8;
    }

    // Resolve blueprints only after registry setup. Budget the preferred plot.
    // Billing itself always uses the actual dimensions, terrain and work left.
    private static final class Costs {
        static final Map<BuildingType,Map<Item,Integer>> QUOTES=quotes();
        private static Map<BuildingType,Map<Item,Integer>> quotes() {
            var result=new EnumMap<BuildingType,Map<Item,Integer>>(BuildingType.class);
            var quoted=EnumSet.copyOf(SOURCES);
            quoted.addAll(List.of(SCHOOL,RESTAURANT,TAVERN));
            for (var type:quoted) {
                int edge=preferredSide(type)-1;
                var base=type.isDynamicArea()
                        ? BlueprintTemplates.createArea(type,BlockPos.ZERO,new BlockPos(edge,0,edge),Direction.SOUTH)
                        : BlueprintTemplates.create(type,BlockPos.ZERO,Direction.SOUTH);
                result.put(type,PrimaryMaterials.apply(true,base).requirements());
            }
            return Map.copyOf(result);
        }
    }

    /** Compare the same construction prices as the order, leaving ordinary
     * operating stock for repairs, mine supports and tool components. */
    static boolean serviceBudget(TownPlan plan, BuildingType type) {
        var price=Costs.QUOTES.get(type);
        if(price==null)return false;
        int boards=Math.max(0,price.getOrDefault(Items.OAK_PLANKS,0)-plan.quantity(Items.OAK_PLANKS));
        return plan.wood-price.getOrDefault(Items.OAK_LOG,0)-Math.ceilDiv(boards,4)>=48
                && plan.stone-price.getOrDefault(Items.COBBLESTONE,0)>=plan.stoneFloor();
    }
    static boolean funded(SettlementRecord town,BuildingType type) {
        for (var b:town.buildings())
            if (b.type()==type && b.active() && !b.demolitionQueued()) return true;
        for (var site:town.formalBlueprints())
            if (site.type()==type && !site.cancellationQueued() && site.materials().ordered()) return true;
        return false;
    }

    /** A soft reserve exists only while an affordable, surveyed mill is being compared. */
    public static int sawmillIron(SettlementRecord town) {
        return funded(town,SAWMILL) ? 0 : AutonomyService.pendingIron(town);
    }

    /** Release a material as soon as its source is funded. The project that
     * starts production can spend that resource even if the initial supply is
     * too small to fund every other outstanding project at the same time. */
    private static Map<Item,Integer> needs(SettlementRecord town,BuildingType ordering,List<PublicStores.Bin> bins) {
        if (town==null || !town.natural() || !town.autonomous()) return Map.of();
        var pending=EnumSet.noneOf(BuildingType.class);
        for (var type:SOURCES) if (type!=ordering && !funded(town,type)) pending.add(type);
        var result=new LinkedHashMap<Item,Integer>();
        if(!pending.contains(TREE_FARM) && !pending.contains(MINE)){
            // Protect one known plot from lower-priority spending, such
            // as continuing the shaft. Its own order uses this stock.
            if(ordering==FARM_FIELD || ordering==MINE || ordering==TREE_FARM)return result;
            var bill=AutonomyService.foodPlot(town);
            if(bill.isEmpty())return result;
            result.putAll(bill);
            int boards=bill.getOrDefault(Items.OAK_PLANKS,0);
            if(boards>0){
                int existing=Math.min(boards,PublicStores.totals(bins,true).getOrDefault(Items.OAK_PLANKS,0));
                result.put(Items.OAK_PLANKS,existing);
                result.merge(Items.OAK_LOG,Math.ceilDiv(boards-existing,4),Integer::sum);
            }
            result.values().removeIf(n->n<=0);
            return result;
        }
        for (var type:pending) {
            var cost=Costs.QUOTES.get(type);
            if (pending.contains(TREE_FARM)) result.merge(Items.OAK_LOG,cost.getOrDefault(Items.OAK_LOG,0),Integer::sum);
            if (pending.contains(MINE)) result.merge(Items.COBBLESTONE,cost.getOrDefault(Items.COBBLESTONE,0),Integer::sum);
        }
        result.values().removeIf(n->n==0);
        return result;
    }

    /**
     * Farms and woodlots require actual growing soil. Roads and
     * general grading can wait, or use approved stone on their flexible
     * faces. Budget one surface per ordered plot, never the whole
     * depth of a foundation. In a settlement which has no such site
     * yet protect the first proposal. Once a plot opens or an extra
     * plot is cancelled, that plot no longer needs an allowance.
     * This is a spending rule on discretionary work, not a warehouse
     * withdrawal. It cannot hold up food, rescue, a private order or
     * the commissioning work itself.
     */
    public static int growingSoil(SettlementRecord town,com.hkin.exiledsettlement.terrain.TerrainProject spender) {
        if(town==null || !town.natural() || !town.autonomous() || spender==null
                || !spender.publicGround || !spender.categoryPrice() || spender.explicit
                || spender.roadReclaim || spender.bridge || spender.escapeFor!=null
                || spender.areaClearance || spender.pitFill)return 0;
        for(var id:spender.dependencies){
            var parent=town.blueprint(id);
            if(parent!=null && parent.type().isDynamicArea() && !spender.road)return 0;
        }
        int floor=0;
        for(var type:List.of(FARM_FIELD,TREE_FARM)){
            boolean planned=false;
            for(var order:town.formalBlueprints()){
                if(order.type()!=type || order.cancellationQueued())continue;
                var min=order.areaMin();
                var max=order.areaMax();
                floor+=(max.getX()-min.getX()+1)*(max.getZ()-min.getZ()+1);
                planned=true;
            }
            if(!planned && town.buildings().stream().noneMatch(b->b.active() && b.type()==type && !b.demolitionQueued()))
                floor+=preferredSide(type)*preferredSide(type);
        }
        return floor;
    }

    /** Exact soil needs no recipe. Count any genuine dirt stack, including
     * named lots, both when making the allowance and when consuming it.
     * For conversions only ordinary units feed the recipe solver. */
    public static boolean reservable(net.minecraft.world.item.ItemStack stack) {
        return stack.is(Items.DIRT) || WarehouseCrafting.plain(stack);
    }

    /** Allocate a town-wide floor once, even with many stores. */
    public static Map<Container,Map<Item,Integer>> allocate(SettlementRecord town, BuildingType ordering,
                                                           List<PublicStores.Bin> bins) {
        return allocate(town,ordering,bins,null);
    }
    public static Map<Container,Map<Item,Integer>> allocate(SettlementRecord town, BuildingType ordering,
            List<PublicStores.Bin> bins,com.hkin.exiledsettlement.terrain.TerrainProject spender) {
        var result=new IdentityHashMap<Container,Map<Item,Integer>>();
        if(town==null)return result;
        var needed=needs(town,ordering,bins);
        int soil=growingSoil(town,spender);
        if(soil>0){
            needed=new LinkedHashMap<>(needed);
            needed.merge(Items.DIRT,soil,Integer::sum);
        }
        int fuel=Math.max(0,town.community().fuelReserve);
        int wheat=Math.max(0,town.community().foodReserve);
        for(var bin:bins){
            if(fuel==0 && wheat==0 && needed.isEmpty())break;
            var held=new LinkedHashMap<Item,Integer>();
            if(needed.containsKey(Items.DIRT)){
                int gap=needed.get(Items.DIRT);
                int amount=Math.min(gap,bin.units(false).getOrDefault(Items.DIRT,0));
                if(amount>0)held.put(Items.DIRT,amount);
                if(amount==gap)needed.remove(Items.DIRT);
                else needed.put(Items.DIRT,gap-amount);
            }
            for(var lot:bin.units(true).entrySet()){
                if(lot.getKey()==Items.DIRT)continue;
                var item=lot.getKey();
                if(item==Items.COAL || item==Items.CHARCOAL){
                    int n=Math.min(fuel,lot.getValue());
                    if(n>0)held.put(item,n);
                    fuel-=n;
                }else if(item==Items.WHEAT){
                    int n=Math.min(wheat,lot.getValue());
                    if(n>0)held.put(item,n);
                    wheat-=n;
                }else if(!needed.isEmpty()){
                    for(var it=needed.entrySet().iterator();it.hasNext();){
                        var claim=it.next();
                        if(!PrimaryMaterials.matches(claim.getKey(),item))continue;
                        int n=Math.min(claim.getValue(),lot.getValue());
                        held.put(item,n);
                        if(n==claim.getValue())it.remove();
                        else claim.setValue(claim.getValue()-n);
                        break;
                    }
                }
            }
            if(!held.isEmpty())result.put(bin.box(),Map.copyOf(held));
        }
        return result;
    }
}
