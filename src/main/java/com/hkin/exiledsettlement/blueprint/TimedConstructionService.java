package com.hkin.exiledsettlement.blueprint;

import com.hkin.exiledsettlement.citizen.SettlementCitizenEntity;
import com.hkin.exiledsettlement.citizen.TerrainWorkSafety;
import com.hkin.exiledsettlement.citizen.TreeSurvey;
import com.hkin.exiledsettlement.settlement.AutonomyWoodland;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;
import net.minecraft.core.Direction;
import com.hkin.exiledsettlement.terrain.TerrainService;
import org.jetbrains.annotations.Nullable;
import java.util.*;

/** Resident construction is an on-site timed presentation, not a physical block puzzle. */
public final class TimedConstructionService {
    public static final int INTERVAL = 10;
    private TimedConstructionService() {}
    private static final Map<BuildingBlueprintTemplate,Map<BlockPos,List<Integer>>> INDICES=new WeakHashMap<>();
    /** A road column has a design surface. Its excavation, buried fill
     * and final stair share a local work area centred on that surface.
     * The enclosing rectangle of a winding road is not a work station. */
    @Nullable private static BlockPos approachSurface(ServerLevel level,BlueprintRecord site,BlockPos at) {
        var project=site==null?null:site.terrainProject();
        if(project==null || at==null || !project.road
                && !com.hkin.exiledsettlement.terrain.PublicWorkAreas.embankment(project))return null;
        var s=SettlementSavedData.get(level).findContaining(site.anchor()).orElse(null);
        if(s==null || s.blueprint(site.id())!=site)return null;
        return com.hkin.exiledsettlement.terrain.PublicWorkAreas.approach(s,project,at);
    }
    public static boolean bridgeWork(ServerLevel level, BlueprintRecord site, BlockPos at) {
        return site!=null && site.terrainProject()!=null
                && (site.terrainProject().playerBridge!=null || approachSurface(level,site,at)!=null);
    }

    private static Map<BlockPos,List<Integer>> indices(BuildingBlueprintTemplate template) {
        return INDICES.computeIfAbsent(template,t->{var out=new HashMap<BlockPos,List<Integer>>();
            for(int i=0;i<t.placements().size();i++)out.computeIfAbsent(t.placements().get(i).position(),p->new ArrayList<>()).add(i);
            return out;});
    }
    private static boolean needed(ServerLevel level,BlueprintRecord site,BuildingBlueprintTemplate template,BlueprintPlacement p,Set<BlockPos> claimed) {
        if(com.hkin.exiledsettlement.fortification.WallJunctions.reference(template,p.position()))return false;
        if(com.hkin.exiledsettlement.building.MobRecoveryService.owns(level,p.position()))return false;
        return level.hasChunkAt(p.position()) && !level.isOutsideBuildHeight(p.position())
                && (!BlueprintPlacementGroups.isPaired(p.state()) || BlueprintPlacementGroups.isPrimary(p.state()))
                && !BlueprintPlacementGroups.claimed(template,p,claimed)
                && (!BlueprintService.placementSatisfied(level,template,p) || site.hasTemporaryFooting(p.position()));
    }
    private record ClearancePhase(boolean active,List<BlueprintService.PendingPlacement> work) {}
    @FunctionalInterface private interface ClearanceSink { void accept(int index,BlockPos at); }
    /** Keep only the requested cell or first unclaimed highest cell, preserving ties in scan order. */
    private static final class ClearanceSelection implements ClearanceSink {
        @Nullable private final BlockPos target;
        private final Set<BlockPos> claimed;
        @Nullable private BlockPos position;
        private int index;
        private ClearanceSelection(@Nullable BlockPos target,Set<BlockPos> claimed) {this.target=target;this.claimed=claimed;}
        @Override public void accept(int index,BlockPos at) {
            if(target!=null ? position==null && target.equals(at)
                    : !claimed.contains(at) && (position==null || at.getY()>position.getY())) {
                this.index=index;position=at;
            }
        }
        @Nullable private BlueprintService.PendingPlacement result() {
            return position==null?null:clearanceWork(index,position);
        }
    }
    private static BlueprintService.PendingPlacement clearanceWork(int index,BlockPos at) {
        return new BlueprintService.PendingPlacement(index,new BlueprintPlacement(at,
                net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(),null,BlueprintPlacementMode.CLEARANCE));
    }
    /** Clearance can open the site first; final building work waits for its surveyed foundation. */
    private static boolean foundationReady(ServerLevel level,BlueprintRecord site) {
        var settlement=com.hkin.exiledsettlement.settlement.SettlementSavedData.get(level).findContaining(site.anchor()).orElse(null);
        return settlement!=null && com.hkin.exiledsettlement.terrain.TerrainService.dependenciesReady(settlement,site.id());
    }
    /** Resolve the next physical operation for a required excavation cell.
     * Roots outside the room may have no template placement of their own.
     * The original soil stays pending, including when the tree is protected.
     * Never persist or grant standing permission to cut an extra position. */
    private static void clearanceOperation(ServerLevel level, BlueprintRecord site, ClearanceSink sink,
                                           int index, BlockPos at) {
        var tree=TreeSurvey.supportedTree(level,at,level.getBlockState(at));
        if (tree==null) {
            sink.accept(index,at);
            return;
        }
        var root=tree.root();
        if (site.hasClearanceTarget(root) || !at.above().equals(root)
                || !site.hasClearanceTarget(at) || !site.primaryMaterials() || !site.materials().ordered()
                || site.customTemplate()!=null || site.cancellationQueued() || site.hasTemporaryFooting(root)) return;
        var town=SettlementSavedData.get(level).findContaining(at).orElse(null);
        if (town!=null && town.blueprint(site.id())==site && town.autonomous()
                && AutonomyWoodland.mayFellAtSite(level,town,site,tree)) sink.accept(-1,root);
    }

