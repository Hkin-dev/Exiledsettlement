package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.BlueprintTemplates;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;

import java.util.*;

/**
 * Bootstraps the first iron tools without an iron-consuming workshop.
 * Transport is ordinary resident inventory. The template furnace owns
 * processing time, recipe, fuel and result (including across chunk unload).
 * Only a batch started in an empty communal furnace may be collected.
 */
public final class CampSmelter {
    private CampSmelter() {}
    private static final String OWNER = "exiledsettlement.CampBatch";
    private static final int BATCH = 8;
    private static final Map<SettlementRecord,Long> reviews = new WeakHashMap<>();
    private static final Map<BuildingRecord,List<BlockPos>> furnaces = new WeakHashMap<>();
    private record Job(BuildingRecord camp, BlockPos at, FurnaceBlockEntity box, Item input, int amount) {}

    private static List<BlockPos> positions(BuildingRecord camp) {
        return furnaces.computeIfAbsent(camp, b -> BlueprintTemplates.createForBuilding(b).placements().stream()
                .filter(p -> p.mode().isFinalStructure() && p.state().is(Blocks.FURNACE))
                .map(p -> p.position().immutable()).distinct().toList());
    }

    /** Only batches explicitly owned by this town belong in its workshop inventory. */
    public static List<FurnaceBlockEntity> batches(ServerLevel level,SettlementRecord town,BuildingRecord camp){
        if(camp.type()!=BuildingType.STARTER_CAMP || !BlueprintTemplates.hasTemplate(camp))return List.of();
        var owned=new ArrayList<FurnaceBlockEntity>();
        for(var p:positions(camp))if(level.hasChunkAt(p) && level.getBlockEntity(p) instanceof FurnaceBlockEntity box){
            var tag=box.getPersistentData();
            if(tag.hasUUID(OWNER) && town.id().equals(tag.getUUID(OWNER)))owned.add(box);
        }
        return owned;
    }
    private static boolean eligible(ServerLevel level,SettlementRecord town,BuildingRecord b) {
        return b.operational() && b.active() && !b.demolitionQueued() && level.hasChunkAt(b.position())
                && !town.community().danger(b.position());
    }

    private static int available(ServerLevel level,SettlementRecord town,Item item) {
        int total=0;
        for (var store:SettlementInventoryService.warehouses(town)) if(eligible(level,town,store))
            total+=WarehouseInventoryService.summarize(level,store).getOrDefault(item,0);
        return total;
    }

    private static Job plan(ServerLevel level,SettlementRecord town,BlockPos required) {
        if (!town.autonomous() || town.community().evacuation || town.creativeCoreInstalled()) return null;
        for (var b:town.buildings()) {
            if(b.type()!=BuildingType.STARTER_CAMP || !eligible(level,town,b) || !BlueprintTemplates.hasTemplate(b))continue;
            for (var at:positions(b)) {
                if(required!=null && !required.equals(at) || !level.hasChunkAt(at) || !town.contains(at)
                        || town.community().danger(at) || !(level.getBlockEntity(at) instanceof FurnaceBlockEntity box))continue;
                boolean lit=level.getBlockState(at).getValue(AbstractFurnaceBlock.LIT);
                var data=box.getPersistentData();
                boolean ours=data.hasUUID(OWNER) && town.id().equals(data.getUUID(OWNER));
                var input=box.getItem(0);
                var output=box.getItem(2);
                if (!ours && (!box.isEmpty() || lit))continue;
                if (!input.isEmpty() && !input.is(Items.RAW_IRON) || !output.isEmpty() && !output.is(Items.IRON_INGOT))continue;
                if (ours && input.isEmpty() && !output.isEmpty() && WarehouseCrafting.plain(output))
                    return new Job(b,at,box,null,output.getCount());
                if (lit || !box.getItem(1).isEmpty() || !output.isEmpty())continue;
                int coal=available(level,town,Items.COAL);
                int charcoal=available(level,town,Items.CHARCOAL);
                // Housing has first call on heat. A batch out in transit counts
                // as cargo, never as a unit of available public fuel.
                int reserve=FoodSupply.heatingReserve(level,town,0);
                if(!input.isEmpty()){
                    if(coal+charcoal>reserve || required!=null)
                        return new Job(b,at,box,coal>0?Items.COAL:Items.CHARCOAL,1);
                    continue;
                }
                // A shipment already headed to the store suppresses redundant
                // production. Purchasing still sees only the quantity deposited.
                if(coal+charcoal<=reserve || available(level,town,Items.IRON_INGOT)>=BATCH
                        || town.citizens().stream().anyMatch(c->c.alive() && c.cargo().delivering(Items.IRON_INGOT)))continue;
                if(required!=null || available(level,town,Items.RAW_IRON)>=BATCH)
                    return new Job(b,at,box,Items.RAW_IRON,BATCH);
            }
        }
        return null;
    }

    public static boolean assign(ServerLevel level,SettlementRecord town,CitizenRecord worker) {
        if(!town.autonomous() || worker.profession()!=CitizenProfession.WORKER || worker.preferredWorksiteId()!=null
                || worker.workState()!=CitizenWorkState.IDLE || level.getGameTime()<reviews.getOrDefault(town,0L))return false;
        reviews.put(town,level.getGameTime()+100);
        if(town.citizens().stream().anyMatch(c->c.alive() && c.workState()==CitizenWorkState.TO_SMELTER))return false;
        var job=plan(level,town,null);
        if(job==null)return false;
        Item cargo=job.input==null ? Items.IRON_INGOT:job.input;
        if(worker.inventoryCapacityFor(new ItemStack(cargo))<job.amount)return false;
        worker.selectActiveSlot(-1);
        return worker.startTask(CitizenWorkState.TO_SMELTER,job.at,null,null);
    }

