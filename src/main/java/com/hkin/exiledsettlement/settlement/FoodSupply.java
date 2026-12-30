package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.citizen.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.*;

import java.util.*;

/**
 * Single use, server-thread view. A unit can fund a seed, migration, emergency
 * stock or one person's rations, in that order. A personal surplus never buys
 * admission. No nutrition points or projected harvests are spendable.
 */
public final class FoodSupply {
    private static final class Lot {
        final Container store;
        final UUID owner;
        final int slot,nutrition;
        final ItemStack before;
        int left,fee;
        Lot(Container store, UUID owner,int slot,ItemStack stack){
            this.store=store;this.owner=owner;this.slot=slot;before=stack.copy();
            nutrition=TownLedger.usableNutrition(stack);left=stack.getCount();
        }
    }
    private final SettlementRecord town;
    private final ServerLevel world;
    private final List<PublicStores.Bin> bins;
    private final FarmSowing.Budget seed;
    private final List<Lot> food=new ArrayList<>();
    private final boolean creative;
    private int available,nutrition,fuel,price=-1,days;
    private boolean affordable,spent,seedShort;
    private record Need(CitizenRecord resident,int amount,Set<UUID> reachable){}
    private boolean binding;
    private long quotedAt;
    private String restriction="";
    public int units(){return creative?Integer.MAX_VALUE:available;}
    public int nutrition(){return nutrition;}
    public int fuel(){return fuel;}
    public int days(){return days;}
    public boolean affordable(){return affordable;}
    public String restriction(){return restriction;}
    public FarmSowing.Budget sowing(){return seed;}
    public boolean canGrow(){return affordable && restriction.isEmpty();}

    private FoodSupply(ServerLevel level,SettlementRecord town) {
        this.town=town;
        seed=FarmSowing.assess(level,town);
        world=level;
        bins=PublicStores.open(level,town);
        creative=PublicStores.creative(town,bins);
        var protect=new IdentityHashMap<>(seed.publicNeed());
        for(var bin:bins){
            var b=bin.building();
            Container box=bin.box();
            for(int i=0;i<box.getContainerSize();i++){
                var stack=box.getItem(i);
                if(stack.isEmpty())continue;
                if(stack.is(Items.COAL)||stack.is(Items.CHARCOAL))fuel+=stack.getCount();
                int needed=protect.getOrDefault(stack.getItem(),0);
                int locked=Math.min(needed,stack.getCount());
                if(locked>0)protect.put(stack.getItem(),needed-locked);
                if(!CommunityLifeService.food(stack) || locked>=stack.getCount()) continue;
                var lot=new Lot(box,b.id(),i,stack);
                lot.left-=locked;available+=lot.left;nutrition+=lot.left*lot.nutrition;
                food.add(lot);
            }
        }
        seedShort=protect.values().stream().anyMatch(n->n>0);
    }
    private static int households(SettlementRecord town) {
        return Math.max(1,(int)town.citizens().stream().filter(CitizenRecord::alive)
                .map(CitizenRecord::homeBuildingId).filter(Objects::nonNull).distinct().count());
    }
    /** Hold the same heating horizon for optional industry and immigration.
     * Actual consumption still happens one ignition at a time. */
    public static int heatingReserve(ServerLevel level,SettlementRecord town,int additionalHomes) {
        int length=town.community().seasonLength;
        long day=town.community().calendarDay(CommunityLifeService.day(level));
        int until=length*3-(int)Math.floorMod(day,4L*length);
        int cover=TownLedger.WINDOW/TownLedger.DAY+1;
        if(until<=0)cover=Math.max(cover,length+until);
        else if(until<=cover)cover+=length;
        return 4*(households(town)+additionalHomes)*cover;
    }
    public static FoodSupply read(ServerLevel level,SettlementRecord town){return new FoodSupply(level,town);}

    /** A physical pickup has a particular owner and may require the exact
     * components of a stack. Public seed has already been set aside once. */
    int availableAt(BuildingRecord outlet,Item item,ItemStack exact){
        int n=0;
        for(var lot:food)if(lot.owner.equals(outlet.id()) && lot.before.is(item)
                && (exact.isEmpty() || ItemStack.isSameItemSameComponents(exact,lot.before)))n+=lot.left;
        return n;
    }

