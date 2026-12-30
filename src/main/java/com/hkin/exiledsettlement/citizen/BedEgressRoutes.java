package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.BlueprintTemplates;
import com.hkin.exiledsettlement.building.BuildingRecord;
import com.hkin.exiledsettlement.building.MobRecoveryService;
import com.hkin.exiledsettlement.building.WorksiteAssignmentMode;
import com.hkin.exiledsettlement.region.ProductionRegionService;
import com.hkin.exiledsettlement.road.BridgeService;
import com.hkin.exiledsettlement.road.RoadSpaceData;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import com.hkin.exiledsettlement.terrain.TerrainProject;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.pathfinder.*;

/** Exact outdoor walking routes for residents who stop making progress on the way to bed. */
public final class BedEgressRoutes {
    private static final String ORDER = "返家通道清障";
    private static final String FOOTING_ORDER = "返家土阶";
    private static final int STALL_TICKS = 300, RETRY_TICKS = 600, POCKET_LIMIT = 224;
    private static final Map<SettlementCitizenEntity, Journey> JOURNEYS = new WeakHashMap<>();
    private static final Map<ServerLevel, Long> NEXT_SEARCH = new WeakHashMap<>();
    private static final Map<CitizenRecord, UUID> ENTRANCE_HELP = new WeakHashMap<>();

    private static final class Journey {
        BlockPos bed;
        long lastTick, checkAfter, lastAdvance, blockedUntil, entranceWait;
        double closest;
        List<BlockPos> nodes = List.of();
        int cursor;
        Passage passage;
        List<Passage> candidates = List.of();
        int candidateIndex;
        BlockPos descent, descentLaunch;
        BlockPos descentSearchOrigin;
        int nextDescent;
        UUID entranceProject;
    }

    private record Passage(BlockPos inside, BlockPos cell, BlockPos outside, boolean footing) {}
    private record EntranceWork(TerrainProject project, List<BlockPos> stations) {}

    static boolean helpingEntrance(CitizenRecord c, TerrainProject p) {
        return p != null && p.entranceAccess && !p.cancelled && !p.completed && !p.done()
                && c.homeBuildingId() != null && p.dependencies.contains(c.homeBuildingId())
                && p.id.equals(ENTRANCE_HELP.get(c));
    }

    private static EntranceWork entranceWork(ServerLevel level, SettlementRecord s, CitizenRecord c,
            SettlementCitizenEntity actor, BuildingRecord home) {
        var template = BlueprintTemplates.createForBuilding(home);
        for (var door : template.entrances()) {
            var approach = com.hkin.exiledsettlement.road.RoadEntranceService.outside(template, door).above();
            if (!level.hasChunkAt(approach) || approach.distManhattan(door.position()) > 6)
                continue;
            for (var cell = approach; !cell.equals(door.position());
                    cell = cell.relative(door.outward().getOpposite())) {
                if (!level.hasChunkAt(cell))
                    continue;
                for (var at : List.of(cell, cell.above()))
                    for (var project : s.terrain().projectsAt(at)) {
                        var site = s.blueprint(project.id);
                        if (!project.entranceAccess || !project.road || project.cancelled || project.completed
                                || project.done() || site == null || site.cancellationQueued()
                                || !project.dependencies.contains(home.id()) || project.next().fill()
                                || !project.next().position().equals(at) || level.getBlockState(at).isAir())
                            continue;
                        var stations = new ArrayList<BlockPos>();
                        for (var side : Direction.Plane.HORIZONTAL)
                            for (int y = -1; y <= 1; y++) {
                                var station = cell.relative(side).above(y);
                                if (s.contains(station) && level.hasChunkAt(station)
                                        && !s.community().danger(station) && actor.canStandAtPosition(station))
                                    stations.add(station);
                            }
                        if (!stations.isEmpty())
                            return new EntranceWork(project, stations);
                    }
            }
        }
        return null;
    }

    private static boolean takeEntrance(ServerLevel level, SettlementRecord s, CitizenRecord c,
            SettlementCitizenEntity actor, EntranceWork work) {
        var p = work.project();
        var target = p.next().position();
        var feet = actor.navigationFeetPosition();
        var site = s.blueprint(p.id);
        if (!c.canWork() || !CitizenWorkService.blueprintWorkAllowed(s, c, site, target)
                || site.assignmentMode() == WorksiteAssignmentMode.MANUAL
                        && !site.id().equals(c.preferredWorksiteId())
                || c.preferredWorksiteId() != null && !site.id().equals(c.preferredWorksiteId())
                        && !p.dependencies.contains(c.preferredWorksiteId())
                || !com.hkin.exiledsettlement.terrain.TerrainService.allowed(s, site)
                || com.hkin.exiledsettlement.terrain.TerrainService.at(level, site, target) == null
                || !WorkTaskService.automaticSlotAvailable(s, site, target)
                || Math.abs(feet.getY() - target.getY()) > 1 || feet.distSqr(target) > 6
                || work.stations().stream().noneMatch(at -> feet.distSqr(at) <= 2)
                || s.citizens().stream().anyMatch(other -> other != c && p.id.equals(other.targetBlueprintId())))
            return false;
        ENTRANCE_HELP.put(c, p.id);
        c.clearWork();
        c.startTask(CitizenWorkState.TO_BLUEPRINT, p.next().position(), null, p.id);
        actor.stopSettlementNavigation();
        return true;
    }

