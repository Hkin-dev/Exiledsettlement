package com.hkin.exiledsettlement.road;

import com.hkin.exiledsettlement.blueprint.BlueprintTemplates;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.citizen.*;
import com.hkin.exiledsettlement.region.ProductionRegionService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.terrain.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import java.util.*;

/** A pre-existing store can open onto a flooded step. Close only a
 * shallow notch along its own sill, never extend a causeway out to sea.
 * Ordinary entrance earthwork owns the bill, not the paid bridge. */
final class BridgeSupplyApron {
    private BridgeSupplyApron() {}

    static boolean prepare(ServerLevel level,SettlementRecord town,TerrainProject span,BlockPos end){
        if(!span.playerBridge.buildingModel || !town.autoRoads().enabled || town.terrain().publicPaused
                || !BridgeRoadConnections.side(town,span.id,end,town.corePosition())
                || town.buildings().stream().anyMatch(b->b.operational() && b.active() && CampStorageAccess.applies(b)))return false;
        var body=town.citizens().stream().filter(CitizenRecord::alive)
                .map(c->CitizenProjectionService.findTickingProjection(level,c)).filter(Objects::nonNull).findFirst().orElse(null);
        if(body==null || !level.isPositionEntityTicking(end))return false;
        var access=new SupplyPassage(level,town,1280).bridgeAccess(body);
        if(access.stations().isEmpty())return false;
        var floors=new HashSet<>(CitizenArrivalService.supplyGround(level,town,body,access));
        // Do not promise an exit when everyone is marooned outside.
        if(floors.isEmpty() || town.citizens().stream().filter(CitizenRecord::alive)
                .map(c->CitizenProjectionService.findTickingProjection(level,c)).filter(Objects::nonNull)
                .noneMatch(worker->floors.contains(worker.navigationFeetPosition())))return false;
        for(var store:SettlementInventoryService.warehouses(town)){
            if(!PublicStores.eligible(level,town,store) || !WarehouseInventoryService.requiresStorageInterior(store)
                    || !BlueprintTemplates.hasTemplate(store) || access.stations().stream().noneMatch(store::containsColumn))continue;
            // Only one doorway repair at a time for this store.
            if(town.terrain().dependingOn(store.id()).stream().anyMatch(w->w.entranceAccess
                    && !w.completed && !w.cancelled && !w.done()))continue;
            // A functioning dry exit needs no additional footprint.
            if(floors.stream().anyMatch(p->!store.containsColumn(p)
                    && Direction.Plane.HORIZONTAL.stream().anyMatch(d->!store.containsColumn(p.relative(d))
                    && floors.contains(p.relative(d)))))continue;
            var template=BlueprintTemplates.createForBuilding(store);
            for(var door:template.entrances()){
                var threshold=RoadEntranceService.outside(template,door);
                var inner=threshold.relative(door.outward().getOpposite()).above();
                if(!BridgeRoadConnections.side(town,span.id,end,threshold)
                        || !body.canStandAtPosition(inner) || new SupplyPassage(level,town,1280)
                        .fromStations(body,access.stations(),inner)!=SupplyPassage.Result.REACHED)continue;
                for(var along:List.of(door.outward().getClockWise(),door.outward().getCounterClockWise())){
                    var steps=new ArrayList<TerrainProject.Step>();
                    for(int i=0;i<2;i++){
                        var at=threshold.relative(along,i);
                        if(!store.containsColumn(at.relative(door.outward().getOpposite()))
                                || !permitted(level,town,at) || !BridgeRoadConnections.side(town,span.id,end,at))break;
                        steps.add(new TerrainProject.Step(at,Blocks.COBBLESTONE.defaultBlockState(),level.getBlockState(at)));
                        boolean land=false;
                        for(var dir:List.of(along,door.outward())){
                            var feet=at.relative(dir).above();
                            if(town.contains(feet) && level.isPositionEntityTicking(feet) && !floors.contains(feet)
                                    && !store.containsColumn(feet) && body.canStandAtPosition(feet)
                                    && TerrainWorkSafety.safeStation(level,feet)
                                    && BridgeConstructionSequence.dryStand(level,feet)
                                    && new SupplyPassage(level,town,1280).fromStations(body,access.stations(),feet)
                                    ==SupplyPassage.Result.BLOCKED
                                    && Direction.Plane.HORIZONTAL.stream().map(feet::relative)
                                    .anyMatch(next->town.contains(next) && !store.containsColumn(next)
                                            && level.isPositionEntityTicking(next) && body.canStandAtPosition(next)
                                            && BridgeConstructionSequence.dryStand(level,next)
                                            && body.canTraverseRecordedConstructionEdge(feet,next)
                                            && body.canTraverseRecordedConstructionEdge(next,feet))){
                                land=true;break;
                            }
                        }
                        if(!land)continue;
                        var quota=OptionalWorkBudget.snapshot(town);
                        if(!quota.fits(steps,null))return false;
                        var work=ProductionRegionService.publish(level,town,store.id(),"桥梁接路 · 仓门落脚面",threshold,steps);
                        if(work==null)return false;
                        work.road=true;work.explicit=false;work.entranceAccess=true;
                        for(var step:steps)work.groundSurfaces.add(step.position());
                        work.dependencies.add(span.id);
                        town.terrain().index(work);
                        quota.reserve(steps,null);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean permitted(ServerLevel level,SettlementRecord town,BlockPos at){
        if(!level.isPositionEntityTicking(at) || !RoadEarthworkService.permitted(level,town,at)
                || BridgeService.column(town,at) || town.terrain().cells.containsKey(at)
                || RoadSpaceData.get(level).contains(at) || !TerrainSurface.ground(level,at.below()))return false;
        var goal=PublicGroundService.targetAt(town,at);
        if(goal!=null && goal!=at.getY())return false;
        var water=level.getBlockState(at);
        return water.is(Blocks.WATER) && water.getFluidState().isSource()
                && level.getBlockState(at.above()).isAir() && level.getBlockState(at.above(2)).isAir();
    }

    static boolean allowed(ServerLevel level,SettlementRecord town,TerrainProject work,CitizenRecord resident){
        if(!work.entranceAccess || !work.road)return true;
        for(var id:work.dependencies){
            var parent=town.terrain().projects.get(id);
            if(parent==null || parent.playerBridge==null)continue;
            if(parent.cancelled || parent.playerBridge.paused || !town.autoRoads().enabled || town.terrain().publicPaused)return false;
            if(work.dependencies.stream().map(town::building).filter(Objects::nonNull)
                    .noneMatch(store->PublicStores.eligible(level,town,store)))return false;
            var body=CitizenProjectionService.findTickingProjection(level,resident);
            if(body==null)return false;
            var access=new SupplyPassage(level,town,1280).bridgeAccess(body);
            return new SupplyPassage(level,town,1280).fromStations(body,access.stations(),body.navigationFeetPosition())
                    ==SupplyPassage.Result.REACHED;
        }
        return true;
    }
}