    /** Read live obstacles before dispatch AND execution. Claimed obstacles still hold the phase gate. */
    private static boolean scanClearance(ServerLevel level,BlueprintRecord site,BuildingBlueprintTemplate template,ClearanceSink sink) {
        // Region earthworks already have their own preparation sequence.
        if(site.region()!=null || site.terrainProject()!=null)return false;
        boolean active=false;
        // Always scan the entire template in order: placementSatisfied also repairs existing chest pairs.
        for(int i=0;i<template.placements().size();i++) {
            var p=template.placements().get(i);var at=p.position();
            if(com.hkin.exiledsettlement.fortification.WallJunctions.reference(template,at))continue;
            if(p.mode()==BlueprintPlacementMode.OPTIONAL_SUPPORT || site.hasTemporaryFooting(at)
                    || p.mode()==BlueprintPlacementMode.CLEARANCE && !BuildingPlacementRules.requiresClearance(template,at))continue;
            if(!level.hasChunkAt(at) || level.isOutsideBuildHeight(at)){active=true;continue;}
            if(level.getBlockState(at).isAir() || BlueprintService.placementSatisfied(level,template,p))continue;
            var cell=BuildingPlacementRules.checkCell(level,template,FarmConstructionSequence.stage(level,template,p));
            // Soil transforms and waterlogging are construction, not demolition.
            if(cell.valid() && !cell.clearable())continue;
            active=true;
            clearanceOperation(level,site,sink,i,at);
        }
        for(var at:site.clearanceTargets().keySet())if(template.placementAt(at)==null) {
            if(!level.hasChunkAt(at) || level.isOutsideBuildHeight(at)){active=true;continue;}
            var state=level.getBlockState(at);
            if(!state.isAir()) {
                active=true;
                clearanceOperation(level,site,sink,-1,at);
            }
        }
        return active;
    }
    private static ClearancePhase clearancePhase(ServerLevel level,BlueprintRecord site,BuildingBlueprintTemplate template) {
        var work=new LinkedHashMap<BlockPos,BlueprintService.PendingPlacement>();
        boolean active=scanClearance(level,site,template,(index,at)->work.putIfAbsent(at,clearanceWork(index,at)));
        var ordered=new ArrayList<>(work.values());
        ordered.sort(Comparator.comparingInt((BlueprintService.PendingPlacement p)->p.placement().position().getY()).reversed());
        return new ClearancePhase(active,ordered);
    }
    public static boolean clearancePending(ServerLevel level,BlueprintRecord site) {
        return scanClearance(level,site,BlueprintTemplates.create(site),(index,at)->{});
    }
    /** Query only this saved cell, including any ordered preparation at the same position. */
    public static BlueprintService.PendingPlacement at(ServerLevel level,BlueprintRecord site,BlockPos at) {
        if(!com.hkin.exiledsettlement.region.RegionConstructionStages.facilitiesReady(level,site))return null;
        if(at==null)return null;var template=BlueprintTemplates.create(site);
        var selection=new ClearanceSelection(at,Set.of());
        if(scanClearance(level,site,template,selection))return selection.result();
        if(!foundationReady(level,site))return null;
        if(FarmConstructionSequence.applies(template))return FarmConstructionSequence.pending(level,site,template,Set.of())
                .stream().filter(p->p.placement().position().equals(at)).findFirst().orElse(null);
        var fortificationAllowed=com.hkin.exiledsettlement.fortification.FortificationConstruction.allowed(level,template);
        for(int i:indices(template).getOrDefault(at,List.of())) {var p=template.placements().get(i);
            if(fortificationAllowed.test(p.position()) && needed(level,site,template,p,Set.of())){var action=IrrigationConstructionService.stage(level,template,p);
                if(IrrigationConstructionService.ready(level,template,action))return new BlueprintService.PendingPlacement(i,action);}}
        if(template.placementAt(at)==null && site.hasClearanceTarget(at) && level.hasChunkAt(at) && !level.getBlockState(at).isAir())
            return new BlueprintService.PendingPlacement(-1,new BlueprintPlacement(at,net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(),null,BlueprintPlacementMode.CLEARANCE));
        return null;
    }
    public static BlueprintService.PendingPlacement first(ServerLevel level,BlueprintRecord site,Set<BlockPos> claimed) {
        claimed=com.hkin.exiledsettlement.citizen.TreeSurvey.claimed(level,claimed);
        if(!com.hkin.exiledsettlement.region.RegionConstructionStages.facilitiesReady(level,site))return null;
        var template=BlueprintTemplates.create(site);
        var selection=new ClearanceSelection(null,claimed);
        if(scanClearance(level,site,template,selection))return selection.result();
        if(!foundationReady(level,site))return null;
        if(FarmConstructionSequence.applies(template))return FarmConstructionSequence.pending(level,site,template,claimed)
                .stream().findFirst().orElse(null);
        var fortificationAllowed=com.hkin.exiledsettlement.fortification.FortificationConstruction.allowed(level,template);
        for(int i=0;i<template.placements().size();i++) {var p=template.placements().get(i);
            if(fortificationAllowed.test(p.position()) && needed(level,site,template,p,claimed)){var action=IrrigationConstructionService.stage(level,template,p);
                if(IrrigationConstructionService.ready(level,template,action))return new BlueprintService.PendingPlacement(i,action);}}
        for(var at:site.clearanceTargets().keySet())if(!claimed.contains(at) && template.placementAt(at)==null) {
            var p=at(level,site,at);if(p!=null)return p;}
        return null;
    }