    public static boolean owns(TerrainProject project) {
        return project != null && project.escapingCitizen != null
                && (ORDER.equals(project.name) || SHORT_ORDER.equals(project.name)
                        || FOOTING_ORDER.equals(project.name));
    }

    private static boolean at(SettlementCitizenEntity actor, BlockPos p) {
        return Math.abs(actor.getY() - p.getY()) < .8
                && actor.distanceToSqr(p.getX() + .5, actor.getY(), p.getZ() + .5) < 1.05;
    }

    private static List<BlockPos> doors(BuildingRecord home) {
        return BlueprintTemplates.entrancesForBuilding(home)
                .stream()
                .map(e -> e.position().relative(e.outward()))
                .distinct()
                .toList();
    }

    static boolean waiting(SettlementCitizenEntity actor, long now) {
        var journey = JOURNEYS.get(actor);
        return journey != null && (now < journey.blockedUntil || now < journey.entranceWait);
    }

    private static boolean waitForExit(Journey journey, SettlementCitizenEntity actor, long now) {
        // The entire small, loaded pocket was explored. Show the actual failure and retry
        // soon enough to notice a newly opened gate, excavated passage or changed home.
        journey.blockedUntil = now + 160;
        journey.checkAfter = journey.blockedUntil;
        actor.stopSettlementNavigation();
        return true;
    }

