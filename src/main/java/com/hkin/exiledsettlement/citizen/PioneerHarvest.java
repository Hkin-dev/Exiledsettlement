package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.PrimaryMaterials;
import com.hkin.exiledsettlement.blueprint.SiteClearance;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.settlement.*;
import com.hkin.exiledsettlement.settlement.PioneerResources.Source;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.*;

/** One missing input for a real surveyed order. One ordinary worker at a
 * time. Gathering, carrying, storing and spending are four distinct events. */
public final class PioneerHarvest {
    private PioneerHarvest(){}
    private record Route(BlockPos target,BlockPos stand,UUID outlet,Approach approach){}
    /** Track the actual approach, not successful submissions of a motion command. */
    private static final class Approach {
        private double best=Double.POSITIVE_INFINITY;
        private int since;
        private boolean pickup;
        boolean stalled(SettlementCitizenEntity actor,BlockPos goal,boolean fetching){
            double distance=actor.distanceToSqr(goal.getX()+.5,goal.getY(),goal.getZ()+.5);
            if(fetching!=pickup || distance<best-.12){
                best=distance;since=actor.tickCount;pickup=fetching;
            }
            return actor.tickCount-since>240;
        }
    }
    private record Tool(BuildingRecord bin,Item item){}
    private static final class Search {
        final Map<BlockPos,Long> deferred=new HashMap<>();
        long next;
        String status="";
    }
    private static final Map<SettlementRecord,Search> searches=new WeakHashMap<>();
    private static final Map<CitizenRecord,Route> routes=new WeakHashMap<>();

    public static String status(SettlementRecord town){
        var s=searches.get(town);return s==null?"":s.status;
    }
    public static void idle(SettlementRecord town){searches.remove(town);}
    private static boolean needed(ServerLevel level,SettlementRecord town,boolean tree){
        var group=tree?Items.OAK_LOG:Items.COBBLESTONE;
        if(!AutonomyService.needsSurfaceSupply(level,town,group))return false;
        for(var c:town.citizens())if(c.alive() && c.cargo().pendingDelivery())
            for(var lot:c.inventory())if(!lot.isEmpty() && c.cargo().delivering(lot.getItem())
                    && PrimaryMaterials.matches(group,lot.getItem()))return false;
        return true;
    }
    private static boolean canUse(Source target,ItemStack tool){
        return target.tree()?tool.getItem() instanceof AxeItem:
                tool.getItem() instanceof PickaxeItem && tool.isCorrectToolForDrops(target.block().defaultBlockState());
    }
    private static int toolSlot(CitizenRecord c, Source target){
        return c.findInventorySlot(stack->canUse(target,stack));
    }
    private static Tool supplies(ServerLevel l,SettlementRecord s,Source target){
        for(var bin:PublicStores.open(l,s))for(var item:bin.units(false).keySet())
            if((item instanceof PickaxeItem || item instanceof AxeItem) && canUse(target,new ItemStack(item)))
                return new Tool(bin.building(),item);
        return null;
    }
    private static ItemStack goods(Source target){
        return new ItemStack(target.block()==Blocks.STONE?Blocks.COBBLESTONE:target.block());
    }
    private static boolean room(ServerLevel l,SettlementRecord s,BuildingRecord outlet,Source target){
        if(outlet==null || !PublicStores.eligible(l,s,outlet))return false;
        if(WarehouseStock.applies(outlet))return outlet.warehouseStock().room()>=(target.tree()?16:1);
        return WarehouseInventoryService.canAccept(l,outlet,goods(target));
    }
    private static boolean station(ServerLevel l,SettlementRecord town,SettlementCitizenEntity actor,Source source,BlockPos at){
        return !source.includes(at) && !source.includes(at.below()) && l.hasChunkAt(at)
                && town.contains(at) && !town.community().danger(at) && actor.canStandAtPosition(at)
                && CitizenInteractionRange.visibleAt(l,actor,at,source.root());
    }

    private static Route plan(ServerLevel l, SettlementRecord town, SettlementCitizenEntity actor,
                              Source source,BlockPos origin,Tool pickup) {
        var paths=new SupplyPassage(l,town,2400);
        if(pickup!=null){
            if(paths.reachable(actor,origin,pickup.bin())!=SupplyPassage.Result.REACHED)return null;
            origin=paths.reached();
        }
        var options=new LinkedHashSet<BlockPos>();
        var root=source.root();
        for(var p:BlockPos.betweenClosed(root.offset(-3,-1,-3),root.offset(3,1,3))){
            if(p.getX()==root.getX() && p.getZ()==root.getZ())continue;
            if(station(l,town,actor,source,p))options.add(p.immutable());
        }
        if(paths.search(actor,origin,options)!=SupplyPassage.Result.REACHED)return null;
        var stand=paths.reached();
        for(var bin:PublicStores.open(l,town)){
            if(room(l,town,bin.building(),source)
                    && paths.afterCut(actor,stand,bin.building(),source::includes)==SupplyPassage.Result.REACHED)
                return new Route(root,stand,bin.building().id(),new Approach());
        }
        return null;
    }