    public static boolean building(BlueprintRecord site) { return site != null && site.terrainProject() == null
            && (site.customTemplate()!=null || site.region()!=null || BlueprintTemplates.supports(site.type())); }

    /** Clearance precedes the surveyed foundation gate; final goals retain real material and protection checks. */
    public static List<BlueprintService.PendingPlacement> pending(ServerLevel level, BlueprintRecord site, Set<BlockPos> claimed) {
        claimed=com.hkin.exiledsettlement.citizen.TreeSurvey.claimed(level,claimed);
        if(!com.hkin.exiledsettlement.region.RegionConstructionStages.facilitiesReady(level,site))return List.of();
        var template = BlueprintTemplates.create(site);
        var phase=clearancePhase(level,site,template);
        if(phase.active()) {
            var available=new ArrayList<BlueprintService.PendingPlacement>();
            for(var p:phase.work())if(!claimed.contains(p.placement().position()))available.add(p);
            return available;
        }
        if(!foundationReady(level,site))return List.of();
        if(FarmConstructionSequence.applies(template))return FarmConstructionSequence.pending(level,site,template,claimed);
        var fortificationAllowed=com.hkin.exiledsettlement.fortification.FortificationConstruction.allowed(level,template);
        var result = new ArrayList<BlueprintService.PendingPlacement>();
        for (int i = 0; i < template.placements().size(); i++) {
            var p = template.placements().get(i);
            if(com.hkin.exiledsettlement.fortification.WallJunctions.reference(template,p.position()))continue;
            if (!fortificationAllowed.test(p.position()) || !level.hasChunkAt(p.position()) || level.isOutsideBuildHeight(p.position())
                    || BlueprintPlacementGroups.isPaired(p.state()) && !BlueprintPlacementGroups.isPrimary(p.state())
                    || BlueprintPlacementGroups.claimed(template,p,claimed)) continue;
            if (!BlueprintService.placementSatisfied(level,template,p) || site.hasTemporaryFooting(p.position())){
                var action=IrrigationConstructionService.stage(level,template,p);
                if(IrrigationConstructionService.ready(level,template,action))result.add(new BlueprintService.PendingPlacement(i,action));
            }
        }
        for(var at:site.clearanceTargets().keySet())if(template.placementAt(at)==null && level.hasChunkAt(at)
                && !level.getBlockState(at).isAir() && !claimed.contains(at))
            result.add(new BlueprintService.PendingPlacement(-1,new BlueprintPlacement(at,net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(),null,BlueprintPlacementMode.CLEARANCE)));
        return result;
    }