    /** Called after normal physical bed/occupancy checks, and only during the personal bed trip. */
    public static boolean guide(ServerLevel level, SettlementRecord s, CitizenRecord c,
            SettlementCitizenEntity actor, BuildingRecord home, BlockPos bed, double speed) {
        long now = level.getGameTime();
        var feet = actor.navigationFeetPosition();
        var j = JOURNEYS.computeIfAbsent(actor, unused -> new Journey());
        double distance = Math.sqrt(feet.distSqr(bed));
        if (!bed.equals(j.bed) || now - j.lastTick > 80) {
            j.bed = bed;
            j.nodes = List.of();
            j.passage = null;
            j.candidates = List.of();
            j.descent = null;
            j.descentLaunch = null;
            j.descentSearchOrigin = null;
            j.nextDescent = 0;
            j.entranceProject = ENTRANCE_HELP.get(c);
            j.entranceWait = 0;
            j.closest = distance;
            j.checkAfter = now + STALL_TICKS;
            j.blockedUntil = 0;
        }
        j.lastTick = now;
        if (j.entranceProject != null) {
            var project = s.terrain().projects.get(j.entranceProject);
            if (project == null || project.cancelled || project.done()
                    || !project.dependencies.contains(home.id())) {
                j.entranceProject = null;
                j.entranceWait = 0;
                ENTRANCE_HELP.remove(c);
            } else if (feet.distSqr(project.next().position()) <= 6) {
                if (now < j.entranceWait)
                    return true;
                var work = entranceWork(level, s, c, actor, home);
                if (work != null && j.entranceProject.equals(work.project().id)
                        && work.stations().stream().anyMatch(station -> feet.distSqr(station) <= 2)) {
                    j.nodes = List.of();
                    if (takeEntrance(level, s, c, actor, work))
                        SettlementSavedData.get(level).touch();
                    else {
                        actor.stopSettlementNavigation();
                        j.entranceWait = now + 40;
                    }
                    return true;
                }
            }
        }
        if (now < j.blockedUntil)
            return true;
        if (!j.nodes.isEmpty()) {
            if (follow(level, s, c, actor, home, j, now, speed))
                return true;
            j.nodes = List.of();
            j.passage = null;
            j.descent = null;
            j.descentLaunch = null;
        }
        if (distance + 2.0 < j.closest) {
            j.closest = distance;
            j.checkAfter = now + STALL_TICKS;
            j.candidates = List.of();
        }
        if (now < j.checkAfter || now < NEXT_SEARCH.getOrDefault(level, 0L) || !actor.onGround()
                || actor.isInWater() || !s.contains(feet) || distance > 74)
            return false;
        var goals = doors(home)
                            .stream()
                            .filter(level::hasChunkAt)
                            .filter(p -> !s.community().danger(p))
                            .filter(p -> actor.canStandAtPosition(p) || actor.canUseBedStation(p))
                            .toList();
        if (goals.isEmpty() || goals.stream().anyMatch(p -> at(actor, p))) {
            j.checkAfter = now + RETRY_TICKS;
            return false;
        }
        NEXT_SEARCH.put(level, now + 16);
        j.checkAfter = now + RETRY_TICKS;
        var search = new Survey(level, s, actor, feet, goals);
        if (!j.candidates.isEmpty())
            return inspectCandidate(level, s, c, actor, j, search, goals, feet, now);
        var direct = search.route(feet, Set.copyOf(goals));
        if (!direct.isEmpty())
            return begin(actor, j, direct, null, now);
        var work = entranceWork(level, s, c, actor, home);
        if (work != null)
            j.entranceProject = work.project().id;
        var returnGoals = work == null ? goals : work.stations();
        if (work != null && takeEntrance(level, s, c, actor, work)) {
            SettlementSavedData.get(level).touch();
            return true;
        }
        var longWay = viaCamp(s, search, feet, returnGoals, work != null);
        if (!longWay.isEmpty())
            return begin(actor, j, longWay, null, now);
        if (!c.canWork())
            return false;
        Set<BlockPos> pocket = search.pocket(feet);
        if (pocket.isEmpty() || goals.stream().anyMatch(pocket::contains))
            return false;
        var lowers = new ArrayList<BlockPos[]>();
        for (var launch : pocket)
            for (var side : Direction.Plane.HORIZONTAL)
                for (int drop = 4; drop <= 6; drop++) {
                    var landing = launch.relative(side).below(drop);
                    if (!pocket.contains(landing) && level.hasChunkAt(landing) && s.contains(landing)
                            && !s.community().danger(landing)
                            && actor.canBeginConstructionDropFrom(launch, landing))
                        lowers.add(new BlockPos[] {launch, landing});
                }
        lowers.sort(Comparator.comparingDouble(pair -> feet.distSqr(pair[0]) + .04 * pair[1].distSqr(bed)));
        // Retry from the next pair only while the resident is still on the same cell.
        // The candidates, both ends of the drop and the path home are surveyed again.
        if (!feet.equals(j.descentSearchOrigin) || j.nextDescent >= lowers.size()) {
            j.descentSearchOrigin = feet.immutable();
            j.nextDescent = 0;
        }
        int sliceEnd = Math.min(j.nextDescent + 2, lowers.size());
        while (j.nextDescent < sliceEnd) {
            var pair = lowers.get(j.nextDescent++);
            if (viaCamp(s, search, pair[1], returnGoals, true).isEmpty())
                continue;
            var approach = search.route(feet, Set.of(pair[0]));
            if (approach.isEmpty())
                continue;
            j.nextDescent = 0;
            j.descentLaunch = pair[0];
            j.descent = pair[1];
            return begin(actor, j, approach, null, now);
        }
        if (j.nextDescent < lowers.size()) {
            j.checkAfter = now + 16;
            return false;
        }
        j.nextDescent = 0;
        var passages = new ArrayList<Passage>();
        for (var inside : pocket)
            for (var side : Direction.Plane.HORIZONTAL) {
                var cut = inside.relative(side);
                var outside = cut.relative(side);
                if (!pocket.contains(outside) && shape(level, s, actor, inside, cut, outside)
                        && permitted(level, s, cut, null))
                    passages.add(new Passage(inside, cut, outside, false));
            }
        passages.sort(Comparator.comparingDouble(p -> feet.distSqr(p.inside()) + .04 * p.outside().distSqr(bed)));
        if (passages.size() > 10)
            passages.subList(10, passages.size()).clear();
        if (c.availableItemCount(net.minecraft.world.item.Items.DIRT) > 0) {
            // Keep natural passages first. Only a supported, single paid stair can join these two sides.
            var footings = new ArrayList<Passage>();
            for (var inside : pocket)
                for (var side : Direction.Plane.HORIZONTAL) {
                    for (int rise = 0; rise <= 1; rise++) {
                        var floor = inside.relative(side).above(rise - 1);
                        if (!level.hasChunkAt(floor) || !level.getBlockState(floor).isAir())
                            continue;
                        for (var onward : Direction.Plane.HORIZONTAL) {
                            var outside = floor.relative(onward).above(2);
                            if (pocket.contains(outside))
                                continue;
                            var option = new Passage(inside, floor, outside, true);
                            if (footingShape(level, s, actor, option) && permitted(level, s, floor, null))
                                footings.add(option);
                        }
                    }
                }
            footings.sort(
                    Comparator.comparingDouble(p -> feet.distSqr(p.inside()) + .04 * p.outside().distSqr(bed)));
            passages.addAll(footings.subList(0, Math.min(6, footings.size())));
        }
        if (passages.isEmpty())
            return waitForExit(j, actor, now);
        j.candidates = List.copyOf(passages);
        j.candidateIndex = 0;
        j.checkAfter = now + 16;
        return false;
    }

