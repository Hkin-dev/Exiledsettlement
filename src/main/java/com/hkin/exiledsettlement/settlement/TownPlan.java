package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.citizen.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import com.hkin.exiledsettlement.terrain.FillSupply;

import java.util.*;
import static com.hkin.exiledsettlement.building.BuildingType.*;

/** Facts for ONE planning pass. All quantities are physical, already on hand.
 * Work in progress suppresses a duplicate order, but does not fulfil a need. */
final class TownPlan {
    final ServerLevel level;
    final SettlementRecord town;
    final FoodSupply supply;
    private final FoodSources food;
    final ShiftPlan shifts;
    final int people;
    final boolean winter;
    final List<BlueprintRecord> orders;
    // Paid work still owns its stock and blocks duplication. A parked
    // order cannot consume the only place in the construction schedule.
    final Map<UUID,String> holds=new HashMap<>();
    final Map<BuildingType,List<BuildingRecord>> running=new EnumMap<>(BuildingType.class);
    final Set<BuildingType> damaged=EnumSet.noneOf(BuildingType.class);
    final Map<Item,Integer> stock=new IdentityHashMap<>();
    final int wood,stone;
    final boolean foodPressure;
    final FillSupply.SoilGap soilGap;
    final boolean workPending,stonePressure,toolPressure,serviceCapacity;

    TownPlan(ServerLevel level,SettlementRecord town){
        this.town=town;this.level=level;
        supply=FoodSupply.read(level,town).forecast();
        people=Math.toIntExact(town.aliveCitizenCount());
        winter=CommunityLifeService.winter(town,CommunityLifeService.day(level));
        orders=town.formalBlueprints().stream().filter(b->WorkTaskService.building(town,b)).toList();
        for(var order:orders) {
            String reason=WorkTaskService.hold(level,town,order);
            if(!reason.isEmpty())holds.put(order.id(),reason);
        }
        stock.putAll(PublicStores.totals(PublicStores.open(level,town),true));
        for(var b:town.buildings()){
            if (!b.active() || b.demolitionQueued())continue;
            if (!b.operational()) {damaged.add(b.type());continue;}
            if(town.community().danger(b.position()) || !level.hasChunkAt(b.position()))continue;
            running.computeIfAbsent(b.type(),k->new ArrayList<>()).add(b);
        }
        wood=group(Items.OAK_LOG);stone=group(Items.COBBLESTONE);
        foodPressure=supply.nutrition()<people*TownLedger.dailyNeed()*6
                || town.ledger().measured() && town.ledger().sustained(town)<people*TownLedger.dailyNeed();
        stonePressure=stone<stoneFloor();
        soilGap=FillSupply.soilGap(level,town,orders);
        workPending=WorkTaskService.engineeringPending(level,town);
        toolPressure=CitizenWorkService.smithNeeded(level,town,workPending,false);
        food=FoodSources.assess(this);
        shifts=new ShiftPlan(level,town);
        production(shifts);
        // Service shifts can alternate. Test spare capacity after covering
        // food, fuel and raw materials, including any locked staff. A cook
        // can make a batch between lessons without creating another job.
        serviceCapacity=shifts.spare();
        services(shifts);
    }
    // In a subsistence farm the next seed is still growing. Requiring
    // five spare carrots in the warehouse before even surveying another
    // patch prevents small fields from ever recovering. Workers still
    // require a physical seed for every new planting.
    private boolean shortCrop(){
        return supply.sowing().known() && town.ledger().measured()
                && town.ledger().sustained(town)<people*TownLedger.dailyNeed()
                && town.ledger().count(TownLedger.Flow.HARVEST,Items.CARROT)>0;
    }
    int stoneFloor(){return Math.max(180,people*24);}
    int quantity(Item item){return stock.getOrDefault(item,0);}
    int group(Item group){return WarehouseCrafting.interchangeableItems(group).stream().mapToInt(this::quantity).sum();}
    List<BuildingRecord> sites(BuildingType type){return running.getOrDefault(type,List.of());}
    boolean pending(BuildingType type){return orders.stream().anyMatch(b->b.type()==type);}
    boolean missing(BuildingType type){return sites(type).isEmpty() && !damaged.contains(type) && !pending(type);}
    private boolean millDemand() {
        // Ordinary construction already cuts boards at the worksite. A
        // separate mill needs a real processing deficit and renewable timber.
        return !sites(TREE_FARM).isEmpty() && supply.fuel()<FoodSupply.heatingReserve(level,town,1)
                && quantity(Items.COAL)+quantity(Items.CHARCOAL)<people*4 && wood>48;
    }
    private boolean harvestable(BuildingRecord field) {
        var seed=supply.sowing();
        var plot=seed.plots().get(field.id());
        if (winter || plot==null || !plot.loaded() || plot.cells()==0) return false;
        if (plot.planted()>0) return true;
        return seed.stillNeeded().getOrDefault(field.id(),Map.of()).keySet().stream().anyMatch(item->
                quantity(item)>0 || town.citizens().stream().anyMatch(c->c.alive() && field.id().equals(c.workBuildingId())
                    && seed.keep(c,item)>0));
    }
    /** A job needs a usable site now. Replacing the first field also needs
     * two completed delivery windows. Use the same evidence when deciding
     * whether the village can consider its next investment. */
    private record FoodSources(int fields, Set<UUID> fishing, Set<UUID> hunting, boolean independent) {
        static FoodSources assess(TownPlan pass) {
            var fish=new HashSet<UUID>();
            var game=new HashSet<UUID>();
            for(var b:pass.sites(FISHING_HUT))
                if(FishingGround.available(pass.level,pass.town,b.position()))fish.add(b.id());
            for(var b:pass.sites(HUNTING_LODGE))
                if(CitizenWorkService.huntingAvailable(pass.level,pass.town,b.position()))game.add(b.id());
            var ledger=pass.town.ledger();
            boolean sufficient=(!fish.isEmpty() || !game.isEmpty()) && ledger.measured()
                    && ledger.withoutFields()>=pass.people*TownLedger.dailyNeed();
            return new FoodSources(pass.sites(FARM_FIELD).size(),fish,game,sufficient);
        }
        boolean established(){return fields>0 || independent;}
    }