    public static boolean fill(ServerLevel level, BlueprintRecord site, BlockPos at) {
        return currentFill(level,site,at)!=null;
    }

    @Nullable public static com.hkin.exiledsettlement.terrain.TerrainProject.Step currentFill(
            ServerLevel level, BlueprintRecord site, BlockPos at) {
        return currentFill(level,site,at,null);
    }

    @Nullable public static com.hkin.exiledsettlement.terrain.TerrainProject.Step currentFill(
            ServerLevel level, BlueprintRecord site, BlockPos at, @Nullable TerrainService.Selection selection) {
        if (site == null || site.terrainProject() == null || at == null) return null;
        // A future fill at this cell must not capture an excavation that has to
        // happen first. Use the same current-step selector as actual execution.
        var pending = selection==null ? TerrainService.at(level,site,at) : selection.at(site,at);
        if(pending==null)return null;
        var step=site.terrainProject().steps.get(-pending.index()-1);
        return step.fill()?step:null;
    }

    /** Farm fill children use their owning field's worksite, never the water-bottom child's bounds. */
    @Nullable private static BuildingBlueprintTemplate worksite(ServerLevel level,BlueprintRecord site,BlockPos target) {
        if(building(site))return BlueprintTemplates.create(site);
        var project=site==null?null:site.terrainProject();
        if(project==null || project.publicGround || project.road || project.bridge || project.areaClearance
                || project.roadReclaim || project.escapeFor!=null || target==null)return null;
        var settlement=com.hkin.exiledsettlement.settlement.SettlementSavedData.get(level).findContaining(site.anchor()).orElse(null);
        if(settlement==null || settlement.blueprint(site.id())!=site)return null;
        var owner=project.regionOwner;
        if(owner==null)for(var dependency:project.dependencies) {
            var candidate=com.hkin.exiledsettlement.region.RegionWorkScope.owner(settlement,dependency);
            if(candidate!=null){if(owner!=null && !owner.equals(candidate))return null;owner=candidate;}
        }
        if(owner==null || !com.hkin.exiledsettlement.region.RegionWorkScope.same(settlement,project,owner))return null;
        var region=com.hkin.exiledsettlement.region.RegionWorkScope.region(settlement,owner);
        if(region==null || !region.agricultural())return null;
        var cell=region.cell(target);
        return cell!=null && target.getY()<=cell.ground().getY() && fill(level,site,target)?region.template():null;
    }

    private static boolean withinWorksite(BuildingBlueprintTemplate t,BlockPos feet) {
        int dx=Math.max(Math.max(t.minCorner().getX()-feet.getX(),feet.getX()-t.maxCorner().getX()),0);
        int dz=Math.max(Math.max(t.minCorner().getZ()-feet.getZ(),feet.getZ()-t.maxCorner().getZ()),0);
        return Math.max(dx,dz)<=4 && feet.getY()>=t.minCorner().getY()-4 && feet.getY()<=t.maxCorner().getY()+4;
    }

    /** Buildings and their farm fills share a worksite; other earthwork keeps its local column. */
    public static boolean arrived(ServerLevel level, BlueprintRecord site, SettlementCitizenEntity actor, BlockPos target) {
        return arrivedAt(level,site,actor.navigationFeetPosition(),target);
    }
    public static boolean arrivedAt(ServerLevel level,BlueprintRecord site,BlockPos feet,BlockPos target) {
        if(site!=null && site.terrainProject()!=null && site.terrainProject().playerBridge!=null)
            return com.hkin.exiledsettlement.road.PlayerBridgeWork.arrived(level,site.terrainProject(),feet,target);
        if(site!=null && site.terrainProject()!=null && site.terrainProject().wetPit!=null
                && site.terrainProject().wetPit.owns(target))
            return site.terrainProject().wetPit.arrived(level,feet,target);
        return area(level,site,target).contains(level,feet);
    }