    // Each scheduled slice checks a single outside endpoint. Renew the inside route from the
    // resident's current feet: another action may have moved them between slices.
    private static boolean inspectCandidate(ServerLevel level, SettlementRecord s, CitizenRecord c,
            SettlementCitizenEntity actor, Journey j, Survey survey, List<BlockPos> goals, BlockPos feet,
            long now) {
        var p = j.candidates.get(j.candidateIndex++);
        if (j.candidateIndex == j.candidates.size())
            j.candidates = List.of();
        else
            j.checkAfter = now + 16;
        if (!c.canWork() || !passageShape(level, s, actor, p) || !permitted(level, s, p.cell(), null)
                || !hasExit(survey, p, goals))
            return j.candidates.isEmpty() && waitForExit(j, actor, now);
        var approach = survey.route(feet, Set.of(p.inside()));
        if (approach.isEmpty())
            return false;
        j.candidates = List.of();
        return begin(actor, j, approach, p, now);
    }

    private static boolean begin(
            SettlementCitizenEntity actor, Journey j, List<BlockPos> path, Passage passage, long now) {
        j.nodes = path;
        j.cursor = 0;
        j.passage = passage;
        j.lastAdvance = now;
        actor.clearBedRecovery();
        actor.stopSettlementNavigation();
        return true;
    }

    private static List<BlockPos> viaCamp(
            SettlementRecord s, Survey survey, BlockPos from, List<BlockPos> destinations, boolean tryDirect) {
        var goals = Set.copyOf(destinations);
        if (tryDirect) {
            var route = survey.route(from, goals);
            if (!route.isEmpty())
                return route;
        }
        if (destinations.stream().noneMatch(to -> from.distSqr(to) > 24 * 24))
            return List.of();
        var camp =
                s.buildings()
                        .stream()
                        .filter(b
                                -> b.active() && b.operational()
                                        && b.type() == com.hkin.exiledsettlement.building.BuildingType.STARTER_CAMP)
                        .findFirst()
                        .orElse(null);
        if (camp == null)
            return List.of();
        var anchors = doors(camp)
                              .stream()
                              .filter(p -> !goals.contains(p) && from.distSqr(p) > 4 && survey.level.hasChunkAt(p))
                              .toList();
        if (anchors.isEmpty())
            return List.of();
        var first = survey.route(from, Set.copyOf(anchors));
        if (first.isEmpty())
            return List.of();
        var tail = survey.route(first.getLast(), goals);
        if (tail.isEmpty())
            return List.of();
        var joined = new ArrayList<>(first);
        joined.addAll(tail.subList(1, tail.size()));
        return joined;
    }

    private static boolean follow(ServerLevel level, SettlementRecord s, CitizenRecord c,
            SettlementCitizenEntity actor, BuildingRecord home, Journey j, long now, double speed) {
        // A short look-ahead lets vanilla handle stairs, corners and delayed door passage.
        int seen = -1;
        for (int i = j.cursor; i < Math.min(j.nodes.size(), j.cursor + 5); i++)
            if (at(actor, j.nodes.get(i)))
                seen = i;
        if (seen >= 0) {
            j.cursor = seen + 1;
            j.lastAdvance = now;
        }
        if (j.cursor == j.nodes.size()) {
            if (j.descent != null) {
                var launch = j.descentLaunch;
                var landing = j.descent;
                j.descent = null;
                j.descentLaunch = null;
                j.nodes = List.of();
                if (!at(actor, launch) || !level.hasChunkAt(landing) || !s.contains(landing)
                        || s.community().danger(landing) || !actor.canBeginConstructionDropFrom(launch, landing))
                    return false;
                var goals = doors(home);
                var work = entranceWork(level, s, c, actor, home);
                var destinations = work == null ? goals : work.stations();
                var survey = new Survey(level, s, actor, launch, goals);
                if (viaCamp(s, survey, landing, destinations, true).isEmpty())
                    return false;
                j.checkAfter = now + 36;
                return actor.beginConstructionDropMovement(landing, speed);
            }
            if (j.passage != null && !publish(level, s, c, actor, home, j.passage))
                return false;
            j.checkAfter = now + (j.passage == null ? STALL_TICKS : 1);
            j.nodes = List.of();
            j.passage = null;
            return false;
        }
        if (now - j.lastAdvance > 160)
            return false;
        var target = j.nodes.get(Math.min(j.cursor + 2, j.nodes.size() - 1));
        if (!level.hasChunkAt(target) || s.community().danger(target))
            return false;
        actor.navigateTo(target, speed);
        return true;
    }

    private static boolean shape(ServerLevel level, SettlementRecord s, SettlementCitizenEntity actor,
            BlockPos inside, BlockPos cut, BlockPos outside) {
        if (!s.contains(inside) || !s.contains(cut) || !s.contains(outside) || !level.hasChunkAt(inside)
                || !level.hasChunkAt(cut) || !level.hasChunkAt(outside) || s.community().danger(inside)
                || s.community().danger(outside) || !actor.canStandAtPosition(inside)
                || !actor.canStandAtPosition(outside))
            return false;
        var soil = level.getBlockState(cut);
        return (soil.is(Blocks.DIRT) || soil.is(Blocks.GRASS_BLOCK)) && level.getBlockState(cut.above()).isAir()
                && level.getBlockState(cut.below()).isFaceSturdy(level, cut.below(), Direction.UP)
                && level.getFluidState(cut.below()).isEmpty();
    }

