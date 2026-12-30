package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.BlueprintTemplates;
import com.hkin.exiledsettlement.blueprint.MineBlueprint;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.settlement.FishingGround;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;

import java.util.*;

/** A read-only witness for one proposed shift. Each admitted seat needs a
 * different dry working position, reachable in both directions under the
 * same movement rules as the work itself. Never reserve or open a gate here. */
public final class WorkPassage {
    private final ServerLevel level;
    private final SettlementRecord town;
    private final SupplyPassage paths;
    private final Map<Item,Integer> available;
    private final Set<BlockPos> occupied = new HashSet<>();

    public WorkPassage(ServerLevel level, SettlementRecord town, Map<Item,Integer> stock) {
        this.level=level;
        this.town=town;
        paths=new SupplyPassage(level,town,4096);
        available=new IdentityHashMap<>(stock);
    }

    public SupplyPassage.Result check(CitizenRecord worker, BuildingRecord b, boolean newcomer) {
        var body=CitizenProjectionService.findTickingProjection(level,worker);
        if(body==null || b==null || !b.active() || b.demolitionQueued() || !b.operational()
                || !level.hasChunksAt(b.minCorner(),b.maxCorner()))return SupplyPassage.Result.UNKNOWN;
        var from=newcomer?paths.arrival(body):body.navigationFeetPosition();
        if(from==null)return SupplyPassage.Result.UNKNOWN;
        var goals=switch(b.type()){
            case FARM_FIELD -> crops(body,b,newcomer);
            case TREE_FARM -> trees(body,b,worker,newcomer);
            case FISHING_HUT -> FishingGround.stations(level,town,b.position(),32);
            case MINE -> MineProductionService.canExtract(level,b)
                    ?MineBlueprint.workPositions(b.position(),b.facing()):List.<BlockPos>of();
            case HUNTING_LODGE -> CitizenWorkService.huntingTargets(level,town,b.position())
                    .stream().map(a->a.blockPosition().immutable()).toList();
            case TOOL_WORKSHOP, SAWMILL -> paths.stations(b,body);
            case RESTAURANT, TAVERN -> com.hkin.exiledsettlement.settlement.CommunityCookingService.cookingStations(level,b);
            case SCHOOL -> b.repairPositions().isEmpty()?b.servicePositions():List.<BlockPos>of();
            default -> List.<BlockPos>of();
        };
        var options=goals.stream().filter(p->!occupied.contains(p) && level.hasChunkAt(p))
                .filter(body::canStandAtPosition).toList();
        if(options.isEmpty())return SupplyPassage.Result.BLOCKED;
        boolean fenced=FarmAccessService.enclosure(b) && !FarmAccessService.inside(b,from)
                && !BlueprintTemplates.entrancesForBuilding(b).isEmpty();
        var result=fenced?paths.passGate(body,from,b,options,false):paths.workplace(body,from,b,options);
        if(result==SupplyPassage.Result.REACHED)occupied.add(paths.reached());
        return result;
    }

    private List<BlockPos> crops(SettlementCitizenEntity body,BuildingRecord b,boolean newcomer){
        var targets=new ArrayList<BlockPos>();
        for(var p:CitizenWorkService.farmGroundPositions(b)){
            if(!level.hasChunkAt(p))continue;
            var state=level.getBlockState(p.above());
            if(state.getBlock() instanceof CropBlock crop && (!newcomer || crop.isMaxAge(state))
                    || state.isAir() && level.getBlockState(p).is(Blocks.FARMLAND)
                    && available.getOrDefault(BuildingProductionService.plantingSeed(b,p),0)>0)targets.add(p.above());
        }
        if(targets.isEmpty())return List.of();
        return CitizenWorkService.farmWorkPositions(body,b).stream()
                .filter(at->targets.stream().anyMatch(p->CitizenWorkService.farmInteractionVisible(level,at,p,body)))
                .toList();
    }

    private List<BlockPos> trees(SettlementCitizenEntity body,BuildingRecord farm,CitizenRecord worker,boolean newcomer){
        var options=new LinkedHashSet<BlockPos>();
        for(var p:CitizenWorkService.forestryTargets(level,farm)){
            if(!level.hasChunkAt(p) || level.getBlockState(p.below()).is(BlockTags.LOGS))continue;
            var root=CitizenWorkService.forestrySeed(level,farm,p);
            if(root!=null)around(body,farm,root,options);
        }
        if(options.isEmpty()){
            var seeds=new IdentityHashMap<Item,Integer>();
            if(!newcomer && farm.id().equals(worker.workBuildingId()))
                for(var stack:worker.inventory())seeds.merge(stack.getItem(),stack.getCount(),Integer::sum);
            available.forEach((item,n)->seeds.merge(item,n,Integer::sum));
            for(var lot:seeds.entrySet()){
                var item=lot.getKey();
                if(!CitizenEquipmentService.isForestrySeed(item)
                        || lot.getValue()<CitizenEquipmentService.plantingSeedMinimum(item))continue;
                for(var p:CitizenWorkService.plantingGrid(farm))
                    if(CitizenWorkService.canSowTree(level,farm,p,item))around(body,farm,p,options);
                if(!options.isEmpty())break;
            }
        }
        return List.copyOf(options);
    }

    private void around(SettlementCitizenEntity body,BuildingRecord farm,BlockPos p,Set<BlockPos> options){
        for(var at:CitizenWorkService.forestryStations(level,body,p))
            if(FarmAccessService.inside(farm,at)) options.add(at);
    }
}