    /** The paid cell and the place to stand can differ by the full
     * depth of a ravine. Resolve one work area for planning, arrival
     * and work. A bank must never resolve back to the pit bottom via
     * the height map of the empty column. */
    private record Area(BlockPos focus, BuildingBlueprintTemplate template, boolean wall, boolean bank, boolean dry,
                        @Nullable BlockPos localColumn) {
        Area(BlockPos focus, BuildingBlueprintTemplate template, boolean wall, boolean bank, boolean dry) {
            this(focus,template,wall,bank,dry,null);
        }
        boolean contains(ServerLevel level,BlockPos feet) {
            // An ordinary foundation may also be worked from its real lower floor.
            // A projected work face is never used as a substitute floor for this check.
            if(localColumn!=null && columnArrivedAt(level,feet,localColumn)
                    && FarmEarthworkPlan.support(level,feet.below()))return TerrainWorkSafety.safeStation(level,feet);
            if(dry && !com.hkin.exiledsettlement.road.BridgeConstructionSequence.dryStand(level,feet))return false;
            if(bank && (!FarmEarthworkPlan.support(level,feet.below())
                    || Math.abs(feet.getY() - (focus.getY()+1))>4))return false;
            boolean close=wall?wallWorkArea(template,feet,focus)
                    :template!=null?withinWorksite(template,feet)
                    :bank?Math.abs(feet.getX()-focus.getX())<=4 && Math.abs(feet.getZ()-focus.getZ())<=4
                    :columnArrivedAt(level,feet,focus);
            return close && TerrainWorkSafety.safeStation(level,feet);
        }
    }
    private static Area area(ServerLevel level,BlueprintRecord site,BlockPos at) {
        var road=approachSurface(level,site,at);
        if(road!=null)return new Area(road,null,false,false,true);
        var template=worksite(level,site,at);
        if(template!=null)return new Area(at,template,
                com.hkin.exiledsettlement.fortification.FortificationConstruction.route(template),false,false);
        var project=site==null?null:site.terrainProject();
        // The material target of a surveyed fill may be down an open shaft.
        // Use the same real work surface as ordinary earthwork, including for
        // a building child that has no production-region template of its own.
        boolean local=com.hkin.exiledsettlement.terrain.FoundationPlacement.localColumn(project);
        if(local || com.hkin.exiledsettlement.terrain.PublicWorkAreas.embankment(project)){
            var fill=currentFill(level,site,at);
            var bank=fill==null?null:TerrainService.groundFillSurface(level,project,fill);
            if(bank!=null)return new Area(bank,null,false,true,true,local?at:null);
        }
        return new Area(at,null,false,false,false);
    }

    /** A long wall is worked in local sections, never from the empty city enclosed by its bounds. */
    private static boolean wallWorkArea(BuildingBlueprintTemplate t,BlockPos feet,BlockPos target) {
        return target!=null && Math.abs((long)feet.getX()-target.getX())<=4
                && Math.abs((long)feet.getZ()-target.getZ())<=4
                && feet.getY()>=t.minCorner().getY()-4 && feet.getY()<=t.maxCorner().getY()+4;
    }