    private static boolean passageShape(
            ServerLevel level, SettlementRecord s, SettlementCitizenEntity actor, Passage p) {
        return p.footing() ? footingShape(level, s, actor, p)
                           : shape(level, s, actor, p.inside(), p.cell(), p.outside());
    }

    private static boolean footingShape(
            ServerLevel level, SettlementRecord s, SettlementCitizenEntity actor, Passage p) {
        var inside = p.inside();
        var floor = p.cell();
        var step = floor.above();
        var outside = p.outside();
        if (!s.contains(inside) || !s.contains(floor) || !s.contains(outside) || !level.hasChunkAt(inside)
                || !level.hasChunkAt(floor) || !level.hasChunkAt(outside) || s.community().danger(inside)
                || s.community().danger(outside) || !actor.canStandAtPosition(inside)
                || !actor.canStandAtPosition(outside) || inside.atY(step.getY()).distManhattan(step) != 1
                || step.atY(outside.getY()).distManhattan(outside) != 1 || step.getY() < inside.getY()
                || step.getY() > inside.getY() + 1 || outside.getY() != step.getY() + 1)
            return false;
        var support = level.getBlockState(floor.below());
        if (!support.is(net.minecraft.tags.BlockTags.DIRT)
                || !support.isFaceSturdy(level, floor.below(), Direction.UP) || !support.getFluidState().isEmpty()
                || !level.getBlockState(floor).isAir())
            return false;
        Integer publicHeight = com.hkin.exiledsettlement.terrain.PublicGroundService.targetAt(s, floor);
        if (publicHeight != null && floor.getY() > publicHeight)
            return false;
        for (int dy = 0; dy <= 2; dy++)
            if (!level.getBlockState(step.above(dy)).isAir())
                return false;
        return step.getY() == inside.getY() || level.getBlockState(inside.above(2)).isAir();
    }

    private static boolean hasExit(Survey survey, Passage p, List<BlockPos> goals) {
        var path = survey.route(p.outside(), Set.copyOf(goals));
        if (path.isEmpty())
            return false;
        // Keep the far side walkable after this edit. Cutting a support or filling the
        // headroom of the selected return route would invalidate the proof.
        return p.footing() ? path.stream().noneMatch(at -> at.equals(p.cell()) || at.above().equals(p.cell()))
                           : path.stream().noneMatch(at -> at.below().equals(p.cell()));
    }

    private static boolean permitted(ServerLevel level, SettlementRecord s, BlockPos cut, TerrainProject own) {
        return permitted(level, s, cut, own, false);
    }

    private static boolean permitted(
            ServerLevel level, SettlementRecord s, BlockPos cut, TerrainProject own, boolean allowUpperClearance) {
        if (cut.equals(s.corePosition()) || s.community().danger(cut) || s.decorations().forbidden(cut)
                || s.terrain().suppressed.contains(cut.asLong()) || level.getBlockEntity(cut) != null
                || RoadSpaceData.get(level).columnHeight(cut) != null
                || RoadSpaceData.get(level).manualHeight(cut) != null || BridgeService.column(s, cut)
                || MobRecoveryService.owns(s, cut))
            return false;
        for (var town : SettlementSavedData.get(level).settlements())
            if (town.contains(cut)
                    && (town.buildings().stream().anyMatch(b -> b.active() && b.containsColumn(cut))
                            || town.formalBlueprints().stream().anyMatch(
                                    b -> !b.cancellationQueued() && b.containsColumn(cut))))
                return false;
        if (s.autoRoads().routes.values().stream().anyMatch(r
                    -> !r.suppressed && r.cellInColumn(cut) != null
                            && (!allowUpperClearance || r.cellInColumn(cut).getY() + 1 >= cut.getY()))
                || s.terrain().projectsAt(cut).stream().anyMatch(p -> p != own && !p.cancelled))
            return false;
        return !WorkerAccessService.requiredFill(level, s, cut);
    }

    private static boolean publish(ServerLevel level, SettlementRecord s, CitizenRecord c,
            SettlementCitizenEntity actor, BuildingRecord home, Passage p) {
        if (!at(actor, p.inside()) || !passageShape(level, s, actor, p) || !permitted(level, s, p.cell(), null)
                || (p.footing() ? c.availableItemCount(net.minecraft.world.item.Items.DIRT) < 1
                                : !WorkerAccessService.allowed(level, s, p.cell(), c)))
            return false;
        var goals = doors(home);
        var search = new Survey(level, s, actor, p.inside(), goals);
        if (!search.route(actor.navigationFeetPosition(), Set.copyOf(goals)).isEmpty()
                || !hasExit(search, p, goals))
            return false;
        if (p.footing() && sharedFooting(level, s, p.inside(), goals, search, null))
            return false;
        var step = new TerrainProject.Step(p.cell(), (p.footing() ? Blocks.DIRT : Blocks.AIR).defaultBlockState(),
                level.getBlockState(p.cell()));
        var project = ProductionRegionService.publish(
                level, s, home.id(), p.footing() ? FOOTING_ORDER : ORDER, p.cell(), List.of(step));
        if (project == null)
            return false;
        project.escapeFor = p.inside();
        project.escapingCitizen = c.id();
        project.accessSurfaces.add(p.footing() ? p.cell() : p.cell().below());
        project.accessSurfaces.add(p.outside().below());
        s.terrain().indexQueryPurpose(project);
        c.clearWork();
        c.startTask(CitizenWorkState.TO_BLUEPRINT, p.cell(), null, project.id);
        SettlementSavedData.get(level).touch();
        return true;
    }

