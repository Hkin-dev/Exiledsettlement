package com.hkin.exiledsettlement.building;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.region.FarmConstructionPolicy;
import com.hkin.exiledsettlement.registry.ExiledSettlementTags;
import com.hkin.exiledsettlement.road.BridgeService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.terrain.TerrainService;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * A damage mark is an obligation to inspect. Only an executable, funded
 * operation calls for a worker. The same inspection is repeated at the site.
 * Repairs to an automatic route or its bridge belong to its original project.
 */
public final class RepairWork {
    public record Action(@Nullable BuildingBlueprintTemplate template, BlueprintPlacement goal,
                         BlueprintPlacement charge, List<BlockPos> footprint, boolean irrigation) {
        public boolean pair() { return footprint.size()==2; }
        public boolean refill() { return irrigation && IrrigationConstructionService.waterlogging(template,charge); }
        public BlockState target() { return irrigation ? charge.state() : goal.state(); }
        public boolean funded(ServerLevel level,SettlementRecord town) {
            return ConstructionOrder.available(level,town,charge.material(),charge.materialCount());
        }
    }

    public record Inspection(boolean resolved,@Nullable Action action,String obstacle) {
        public boolean ready() { return action!=null; }
    }
    private static final Inspection DONE = new Inspection(true,null,"");
    private static final Inspection EXTERNAL = new Inspection(false,null,"");
    private static Inspection waitFor(String reason) { return new Inspection(false,null,reason); }

    // The position, not a worker, remembers a veto. This scheduling hint is
    // deliberately transient: a restart must re-check real damage and authority.
    private record Key(@Nullable UUID owner, BlockPos at) {}
    private record Hold(BlockState before, BlockState target, String reason, long until, int delay) {}
    private final Map<Key,Hold> holds = new HashMap<>();
    private static Key key(@Nullable BuildingRecord building,BlockPos at) {
        return new Key(building==null ? null : building.id(),at.immutable());
    }
    private void forget(@Nullable BuildingRecord building,BlockPos p) {
        if (!holds.isEmpty()) holds.remove(key(building,p));
    }
    public void completed(@Nullable BuildingRecord building,BlockPos p) {
        forget(building,p);
        if (building!=null) building.effort.forget(p);
    }
    public void postpone(ServerLevel level,@Nullable BuildingRecord building,Action action,String reason) {
        for (var at : action.footprint()) {
            var index=key(building,at);
            var before=level.getBlockState(at);
            var prior=holds.get(index);
            int delay=WorksitePermission.delay(reason,prior!=null && prior.before==before && prior.target==action.target()
                    && prior.reason.equals(reason) ? prior.delay : 0);
            holds.put(index,new Hold(before,action.target(),reason,level.getGameTime()+delay,delay));
        }
    }
    private static BlueprintPlacement common(BlockPos at,BlockState state) {
        var item = state.is(Blocks.FARMLAND) || state.is(Blocks.DIRT_PATH) ? Items.DIRT : state.getBlock().asItem();
        return new BlueprintPlacement(at,state,item==Items.AIR?null:item);
    }