    public static boolean columnArrived(ServerLevel level, SettlementCitizenEntity actor, BlockPos target) {
        return columnArrivedAt(level,actor.navigationFeetPosition(),target);
    }
    private static boolean columnArrivedAt(ServerLevel level,BlockPos feet,BlockPos target) {
        if (target == null || !level.hasChunkAt(target)) return false;
        int surface=level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,target.getX(),target.getZ());
        return Math.abs(feet.getX()-target.getX())<=4 && Math.abs(feet.getZ()-target.getZ())<=4
                && (Math.abs(feet.getY()-target.getY())<=4 || Math.abs(feet.getY()-surface)<=4);
    }

    /** Only walking needs a standable destination. No per-block reach or line of sight is required after arrival. */
    @Nullable public static BlockPos approach(ServerLevel level, BlueprintRecord site, SettlementCitizenEntity actor, BlockPos target) {
        if(site!=null && site.terrainProject()!=null && site.terrainProject().playerBridge!=null)
            return com.hkin.exiledsettlement.road.PlayerBridgeWork.approach(level,site.terrainProject(),actor,target);
        if(site!=null && site.terrainProject()!=null && site.terrainProject().wetPit!=null
                && site.terrainProject().wetPit.owns(target))
            return site.terrainProject().wetPit.approach(level,actor,target);
        var area=area(level,site,target);
        target=area.focus();
        var bases=new ArrayList<BlockPos>();
        var worksite=area.template();
        boolean wall=area.wall();
        if(wall && target!=null) {
            if(area.contains(level,actor.navigationFeetPosition()) && actor.canStandAtPosition(actor.navigationFeetPosition()))return actor.navigationFeetPosition();
            for(int dx=-4;dx<=4;dx++)for(int dz=-4;dz<=4;dz++)bases.add(target.offset(dx,0,dz));
        } else if(worksite!=null) {
            var min=worksite.minCorner();var max=worksite.maxCorner();var feet=actor.navigationFeetPosition();
            if(withinWorksite(worksite,feet)) {
                if(!TerrainWorkSafety.safeStation(level,feet)) {
                    // Offer nearby exits first when a hazard appeared or the worker was pushed.
                    for(int dx=-2;dx<=2;dx++)for(int dz=-2;dz<=2;dz++)
                        if(dx!=0 || dz!=0)bases.add(feet.offset(dx,0,dz));
                } else if(site.terrainProject()!=null && site.terrainProject().road
                        && actor.canStandAtPosition(feet))return feet;
            }
            int x=Math.clamp(feet.getX(),min.getX(),max.getX()),z=Math.clamp(feet.getZ(),min.getZ(),max.getZ());
            bases.addAll(List.of(new BlockPos(min.getX()-2,min.getY(),z),new BlockPos(max.getX()+2,min.getY(),z),
                    new BlockPos(x,min.getY(),min.getZ()-2),new BlockPos(x,min.getY(),max.getZ()+2)));
        } else if(target!=null) {
            for(int dx=-4;dx<=4;dx++)for(int dz=-4;dz<=4;dz++)bases.add(target.offset(dx,0,dz));
        }
        var candidates=new ArrayList<BlockPos>();
        for(var base:bases) {
            if(!level.hasChunkAt(base))continue;
            int surface=level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,base.getX(),base.getZ());
            int[] levels=area.localColumn()==null
                    ? new int[]{surface,actor.navigationFeetPosition().getY(),base.getY(),base.getY()+1}
                    : new int[]{surface,actor.navigationFeetPosition().getY(),base.getY(),base.getY()+1,
                                area.localColumn().getY(),area.localColumn().getY()+1};
            for(int y:levels) {
                var p=base.atY(y);
                if(actor.canStandAtPosition(p) && area.contains(level,p))candidates.add(p);
            }
        }
        var ordered=candidates.stream().distinct().sorted(Comparator.comparingDouble(p->p.distSqr(actor.blockPosition()))).toList();
        return com.hkin.exiledsettlement.citizen.WorksiteReturn.station(level,site,actor,ordered,target,true);
    }

    /** Staging avoids physics undoing an attachment before later timed steps supply its final neighbours. */
    public static boolean put(ServerLevel level, BlockPos at, BlockState target, LivingEntity worker) {
        return com.hkin.exiledsettlement.citizen.ResidentBlockDrops.run(level, worker, () -> putDirect(level, at, target, worker), Boolean.TRUE::equals);
    }

    private static boolean putDirect(ServerLevel level, BlockPos at, BlockState target, LivingEntity worker) {
        if(com.hkin.exiledsettlement.building.MobRecoveryService.owns(level,at))return false;
        if(level.isOutsideBuildHeight(at) || !level.hasChunkAt(at))return false;
        var before=level.getBlockState(at);
        if(before.equals(target)){BlueprintBlockStateResolver.refreshAround(level,at);return true;}
        var tree=com.hkin.exiledsettlement.citizen.ResidentTreeFelling.clear(level,at,worker,worker.getMainHandItem(),p->true,target);
        if(tree!=null) {
            if(!tree.failure().isEmpty())return false;
            tree.drops().forEach(drop->Block.popResource(level,at,drop));return true;
        }
        if(!before.isAir() && !CommonHooks.canEntityDestroy(level,at,worker))return false;
        var snapshot=BlockSnapshot.create(level.dimension(),level,at,Block.UPDATE_CLIENTS);
        var drops=before.isAir()?List.<ItemStack>of():Block.getDrops(before,level,at,level.getBlockEntity(at),worker,worker.getMainHandItem());
        if(!level.setBlock(at,target,Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS))return false;
        if(EventHooks.onBlockPlace(worker,snapshot,Direction.UP) || !level.getBlockState(at).equals(target)) {
            snapshot.restore(Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS);return false;
        }
        BlueprintBlockStateResolver.refreshAround(level,at);
        drops.forEach(drop->Block.popResource(level,at,drop));
        return true;
    }
}