    static final String SHORT_ORDER = "返家近处通道清障";
    private static final Map<ServerLevel, Long> NEXT_SHORT_SEARCH = new WeakHashMap<>();

    private static boolean sharedFooting(ServerLevel level, SettlementRecord s, BlockPos inside,
            List<BlockPos> doors, Survey survey, TerrainProject own) {
        for (var worker : s.citizens()) {
            if (!worker.alive() || !worker.canWork())
                continue;
            // An event may reject placement and release the transient assignment while its saved
            // order, owner and material are still available. Neighbours can wait for that order.
            for (var prior : s.terrain().escapeProjects(worker.id())) {
                if (!FOOTING_ORDER.equals(prior.name) || prior.cancelled || prior.done() || prior.escapeFor == null
                        || inside.distSqr(prior.escapeFor) > 12 * 12
                        || own != null && prior.id.compareTo(own.id) >= 0)
                    continue;
                var site = s.blueprint(prior.id);
                if (site == null || site.cancellationQueued()
                        || worker.availableItemCount(net.minecraft.world.item.Items.DIRT) < 1
                        || !validOrder(level, s, prior, false))
                    continue;
                var outside = prior.accessSurfaces.stream()
                                      .filter(p -> !p.equals(prior.anchor))
                                      .findFirst()
                                      .orElseThrow()
                                      .above();
                var priorPassage = new Passage(prior.escapeFor, prior.anchor, outside, true);
                if (!survey.route(inside, Set.of(prior.escapeFor)).isEmpty()
                        && hasExit(survey, priorPassage, doors))
                    return true;
            }
        }
        return false;
    }

    static boolean mayTryShortRoute(ServerLevel level, SettlementCitizenEntity actor) {
        long now = level.getGameTime();
        var journey = JOURNEYS.get(actor);
        if (journey == null || now >= journey.blockedUntil || now < NEXT_SHORT_SEARCH.getOrDefault(level, 0L))
            return false;
        NEXT_SHORT_SEARCH.put(level, now + 16);
        return true;
    }

    /**
     * The older local escape may need more than one clearance cell. Only admit its straight,
     * supported steps when the fully loaded far landing has a native route to the actual home.
     */
    static boolean shortPassage(ServerLevel level, SettlementRecord s, CitizenRecord c,
            SettlementCitizenEntity actor, BlockPos feet, Collection<BlockPos> grounds,
            List<TerrainProject.Step> steps, TerrainProject own, boolean verifyRoute) {
        if (feet == null || grounds.size() < 2 || grounds.size() > 6 || steps.isEmpty() || steps.size() > 18
                || !level.hasChunkAt(feet) || !s.contains(feet))
            return false;
        var home = s.building(c.homeBuildingId());
        if (home == null || !home.operational() || c.bedPosition() == null || !c.alive() || !actor.isAlive()
                || actor.isPhysicallySleepingAt(c.bedPosition()))
            return false;
        var ordered = new ArrayList<>(grounds);
        ordered.sort(
                Comparator.comparingInt(p -> Math.abs(p.getX() - feet.getX()) + Math.abs(p.getZ() - feet.getZ())));
        var first = ordered.getFirst();
        int dx = first.getX() - feet.getX(), dz = first.getZ() - feet.getZ();
        if (Math.abs(dx) + Math.abs(dz) != 1)
            return false;
        var clears = new HashSet<BlockPos>();
        for (var step : steps) {
            var at = step.position();
            if (step.fill() || !level.hasChunkAt(at) || !s.contains(at) || !permitted(level, s, at, own, true)
                    || !com.hkin.exiledsettlement.terrain.TerrainService.natural(step.original()))
                return false;
            // A confined resident must be able to reach every required cut with ordinary
            // construction reach from this side. Do not rely on unrelated excavation to get there.
            if (own == null && !CitizenInteractionRange.contains(actor, at))
                return false;
            var state = level.getBlockState(at);
            if (!state.isAir() && (!state.equals(step.original()) || !state.getFluidState().isEmpty()))
                return false;
            clears.add(at);
        }
        var prior = feet;
        for (int i = 0; i < ordered.size(); i++) {
            var base = ordered.get(i);
            var next = base.above();
            if (base.getX() != feet.getX() + dx * (i + 1) || base.getZ() != feet.getZ() + dz * (i + 1)
                    || !level.hasChunkAt(base) || !s.contains(base) || s.community().danger(base)
                    || clears.contains(base) || !level.getBlockState(base).isFaceSturdy(level, base, Direction.UP)
                    || !level.getFluidState(base).isEmpty() || Math.abs(next.getY() - prior.getY()) > 1)
                return false;
            int crest = Math.max(next.getY(), prior.getY());
            for (var column : List.of(prior, next))
                for (int y = column.getY(); y <= crest + 1; y++) {
                    var cell = column.atY(y);
                    var state = level.getBlockState(cell);
                    if (!state.getFluidState().isEmpty()
                            || !clears.contains(cell) && !state.getCollisionShape(level, cell).isEmpty())
                        return false;
                }
            prior = next;
        }
        if (!actor.canStandAtPosition(prior))
            return false;
        if (!verifyRoute)
            return true;
        var goals = doors(home);
        if (goals.isEmpty())
            return false;
        var survey = new Survey(level, s, actor, feet, goals);
        var targets = Set.copyOf(goals);
        var current = actor.navigationFeetPosition();
        var exit = survey.route(prior, targets);
        return current.distSqr(feet) <= 24 * 24 && survey.route(current, targets).isEmpty()
                && survey.route(current, Set.of(prior)).isEmpty() && !exit.isEmpty()
                && exit.stream().noneMatch(at -> clears.contains(at.below()));
    }

