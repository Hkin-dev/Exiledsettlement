package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.citizen.CitizenRecord;
import com.hkin.exiledsettlement.building.BuildingRecord;
import com.hkin.exiledsettlement.building.SettlementInventoryService;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.*;

/**
 * A record of completed actions, not an inventory. Never withdraw anything from
 * these numbers. The three productivity windows run on resident simulation time.
 * A harvest creates pending cargo, not purchasing power. Only the first handoff
 * to operational public storage (or actual personal consumption) is service.
 */
public final class TownLedger {
    public enum Flow {
        FOUNDING, PICKUP, SALVAGE, HARVEST, FISH, CUT, MINE, SOW, DEPOSIT, FRESH_DELIVERY, SELF_FED,
        EAT, MIGRATION, HEAT, ALLOCATE, BYPRODUCT, BUILD, REFUND, GATHER, FORGE_INPUT, FORGE_OUTPUT, TOOL_INPUT, TOOL_OUTPUT, WITHDRAW, MILL_INPUT, MILL_OUTPUT, COOK_INPUT, COOK_OUTPUT, PERSONAL_STEP,
        PACK_INPUT, PACK_OUTPUT, DISCARD
    }
    public static final int DAY=24000, WINDOW=DAY*2;
    private final SimulationShare background=new SimulationShare();
    public SimulationShare background(){return background;}
    private long elapsed, lastWorldTick=Long.MIN_VALUE, events, lastDelivery=-1;
    private final Map<String,Long> totals=new TreeMap<>();
    private Window current=new Window(), previous, earlier;
    private static final int SAVED_TAIL=64;
    private final ArrayDeque<String> recent=new ArrayDeque<>();
    private int receiptTick, tickEntries;
    // Track the existing producer independently of a pioneer or a
    // salvage crew. Re-depositing a purchased log is not a timber yield.
    private final Yield timber=new Yield(), rock=new Yield();
    private static final class Yield {
        long made,returned;
        void save(CompoundTag t,String key){
            t.putLong(key+"Made",made);
            t.putLong(key+"Returned",returned);
        }
        void read(CompoundTag t,String key,long now) {
            // Old saves begin a new observation period.
            made=time(t,key+"Made",now);
            returned=time(t,key+"Returned",now);
        }
        private static long time(CompoundTag t,String k,long now){
            return t.contains(k,net.minecraft.nbt.Tag.TAG_LONG) && t.getLong(k)>=0 && t.getLong(k)<=now
                    ?t.getLong(k):now;
        }
    }
    private Yield source(Item item) {
        if(com.hkin.exiledsettlement.blueprint.PrimaryMaterials.matches(net.minecraft.world.item.Items.OAK_LOG,item))return timber;
        if(com.hkin.exiledsettlement.blueprint.PrimaryMaterials.matches(net.minecraft.world.item.Items.COBBLESTONE,item))return rock;
        return null;
    }
    /** Give an existing producer a full effective day to deliver. A
     * recent batch still on its way gets the same opportunity. */
    boolean drySource(SettlementRecord town,Item group){
        var output=source(group);
        return output!=null && elapsed-output.returned>=DAY
                && (elapsed-output.made>=DAY || town.citizens().stream().noneMatch(c->
                    c.alive() && c.cargo().carryingOutput(group)));
    }
    private int populationAtHire;
    private long lastHire=-1;
    private String openRole="";
    private long firstShift=-1, lastShift=-1, previousDemandTick=-1, previousDemandAge=-1;
    private int uncoveredWork;

