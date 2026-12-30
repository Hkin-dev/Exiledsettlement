package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.BlueprintRecord;
import com.hkin.exiledsettlement.blueprint.TimedConstructionService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.terrain.FoundationPlacement;
import com.hkin.exiledsettlement.terrain.FillSupply;
import com.hkin.exiledsettlement.terrain.TerrainProject;
import com.hkin.exiledsettlement.terrain.TerrainService;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;

/**
 * One paid fill after the worker has reached the site. Workstation selection,
 * timing and subsequent work can differ. The cell, occupants, material receipt
 * and protection decision are shared by every terrain worker.
 */
final class TerrainFill {
    private TerrainFill() {}

    static String apply(ServerLevel level, SettlementRecord town, BlueprintRecord site, int index,
                        CitizenRecord worker, SettlementCitizenEntity actor,
                        BlockState target, ItemStack tool, boolean timed) {
        var project = site.terrainProject();
        if (site.cancellationQueued() || town.blueprint(site.id()) != site || !TerrainService.allowed(town,site)
                || project.cancelled || project.heightSuperseded || project.completed || index < project.cursor
                || project.finished.get(index) || project.abandoned.get(index)) return "CONSTRUCTION_CANCELLED";
        var step = project.steps.get(index);
        if (!step.fill()) return "CONSTRUCTION_TARGET_CHANGED";
        String reason = TerrainService.guard(level,town,site,step);
        if (!reason.isEmpty()) return reason;
        var at = step.position();
        var before = level.getBlockState(at);
        boolean foundation = FoundationPlacement.applies(project,step);
        int layer=com.hkin.exiledsettlement.road.BridgeExcavation.layer(level,project,step,before);
        boolean wildlife = FoundationPlacement.publicLift(town,project,step);
        boolean raise=foundation || project.playerBridge!=null
                && com.hkin.exiledsettlement.road.BridgeAccess.canRaise(level,project,step);
        if (FoundationPlacement.occupied(level,at,raise,wildlife)
                || FoundationPlacement.blocksFill(level,at,before,target,raise,wildlife))
            return "FARM_EARTHWORK_OCCUPIED";

        // Hold one physical unit from its actual source. An event refusal
        // returns the very same stack, including any custom components.
        var key = project.input(target);
        if (!FillSupply.fund(level,town,site,index,key)) return "MATERIALS_MISSING";
        try (var intent=town.construction.start(level,town,site.id(),"terrain",at,target,key,1);
             var payment = new ConstructionPayment(level,town,site,worker.id(),key,1)) {
            if (!intent.ready()) return "CONSTRUCTION_RECORD_MISMATCH";
            if (!payment.ready()) return "MATERIALS_MISSING";
            if(project.wetPit!=null && step.target().is(Blocks.GRAVEL)){
                if(!timed || !target.is(Blocks.GRAVEL))return "CONSTRUCTION_TARGET_CHANGED";
                var receipt=new com.hkin.exiledsettlement.blueprint.SiteStock().forSite(site.id());
                var failure=project.wetPit.launch(level,town,site,index,actor,worker.id(),receipt);
                if(!failure.isEmpty())return failure;
                payment.handOff(receipt);
                intent.commit();
                return "";
            }
            boolean accepted;
            // Attachments retain their placement order. Trees retain the
            // all-or-nothing felling and loot rules for a whole tree.
            boolean specialized = (timed || layer>=0) && !foundation || ResidentTreeFelling.vegetation(before);
            if (specialized) {
                accepted = TimedConstructionService.put(level,at,target,actor);
            } else {
                accepted = put(level,town,site,step,before,target,actor,worker,tool,foundation);
            }
            if (!accepted) return "PROTECTED_AREA";
            // Whether reached through a timed installation or an earthwork
            // step, the authorized falling layer is exchanged exactly once.
            if(layer>=0)project.playerBridge.excavation.cleared(layer);
            payment.commit();
            intent.commit();
            if(project.categoryPrice()) com.hkin.exiledsettlement.blueprint.FabricatedParts.record(level,at,target,key,1);
            project.recordFill(index, timed && !foundation ? target : level.getBlockState(at));
            if (raise) {
                if (specialized) FoundationPlacement.lift(before,level.getBlockState(at),level,at);
                else FoundationPlacement.publish(level,at,before);
                if (wildlife) {
                    var top = at.above();
                    for (var resident : level.getEntitiesOfClass(SettlementCitizenEntity.class,new AABB(top),
                            e -> e.isAlive() && Math.abs(e.getY()-top.getY()) < 1.0e-6)) resident.raisedByTerrain();
                }
            }
            return "";
        }
    }

    private static boolean put(ServerLevel level, SettlementRecord town, BlueprintRecord site,
                               TerrainProject.Step step, BlockState before,
                               BlockState target, SettlementCitizenEntity actor, CitizenRecord worker,
                               ItemStack tool, boolean foundation) {
        var at = step.position();
        if (!before.isAir() && !before.is(Blocks.WATER) && !CommonHooks.canEntityDestroy(level,at,actor)) return false;
        var drops = !before.isAir() && (foundation || TerrainService.replaceableWater(before)
                || before.is(Blocks.ICE) || before.is(Blocks.FROSTED_ICE))
                ? Block.getDrops(before,level,at,level.getBlockEntity(at),actor,tool) : java.util.List.<ItemStack>of();
        var snapshot = BlockSnapshot.create(level.dimension(),level,at,
                foundation ? FoundationPlacement.STAGED : Block.UPDATE_CLIENTS);
        var resolved = TerrainService.resolve(level,new TerrainProject.Step(at,target,step.original()));
        if (!level.setBlock(at,resolved,foundation ? FoundationPlacement.STAGED : Block.UPDATE_ALL)) return false;
        if (EventHooks.onBlockPlace(actor,snapshot,Direction.UP)
                || !(foundation ? level.getBlockState(at).equals(target) : TerrainService.satisfied(level.getBlockState(at),target))) {
            if (foundation) snapshot.restore(FoundationPlacement.STAGED);
            else snapshot.restore();
            return false;
        }
        for (var drop : drops) {
            var extra = ResidentIntake.salvage(town,worker,site.id(),at,drop);
            if (!extra.isEmpty()) Block.popResource(level,at,extra);
        }
        return true;
    }
}
