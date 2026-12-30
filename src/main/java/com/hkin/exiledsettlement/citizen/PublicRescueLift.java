package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.BlueprintRecord;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import com.hkin.exiledsettlement.terrain.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * An occupied rescue column can belong to a planned public fill. In that case
 * only the public order can raise it. Retain its geometry, guards, work and
 * payment even if the resident evacuating the hollow is currently off shift.
 */
record PublicRescueLift(BlueprintRecord site, int index) {
    static boolean clearable(BlockState state) {
        return state.isAir() || state.is(Blocks.SNOW) && state.getValue(SnowLayerBlock.LAYERS)==1;
    }

    static PublicRescueLift find(ServerLevel level, SettlementRecord town, CitizenRecord worker,
                                 SettlementCitizenEntity actor, BlockPos feet, int exitY) {
        int top=exitY-2; // the final step to the bank is a normal hop
        if (feet.getY()>top || top-feet.getY()>=PitEscapeService.RESERVE || !town.autonomous()
                || !town.terrain().enabled || town.terrain().publicPaused
                || town.community().constructionPaused()
                || !TerrainSurface.bearing(level,feet.below())) return null;
        for (var project:town.terrain().projectsAt(feet)) {
            if (!project.publicGround || project.pitFill || project.bridge
                    || project.explicit || project.areaClearance || project.roadReclaim
                    || project.regionOwner!=null || project.escapeFor!=null
                    || project.cancelled || project.completed || project.heightSuperseded) continue;
            var site=town.blueprint(project.id);
            // The road flag also tags the public soil below a road.
            // Surface work is never delegated here, only an authorised
            // full-block foundation below the road's registered height.
            if (project.road && (top>=project.anchor.getY() || !town.autoRoads().enabled)) continue;
            if (site==null || site.terrainProject()!=project || site.cancellationQueued()
                    || site.assignmentMode()!=com.hkin.exiledsettlement.building.WorksiteAssignmentMode.AUTO
                    || !TerrainService.allowed(town,site)) continue;
            int id=-1;
            for (int i:project.indices(feet)) if (i>=project.cursor && !project.finished.get(i)
                    && !project.abandoned.get(i) && FoundationPlacement.applies(project,project.steps.get(i))) {
                id=i;
                break;
            }
            if (id<0) continue;
            for (int y=feet.getY();y<=exitY+1;y++) {
                var at=feet.atY(y);
                if (!level.hasChunkAt(at) || level.isOutsideBuildHeight(at) || !town.contains(at)
                        || town.community().danger(at) || !clearable(level.getBlockState(at))) return null;
                if (y>top) continue;
                if (!PitEscapeService.supportSite(level,town,at,project)) return null;
                for (var other:town.citizens()) if (other!=worker && other.alive()
                        && (at.equals(other.workerAccess.block) || at.equals(other.targetPosition()))) return null;
            }
            if (WorkerAccessService.canRaiseFoundation(level,town,worker,actor,site,feet,top))
                return new PublicRescueLift(site,id);
        }
        return null;
    }

    boolean raise(ServerLevel level, SettlementSavedData data, SettlementRecord town,
                  CitizenRecord worker, SettlementCitizenEntity actor, BlockPos feet) {
        var project=site.terrainProject();
        var step=project.steps.get(index);
        if (!actor.onGround() || actor.isInWater() || !actor.navigationFeetPosition().equals(feet)
                || !actor.isCenteredOnConstructionBlock(feet) || !step.position().equals(feet)
                || !clearable(level.getBlockState(feet)) || !TerrainSurface.bearing(level,feet.below())
                || !level.isPositionEntityTicking(feet) || level.getEntity(actor.getUUID())!=actor) return false;
        var target=BuriedFillMaterials.choose(level,town,project,step,worker);
        var reason=TerrainFill.apply(level,town,site,index,worker,actor,target,ItemStack.EMPTY,false);
        if (!reason.isEmpty()) {
            worker.updateWorkFailure(reason);
            return false;
        }
        project.mark(index);
        site.removeClearanceTarget(feet);
        site.constructionController().recordGroundAction(level.getGameTime(),"TERRAIN_FILL",feet);
        CitizenWorkService.recordActualEngineeringAction(level,actor);
        actor.navigationGeometryChanged(level.getGameTime());
        worker.updateActivity(CitizenActivity.BUILDING);
        worker.updateWorkFailure("");
        actor.setActivity(CitizenActivity.BUILDING);
        actor.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
        data.touch();
        return true;
    }
}