    private void production(ShiftPlan plan){
        for(var b:sites(FARM_FIELD)) plan.staff(b,"播种与收获",1,harvestable(b));
        for(var b:sites(FISHING_HUT))plan.staff(b,"捕鱼",1,food.fishing().contains(b.id()));
        for(var b:sites(HUNTING_LODGE))plan.staff(b,"狩猎",1,food.hunting().contains(b.id()));
        plan.general("现场施工",workPending);
        var secondFaces=new ArrayList<BuildingRecord>();
        for(var b:sites(MINE)){
            int faces=MineProductionService.canExtract(level,b)?MineExpansionService.workPositions(b).size():0;
            if(faces>1)secondFaces.add(b);
            if(faces>0)plan.staff(b,"矿产与燃料",1,true);
            else plan.batch(b,"井内积货外运",CitizenWorkService.mineHaulAvailable(level,town,b));
        }
        for(var b:sites(TREE_FARM))plan.staff(b,"木材与补种",1,!b.servicePositions().isEmpty());
        // Match one funded recipe before assigning second shifts. A live
        // artisan owns the materials until they are consumed or returned.
        boolean batch=toolPressure && !sites(TOOL_WORKSHOP).isEmpty() && CitizenWorkService.smithNeeded(level,town,workPending,true);
        for(var b:sites(TOOL_WORKSHOP)){
            plan.batch(b,"补充工具",batch);
            batch=false;
        }
        plan.general("工坊外运",CitizenWorkService.workerHaulAvailable(level,town));
        if(!orders.isEmpty() && orders.stream().anyMatch(b->WorkTaskService.defaultWorkers(b)>1 && WorkTaskService.committed(level,town,b)))
            plan.general("并行施工",true);
        boolean mineDemand=stonePressure || supply.fuel()<people*12;
        if(mineDemand || soilGap!=null)for(var b:secondFaces)
            plan.staff(b,"第二采掘面",2,true,mineDemand);
        for(var b:sites(FARM_FIELD)){
            var plot=supply.sowing().plots().get(b.id());
            if(!winter && plot!=null && plot.loaded() && plot.mature()>=6)
                plan.staff(b,"及时抢收",2,true,false);
        }
        for(var b:sites(SAWMILL))plan.staff(b,"加工木材",1,millDemand());
    }

    private void services(ShiftPlan plan){
        // One kitchen batch, irrespective of the number of eligible
        // kitchens. A second seat would compete for the same inputs.
        var kitchens=new ArrayList<BuildingRecord>(sites(RESTAURANT));
        kitchens.addAll(sites(TAVERN));
        if(!kitchens.isEmpty()){
            kitchens.sort(Comparator.comparingDouble(b->b.position().distSqr(town.corePosition())));
            boolean needsCook=kitchens.stream().noneMatch(b->KitchenPlan.engaged(town,b))
                    && CommunityCookingService.supplied(this,false);
            for(var b:kitchens){
                if(!CommunityCookingService.offersMeals(b))continue;
                boolean keep=KitchenPlan.engaged(town,b);
                boolean begin=needsCook && b.repairPositions().isEmpty() && b.allowsAutomaticTarget()
                        && !CommunityCookingService.cookingStations(level,b).isEmpty();
                plan.batch(b,"加工熟食",keep || begin);
                if(begin)needsCook=false;
            }
        }
        boolean teaching=TeachingService.hasStudents(town);
        for(var b:sites(SCHOOL)){
            boolean available=teaching && b.repairPositions().isEmpty() && !b.servicePositions().isEmpty();
            plan.staff(b,"职业教学",1,available);
            if(available)teaching=false;
        }
    }
    /** Independent claims on the next planning pass. A paid order only
     * represents its own service. A new investment can wait behind prior
     * work, a broken supply chain must still be considered. */
    private record Programme(LinkedHashSet<BuildingType> recovery, LinkedHashSet<BuildingType> investment) {
        Programme(){this(new LinkedHashSet<>(),new LinkedHashSet<>());}
        SequencedSet<BuildingType> candidates(List<BlueprintRecord> orders, boolean available) {
            var result = new LinkedHashSet<>(recovery);
            if(available)result.addAll(investment);
            // Deduplicate by actual service, including manual and
            // protected orders. Existing payments and capacity stay theirs.
            for(var order:orders){
                var type=order.type();
                if(type.isHouse())result.removeIf(BuildingType::isHouse);
                else result.remove(type);
                if(type==RESTAURANT || type==TAVERN){
                    result.remove(RESTAURANT);
                    result.remove(TAVERN);
                }
                if(type==HUNTING_LODGE || type==FISHING_HUT){
                    result.remove(HUNTING_LODGE);
                    result.remove(FISHING_HUT);
                }
            }
            return result;
        }
        void propose(BuildingType type, boolean urgent) {
            (urgent?recovery:investment).add(type);
        }
    }

