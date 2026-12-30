package com.hkin.exiledsettlement.settlement;

import com.google.gson.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.citizen.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import net.minecraft.world.phys.Vec3;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import com.hkin.exiledsettlement.blueprint.BlueprintTemplates;
import java.util.*;

/** Assigned chefs use real ingredients, an indoor station and physical public-stock delivery. */
public final class CommunityCookingService {
    public record Recipe(Item input, int inputCount, Item output, int outputCount) { }
    private static List<Recipe> recipes = List.of(new Recipe(Items.WHEAT, 3, Items.BREAD, 1),
            new Recipe(Items.POTATO, 4, Items.BAKED_POTATO, 4),
            new Recipe(Items.BEEF, 4, Items.COOKED_BEEF, 4),
            new Recipe(Items.COD, 4, Items.COOKED_COD, 4));
    private CommunityCookingService() { }
    static boolean supplied(TownPlan plan,boolean investment){
        return new KitchenPlan(plan).choose(recipes,investment)!=null;
    }
    public static boolean offersMeals(BuildingRecord building) {
        return building.type() == BuildingType.RESTAURANT
                || (building.type() == BuildingType.TAVERN && building.templateVersion() >= 2);
    }
    /** Restaurants and combined taverns use a physical smoker, never
     * the warehouse's interaction space or its inventory. */
    public static List<BlockPos> cookingStations(ServerLevel level,BuildingRecord building) {
        if(!offersMeals(building))return List.of();
        var candidates=new LinkedHashSet<BlockPos>();
        for(var at:building.servicePositions()){
            if(!level.hasChunkAt(at))continue;
            var state=level.getBlockState(at);
            if(!state.is(Blocks.SMOKER))continue;
            var front=state.getValue(HorizontalDirectionalBlock.FACING);
            for(var side:List.of(front,front.getClockWise(),front.getCounterClockWise(),front.getOpposite())){
                var stand=at.relative(side);
                if(inside(building,stand) && level.hasChunkAt(stand)
                        && WarehouseInventoryService.canStand(level,stand))candidates.add(stand);
            }
        }
        return List.copyOf(candidates);
    }

    private static boolean inside(BuildingRecord building,BlockPos feet){
        return feet.getX()>building.minCorner().getX() && feet.getX()<building.maxCorner().getX()
                && feet.getZ()>building.minCorner().getZ() && feet.getZ()<building.maxCorner().getZ();
    }

    private static boolean atCookingStation(ServerLevel level,BuildingRecord building,SettlementCitizenEntity entity,
                                            List<BlockPos> stations) {
        return inside(building,entity.blockPosition()) && entity.onGround() && level.noCollision(entity)
                && stations.stream().anyMatch(p->entity.distanceToSqr(Vec3.atBottomCenterOf(p))<=.81);
    }

    private static BlockPos cookingDestination(ServerLevel level,BuildingRecord building,SettlementCitizenEntity entity,
                                                List<BlockPos> stations) {
        if(stations.isEmpty())return null;
        var station=entity.findReachableStation(stations.stream()
                .sorted(Comparator.comparingDouble(p->p.distSqr(entity.blockPosition()))).toList());
        if(station!=null)return station;
        var feet=entity.navigationFeetPosition();
        if(inside(building,feet))return null;
        return BlueprintTemplates.entrancesForBuilding(building).stream()
                .map(door->door.position().relative(door.outward().getOpposite()))
                .filter(p->p.distSqr(feet)>2 && entity.canUseBedStation(p))
                .min(Comparator.comparingDouble(p->p.distSqr(feet))).orElse(null);
    }