    static boolean assign(ServerLevel l,SettlementRecord town,CitizenRecord worker,
                          SettlementCitizenEntity actor,Set<BlockPos> claimed){
        if(!town.natural() || actor==null || worker.profession()!=CitizenProfession.WORKER
                || worker.hasManualAssignment() || worker.preferredWorksiteId()!=null
                || worker.workState()!=CitizenWorkState.IDLE || !AutonomyService.missingSource(l,town))return false;
        var s=searches.computeIfAbsent(town,k->new Search());
        long now=l.getGameTime();
        if(s.next>now || town.citizens().stream().anyMatch(c->c.alive() && c.workState()==CitizenWorkState.TO_GATHER))return false;
        s.next=now+40;
        boolean tree=needed(l,town,true),stone=needed(l,town,false);
        if(!tree && !stone){s.status="";return false;}
        s.deferred.values().removeIf(due->now>=due);
        var from=actor.navigationFeetPosition();
        var choices=town.resources.candidates().stream().filter(t->t.tree()?tree:stone)
                .filter(t->!claimed.contains(t.root()) && !s.deferred.containsKey(t.root()))
                .sorted(Comparator.comparingDouble((Source t)->from.distSqr(t.root())).thenComparing(Source::root)).toList();
        int checked=0;
        boolean pick=false;
        for(var p:choices){
            if(++checked>3)break;
            if(!town.resources.valid(l,town,p) || worker.inventoryCapacityFor(goods(p))<(p.tree()?16:1)){
                s.deferred.put(p.root(),now+600);continue;
            }
            int slot=toolSlot(worker,p);
            var pickup=slot>=0?null:supplies(l,town,p);
            if(!p.tree() && slot<0 && pickup==null){pick=true;continue;}
            var route=plan(l,town,actor,p,from,pickup);
            if(route==null){s.deferred.put(p.root(),now+600);continue;}
            if(!worker.startTask(CitizenWorkState.TO_GATHER,p.root(),null,null))return false;
            worker.selectActiveSlot(slot);
            routes.put(worker,route);
            claimed.add(p.root());
            s.status=worker.name()+" 正在采集"+(p.tree()?"原木":"露石")+" · "+p.root().toShortString();
            return true;
        }
        s.status=pick?"采石缺少可用的镐，等待归仓或制工具"
                :"建村勘察 "+town.resources.surveyed()+" 区块，"+(checked>3?"继续核实采集点":
                "尚无已核实可往返的"+(tree&&stone?"木石":tree?"树木":"露石")+"，稍后复查");
        if(choices.isEmpty())s.next=now+200;
        return false;
    }

    private static boolean fetch(ServerLevel level,SettlementSavedData data,SettlementRecord s,CitizenRecord c,
                                 SettlementCitizenEntity actor,Source target,Tool tool){
        var b=tool.bin();
        var at=WarehouseInventoryService.reserveExtractionPosition(level,b,actor,tool.item());
        if(at==null)return false;
        if(!WarehouseInventoryService.canInteract(level,b,actor)){
            CitizenWorkService.moveToWarehouseStation(level,data,c,actor,at,CitizenActivity.GATHERING);
            return true;
        }
        var taken=WarehouseInventoryService.extractItemForResident(level,b,actor,tool.item(),1,
                stack->canUse(target,stack)?c.inventoryCapacityFor(stack):0);
        if(taken.isEmpty())return false;
        var overflow=c.insertIntoInventory(taken);
        if(!overflow.isEmpty())Block.popResource(level,actor.blockPosition(),overflow);
        WarehouseInventoryService.releaseInteractionPosition(level,actor);
        c.selectActiveSlot(toolSlot(c,target));
        CitizenWorkService.syncHeldItem(c,actor);
        data.touch();
        return overflow.isEmpty();
    }

    private static void end(ServerLevel l,SettlementSavedData data,SettlementRecord town,CitizenRecord c,
                            SettlementCitizenEntity actor,boolean defer){
        var s=searches.get(town);
        if(s!=null){
            if(defer && c.targetPosition()!=null)s.deferred.put(c.targetPosition(),l.getGameTime()+600);
            s.status="";
        }
        routes.remove(c);
        CitizenWorkService.clear(data,c,actor);
    }