    private void homes(SequencedSet<BuildingType> goals){
        goals.addAll(List.of(SPRUCE_HOME,HOUSE,GALLERY_HOME,HOUSE_2,COURTYARD_HOME,HOUSE_3));
    }

    private void sources(Programme work) {
        int daily=people*TownLedger.dailyNeed();
        var ledger=town.ledger();
        boolean firstPlot=missing(FARM_FIELD);
        boolean atRisk=foodPressure;

        // An independent first plot must not depend on the owner sending
        // workers to an unrelated house. A new field needs growing time.
        if(!winter && firstPlot && (!food.independent() || atRisk))work.propose(FARM_FIELD,true);
        boolean hungryCrop=food.fields()>0 && !winter && atRisk && !pending(FARM_FIELD)
                && food.fields()<Math.max(2,Math.ceilDiv(people,6))
                && supply.sowing().planted()>0 && (quantity(Items.CARROT)>4 || shortCrop());
        if(hungryCrop)work.propose(FARM_FIELD,shortCrop() || supply.nutrition()<daily*3);

        // Soil for a paid field and fuel for the current population are
        // prerequisites. New capacity with no pressing deficit can wait.
        if(missing(MINE))work.propose(MINE,soilGap!=null || supply.fuel()<people*12 || stonePressure && toolPressure);
        if(missing(TREE_FARM))work.propose(TREE_FARM,wood<48 && (toolPressure || supply.fuel()<people*12));

        // A kitchen or another house is never a food source. Fish and
        // game are alternatives, each still needs a working site.
        if((winter || atRisk) && !food.independent() && (!sites(MINE).isEmpty() || winter && atRisk)){
            boolean urgent=winter && atRisk || ledger.measured() && ledger.sustained(town)<daily;
            if(missing(FISHING_HUT) && food.hunting().isEmpty())
                work.propose(FISHING_HUT,urgent);
            if(missing(HUNTING_LODGE) && sites(FISHING_HUT).isEmpty()
                    && CitizenWorkService.huntingAvailable(level,town,town.corePosition()))
                work.propose(HUNTING_LODGE,urgent);
        }
    }

    SequencedSet<BuildingType> projects(boolean lastingNeed){
        var work=new Programme();
        if(town.housingCapacity()<people)homes(work.recovery());
        sources(work);
        if(lastingNeed && supply.canGrow() && people>=town.housingCapacity())homes(work.investment());
        boolean available=orders.size()==holds.size();
        if(available)improvements(work.investment());
        return work.candidates(orders,available);
    }

    private void improvements(SequencedSet<BuildingType> goals){
        if(food.established() && !sites(MINE).isEmpty() && !sites(TREE_FARM).isEmpty()){
            if(toolPressure && missing(TOOL_WORKSHOP) && quantity(Items.IRON_INGOT)>=6 && quantity(Items.STICK)>=2)goals.add(TOOL_WORKSHOP);
            if(millDemand() && missing(SAWMILL) && wood>=160 && quantity(Items.IRON_INGOT)>=2 && !sites(TOOL_WORKSHOP).isEmpty())
                goals.add(SAWMILL);
            // These are investments of spare labour, never prerequisites
            // for food, housing or the supply chain itself.
            if(!foodPressure && !sites(TOOL_WORKSHOP).isEmpty() && serviceCapacity
                    && supply.fuel()>=FoodSupply.heatingReserve(level,town,0)){
                if(missing(RESTAURANT) && !pending(TAVERN) && !damaged.contains(TAVERN)
                        && sites(TAVERN).stream().noneMatch(CommunityCookingService::offersMeals)
                        && CommunityCookingService.supplied(this,true)){
                    if(AutonomyBudget.serviceBudget(this,RESTAURANT))goals.add(RESTAURANT);
                    if(AutonomyBudget.serviceBudget(this,TAVERN))goals.add(TAVERN);
                }
                if(missing(SCHOOL) && TeachingService.hasStudents(town)
                        && AutonomyBudget.serviceBudget(this,SCHOOL))goals.add(SCHOOL);
            }
            if(missing(WAREHOUSE) && SettlementInventoryService.warehouses(town).stream()
                    .noneMatch(b->WarehouseStock.applies(b) && b.warehouseStock().room()>1024))goals.add(WAREHOUSE);
        }
    }
}