    /** A future work ration has lower priority than an actual meal request.
     * Only hold food at this particular outlet for the hungry residents
     * who have no personal meal. Sowable stock is allocated once town-wide.
     * A hold is not a payment and expires as soon as the need is met. */
    static int spareToCarry(ServerLevel level, SettlementRecord town, BuildingRecord source,
                            CitizenRecord visitor, ItemStack selection, int requested) {
        if (requested<=0 || selection.isEmpty())return 0;
        boolean household=source.type().isHouse();
        int hungry=waitingDiners(town,source,visitor);
        if(!household && !PublicStores.eligible(level,town,source))return 0;
        if(household && !source.id().equals(visitor.homeBuildingId()))return 0;
        if (household){
            int units=0;
            for(var bin:WarehouseInventoryService.loadedContainers(level,source)){
                var box=bin.container();
                for(int i=0;i<box.getContainerSize();i++){
                    var stack=box.getItem(i);
                    if(CommunityLifeService.food(stack))units+=stack.getCount();
                }
            }
            return Math.clamp(units-hungry,0,requested);
        }
        // No path prediction grants the extraction. The visitor is physically
        // at the counter and the subsequent transfer checks the live slots.
        var available=read(level,town);
        int local=0;
        for(var lot:available.food)if(source.id().equals(lot.owner))local+=lot.left;
        int matching=available.availableAt(source,selection.getItem(),selection);
        return Math.clamp(local-hungry,0,Math.min(requested,matching));
    }
    private static int waitingDiners(SettlementRecord town,BuildingRecord source,CitizenRecord visitor) {
        int hungry=0;
        for(var c:town.citizens())if(c!=visitor && c.alive() && c.nutrition()<=70
                && (!source.type().isHouse() || source.id().equals(c.homeBuildingId()))
                && CommunityLifeService.carriedFood(c)==0)hungry++;
        return hungry;
    }
    /** Report real, unreserved stacks and a single total withdrawal limit.
     * A hungry neighbour needs one meal, not one of every variety. */
    int forTravel(BuildingRecord outlet,CitizenRecord visitor,java.util.function.ObjIntConsumer<ItemStack> accept){
        int total=0;
        for(var lot:food)if(lot.owner.equals(outlet.id()) && lot.left>0){
            accept.accept(lot.before,lot.left);
            total+=lot.left;
        }
        return Math.max(0,total-waitingDiners(town,outlet,visitor));
    }
    private int reserve(int amount,boolean pay) {
        for(int j=0;j<food.size() && amount>0;j++){
            var lot=food.get(pay?j:food.size()-1-j);
            int n=Math.min(lot.left,amount);lot.left-=n;amount-=n;
            if(pay)lot.fee+=n;
        }
        return amount;
    }
    /** The town may compare needs frequently. Only a real admission
     * rechecks walking routes, and a forecast cannot be committed. */
    FoodSupply forecast(){return quote(world,true,false,town.level().migrantFoodCost());}
    public FoodSupply quote(ServerLevel level,boolean automatic) {
        return quote(level,automatic,true,town.level().migrantFoodCost());
    }
    /** Voluntary family admission has its own tariff and housing test.
     * It draws from the same pantry and keeps the same public floor. */
    FoodSupply family(int adults,int children){
        if(adults<0 || children<0)throw new IllegalArgumentException("Negative family size");
        return quote(world,false,true,12*adults+6*children);
    }
    private FoodSupply quote(ServerLevel level,boolean automatic,boolean commitEligible,int fee) {
        if(world!=level)throw new IllegalArgumentException("Different world");
        if(price>=0)throw new IllegalStateException("Offer is single use");
        binding=commitEligible;
        quotedAt=world.getGameTime();
        price=fee;
        food.sort(Comparator.comparingInt(a->a.nutrition));
        affordable=creative || (reserve(price,true)==0 && reserve(town.community().foodReserve,false)==0);
        if(!affordable) return deny("入村费用或公共储备不足");
        if(!automatic)return this;
        if(creative)return deny("创造供给不计入自治扩招");
        if(!seed.known() || seedShort)return deny("待核实耕地或补足种源");
        var ledger=town.ledger();
        int demand=Math.toIntExact((town.aliveCitizenCount()+1)*TownLedger.dailyNeed());
        if(seed.dryPoint()!=null && ledger.withoutFields()<demand)
            return deny("农田缺水 @ "+seed.dryPoint().toShortString()+"，等待修复或其他食物稳定入仓");
        if(!ledger.measured())return deny("观察两轮完整产粮和交仓");
        if(ledger.sustained(town)<demand)return deny("实际交粮不足以多养一人");
        if(ledger.deliveryAge()>TownLedger.WINDOW)return deny("近期没有可核实的交粮");
        long day=CommunityLifeService.day(level);
        int season=town.community().seasonLength;
        int untilWinter=season*3-(int)Math.floorMod(town.community().calendarDay(day),(long)season*4);
        // Cover an entire delivery interval and an extra missed shift. At
        // autumn's end test the entire outdoor shutdown without future income.
        days=TownLedger.WINDOW/TownLedger.DAY+1;
        if(untilWinter<=0)return deny("冬季停耕，暂不增加供养负担");
        if(untilWinter<=season) {
            if(untilWinter<=days)days+=season;
            if(fuel<heatingReserve(level,town,1))return deny("保暖燃料不足");
        }
        var requests=new ArrayList<Need>();
        for(var citizen:town.citizens()){
            if(!citizen.alive())continue;
            if(citizen.nutrition()<50 || citizen.warmth()<30 || citizen.arrivalPositionPending()
                    || CitizenProjectionService.findTickingProjection(level,citizen)==null)
                return deny("先恢复现有居民的供给与安置");
            int target=TownLedger.dailyNeed()*days+Math.max(0,70-citizen.nutrition());
            var held=new IdentityHashMap<Item,Integer>();
            for(int slot=0;slot<CitizenRecord.INVENTORY_SIZE && target>0;slot++){
                var stack=citizen.inventoryItem(slot);
                int value=TownLedger.usableNutrition(stack);
                if(value<=0)continue;
                int keep=held.computeIfAbsent(stack.getItem(),it->seed.keep(citizen,it));
                int usable=Math.max(0,stack.getCount()-PriestProductionService.reservedCount(citizen,slot));
                int excluded=Math.min(usable,keep);
                held.put(stack.getItem(),keep-excluded);
                target-=value*(usable-excluded);
            }
            requests.add(new Need(citizen,Math.max(0,target),Set.of()));
        }
        requests.add(new Need(null,TownLedger.dailyNeed()*days,Set.of()));
        var outlets=new LinkedHashSet<UUID>();
        for(var lot:food)if(lot.left>0)outlets.add(lot.owner);
        if(binding){
            var walk=new SupplyPassage(level,town,4096);
            var sample=town.citizens().stream().filter(CitizenRecord::canWork)
                    .map(c->CitizenProjectionService.findTickingProjection(level,c)).filter(Objects::nonNull)
                    .findFirst().orElse(null);
            if(sample==null)return deny("等待复核在岗居民");
            var arrival=walk.arrival(sample);
            var home=town.nextMigrantBed();
            if(arrival==null || walk.bedside(sample,arrival,home)!=SupplyPassage.Result.REACHED)
                return deny("待核实入村落点到空床的往返路线");
            for(int i=0;i<requests.size();i++){
                var r=requests.get(i);
                if(r.amount()==0)continue;
                var body=r.resident()==null?sample:CitizenProjectionService.findTickingProjection(level,r.resident());
                if(body==null)return deny("等待居民回到模拟范围");
                var start=r.resident()==null?arrival:body.navigationFeetPosition();
                var access=new LinkedHashSet<UUID>();
                for(var store:outlets){
                    var b=town.building(store);
                    if(b!=null && walk.reachable(body,start,b)==SupplyPassage.Result.REACHED)access.add(store);
                }
                if(access.isEmpty())return deny((r.resident()==null?"新居民":r.resident().name())+"尚未核实取粮往返路线");
                requests.set(i,new Need(r.resident(),r.amount(),Set.copyOf(access)));
            }
        }
        // Serve the smallest set of reachable sources first. A real
        // stack has just one balance even when several routes reach it.
        requests.sort(Comparator.comparingInt((Need need)->need.reachable().size())
                .thenComparing(Comparator.comparingInt(Need::amount).reversed()));
        for(var request:requests){
            int target=request.amount();
            for(int j=food.size()-1;j>=0 && target>0;j--){
                var lot=food.get(j);
                if(binding && !request.reachable().contains(lot.owner))continue;
                int count=Math.min(lot.left,Math.ceilDiv(target,lot.nutrition));
                lot.left-=count;target-=count*lot.nutrition;
            }
            if(target>0)return deny(binding?"可到达的供餐点口粮不足":"留种、支付与应急储备后口粮不足");
        }
        return this;
    }
    private FoodSupply deny(String reason){restriction=reason;return this;}
    /** Commit the selected real slots on the same server turn or spend nothing. */
    boolean commit() {
        if(!binding || spent || !canGrow() || world.getGameTime()!=quotedAt)return false;
        spent=true;
        var current=PublicStores.open(world,town);
        if(!current.equals(bins) || creative!=PublicStores.creative(town,current))return false;
        if(creative)return true;
        int sum=0;
        for(var lot:food) {
            if(!ItemStack.matches(lot.before,lot.store.getItem(lot.slot)))return false;
            sum+=lot.fee;
        }
        if (sum!=price) return false;
        for(var bin:bins)bin.observeTransfer(world);
        var changed=Collections.newSetFromMap(new IdentityHashMap<Container,Boolean>());
        for(var lot:food) if(lot.fee>0) {
            lot.store.getItem(lot.slot).shrink(lot.fee);
            changed.add(lot.store);
            town.ledger().record(TownLedger.Flow.MIGRATION,null,lot.owner,lot.before.getItem(),lot.fee);
        }
        changed.forEach(Container::setChanged);
        CommunityStock.invalidate(world,town);
        return true;
    }
}