    private static boolean fetch(ServerLevel l,SettlementSavedData data,SettlementRecord town,CitizenRecord c,
                                 SettlementCitizenEntity actor,Job job) {
        if(job.input==null)return false;
        if(job.input!=Items.RAW_IRON && available(l,town,Items.COAL)+available(l,town,Items.CHARCOAL)
                <=FoodSupply.heatingReserve(l,town,0))return false;
        var source=SettlementInventoryService.warehouses(town).stream().filter(b->eligible(l,town,b)
                && WarehouseInventoryService.summarize(l,b).getOrDefault(job.input,0)>0)
                .min(Comparator.comparingDouble(b->actor.blockPosition().distSqr(b.position()))).orElse(null);
        if(source==null)return false;
        var station=WarehouseInventoryService.reserveExtractionPosition(l,source,actor,job.input);
        if(station==null)return false;
        if(!WarehouseInventoryService.canInteract(l,source,actor)) {
            CitizenWorkService.moveToWarehouseStation(l,data,c,actor,station,CitizenActivity.SMELTING);
            return true;
        }
        var taken=WarehouseInventoryService.extractItemForResident(l,source,actor,job.input,job.amount,
                stack->WarehouseCrafting.plain(stack) ? c.inventoryCapacityFor(stack):0);
        if(taken.isEmpty())return false;
        var remaining=c.insertIntoInventory(taken);
        if(!remaining.isEmpty())Block.popResource(l,actor.blockPosition(),remaining);
        c.selectActiveSlot(c.findInventorySlot(st->st.is(job.input) && WarehouseCrafting.plain(st)));
        WarehouseInventoryService.releaseInteractionPosition(l,actor);
        CitizenWorkService.syncHeldItem(c,actor);
        data.touch();
        return true;
    }

    static void work(ServerLevel l,SettlementSavedData data,SettlementRecord town,CitizenRecord c,
                     SettlementCitizenEntity actor) {
        var at=c.targetPosition();
        var job=at==null || c.profession()!=CitizenProfession.WORKER?null:plan(l,town,at);
        if(job==null || "NO_PATH".equals(c.workFailure()) || "STUCK".equals(c.workFailure())) {
            CitizenWorkService.clear(data,c,actor);return;
        }
        var held=c.carriedItem();
        if(job.input!=null && held.isEmpty()){
            if(!fetch(l,data,town,c,actor,job))CitizenWorkService.clear(data,c,actor);
            return;
        }
        if(!CitizenInteractionRange.visible(actor,at)) {
            var choices=new ArrayList<BlockPos>();
            for(int dx=-3;dx<=3;dx++)for(int dz=-3;dz<=3;dz++)for(int dy=-1;dy<=1;dy++){
                var station=at.offset(dx,dy,dz);
                if(!l.hasChunkAt(station)||!town.contains(station)||town.community().danger(station)
                        || !actor.canStandAtPosition(station) || !CitizenInteractionRange.visibleAt(l,actor,station,at))continue;
                choices.add(station);
            }
            choices.sort(Comparator.comparingDouble(p->p.distSqr(actor.blockPosition())));
            var destination=actor.findReachableBedStation(choices);
            if(destination==null)CitizenWorkService.clear(data,c,actor);
            else CitizenWorkService.move(data,c,actor,destination,CitizenActivity.SMELTING);
            return;
        }
        if(job.input==null) {
            int capacity=c.inventoryCapacityFor(job.box.getItem(2));
            var ingots=job.box.removeItem(2,Math.min(capacity,job.amount));
            if(!ingots.isEmpty()){
                int count=ingots.getCount();
                var extra=c.insertIntoInventory(ingots);
                if(!extra.isEmpty())Block.popResource(l,at,extra);
                c.cargo().dispatch(ingots,count-extra.getCount());
                town.ledger().record(TownLedger.Flow.FORGE_OUTPUT,c.id(),job.camp.id(),Items.IRON_INGOT,count);
            }
            if(job.box.isEmpty())job.box.getPersistentData().remove(OWNER);
        } else {
            boolean fuel=job.input!=Items.RAW_IRON;
            int slot=fuel?1:0;
            if(job.box.getItem(slot).isEmpty() && WarehouseCrafting.plain(held)
                    && (fuel ? held.is(Items.COAL)||held.is(Items.CHARCOAL):held.is(Items.RAW_IRON))
                    && job.box.canPlaceItem(slot,held)) {
                var paid=c.extractInventorySlot(c.activeSlot(),job.amount);
                if(!paid.isEmpty()){
                    job.box.getPersistentData().putUUID(OWNER,town.id());
                    job.box.setItem(slot,paid);
                    town.ledger().record(TownLedger.Flow.FORGE_INPUT,c.id(),job.camp.id(),paid.getItem(),paid.getCount());
                }
            }
        }
        job.box.setChanged();
        CitizenWorkService.clear(data,c,actor);
        if(c.cargo().pendingDelivery())CitizenWorkService.assignPersonalDelivery(l,town,c);
        data.touch();
    }
}
