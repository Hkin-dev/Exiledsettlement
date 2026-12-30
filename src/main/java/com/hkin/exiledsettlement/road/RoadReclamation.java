package com.hkin.exiledsettlement.road;

import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.terrain.TerrainProject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import com.hkin.exiledsettlement.blueprint.BlueprintService;
import com.hkin.exiledsettlement.building.WorksiteAssignmentMode;
import com.hkin.exiledsettlement.terrain.BuriedFillMaterials;
import com.hkin.exiledsettlement.terrain.PublicGroundService;
import com.hkin.exiledsettlement.terrain.TerrainLayerService;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * An old road belongs to the replacement route until the latter works.
 * The replacement is a route fact. Ownership, overlap and player protection
 * are facts about each individual column, including its current height.
 */
public final class RoadReclamation {
    private RoadReclamation() {}

    /** Resolve ownership before a public-works order receives a target or a price. */
    static List<TerrainProject.Step> steps(ServerLevel level, SettlementRecord town, BlockPos at, BlockState before) {
        var goal = PublicGroundService.afterRoad(level,town,at);
        if (goal == null) return null;
        if (goal.is(Blocks.COBBLESTONE) && BuriedFillMaterials.existingWall(level,town,at,before))
            return List.of();
        var cut = new TerrainProject.Step(at,Blocks.AIR.defaultBlockState(),before);
        return goal.isAir() ? List.of(cut) : List.of(cut,new TerrainProject.Step(at,goal,Blocks.AIR.defaultBlockState()));
    }

    private static boolean followsGround(SettlementRecord town, TerrainProject project) {
        if (!project.unstartedRoadSurface()) return false;
        var site = town.blueprint(project.id);
        return site != null && site.terrainProject() == project && !site.cancellationQueued() && !site.refundItem()
                && site.assignmentRevision() == 0 && site.assignmentMode() == WorksiteAssignmentMode.AUTO
                && site.effort.fraction(project.anchor) == 0
                && !site.hasTemporaryFootings() && site.clearanceTargets().isEmpty()
                && !site.materials().ordered() && site.materials().empty() && site.accessStock().empty();
    }

    /** A change in the published ground revises outstanding intent, never a paid step.
     * Rotate independently of optional road planning, which can be held by a full queue. */
    public static boolean refresh(ServerLevel level, SettlementRecord town) {
        long now=level.getGameTime();
        if (Math.floorMod(now,20L)!=0 || !town.active() || town.terrain().publicPaused
                || town.autoRoads().routes.values().stream().noneMatch(r -> !r.retired.isEmpty())) return false;
        var orders=town.terrain().unfinishedProjects();
        long cursor=Math.floorDiv(now,20L)*32L;
        boolean changed=false;
        for(int n=0;n<Math.min(32,orders.size());n++){
            var p=orders.get((int)Math.floorMod(cursor+n,(long)orders.size()));
            if(!followsGround(town,p) || !level.hasChunkAt(p.anchor)
                    || !BlueprintService.matchesPlacedState(level.getBlockState(p.anchor),p.steps.getFirst().original()))continue;
            var goal=PublicGroundService.afterRoad(level,town,p.anchor);
            if(goal!=null && !p.steps.getLast().target().equals(goal)
                    && columnGuard(level,town,p,p.anchor).isEmpty())changed|=p.planRoadSurface(goal);
        }
        if(changed)TerrainLayerService.invalidate(town);
        return changed;
    }

    static boolean ready(ServerLevel level, SettlementRecord town, AutoRoadState.Route route) {
        if (route.suppressed || !route.accessConnected || route.cells.isEmpty()) return false;
        var roads = RoadSpaceData.get(level);
        for (var p : route.cells) if (!level.hasChunkAt(p) || !roads.contains(p)) return false;
        for (var p : route.centerline) if (!level.hasChunkAt(p)) return false;
        if (!RoadEarthworkService.accessBlocker(level,town,route).isEmpty()) return false;
        for (var p : route.cells) {
            if (!RoadEarthworkService.surfaceReady(level,town,route,p)) return false;
        }
        return true;
    }

    /** Created and discarded by one synchronous selection. Never a permit to modify the road. */
    public static final class Review {
        private final IdentityHashMap<AutoRoadState.Route,Boolean> checked = new IdentityHashMap<>();
        private final ServerLevel level;
        private final SettlementRecord town;
        private final long tick;

        public Review(ServerLevel level, SettlementRecord town) {
            this.level = level;
            this.town = town;
            tick = level.getGameTime();
        }

        public String inspect(TerrainProject project, BlockPos at) {
            if (tick != level.getGameTime()) throw new IllegalStateException("Expired road review");
            return guard(level,town,project,at,this);
        }
    }

    /** Called on arrival and before a real dig or fill. Always reads the complete live route. */
    public static String check(ServerLevel level, SettlementRecord town, TerrainProject project, BlockPos at) {
        return guard(level,town,project,at,null);
    }

    private static String guard(ServerLevel level, SettlementRecord town, TerrainProject project,
                                BlockPos at, Review review) {
        if (!project.roadReclaim) return "";
        String blocked=columnGuard(level,town,project,at);
        if (!blocked.isEmpty()) return blocked;
        var last=project.steps.getLast();
        if (last.target().isAir() || followsGround(town,project)) {
            var goal=PublicGroundService.afterRoad(level,town,at);
            if (!last.target().equals(goal)) return "CONSTRUCTION_TARGET_CHANGED";
        }
        var routes=town.autoRoads().routes.values();
        for (var route : routes) {
            if (route.suppressed || !project.dependencies.contains(route.id) || !route.retired.contains(at)) continue;
            boolean passable = review == null ? ready(level,town,route)
                    : review.checked.computeIfAbsent(route, r -> ready(level,town,r));
            if (!passable) return "CONSTRUCTION_TARGET_CHANGED";
        }
        return "";
    }

    private static String columnGuard(ServerLevel level, SettlementRecord town, TerrainProject project, BlockPos at) {
        boolean owned = false;
        var routes = town.autoRoads().routes.values();
        for (var route : routes) {
            if (route.suppressed) continue;
            if (route.cellInColumn(at) != null) return "CONSTRUCTION_TARGET_CHANGED";
            if (project.dependencies.contains(route.id) && route.retired.contains(at)) owned = true;
        }
        if (!owned) return "CONSTRUCTION_TARGET_CHANGED";
        var roads = RoadSpaceData.get(level);
        if (roads.manualHeight(at) != null || roads.levelAt(at) > 1 || PlayerRoadEdits.retained(level,at)
                || PlayerRoadEdits.holding(level,at) || BridgeService.column(town,at)) return "PROTECTED_AREA";
        return "";
    }
}