    static void work(ServerLevel l,SettlementSavedData data,SettlementRecord town,CitizenRecord c,
                     SettlementCitizenEntity actor){
        var at=c.targetPosition();
        var target=at==null?null:town.resources.at(at);
        var route=routes.get(c);
        if(target==null || route==null || !at.equals(route.target()) || !town.autonomous()
                || town.community().constructionPaused()
                || !town.construction.clear() || c.profession()!=CitizenProfession.WORKER
                || c.hasManualAssignment() || c.preferredWorksiteId()!=null
                || !l.hasChunkAt(at) || !l.getBlockState(at).is(target.block())
                || !AutonomyService.missingSource(l,town)){
            end(l,data,town,c,actor,false);return;
        }
        if("NO_PATH".equals(c.workFailure()) || "STUCK".equals(c.workFailure())
                || !room(l,town,town.building(route.outlet()),target)){
            end(l,data,town,c,actor,true);return;
        }
        int slot=toolSlot(c,target);
        if(slot<0){
            var supply=supplies(l,town,target);
            if(supply!=null){
                if(route.approach().stalled(actor,supply.bin().position(),true)
                        || !fetch(l,data,town,c,actor,target,supply))end(l,data,town,c,actor,true);
                return;
            }
            if(!target.tree()){end(l,data,town,c,actor,true);return;}
        }
        if(c.activeSlot()!=slot){c.selectActiveSlot(slot);CitizenWorkService.syncHeldItem(c,actor);}
        // Arrival has a physical tolerance. The predicted centre may be hidden
        // behind a leaf at the actor's real eye position, or a nearby point may
        // already give a valid reach. Only the actual foot and eye award time.
        var feet=actor.navigationFeetPosition();
        if(!actor.onGround() || target.includes(feet) || target.includes(feet.below())
                || !town.contains(feet) || town.community().danger(feet)
                || !actor.canStandAtPosition(feet) || !CitizenInteractionRange.visible(actor,at)){
            c.labour().pause();
            if(!station(l,town,actor,target,route.stand()) || route.approach().stalled(actor,route.stand(),false)){
                end(l,data,town,c,actor,true);return;
            }
            if(feet.equals(route.stand()) && !actor.isCenteredOnConstructionBlock(feet)){
                if(!actor.hasActiveConstructionMovement())actor.beginConstructionCentering(feet,CitizenWorkService.WALK_SPEED);
            }else CitizenWorkService.move(data,c,actor,route.stand(),CitizenActivity.GATHERING);
            return;
        }
        actor.stopSettlementNavigation();
        var tool=slot<0?ItemStack.EMPTY:c.inventoryItem(slot);
        CitizenWorkService.setActivity(data,c,actor,CitizenActivity.GATHERING,"");
        if(!c.labour().ready(l.getGameTime(),CitizenWorkState.TO_GATHER,town.id(),at,
                CitizenWorkService.PRODUCTION_CYCLE,CitizenToolSpeed.multiplier(c,tool)))return;
        // Revalidate the actual demand, route, living object and local rights
        // at the moment of work. No stock credit until a later, real deposit.
        if(!needed(l,town,target.tree()) || !town.resources.valid(l,town,target)
                || new SupplyPassage(l,town,1600).afterCut(actor,feet,town.building(route.outlet()),target::includes)
                    !=SupplyPassage.Result.REACHED || c.inventoryCapacityFor(goods(target))<(target.tree()?16:1)){
            end(l,data,town,c,actor,true);return;
        }
        try(var edit=town.construction.removal(l,town,c.id(),"Gather",target.tree()?target.crown():List.of(at))){
            if(!edit.ready()){end(l,data,town,c,actor,false);return;}
            var result=SiteClearance.clear(l,at,actor,tool,target::includes);
            if(!result.failure().isEmpty() || !result.removed().contains(at)){
                if("PROTECTED_AREA".equals(result.failure()))town.resources.release(at);
                data.touch();
                end(l,data,town,c,actor,true);return;
            }
            town.resources.release(at);
            c.damageInventoryItem(slot,1);
            for(var drop:result.drops()){
                var overflow=c.insertIntoInventory(drop);
                town.ledger().gathered(TownLedger.Flow.GATHER,c,null,drop,overflow);
                c.cargo().dispatch(drop,drop.getCount()-overflow.getCount());
                if(!overflow.isEmpty())Block.popResource(l,at,overflow);
            }
            edit.commit();
            data.touch();
        }
        end(l,data,town,c,actor,false);
    }
}
