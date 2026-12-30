package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;
import java.util.*;
import java.util.function.Predicate;

/** One resident action, one tree, one loot commit. No profession or vertical reach gate. */
public final class ResidentTreeFelling {
    private ResidentTreeFelling() {}
    private static final int LIMIT=4096;
    public static boolean vegetation(BlockState state) {
        return TreeSurvey.candidate(state);
    }
    private static boolean wood(BlockState s){return vegetation(s) && !leaf(s);}
    private static boolean leaf(BlockState s){return s.is(BlockTags.LEAVES) && (!s.hasProperty(LeavesBlock.PERSISTENT) || !s.getValue(LeavesBlock.PERSISTENT));}
    private static SiteClearance.Result failed(String why){return new SiteClearance.Result(List.of(),List.of(),why);}

    /** Null means an ordinary single block, not a recognised tree. Failures never cut its root. */
    public static SiteClearance.Result clear(ServerLevel level,BlockPos at,LivingEntity worker,ItemStack tool,
            Predicate<BlockPos> allowed,BlockState replacement) {
        long start=TreeWorkMetrics.ENABLED?System.nanoTime():0;
        try{return clearWork(level,at,worker,tool,allowed,replacement);}finally{TreeWorkMetrics.record("felling",start);}
    }
    private static SiteClearance.Result clearWork(ServerLevel level,BlockPos at,LivingEntity worker,ItemStack tool,
            Predicate<BlockPos> allowed,BlockState replacement) {
        if(!(worker instanceof SettlementCitizenEntity) || !level.hasChunkAt(at) || !vegetation(level.getBlockState(at)))return null;
        var settlement=SettlementSavedData.get(level).findById(CitizenProjectionService.settlementId(worker)).orElse(null);
        if(settlement==null)return null;
        var citizen=settlement.citizen(CitizenProjectionService.citizenId(worker));
        if(citizen==null)return null;
        var survey=TreeSurvey.fresh(level,at);
        Map<BlockPos,BlockState> selected=survey.parts();
        var job=citizen.workState()==CitizenWorkState.TO_FOREST ? null : WorkTaskService.task(settlement,citizen);
        var order=job==null?null:settlement.blueprint(job.mother());
        boolean unattended=settlement.natural() && order!=null && order.primaryMaterials();
        boolean direct=order!=null && order.id().equals(job.child())
                && citizen.workState()==CitizenWorkState.TO_BLUEPRINT && at.equals(citizen.targetPosition())
                && WorkTaskService.building(settlement,order);
        boolean buildingCut=direct && order.hasClearanceTarget(at);
        // A tree blocking a scheduled soil excavation is resolved before
        // the soil itself. It receives only the same narrow site context.
        boolean beforeSoil=direct && survey.tree() && at.equals(survey.root())
                && order.hasClearanceTarget(at.below()) && settlement.autonomous();
        boolean naturalStem=survey.tree() && (unattended || buildingCut)
                && AutonomyWoodland.naturalAtSite(level,settlement,buildingCut || beforeSoil ? order : null,survey);
        if(unattended) {
            var state=level.getBlockState(at);
            if (AutonomyWoodland.trimmable(survey,state) && !order.cancellationQueued()
                    && BlueprintTemplates.create(order).placementAt(at)!=null) {
                // Only the intersecting leaf goes through the normal protected
                // clearance transaction. No neighbouring trunk is a drop source.
                selected=Map.of(at.immutable(),state);
            } else if (survey.tree() ? !naturalStem
                    : survey.kind()==TreeSurvey.Kind.ORDINARY && !leaf(state)) {
                return failed("PROTECTED_AREA");
            }
        }
        if(survey.kind()==TreeSurvey.Kind.ORDINARY)return null;
        if(selected.isEmpty())return failed(survey.reason());
        // Tree identity is needed for protection; it does not make every part
        // of the living tree a removal target. A direct building clearance may
        // reuse posts already in place. Never apply this to a road, an access
        // cut, a forestry task or a neighbouring blueprint.
        var parts=new ArrayList<>(selected.keySet());
        var retained=new LinkedHashMap<BlockPos,BlockState>();
        if (buildingCut && naturalStem) {
            var template=BlueprintTemplates.create(order);
            for (var it=parts.iterator();it.hasNext();) {
                var pos=it.next();
                if (pos.equals(at) || !wood(selected.get(pos))
                        || !BlueprintService.retainsStandingLog(level,settlement,order,template,pos)) continue;
                if (!permittedAtLocation(level,settlement,citizen,pos)) return failed("PROTECTED_AREA");
                retained.put(pos,selected.get(pos));
                it.remove();
            }
        }
        var before=parts.stream().map(selected::get).toList();
        // Complete preflight before any mutation, then stage without physics/drop side effects.
        for(int i=0;i<parts.size();i++) {var p=parts.get(i);var state=before.get(i);
            if(!allowed.test(p) || !permitted(level,settlement,citizen,p) || state.getDestroySpeed(level,p)<0
                    || !CommonHooks.canEntityDestroy(level,p,worker))return failed("PROTECTED_AREA");
        }
        if (retainedChanged(level,retained)) return failed("CONSTRUCTION_TARGET_CHANGED");
        int flags=Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE|Block.UPDATE_SUPPRESS_DROPS;
        var snapshots=parts.stream().map(p->BlockSnapshot.create(level.dimension(),level,p,flags)).toList();
        var drops=new ArrayList<ItemStack>();
        for(int i=0;i<parts.size();i++) {var p=parts.get(i);var state=before.get(i);
            drops.addAll(Block.getDrops(state,level,p,level.getBlockEntity(p),worker,tool));
            var next=p.equals(at)?replacement:state.getFluidState().createLegacyBlock();
            if(!level.getBlockState(p).equals(state) || !level.setBlock(p,next,flags)
                    || EventHooks.onBlockPlace(worker,snapshots.get(i),Direction.UP) || !level.getBlockState(p).equals(next)) {
                for(int j=i;j>=0;j--)snapshots.get(j).restore(flags);
                return failed("PROTECTED_AREA");
            }
        }
        if (retainedChanged(level,retained)) {
            for(int j=snapshots.size()-1;j>=0;j--) snapshots.get(j).restore(flags);
            return failed("CONSTRUCTION_TARGET_CHANGED");
        }
        TreeSurvey.terrainChanged(level);
        for(int i=0;i<parts.size();i++)level.updateNeighborsAt(parts.get(i),before.get(i).getBlock());
        return new SiteClearance.Result(List.copyOf(drops),List.copyOf(parts),"");
    }
    private static boolean retainedChanged(ServerLevel level,Map<BlockPos,BlockState> posts) {
        for (var post:posts.entrySet())
            if (!level.hasChunkAt(post.getKey()) || !level.getBlockState(post.getKey()).equals(post.getValue())) return true;
        return false;
    }
    /** Permission preview for automatic road preparation. External events run only during execution. */
    public static boolean plannable(ServerLevel level,SettlementRecord s,BlockPos at) {
        if(!level.hasChunkAt(at) || !TreeSurvey.candidate(level.getBlockState(at)))return false;
        return plannable(level,s,TreeSurvey.inspect(level,at));
    }
    public static boolean plannable(ServerLevel level, SettlementRecord s, TreeSurvey.Result tree) {
        return tree.tree() && plannable(level,s,tree.parts());
    }
    public static boolean plannableLeaf(ServerLevel level, SettlementRecord s, BlockPos at, TreeSurvey.Result tree) {
        if (!s.natural() || !level.hasChunkAt(at)) return false;
        var state=level.getBlockState(at);
        return AutonomyWoodland.trimmable(tree,state) && plannable(level,s,Map.of(at.immutable(),state));
    }
    private static boolean plannable(ServerLevel level, SettlementRecord s, Map<BlockPos,BlockState> parts) {
        for (var part : parts.entrySet()) {
            var pos = part.getKey();
            var state = part.getValue();
            if (!permittedAtLocation(level,s,null,pos) || state.getDestroySpeed(level,pos) < 0
                    || !state.getFluidState().isEmpty()) return false;
        }
        // Road planning is a synchronous, read-only preview. Resolve each current blueprint
        // once for the entire tree. Felling still rechecks the live permissions and events.
        for (var blueprint : s.formalBlueprints()) {
            if (blueprint.cancellationQueued()) continue;
            var template = BlueprintTemplates.create(blueprint);
            for (var pos : parts.keySet()) {
                if (protectsStructure(template.placementAt(pos))
                        || FoundationFootprint.standingSupport(level,s,blueprint,template,pos)) return false;
            }
        }
        return true;
    }
    private static boolean permittedAtLocation(ServerLevel level,SettlementRecord settlement,CitizenRecord citizen,BlockPos p) {
        var site=BuildingWorkPolicy.assigned(settlement,citizen);
        if(!settlement.contains(p) || settlement.community().danger(p) || BuildingWorkPolicy.automaticForbidden(settlement,site,p)
                || BuildingWorkPolicy.suppressed(settlement,site,p) || level.getBlockEntity(p)!=null)return false;
        for(var b:settlement.buildings())if(b.active()) {
            if(b.type()==BuildingType.TREE_FARM && b.containsColumn(p)) {
                if(citizen==null || citizen.workState()!=CitizenWorkState.TO_FOREST || !b.id().equals(citizen.targetBuildingId()))return false;
            } else if(b.contains(p))return false;
        }
        return true;
    }
    private static boolean protectsStructure(BlueprintPlacement goal) {
        return goal != null && goal.mode().isFinalStructure() && !goal.state().isAir();
    }
    static boolean permitted(ServerLevel level,SettlementRecord settlement,CitizenRecord citizen,BlockPos p) {
        if (!permittedAtLocation(level,settlement,citizen,p)) return false;
        var task=citizen==null?null:WorkTaskService.task(settlement,citizen);
        for(var b:settlement.formalBlueprints())if(!b.cancellationQueued()) {
            var template=BlueprintTemplates.create(b);
            var goal=template.placementAt(p);
            if(FoundationFootprint.standingSupport(level,settlement,b,template,p))return false;
            if(protectsStructure(goal)
                    && (BlueprintService.matchesPlacedState(level.getBlockState(p),goal.state())
                        || task==null || !b.id().equals(task.mother())))return false;
        }
        return true;
    }
}
