package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.blueprint.BlueprintService;
import com.hkin.exiledsettlement.building.BuildingType;
import net.minecraft.world.item.Items;

/**
 * Comparable cost of alternatives which relieve the SAME shortage.
 * The score is only a ranking. It never changes the bill or promises
 * any of the future drops from clearing, fishing, harvesting or mining.
 */
final class SiteEconomy {
    private SiteEconomy(){}
    enum Need { HOME, FOOD, TIMBER, ORE, TOOLS, CAPACITY, PLANKS, EDUCATION, MEALS }
    static Need need(BuildingType type) {
        if(type.isHouse())return Need.HOME;
        return switch(type){
            case FARM_FIELD,FISHING_HUT,HUNTING_LODGE -> Need.FOOD;
            case TREE_FARM -> Need.TIMBER;
            case MINE -> Need.ORE;
            case TOOL_WORKSHOP -> Need.TOOLS;
            case SAWMILL -> Need.PLANKS;
            case WAREHOUSE -> Need.CAPACITY;
            case SCHOOL -> Need.EDUCATION;
            case RESTAURANT,TAVERN -> Need.MEALS;
            default -> throw new IllegalArgumentException("No automatic service for "+type);
        };
    }
    record Supply(int logs,int stone,int planks,int iron,int soil,int bedsNeeded) {}
    static Supply supply(TownPlan plan){
        return new Supply(plan.wood,plan.stone,plan.quantity(Items.OAK_PLANKS),plan.quantity(Items.IRON_INGOT),
                plan.quantity(Items.DIRT),Math.max(1,plan.people+1-plan.town.housingCapacity()));
    }
    private static double scarce(int n,int available) {
        if(n<=0)return 0;
        // A unit that would consume the entire stock costs up to three
        // additional units in the comparison. The real debit is unchanged.
        return n*(1.0+3.0*Math.min(1.0,n/(double)Math.max(1,available)));
    }
    static double score(Supply stock,BuildingType type,BlueprintService.AutonomousQuote price,
                        int travel,int fill,int cut) {
        if(price.state()!=BlueprintService.Admission.READY && price.state()!=BlueprintService.Admission.OCCUPIED)
            return Double.POSITIVE_INFINITY;
        var bill=price.bill();
        int boards=bill.getOrDefault(Items.OAK_PLANKS,0);
        int leftover=Math.max(0,boards-stock.planks);
        int wood=bill.getOrDefault(Items.OAK_LOG,0)+Math.ceilDiv(leftover,4);
        int stone=bill.getOrDefault(Items.COBBLESTONE,0);
        int iron=bill.getOrDefault(Items.IRON_INGOT,0);
        double cost=scarce(wood,stock.logs)+scarce(stone,stock.stone)+8*scarce(iron,stock.iron)
                + Math.min(boards,stock.planks)/4.0;
        // Compare only the part of projected bed capacity that is useful
        // today. Each clearing/installation is a separate on-site action.
        int useful=type.isHouse()? Math.max(1,Math.min(stock.bedsNeeded,type.housingLimit())):1;
        int clearing=Math.max(price.clearances(),cut);
        return (cost+scarce(fill,stock.soil)+clearing+price.installations()/4.0+travel*2.0
                +(price.state()==BlueprintService.Admission.OCCUPIED?64:0))/useful;
    }
}
