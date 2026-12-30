package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.building.BuildingRecord;
import com.hkin.exiledsettlement.building.PublicStores;
import com.hkin.exiledsettlement.citizen.CitizenRecord;
import com.hkin.exiledsettlement.settlement.CommunityCookingService.Recipe;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.*;

/** One supply test for investment, staffing, assignment and actual withdrawals.
 * Proposals are never reservations. An unfinished cook owns only the goods
 * physically taken, and only a completed delivery makes food public. */
final class KitchenPlan {
    private final SettlementRecord town;
    private final FoodSupply supply;
    private final Map<Item,Integer> plain;
    private final int heat;
    private final Map<String,Integer> expected=new HashMap<>();
    private final Map<String,Integer> promised=new HashMap<>();
    private int waitingFood,waitingFuel;
    private final boolean automatic;

    KitchenPlan(TownPlan plan) {
        this(plan.level,plan.town,plan.supply,plan.stock,null,true);
    }
    static KitchenPlan current(ServerLevel level,SettlementRecord town,CitizenRecord cook) {
        var building=town.building(cook.workBuildingId());
        return new KitchenPlan(level,town,FoodSupply.read(level,town),
                PublicStores.totals(PublicStores.open(level,town),true),cook,
                town.autonomous() && !cook.hasManualAssignment() && building!=null && building.allowsAutomaticTarget());
    }
    private KitchenPlan(ServerLevel level,SettlementRecord town,FoodSupply supply,Map<Item,Integer> plain,
                        CitizenRecord visitor,boolean automatic) {
        this.town=town;
        this.supply=supply;
        this.plain=plain;
        this.automatic=automatic;
        heat=town.autonomous()?Math.max(town.community().fuelReserve,FoodSupply.heatingReserve(level,town,0))
                :town.community().fuelReserve;
        for(var cook:town.citizens()){
            var life=cook.life();
            if(!cook.alive() || cook==visitor || !life.task.startsWith("cook:"))continue;
            expected.merge(life.cookingOutput,life.cookingOutputCount,Integer::sum);
            if(life.cookingStage<2)waitingFuel++;
            if(life.cookingStage==0){
                var key=net.minecraft.resources.ResourceLocation.tryParse(life.cookingInput);
                if(key==null)continue;
                var item=BuiltInRegistries.ITEM.get(key);
                int missing=Math.max(0,life.cookingInputCount-cook.availableItemCount(item));
                promised.merge(life.cookingInput,missing,Integer::sum);
                if(CommunityLifeService.food(new ItemStack(item)))waitingFood+=missing;
            }
        }
    }
    static boolean engaged(SettlementRecord town, BuildingRecord kitchen) {
        return town.citizens().stream().anyMatch(c->c.alive() && c.life().task.startsWith("cook:")
                && kitchen.id().equals(c.life().destination));
    }
    private static String id(Item item){return BuiltInRegistries.ITEM.getKey(item).toString();}
    private int stock(Item item){return plain.getOrDefault(item,0);}
    boolean fuel(int count) {
        return stock(Items.COAL)+stock(Items.CHARCOAL)-waitingFuel-count>=heat;
    }
    boolean ingredient(Item item,int count) {
        int free=stock(item)-promised.getOrDefault(id(item),0)-supply.sowing().publicNeed().getOrDefault(item,0);
        if(free<count)return false;
        if(!CommunityLifeService.food(new ItemStack(item)))return true;
        return supply.units()-waitingFood-count>=town.community().foodReserve;
    }
    /** New construction requires a repeatable input and an improvement
     * over eating it raw. An existing cook may also use donated stock. */
    Recipe choose(List<Recipe> recipes,boolean investment){
        if(town.community().mealTarget<=0 || !fuel(1))return null;
        int best=0;
        Recipe chosen=null;
        for(var r:recipes){
            if(stock(r.output())+expected.getOrDefault(id(r.output()),0)>=town.community().mealTarget
                    || !ingredient(r.input(),r.inputCount()))continue;
            int gain=TownLedger.usableNutrition(new ItemStack(r.output()))*r.outputCount()
                    -TownLedger.usableNutrition(new ItemStack(r.input()))*r.inputCount();
            if(!automatic)return r;
            if(investment && (!town.ledger().replenished(r.input(),r.inputCount())
                    || !ingredient(r.input(),2*r.inputCount()) || !fuel(2)))continue;
            if(gain>best){chosen=r;best=gain;}
        }
        return chosen;
    }
}