    /** Checked again by the ordinary earthwork guard, including restored work orders. */
    public static boolean validOrder(
            ServerLevel level, SettlementRecord s, TerrainProject project, boolean verifyRoute) {
        var c = s.citizen(project.escapingCitizen);
        var home = c == null ? null : s.building(c.homeBuildingId());
        if (home == null || !home.active() || !home.operational() || c.bedPosition() == null
                || !project.dependencies.contains(home.id()))
            return false;
        var actor = CitizenProjectionService.findProjection(level, c);
        if (SHORT_ORDER.equals(project.name)) {
            return actor != null
                    && shortPassage(level, s, c, actor, project.escapeFor, project.accessSurfaces, project.steps,
                            project, verifyRoute);
        }
        if (FOOTING_ORDER.equals(project.name)) {
            var cell = project.anchor;
            var inside = project.escapeFor;
            if (actor == null || inside == null || !actor.isAlive() || !c.canWork()
                    || actor.isPhysicallySleepingAt(c.bedPosition()) || project.steps.size() != 1
                    || !project.steps.getFirst().position().equals(cell)
                    || !project.steps.getFirst().target().is(Blocks.DIRT)
                    || !project.steps.getFirst().original().isAir() || project.accessSurfaces.size() != 2
                    || !project.accessSurfaces.contains(cell))
                return false;
            var outside = project.accessSurfaces.stream()
                                  .filter(at -> !at.equals(cell))
                                  .findFirst()
                                  .orElseThrow()
                                  .above();
            var p = new Passage(inside, cell, outside, true);
            if (!footingShape(level, s, actor, p) || !permitted(level, s, cell, project))
                return false;
            if (!verifyRoute)
                return true;
            var current = actor.navigationFeetPosition();
            var goals = doors(home);
            if (goals.isEmpty() || current.distSqr(inside) > 24 * 24)
                return false;
            var survey = new Survey(level, s, actor, inside, goals);
            var pocket = survey.pocket(current);
            return pocket.contains(inside) && !pocket.contains(outside)
                    && survey.route(current, Set.copyOf(goals)).isEmpty() && hasExit(survey, p, goals)
                    && !sharedFooting(level, s, inside, goals, survey, project);
        }
        var inside = project.escapeFor;
        var cut = project.anchor;
        if (actor == null || !actor.isAlive() || !c.alive() || actor.isPhysicallySleepingAt(c.bedPosition())
                || inside == null || project.steps.size() != 1 || !project.steps.getFirst().position().equals(cut)
                || inside.getY() != cut.getY() || inside.distManhattan(cut) != 1)
            return false;
        var outside = cut.offset(cut.subtract(inside));
        if (!shape(level, s, actor, inside, cut, outside) || !permitted(level, s, cut, project))
            return false;
        if (!verifyRoute)
            return true;
        var goals = doors(home);
        if (goals.isEmpty() || actor.navigationFeetPosition().distSqr(inside) > 24 * 24)
            return false;
        var search = new Survey(level, s, actor, inside, goals);
        var targets = Set.copyOf(goals);
        return search.route(actor.navigationFeetPosition(), targets).isEmpty()
                && hasExit(search, new Passage(inside, cut, outside, false), goals);
    }