    public Inspection inspect(ServerLevel level,SettlementRecord town,@Nullable BuildingRecord building,BlockPos at) {
        boolean road=building==null;
        if (at==null || (road ? !town.roadRepairPositions().contains(at)
                : !building.active() || building.demolitionQueued() || !building.repairPositions().contains(at)))
            return EXTERNAL;
        if (level.isOutsideBuildHeight(at) || !level.hasChunkAt(at) || MobRecoveryService.owns(town,at)) return EXTERNAL;
        if (FarmConstructionPolicy.farm(building) && !TerrainService.productionStructure(building,at)) return EXTERNAL;

        var expected=BuildingRepairService.expectedState(level,town,building,at);
        if (expected==null) return DONE;
        var current=level.getBlockState(at);
        var template=road ? null : BlueprintTemplates.createForBuilding(building);
        var goal=road ? common(at,expected) : template.placementAt(at);
        if (goal==null) return EXTERNAL;
        var parts=road ? List.of(goal) : BlueprintPlacementGroups.parts(template,goal);
        if (parts.isEmpty()) return waitFor("BLUEPRINT_INVALID_PAIR");
        for (var part : parts) if (!level.hasChunkAt(part.position())) return EXTERNAL;
        if (road ? current.equals(expected) : BlueprintPlacementGroups.satisfied(level,template,goal)) return DONE;
        if (road && (BridgeService.owner(town,at)!=null || town.autoRoads().routes.values().stream()
                .anyMatch(route -> !route.suppressed && route.containsCell(at)))) return EXTERNAL;
        boolean irrigation=!road && IrrigationConstructionService.applies(template,goal);
        var charge=goal;
        if (irrigation) {
            if (!BuildingRepairService.automaticAt(town,at)) return waitFor("PROTECTED_AREA");
            charge=IrrigationConstructionService.stage(level,template,goal);
            if (!IrrigationConstructionService.ready(level,template,charge)) return waitFor("FARM_EARTHWORK_NO_SUPPORT");
        } else if (parts.size()==2) {
            var billed=BlueprintPlacementGroups.billedPart(template,goal);
            charge=template.primaryMaterials() && (billed.fabricated() || billed.material()!=null)
                    ? billed : common(billed.position(),billed.state());
        }
        var action=new Action(template,goal,charge,parts.stream().map(BlueprintPlacement::position).toList(),irrigation);
        if (!action.pair() && !action.refill() && !current.isAir() && !current.is(ExiledSettlementTags.REPLACEABLE_FOUNDATION))
            return waitFor("REPAIR_POSITION_OCCUPIED");
        for (var part : parts) {
            var p=part.position();
            if (!town.contains(p) || town.community().danger(p) || MobRecoveryService.owns(town,p))
                return waitFor("PROTECTED_AREA");
            if (action.pair()) {
                var live=level.getBlockState(p);
                if (!BlueprintService.matchesPlacedState(live,part.state())
                        && (!live.canBeReplaced() || !live.getFluidState().isEmpty() || level.getBlockEntity(p)!=null))
                    return waitFor("REPAIR_POSITION_OCCUPIED");
            }
            if (holds.isEmpty()) continue;
            var hold=holds.get(key(building,p));
            if (hold!=null && hold.before==level.getBlockState(p) && hold.until>level.getGameTime())
                return waitFor(hold.reason);
        }
        return new Inspection(false,action,"");
    }

    public boolean needsWorker(ServerLevel level,SettlementRecord town) {
        if (town.community().emergencySupply()) return false;
        for (var b : town.buildings()) {
            if (!b.active() || b.demolitionQueued() || !level.hasChunkAt(b.position())) continue;
            for (var at : b.repairPositions()) {
                var result=inspect(level,town,b,at);
                if (result.ready() && result.action.funded(level,town)) return true;
            }
        }
        for (var at : town.roadRepairPositions()) {
            var result=inspect(level,town,null,at);
            if (result.ready() && result.action.funded(level,town)) return true;
        }
        return false;
    }

    public String notice(ServerLevel level,SettlementRecord town) {
        // Forget abandoned orders even if their previous worker never returns.
        holds.keySet().removeIf(k -> k.owner==null ? !town.roadRepairPositions().contains(k.at)
                : town.building(k.owner)==null || !town.building(k.owner).active()
                || !town.building(k.owner).repairPositions().contains(k.at));
        for (var b : town.buildings()) {
            if (!b.active() || b.demolitionQueued()) continue;
            for (var at : b.repairPositions()) {
                var result=inspect(level,town,b,at);
                if (result.obstacle.isEmpty()) continue;
                String why=switch (result.obstacle) {
                    case "PROTECTED_AREA" -> "等待解除保护或危险";
                    case "REPAIR_POSITION_OCCUPIED", "BLUEPRINT_PAIR_OCCUPIED" -> "位置被占用";
                    case "FARM_EARTHWORK_NO_SUPPORT","BLUEPRINT_UNSUPPORTED" -> "等待支撑";
                    default -> "等待复查";
                };
                return "维修"+why+" @ "+at.toShortString();
            }
        }
        return "";
    }
}