    public static int usableNutrition(ItemStack stack) {
        if (!CommunityLifeService.food(stack)) return 0;
        return Math.min(30,Math.max(15,stack.get(DataComponents.FOOD).nutrition()*8));
    }
    public static int dailyNeed() {
        return Math.max(1,Math.ceilDiv(DAY*CommunityContent.nutritionLoss,Math.max(1,CommunityContent.needIntervalTicks)));
    }
    /** Called from bound, ticking entities. There is no income or hunger catch-up. */
    public void observe(long gameTick) {
        if (lastWorldTick==gameTick) return;
        lastWorldTick=gameTick;
        if (++elapsed%WINDOW==0) {
            earlier=previous;
            previous=current;
            current=new Window();
        }
    }
    public long ticks() {return elapsed;}
    public boolean measured(){return earlier!=null && previous!=null;}
    public long deliveryAge(){return lastDelivery<0 ? Long.MAX_VALUE : elapsed-lastDelivery;}
    public long lastHire(){return lastHire;}
    public int populationAtHire(){return populationAtHire;}
    public void hired(int population){
        lastHire=elapsed;
        populationAtHire=population;
        resetDemand();
    }
    public void resetDemand() {
        openRole=""; firstShift=lastShift=previousDemandTick=previousDemandAge=-1;
        uncoveredWork=0;
    }
    public int uncoveredWork(){return uncoveredWork;}
    public String openRole(){return openRole;}

    /** Count only two adjacent observations within the same live working
     * shift. A night, unloaded village, clock skip, restart or the first
     * instant of a vacancy contributes zero. Several turns can add up to
     * a full shift. A verified solution releases the demand immediately. */
    boolean vacancy(String role,long now,long dayTime,boolean observed,int interval) {
        long day=Math.floorDiv(dayTime,DAY);
        if(!observed || !SimulationShare.daylight(dayTime)){
            previousDemandTick=previousDemandAge=-1;
            return false;
        }
        if (role.isEmpty()) {resetDemand();return false;}
        if (!role.equals(openRole) || day<lastShift) {
            resetDemand();openRole=role;firstShift=day;
        }
        int required=2*(com.hkin.exiledsettlement.citizen.CitizenWorkService.ordinaryShiftTicks()-interval);
        if(previousDemandTick>=0 && day==lastShift && now-previousDemandTick==interval
                && elapsed-previousDemandAge==interval)
            uncoveredWork=Math.min(required,uncoveredWork+interval);
        previousDemandTick=now;previousDemandAge=elapsed;lastShift=day;
        return day>firstShift && uncoveredWork>=required;
    }