    /** Native step, diagonal and safe fall rules. No world or entity position changes during a survey. */
    private static final class Survey {
        private final SettlementCitizenEntity actor;
        private final SettlementRecord settlement;
        private final PathNavigationRegion region;
        private final CitizenGroundNavigation policy;
        private final ServerLevel level;
        private final BlockPos low, high, door;
        Survey(ServerLevel level, SettlementRecord settlement, SettlementCitizenEntity actor, BlockPos origin,
                List<BlockPos> doors) {
            this.level = level;
            this.actor = actor;
            this.settlement = settlement;
            door = doors.getFirst();
            low = BlockPos.min(origin, door).offset(-24, -18, -24);
            high = BlockPos.max(origin, door).offset(24, 18, 24);
            region = new PathNavigationRegion(level, low, high);
            policy = new CitizenGroundNavigation(actor, level);
            policy.restrictToLoadedRegion();
        }
        private WalkNodeEvaluator walker(BlockPos origin, boolean dryRoute) {
            // Keep the settlement evaluator's gate, mine, road, furniture and diagonal rules.
            // Only the search origin changes for testing the far side of an unopened passage.
            policy.destination(settlement, origin, door);
            var terrain = (WalkNodeEvaluator) policy.getNodeEvaluator();
            var rules = actor.getNavigation().getNodeEvaluator();
            terrain.setCanPassDoors(rules.canPassDoors());
            terrain.setCanOpenDoors(rules.canOpenDoors());
            terrain.setCanFloat(rules.canFloat());
            terrain.setCanWalkOverFences(rules.canWalkOverFences());
            return new WalkNodeEvaluator() {
                @Override
                public void prepare(PathNavigationRegion region, Mob mob) {
                    terrain.prepare(region, mob);
                }

                @Override
                public void done() {
                    terrain.done();
                }

                @Override
                public Node getStart() {
                    var node = new Node(origin.getX(), origin.getY(), origin.getZ());
                    node.type = terrain.getPathTypeOfMob(
                            new PathfindingContext(region, actor), node.x, node.y, node.z, actor);
                    node.costMalus = actor.getPathfindingMalus(node.type);
                    return node;
                }

                @Override
                public Target getTarget(double x, double y, double z) {
                    return terrain.getTarget(x, y, z);
                }

                @Override
                public int getNeighbors(Node[] neighbours, Node current) {
                    int count = terrain.getNeighbors(neighbours, current), kept = 0;
                    for (int i = 0; i < count; i++) {
                        var n = neighbours[i];
                        var p = n.asBlockPos();
                        if (level.hasChunkAt(p) && settlement.contains(p) && !settlement.community().danger(p)
                                && policy.permitsWaypoint(p) && (!dryRoute || permittedNode(n.type)))
                            neighbours[kept++] = n;
                    }
                    return kept;
                }
            };
        }
        private static boolean permittedNode(PathType type) {
            return type == PathType.WALKABLE || type == PathType.OPEN || type == PathType.WALKABLE_DOOR
                    || type == PathType.DOOR_OPEN;
        }
        List<BlockPos> route(BlockPos from, Set<BlockPos> goals) {
            if (!level.hasChunkAt(from) || !level.hasChunkAt(door) || goals.stream().noneMatch(level::hasChunkAt))
                return List.of();
            var path = new PathFinder(walker(from, true), 1300).findPath(region, actor, goals, 91f, 0, 1f);
            if (path == null || !path.canReach() || !goals.contains(path.getTarget()))
                return List.of();
            var result = new ArrayList<BlockPos>(path.getNodeCount());
            for (int i = 0; i < path.getNodeCount(); i++)
                result.add(path.getNodePos(i));
            return List.copyOf(result);
        }
        Set<BlockPos> pocket(BlockPos from) {
            var evaluator = walker(from, false);
            evaluator.prepare(region, actor);
            try {
                var seen = new LinkedHashSet<BlockPos>();
                var queue = new ArrayDeque<Node>();
                var start = evaluator.getStart();
                seen.add(from);
                queue.add(start);
                var next = new Node[32];
                while (!queue.isEmpty()) {
                    var node = queue.removeFirst();
                    var at = node.asBlockPos();
                    // Missing terrain or the edge of the permitted search is not proof of confinement.
                    if (at.getX() <= low.getX() + 2 || at.getX() >= high.getX() - 2 || at.getY() <= low.getY() + 2
                            || at.getY() >= high.getY() - 2 || at.getZ() <= low.getZ() + 2
                            || at.getZ() >= high.getZ() - 2
                            || !level.hasChunksAt(at.offset(-2, -2, -2), at.offset(2, 2, 2)))
                        return Set.of();
                    for (var side : Direction.Plane.HORIZONTAL)
                        if (!settlement.contains(at.relative(side)))
                            return Set.of();
                    int n = evaluator.getNeighbors(next, node);
                    for (int i = 0; i < n; i++) {
                        var p = next[i].asBlockPos();
                        if (!seen.add(p))
                            continue;
                        if (seen.size() > POCKET_LIMIT || Math.abs(p.getX() - from.getX()) > 22
                                || Math.abs(p.getZ() - from.getZ()) > 22)
                            return Set.of();
                        queue.addLast(next[i]);
                    }
                }
                return seen;
            } finally {
                evaluator.done();
            }
        }
    }
}