    private static final Map<CitizenRecord,Long> RETRY = new WeakHashMap<>();
    private static final Map<CitizenRecord,String> WAIT_REASON = new WeakHashMap<>();
    private static boolean reject(CitizenRecord citizen, String reason) {
        WAIT_REASON.put(citizen,reason);return false;
    }
    public static String waitingReason(CitizenRecord citizen) {
        return WAIT_REASON.getOrDefault(citizen,"厨师等待供餐检查");
    }
    private static BuildingRecord assignedKitchen(SettlementRecord settlement, CitizenRecord citizen) {
        var building=settlement.building(citizen.workBuildingId());
        return citizen.canWork() && citizen.profession()==CitizenProfession.CHEF && building!=null
                && offersMeals(building) && building.active() && !building.demolitionQueued() ? building : null;
    }
    private static boolean hasCargo(CitizenRecord citizen) {
        for(int slot=0;slot<CitizenRecord.INVENTORY_SIZE;slot++)
            if(CitizenEquipmentService.deliverableCount(citizen,slot)>0
                    && !citizen.inventoryItem(slot).has(net.minecraft.core.component.DataComponents.TOOL)) return true;
        return false;
    }
    /** An idle chef stays on kitchen duty; unrelated cargo is returned through normal delivery first. */
    public static boolean shift(ServerLevel level, SettlementSavedData data, SettlementRecord settlement,
                                CitizenRecord citizen, SettlementCitizenEntity entity) {
        if(hasCargo(citizen)) return false;
        if(assign(level,settlement,citizen)) {data.touch();return work(level,data,settlement,citizen,entity);}
        entity.stopSettlementNavigation();
        citizen.setActivity(CitizenActivity.KITCHEN_STANDBY,waitingReason(citizen));
        entity.setActivity(CitizenActivity.KITCHEN_STANDBY);
        data.touch();return true;
    }
    public static void reload(JsonArray values) {
        List<Recipe> loaded = new ArrayList<>();
        for (JsonElement element : values) {
            var o = element.getAsJsonObject();
            Item input = item(o.get("input").getAsString()), output = item(o.get("output").getAsString());
            int in = o.get("input_count").getAsInt(), out = o.get("output_count").getAsInt();
            if (input == Items.AIR || output == Items.AIR || in < 1 || in > 64 || out < 1 || out > 64
                    || !CommunityLifeService.food(new ItemStack(output))) throw new IllegalArgumentException("Invalid cooking recipe");
            loaded.add(new Recipe(input, in, output, out));
            if (loaded.size() > 64) throw new IllegalArgumentException("Too many cooking recipes");
        }
        if (loaded.isEmpty()) throw new IllegalArgumentException("No cooking recipes");
        recipes = List.copyOf(loaded);
    }
    private static Item item(String id) {
        var key = ResourceLocation.tryParse(id); return key == null ? Items.AIR : BuiltInRegistries.ITEM.get(key);
    }
    public static boolean assign(ServerLevel level, SettlementRecord settlement, CitizenRecord citizen) {
        if(!citizen.life().task.isEmpty() || citizen.workState()!=CitizenWorkState.IDLE) return false;
        var restaurant=assignedKitchen(settlement,citizen);
        if(restaurant==null) return reject(citizen,"厨师未分配到可用酒馆或餐厅");
        if(CitizenWorkService.schedulePhase(level.getDayTime(),citizen)!=CitizenWorkService.SchedulePhase.WORK)
            return reject(citizen,"厨师休息时间，下一工作时段继续");
        long now = level.getGameTime();
        if (RETRY.getOrDefault(citizen, -1L) > now) return false;
        RETRY.put(citizen, now + 100);
        var state = settlement.community();
        if (state.mealTarget <= 0) return reject(citizen,"熟食储备目标为零，暂停烹饪");
        if (!restaurant.operational() || !restaurant.repairPositions().isEmpty()) return reject(citizen,"酒馆设施未就绪或等待维修");
        if (state.danger(restaurant.position())) return reject(citizen,"酒馆位于危险区域，暂停烹饪");
        if (hasCargo(citizen)) return reject(citizen,"厨师先将携货送回仓库");
        if(settlement.citizens().stream().anyMatch(c -> c!=citizen && c.alive()
                && restaurant.id().equals(c.life().destination) && c.life().task.startsWith("cook:")))
            return reject(citizen,"本店已有厨师批次，等待完成");
        if (cookingStations(level,restaurant).isEmpty()) return reject(citizen,"熏炉旁没有可用工位");
        var budget=KitchenPlan.current(level,settlement,citizen);
        if(!budget.fuel(1))return reject(citizen,"厨师等待燃料，先保留取暖用煤");
        var recipe=budget.choose(recipes,false);
        if(recipe==null)return reject(citizen,"熟食已足，或暂无保留口粮与种源后可用的原料");
        var life = citizen.life(); life.task = "cook:" + BuiltInRegistries.ITEM.getKey(recipe.input());
        life.destination = restaurant.id(); life.taskStarted = level.getGameTime(); life.workTicks = 0;
        life.cookingInput = BuiltInRegistries.ITEM.getKey(recipe.input()).toString();
        life.cookingOutput = BuiltInRegistries.ITEM.getKey(recipe.output()).toString();
        life.cookingFuel = ""; life.cookingInputCount = recipe.inputCount();
        life.cookingOutputCount = recipe.outputCount(); life.cookingStage = 0; return true;
    }
    public static boolean work(ServerLevel level, SettlementSavedData data, SettlementRecord settlement,
                               CitizenRecord citizen, SettlementCitizenEntity entity) {
        var life = citizen.life(); var restaurant = settlement.building(life.destination);
        Item input = item(life.cookingInput), output = item(life.cookingOutput);
        if (restaurant == null || assignedKitchen(settlement,citizen)!=restaurant
                || input == Items.AIR || output == Items.AIR
                || life.cookingInputCount < 1 || life.cookingOutputCount < 1) {
            life.clearTask(); WarehouseInventoryService.releaseInteractionPosition(level,entity);
            entity.stopSettlementNavigation();data.touch(); return false; // Reassigned/legacy workers keep cargo for return.
        }
        if(CitizenWorkService.schedulePhase(level.getDayTime(),citizen)!=CitizenWorkService.SchedulePhase.WORK) return false;
        // Do not expire funded work across a night, a blocked route or a full warehouse.
        if(life.cookingStage<3 && (!restaurant.operational() || !restaurant.repairPositions().isEmpty()
                || settlement.community().danger(restaurant.position()))) {
            CommunityLifeService.blocked(citizen,entity,"酒馆维修、停用或危险：暂停烹饪，保留本批食材");
            WarehouseInventoryService.releaseInteractionPosition(level,entity);data.touch();return true;
        }
        if (life.cookingStage == 0) {
            int count = count(citizen, input);
            if (count >= life.cookingInputCount) life.cookingStage = 1;
            else fetch(level, settlement, citizen, entity, input, life.cookingInputCount - count);
        } else if (life.cookingStage == 1) {
            Item fuel = life.cookingFuel.isEmpty() ? Items.AIR : item(life.cookingFuel);
            if (fuel == Items.AIR || count(citizen,fuel)==0 && CommunityStock.count(level,settlement,fuel)==0) {
                fuel = count(citizen,Items.CHARCOAL)>0 || count(citizen,Items.COAL)==0
                        && CommunityStock.count(level,settlement,Items.CHARCOAL)>0?Items.CHARCOAL:Items.COAL;
                life.cookingFuel = BuiltInRegistries.ITEM.getKey(fuel).toString();
            }
            if (count(citizen, fuel) > 0) life.cookingStage = 2;
            else fetch(level, settlement, citizen, entity, fuel, 1);
        } else if (life.cookingStage == 2) {
            if (count(citizen, input) < life.cookingInputCount || count(citizen, item(life.cookingFuel)) < 1) {
                // Eating or emergency warming can consume supplies during a suspended batch.
                life.cookingStage = 0; life.workTicks = 0; data.touch(); return true;
            }
            var positions=cookingStations(level,restaurant);
            boolean here=atCookingStation(level,restaurant,entity,positions);
            var station=here ? entity.navigationFeetPosition() : cookingDestination(level,restaurant,entity,positions);
            if (station == null) CommunityLifeService.blocked(citizen,entity,"厨房熏炉缺失或工位不可达");
            else {
                CommunityLifeService.move(citizen,entity,station,
                        here ? CitizenActivity.COOKING : CitizenActivity.TO_KITCHEN,"");
                if (here) {
                    int ticks=citizen.labour().kitchenAttendance(level.getGameTime(),restaurant.id(),entity.blockPosition());
                    life.workTicks = Math.min(400,life.workTicks+(int)(ticks*citizen.professionExperience().multiplier(citizen.profession())));
                    if (life.workTicks >= 400 && completeBatch(settlement, citizen)) {
                        WarehouseInventoryService.releaseInteractionPosition(level, entity);
                    } else if(life.workTicks>=400) {
                        CommunityLifeService.blocked(citizen,entity,"厨师背包空间不足或本批物料缺失，保留批次");
                    }
                }
            }
        } else {
            var available = citizen.inventoryItem(citizen.findInventorySlot(stack -> stack.is(output)));
            var stack = available.copyWithCount(Math.min(available.getCount(), life.cookingOutputCount));
            if (stack.isEmpty()) { life.clearTask(); data.touch(); return false; }
            var destination = SettlementInventoryService.warehouses(settlement).stream()
                    .filter(b -> !settlement.community().danger(b.position()) && WarehouseInventoryService.canAccept(level, b, stack))
                    .min(Comparator.comparingDouble(b -> b.position().distSqr(citizen.lastPosition()))).orElse(null);
            if (destination == null) CommunityLifeService.blocked(citizen, entity, "熟食待交货：仓库满载或过滤拒绝");
            else {
                var station = WarehouseInventoryService.approachPosition(level, destination, entity);
                if (station == null) station = WarehouseInventoryService.reserveInsertionPosition(level, destination, entity, stack);
                if (station == null) CommunityLifeService.blocked(citizen, entity, "熟食交货点不可达或被占用");
                else {
                    CommunityLifeService.move(citizen, entity, station, CitizenActivity.DELIVERING_MEALS, "");
                    if (WarehouseInventoryService.canInteract(level, destination, entity)) {
                        ItemStack remainder = WarehouseInventoryService.insertForResident(level, destination, entity, stack.copy());
                        int inserted = stack.getCount() - remainder.getCount();
                    if (inserted > 0) {
                        // Processed ingredients never create a second harvest credit.
                        settlement.ledger().record(TownLedger.Flow.DEPOSIT,citizen.id(),destination.id(),output,inserted);
                        citizen.extractInventoryItem(s -> ItemStack.isSameItemSameComponents(s, stack), inserted);
                        CommunityStock.invalidate(level,settlement);
                    }
                        life.cookingOutputCount -= inserted;
                        if (life.cookingOutputCount <= 0) { life.clearTask(); WarehouseInventoryService.releaseInteractionPosition(level, entity); }
                    }
                }
            }
        }
        data.touch(); return true;
    }
    /** Atomic preflight before consuming anything; used by the physical station path and regression tests. */
    public static boolean completeBatch(SettlementRecord settlement, CitizenRecord citizen) {
        var task = citizen.life();
        return FoodBatch.kitchen(settlement,citizen,item(task.cookingInput),item(task.cookingFuel),item(task.cookingOutput));
    }
    private static int count(CitizenRecord citizen, Item item) {
        return citizen.availableItemCount(item);
    }
    private static void unfunded(ServerLevel level,SettlementRecord town,CitizenRecord cook,
                                 SettlementCitizenEntity entity,String why){
        var b=town.building(cook.workBuildingId());
        // No automatic seat may remain locked by a reservation that can no
        // longer be honoured. Unconsumed goods stay in the real inventory.
        if(town.autonomous() && !cook.hasManualAssignment() && b!=null && b.allowsAutomaticTarget()){
            cook.life().clearTask();
            WarehouseInventoryService.releaseInteractionPosition(level,entity);
            RETRY.put(cook,level.getGameTime()+100);
        }
        CommunityLifeService.blocked(cook,entity,why);
    }
    private static void fetch(ServerLevel level, SettlementRecord settlement, CitizenRecord citizen,
                              SettlementCitizenEntity entity, Item item, int wanted) {
        boolean fuel=item==Items.COAL || item==Items.CHARCOAL;
        var sources=PublicStores.open(level,settlement).stream().filter(b->b.units(true).getOrDefault(item,0)>0)
                .map(PublicStores.Bin::building).distinct()
                .sorted(Comparator.comparingDouble(b->b.position().distSqr(citizen.lastPosition()))).toList();
        var source=sources.isEmpty()?null:sources.getFirst();
        if(sources.size()>1){
            var paths=new SupplyPassage(level,settlement,1920);
            for(var option:sources)if(paths.reachable(entity,entity.navigationFeetPosition(),option)==SupplyPassage.Result.REACHED){
                source=option;break;
            }
        }
        if(source==null){
            unfunded(level,settlement,citizen,entity,"餐厅缺少可用原料或燃料");
            return;
        }
        if (CommunityLifeService.atStorage(level, citizen, entity, source, item,
                fuel?CitizenActivity.FETCHING_COOKING_FUEL:CitizenActivity.FETCHING_COOKING_INPUT)) {
            var budget=KitchenPlan.current(level,settlement,citizen);
            if(!(fuel?budget.fuel(wanted):budget.ingredient(item,wanted))){
                unfunded(level,settlement,citizen,entity,fuel?"烹饪暂停，先留取暖用煤":"烹饪暂停，先留口粮和种源");
                return;
            }
            ItemStack taken=WarehouseInventoryService.extractItemForResident(level,source,entity,item,wanted,
                    stack->WarehouseCrafting.plain(stack)?citizen.inventoryCapacityFor(stack):0);
            if (taken.isEmpty()) { CommunityLifeService.blocked(citizen, entity, "烹饪背包空间不足或材料已取走"); return; }
            citizen.insertIntoInventory(taken);
            CommunityStock.invalidate(level, settlement);
        }
    }
}
