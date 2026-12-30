package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.BlueprintRecord;
import com.hkin.exiledsettlement.building.WorksiteAssignmentMode;
import com.hkin.exiledsettlement.building.WarehouseInventoryService;
import com.hkin.exiledsettlement.debug.SaveAcceptanceService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.terrain.FoundationPlacement;
import com.hkin.exiledsettlement.terrain.FillSupply;
import com.hkin.exiledsettlement.terrain.TerrainService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;

/** A trapped resident can point a builder to one already authorized foundation step. */
final class ResidentExitFoundation {
    private record Request(UUID site, BlockPos bank, long until) {}
    private record FailedApproach(BlockPos feet, BlockPos target, long until) {}
    private static final Map<SettlementRecord,Map<UUID,Request>> REQUESTS = new WeakHashMap<>();
    private static final Map<SettlementCitizenEntity,FailedApproach> FAILED_APPROACHES = new WeakHashMap<>();
    private ResidentExitFoundation() {}

    static BlueprintRecord eligible(ServerLevel level, SettlementRecord town, BlockPos bank) {
        for (var project : town.terrain().projectsAt(bank)) {
            if (project.completed || project.cancelled || project.road || project.publicGround
                    || project.bridge || project.areaClearance || project.roadReclaim) continue;
            var site = town.blueprint(project.id);
            if (site == null || site.cancellationQueued() || !TerrainService.allowed(town,site)
                    || WorkTaskService.parents(town,site,bank).isEmpty()) continue;
            var pending = TerrainService.at(level,site,bank);
            if (pending == null) continue;
            int index = -pending.index()-1;
            var step = project.steps.get(index);
            // TerrainService.at includes the protection and sequence checks for a designated
            // foundation repair. A sealed basin can need this one step above the dispatch
            // queue's lowest layer, just like a builder raising their own working position.
            if (!project.abandoned.get(index) && FoundationPlacement.applies(project,step)
                    && FoundationPlacement.replaces(level,project,step)
                    && level.getBlockState(bank.below()).isFaceSturdy(level,bank.below(),Direction.UP)
                    && level.getFluidState(bank).isEmpty()) return site;
        }
        return null;
    }

    static void signal(ServerLevel level, SettlementRecord town, CitizenRecord resident, BlueprintRecord site, BlockPos bank) {
        var requests = REQUESTS.computeIfAbsent(town, ignored -> new LinkedHashMap<>());
        long now = level.getGameTime();
        var old = requests.put(resident.id(),new Request(site.id(),bank.immutable(),now+600));
        if (old == null || old.until()<now || !old.site().equals(site.id()) || !old.bank().equals(bank))
            SaveAcceptanceService.action(level,resident,"resident_requested_foundation_step",bank,"",0);
    }

    static boolean availableTo(SettlementRecord town, CitizenRecord worker, BlueprintRecord site, BlockPos bank) {
        var parents = WorkTaskService.parents(town,site,bank);
        var preferred = worker.preferredWorksiteId();
        if (preferred==null && site.assignmentMode()!=WorksiteAssignmentMode.AUTO) return false;
        if (preferred != null && !preferred.equals(site.id())
                && parents.stream().noneMatch(parent -> preferred.equals(parent.id()))) return false;
        if (parents.stream().anyMatch(parent -> parent.assignmentMode()!=WorksiteAssignmentMode.AUTO)
                && preferred == null) return false;
        var task = WorkTaskService.task(town,worker);
        return task != null && parents.stream().anyMatch(parent -> parent.id().equals(task.mother()))
                || WorkTaskService.automaticSlotAvailable(town,site,bank);
    }

    private static boolean canApproach(ServerLevel level, SettlementCitizenEntity actor, BlockPos target) {
        if (CitizenInteractionRange.visiblePlacement(actor,target)) return true;
        var feet = actor.navigationFeetPosition();
        var failed = FAILED_APPROACHES.get(actor);
        long now = level.getGameTime();
        if (failed!=null && now<failed.until() && feet.equals(failed.feet()) && target.equals(failed.target())) return false;
        if (!NavigationSearchBudget.acquire(actor)) return false;
        boolean reachable = NavigationSearchBudget.search(level, () -> {
            var stations = new ArrayList<BlockPos>();
            for (var cursor : BlockPos.betweenClosed(target.offset(-4,-2,-4),target.offset(4,2,4))) {
                if (cursor.distSqr(feet) <= 24*24 && level.hasChunkAt(cursor)
                        && CitizenInteractionRange.containsAt(cursor,target) && actor.canStandAtPosition(cursor)
                        && CitizenInteractionRange.visibleAt(level,actor,cursor,target)) stations.add(cursor.immutable());
            }
            stations.sort(Comparator.comparingDouble(feet::distSqr));
            return actor.findReachableStation(stations) != null;
        });
        if (!reachable) FAILED_APPROACHES.put(actor,new FailedApproach(feet.immutable(),target.immutable(),now+40));
        return reachable;
    }

    static boolean assign(ServerLevel level, SettlementRecord town, CitizenRecord builder,
            SettlementCitizenEntity actor, Set<BlockPos> claimed) {
        var requests = REQUESTS.get(town);
        if (requests == null || requests.isEmpty() || actor == null) return false;
        long now = level.getGameTime();
        var it = requests.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            var request = entry.getValue();
            var owner = town.citizen(entry.getKey());
            var waiting = owner == null ? null : CitizenProjectionService.findTickingProjection(level,owner);
            var bank = request.bank();
            if (now > request.until() || waiting == null || !waiting.isAlive()
                    || waiting.blockPosition().distSqr(bank)>9) { it.remove();continue; }
            if (claimed.contains(bank) || actor.blockPosition().distSqr(bank)>28*28
                    || actor.constructionTargetDeferred(bank)) continue;
            var site = eligible(level,town,bank);
            if (site == null || !site.id().equals(request.site())) { it.remove();continue; }
            if (CitizenWorkService.siteDeferred(level,builder,site.id())
                    || CitizenWorkService.siteDeferred(level,builder,WorkTaskService.mother(town,site,bank))
                    || !CitizenWorkService.blueprintWorkAllowed(town,builder,site,bank)
                    || !availableTo(town,builder,site,bank)) continue;
            var pending = TerrainService.at(level,site,bank);
            if (pending == null) continue;
            var project = site.terrainProject();
            var step = project.steps.get(-pending.index()-1);
            if (!FillSupply.canFund(level,town,site,step)) continue;
            var face = TerrainService.fillSurfaceWorkFace(level,project,step);
            if (!canApproach(level,actor,face==null ? bank : face)) continue;
            if (builder.startTask(CitizenWorkState.TO_BLUEPRINT,bank,null,site.id())) {
                claimed.add(bank);
                SaveAcceptanceService.action(level,builder,"resident_foundation_assigned",bank,"",0);
                return true;
            }
        }
        return false;
    }
}