    private static final class Window {
        int publicFood, seedExpense;
        final Map<String,Integer> harvest=new TreeMap<>();
        final Map<UUID,Integer> self=new HashMap<>();
        int daily(SettlementRecord town){
            long value=publicFood-seedExpense;
            for (var c:town.citizens()) if (c.alive())
                value+=Math.min(dailyNeed()*(WINDOW/DAY),self.getOrDefault(c.id(),0));
            return (int)Math.max(0,value*DAY/WINDOW);
        }
        /** The existing delivery history identifies goods, but not which plot grew each
         * item. During an irrigation outage only count proven non-field food deliveries.
         * Anonymous personal meals and processed stock cannot establish that lower bound. */
        int independentFood() {
            long nutrition=0;
            for (var entry : harvest.entrySet()) {
                var id=net.minecraft.resources.ResourceLocation.tryParse(entry.getKey());
                if (id==null) continue;
                var item=BuiltInRegistries.ITEM.get(id);
                if (item==net.minecraft.world.item.Items.AIR) continue;
                var stack=new ItemStack(item);
                if (stack.is(net.minecraft.tags.ItemTags.FISHES) || stack.is(net.minecraft.tags.ItemTags.MEAT)
                        || stack.is(net.minecraft.world.item.Items.APPLE))
                    nutrition+=(long)usableNutrition(stack)*entry.getValue();
            }
            return (int)(Math.max(0,Math.min(publicFood,nutrition)-seedExpense)*DAY/WINDOW);
        }
        CompoundTag save(){
            var t=new CompoundTag();
            t.putInt("Public",publicFood);t.putInt("Sown",seedExpense);
            var goods=new CompoundTag();
            harvest.forEach(goods::putInt);
            t.put("Delivered",goods);
            var people=new CompoundTag();
            self.forEach((id,n)->people.putInt(id.toString(),n));
            t.put("Personal",people);
            return t;
        }
        static Window read(CompoundTag t){
            var w=new Window();
            w.publicFood=Math.max(0,t.getInt("Public"));
            w.seedExpense=Math.max(0,t.getInt("Sown"));
            var goods=t.getCompound("Delivered");
            for(String id:goods.getAllKeys())w.harvest.put(id,Math.max(0,goods.getInt(id)));
            var people=t.getCompound("Personal");
            for (String key:people.getAllKeys()) try {
                w.self.put(UUID.fromString(key),Math.max(0,people.getInt(key)));
            } catch(IllegalArgumentException ignored) {}
            return w;
        }
    }
    boolean replenished(Item item,int count) {
        if(!measured() || count<=0)return false;
        String id=BuiltInRegistries.ITEM.getKey(item).toString();
        return earlier.harvest.getOrDefault(id,0)>=count && previous.harvest.getOrDefault(id,0)>=count;
    }
    public int sustained(SettlementRecord town){
        return !measured()?0:Math.min(previous.daily(town),earlier.daily(town));
    }
    int withoutFields() {
        return !measured()?0:Math.min(previous.independentFood(),earlier.independentFood());
    }
    public List<Integer> windows(SettlementRecord town){
        return List.of(earlier==null?-1:earlier.daily(town),previous==null?-1:previous.daily(town),current.daily(town));
    }
    public Map<String,Long> totals(){return Collections.unmodifiableMap(totals);}
    /** Includes the whole last server tick even when a tree produces more
     * entries than the short history kept on disk. Residents' effective time
     * is independent: it can stand still during orders, unloading and pauses. */
    public List<String> recent(){return List.copyOf(recent);}
    public long events(){return events;}
    public long count(Flow flow,Item item){return totals.getOrDefault(flow+"/"+BuiltInRegistries.ITEM.getKey(item),0L);}
    public void record(Flow flow,UUID actor,UUID site,Item item,int count) {
        if (count<=0) return;
        append(flow+"/"+BuiltInRegistries.ITEM.getKey(item),actor,site,count,"");
    }
    /** Physical intake from an authorised block operation.
     * This can reconcile food, never certify a food supply. */
    public void salvage(UUID actor,UUID site,net.minecraft.core.BlockPos block,Item item,int count){
        if(count>0)append(Flow.SALVAGE+"/"+BuiltInRegistries.ITEM.getKey(item),actor,site,count," "+block.asLong());
    }
    /** The worker's own emergency footing leaves personal inventory
     * directly. It was never a site allocation or a warehouse expense. */
    public void personalStep(UUID actor,net.minecraft.core.BlockPos block,Item item) {
        append(Flow.PERSONAL_STEP+"/"+BuiltInRegistries.ITEM.getKey(item),actor,null,1," "+block.asLong());
    }
    /** A completed lesson is a service. There is no item to deposit or salvage. */
    void taught(CitizenRecord teacher, BuildingRecord school, CitizenRecord student) {
        append("TEACH/"+student.profession().serializedName(),teacher.id(),school.id(),1," "+student.id());
    }
    private void append(String key,UUID actor,UUID site,int count,String details) {
        totals.merge(key,(long)count,Long::sum);
        var server=net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        int tick=server==null?0:server.getTickCount();
        if(server==null || receiptTick!=tick){
            receiptTick=tick;
            tickEntries=0;
        }
        int keep=Math.max(SAVED_TAIL,++tickEntries);
        while(recent.size()>=keep)recent.removeFirst();
        recent.addLast((++events)+" "+elapsed+" "+key+" "+count+" "+(actor==null?"-":actor)+" "+(site==null?"-":site)+details);
    }
    public void gathered(Flow flow,CitizenRecord worker,BuildingRecord source,ItemStack stack,ItemStack remainder){
        int received=stack.getCount()-remainder.getCount();
        if (received<=0) return;
        record(flow,worker.id(),source==null?null:source.id(),stack.getItem(),received);
        worker.cargo().produced(stack,received);
        if(flow==Flow.CUT || flow==Flow.MINE){
            var output=source(stack.getItem());
            if(output!=null){
                output.made=elapsed;
                worker.cargo().gatheredMaterial(stack,received);
            }
        }
    }
    public void delivered(CitizenRecord worker, BuildingRecord store,ItemStack stack,int count){
        if (count<=0 || !SettlementInventoryService.operationalStorage(store)) return;
        record(Flow.DEPOSIT,worker.id(),store.id(),stack.getItem(),count);
        if(worker.cargo().newMaterial(stack,count)>0){
            var output=source(stack.getItem());
            if(output!=null)output.returned=elapsed;
        }
        int fresh=worker.cargo().fresh(stack,count);
        if (fresh<=0) return;
        record(Flow.FRESH_DELIVERY,worker.id(),store.id(),stack.getItem(),fresh);
        current.harvest.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),fresh,Integer::sum);
        int nutrition=usableNutrition(stack);
        if(nutrition==0)return; // grain can support a recipe, not an immediate meal
        current.publicFood+=nutrition*fresh;
        lastDelivery=elapsed;
    }
    public void sow(CitizenRecord worker,BuildingRecord farm,ItemStack seed,boolean fresh) {
        record(Flow.SOW,worker.id(),farm.id(),seed.getItem(),1);
        // Fresh cargo was retired on extraction. Previously credited seeds
        // need to be deducted from net edible deliveries once, here.
        if(!fresh)current.seedExpense+=usableNutrition(seed);
    }
    public void selfFed(CitizenRecord citizen,ItemStack ration) {
        record(Flow.SELF_FED,citizen.id(),null,ration.getItem(),1);
        current.self.merge(citizen.id(),Math.max(0,Math.min(100-citizen.nutrition(),usableNutrition(ration))),Integer::sum);
    }
    public CompoundTag save(){
        var t=new CompoundTag();
        background.saveInto(t);
        timber.save(t,"Timber");rock.save(t,"Rock");
        t.putInt("Version",1);t.putLong("Ticks",elapsed);t.putLong("Events",events);
        t.putLong("LastDelivery",lastDelivery);t.putLong("LastHire",lastHire);
        t.putInt("PopulationAtHire",populationAtHire);
        t.putString("Role",openRole);
        t.putLong("FirstShift",firstShift);t.putLong("LastShift",lastShift);t.putInt("UncoveredWork",uncoveredWork);
        var counts=new CompoundTag();
        totals.forEach(counts::putLong);t.put("Counts",counts);
        t.put("Current",current.save());
        if (previous!=null) t.put("Previous",previous.save());
        if (earlier!=null) t.put("Earlier",earlier.save());
        var list=new net.minecraft.nbt.ListTag();
        int skip=recent.size()-SAVED_TAIL;
        for(String entry:recent)if(skip--<=0)list.add(net.minecraft.nbt.StringTag.valueOf(entry));
        t.put("Recent",list);
        return t;
    }
    public void load(CompoundTag t) {
        if (t.getInt("Version")!=1) return;
        background.load(t);
        elapsed=Math.max(0,t.getLong("Ticks"));events=Math.max(0,t.getLong("Events"));
        timber.read(t,"Timber",elapsed);rock.read(t,"Rock",elapsed);
        lastDelivery=t.getLong("LastDelivery");lastHire=t.getLong("LastHire");
        populationAtHire=t.getInt("PopulationAtHire");
        resetDemand();
        if(t.contains("UncoveredWork") && t.getLong("FirstShift")>=0 && t.getLong("LastShift")>=t.getLong("FirstShift")){
            openRole=t.getString("Role");firstShift=t.getLong("FirstShift");lastShift=t.getLong("LastShift");
            uncoveredWork=Math.clamp(t.getInt("UncoveredWork"),0,2*DAY);
        }
        var counts=t.getCompound("Counts");
        for (String k:counts.getAllKeys()) totals.put(k,Math.max(0,counts.getLong(k)));
        current=Window.read(t.getCompound("Current"));
        previous=t.contains("Previous")?Window.read(t.getCompound("Previous")):null;
        earlier=t.contains("Earlier")?Window.read(t.getCompound("Earlier")):null;
        var list=t.getList("Recent",8);
        recent.clear();
        tickEntries=0;
        for(int i=Math.max(0,list.size()-SAVED_TAIL);i<list.size();i++) recent.add(list.getString(i));
    }
}
