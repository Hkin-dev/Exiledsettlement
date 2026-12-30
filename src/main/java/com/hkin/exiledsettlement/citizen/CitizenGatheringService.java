package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.BlueprintTemplates;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.decoration.DecorationCatalog;
import com.hkin.exiledsettlement.road.*;
import com.hkin.exiledsettlement.settlement.*;
import com.hkin.exiledsettlement.terrain.TerrainService;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.pathfinder.Path;
import java.util.*;

/** Server-side free time. No saved tasks, items, relationship scores or work reservations. */
public final class CitizenGatheringService {
    private CitizenGatheringService() { }

    private record Point(UUID building, BlockPos center, boolean recreation) { }
    private record Stop(Point point, BlockPos feet) { }
    private static final class Walk {
        long seen, retry, progress, departure, check, nextLook;
        double best;
        Stop stop, previous;
        Point lastPoint;
        UUID partner;
        CitizenWorkService.SchedulePhase phase;
    }
    private static final class Pool {
        long refresh;
        int buildings;
        List<Point> points = List.of();
        // Only the few seats at a given point are consulted, even in a large town.
        final Map<Point, List<Walk>> groups = new HashMap<>();

        void update(SettlementRecord town, long now) {
            if (refresh > now && buildings == town.buildings().size()) return;
            refresh = now + 200;
            buildings = town.buildings().size();
            points = points(town);
            groups.entrySet().removeIf(entry -> {
                entry.getValue().removeIf(w -> stale(w, now));
                return entry.getValue().isEmpty();
            });
        }
        List<Walk> members(Point p, long now) {
            var group = groups.get(p);
            if (group == null) return List.of();
            group.removeIf(w -> stale(w, now) || !p.equals(w.stop.point));
            return group;
        }
        private boolean stale(Walk w, long now) {
            return w.stop == null || now - w.seen > CitizenWorkService.WORK_INTERVAL_TICKS;
        }
    }
    private static final Map<SettlementRecord, Pool> POOLS = new WeakHashMap<>();
    private static final Map<SettlementCitizenEntity, Walk> WALKS = new WeakHashMap<>();
    private static final int[] HEIGHTS = {0, 1, -1};

    /** Called only after life, logistics, employment, interaction and bed routing have had first refusal. */
    static void idle(ServerLevel level, SettlementRecord town, SettlementCitizenEntity e,
                     CitizenWorkService.SchedulePhase phase) {
        long now = level.getGameTime();
        Walk w = WALKS.computeIfAbsent(e, key -> new Walk());
        if (phase != w.phase || now - w.seen > CitizenWorkService.WORK_INTERVAL_TICKS) {
            // A new shift, projection gap or interruption invalidates the old invitation.
            leave(e, w, now);
            w.phase = phase;
        }
        w.seen = now;
        if (w.stop == null) {
            if (now < w.retry || !e.onGround() || e.isInWater()) return;
            var pool = POOLS.computeIfAbsent(town, key -> new Pool());
            pool.update(town, now);
            w.stop = choose(level, town, pool, w, e, now);
            if (w.stop == null) {
                w.retry = now + 36 + e.getRandom().nextInt(37);
                return;
            }
            if (w.stop.point != null) {
                var group = pool.groups.computeIfAbsent(w.stop.point, key -> new ArrayList<>());
                if (!group.contains(w)) group.add(w);
                w.lastPoint = w.stop.point;
            }
            w.progress = now;
            w.best = Double.MAX_VALUE;
            w.check = now + 32;
        }

        BlockPos target = w.stop.feet;
        double distance = Math.sqrt(e.distanceToSqr(target.getX()+.5, target.getY(), target.getZ()+.5));
        boolean arrived = distance <= .9 && e.onGround();
        if (now >= w.check || arrived && w.departure == 0) {
            w.check = now + 32;
            if (!safe(level, town, e, w.stop)) {
                abandon(e, w, now);
                return;
            }
        }
        if (w.departure != 0) {
            // Don't keep pulling a jostled visitor back to a precise coordinate.
            if (now >= w.departure || distance > 1.4) leave(e, w, now);
            else if (phase == CitizenWorkService.SchedulePhase.REST && now >= w.nextLook)
                greet(level, town, e, w, now);
            return;
        }
        if (arrived) {
            e.stopSettlementNavigation();
            w.departure = now + (w.stop.point == null ? 52 + e.getRandom().nextInt(61)
                    : 100 + e.getRandom().nextInt(81));
            if (w.stop.point != null) turn(e, w.stop.point.center.getX()+.5, w.stop.point.center.getZ()+.5);
            return;
        }
        if (distance < w.best - .5) {
            w.best = distance;
            w.progress = now;
        }
        if (e.waitingForNavigationSearch()) w.progress = now;
        if (now - w.progress >= 96) {
            abandon(e, w, now);
            return;
        }
        // One budgeted live route. Never run a path search per candidate.
        String failure = e.navigateTo(target, CitizenWorkService.WALK_SPEED);
        Path path = e.getNavigation().getPath();
        if (!failure.isEmpty() && !"TRAFFIC_WAIT".equals(failure)
                || path != null && !path.isDone() && !safeRoute(level, town, e, path)) abandon(e, w, now);
    }

    private static void leave(SettlementCitizenEntity e, Walk w, long retry) {
        e.stopSettlementNavigation();
        if (w.stop != null) w.previous = w.stop;
        w.stop = null;
        w.partner = null;
        w.departure = 0;
        w.retry = retry;
    }

    private static void abandon(SettlementCitizenEntity e, Walk w, long now) {
        leave(e, w, now + 12 + e.getRandom().nextInt(21));
    }

    private static SettlementRecord localTown(ServerLevel level, SettlementRecord town, BlockPos at) {
        return town.contains(at) ? town : SettlementSavedData.get(level).findContaining(at).orElse(town);
    }

    private static boolean safeRoute(ServerLevel level, SettlementRecord town, SettlementCitizenEntity e, Path path) {
        if (!path.canReach()) return false;
        var from = e.navigationFeetPosition();
        boolean outside = !worksite(localTown(level, town, from), from);
        int y = from.getY();
        for (int i = path.getNextNodeIndex(); i < path.getNodeCount(); i++) {
            var at = path.getNodePos(i);
            var local = localTown(level, town, at);
            if (Math.abs(at.getY()-y) > 1 || town.community().danger(at) || local.community().danger(at)) return false;
            y = at.getY();
            if (!worksite(local, at)) outside = true;
            else if (outside) return false; // Can leave a shift on site, never cut back through it.
        }
        return true;
    }

    private static boolean worksite(SettlementRecord town, BlockPos at) {
        for (var b : town.formalBlueprints()) if (b.containsColumn(at)) return true;
        return TerrainService.pendingAt(town, at) || TerrainService.pendingAt(town, at.below())
                || TerrainService.pendingAt(town, at.above());
    }

    private static Stop choose(ServerLevel level, SettlementRecord town, Pool pool, Walk w,
                               SettlementCitizenEntity e, long now) {
        var origin = e.navigationFeetPosition();
        var random = e.getRandom();
        // Alternate a visit with a short stroll from the actual feet, including outside the town.
        if ((w.previous == null || w.previous.point == null) && random.nextInt(5) != 0) {
            Point best = null;
            double score = Double.MAX_VALUE;
            for (var p : pool.points) {
                double distance = origin.distSqr(p.center);
                if (distance > 22*22 || distance < 16 || !usable(town.building(p.building))) continue;
                int members = pool.members(p, now).size();
                if (members >= 5) continue;
                double value = distance + random.nextInt(140) - (members > 0 ? 185 : 0)
                        - (p.recreation ? 200 : 0) + (p.equals(w.lastPoint) ? 310 : 0);
                if (value < score) {
                    score = value;
                    best = p;
                }
            }
            if (best != null) {
                var group = pool.members(best, now);
                int start = random.nextInt(8);
                for (int i = 0; i < 8; i++) {
                    var at = radial(best.center, start + i, 2);
                    if (group.stream().anyMatch(other -> other.stop.feet.distSqr(at) < 4)) continue;
                    Stop seat = nearby(level, town, e, best, at, w.previous);
                    if (seat != null) return seat;
                }
            }
        }
        int start = random.nextInt(8);
        // Occasionally head back towards company after a long walk. There is no home radius.
        if (random.nextInt(3) == 0) {
            var near = town.corePosition();
            for (var p : pool.points) if (p.center.distSqr(origin) < near.distSqr(origin)) near = p.center;
            if (near.distSqr(origin) > 12*12) start = (int)Math.round(Math.atan2(
                    near.getZ()-origin.getZ(), near.getX()-origin.getX()) * 4 / Math.PI);
        }
        for (int i = 0; i < 8; i++) {
            var at = radial(origin, start + i*3, 5 + random.nextInt(6));
            Stop walk = nearby(level, town, e, null, at, w.previous);
            if (walk != null) return walk;
        }
        return null;
    }

    private static BlockPos radial(BlockPos center, int index, int radius) {
        double angle = index * Math.PI / 4;
        return center.offset((int)Math.round(Math.cos(angle)*radius), 0, (int)Math.round(Math.sin(angle)*radius));
    }

    private static Stop nearby(ServerLevel level, SettlementRecord town, SettlementCitizenEntity e,
                               Point point, BlockPos at, Stop previous) {
        if (at.distSqr(e.navigationFeetPosition()) < 16 || previous != null && at.distSqr(previous.feet) < 16) return null;
        for (int dy : HEIGHTS) {
            Stop stop = new Stop(point, at.offset(0,dy,0));
            if (safe(level, town, e, stop)) return stop;
        }
        return null;
    }

    private static boolean usable(BuildingRecord b) {
        return b != null && b.active() && b.operational() && !b.demolitionQueued();
    }

    private static List<Point> points(SettlementRecord town) {
        List<Point> result = new ArrayList<>();
        for (var b : town.buildings()) {
            if (!usable(b)) continue;
            boolean venue = b.type() == BuildingType.TAVERN || b.type() == BuildingType.RESTAURANT;
            boolean garden = b.type() == BuildingType.LEISURE_GARDEN;
            boolean bench = b.type() == BuildingType.BENCH && (b.templateVersion() == 1
                    || b.templateVersion() == DecorationCatalog.ENTRIES.get("bench").version());
            if (!venue && !garden && !bench && !b.type().isHouse()) continue;
            var min = b.minCorner();
            var max = b.maxCorner();
            int x = (min.getX()+max.getX()) >> 1, z = (min.getZ()+max.getZ()) >> 1, y = b.position().getY();
            if (venue || garden) result.add(new Point(b.id(), new BlockPos(x,y,z), true));
            boolean leisure = !b.type().isHouse();
            int space = bench ? 2 : 4;
            result.add(new Point(b.id(), new BlockPos(x,y,min.getZ()-space), leisure));
            result.add(new Point(b.id(), new BlockPos(x,y,max.getZ()+space), leisure));
            result.add(new Point(b.id(), new BlockPos(min.getX()-space,y,z), leisure));
            result.add(new Point(b.id(), new BlockPos(max.getX()+space,y,z), leisure));
        }
        return result;
    }

    private static boolean safe(ServerLevel level, SettlementRecord town, SettlementCitizenEntity e, Stop stop) {
        var at = stop.feet;
        if (stop.point != null && !usable(town.building(stop.point.building))) return false;
        if (!level.hasChunkAt(at) || town.community().danger(at) || !e.canStandAtPosition(at)) return false;
        town = localTown(level, town, at);
        if (town.community().danger(at)) return false;
        if ((level.isRaining() || WorldSeasonData.get(level).season(level.getDayTime()) == 3)
                && level.canSeeSky(at.above())) return false;
        var roads = RoadSpaceData.get(level);
        if (roads.contains(at) || roads.contains(at.below()) || AutoRoadService.plannedAt(town,at)
                || AutoRoadService.plannedAt(town,at.below())) return false;
        for (var b : town.buildings()) {
            if (!b.active()) continue;
            if (b.containsColumn(at) && (b.demolitionQueued() || !b.operational()
                    || b.type() != BuildingType.STARTER_CAMP && b.type() != BuildingType.LEISURE_GARDEN
                    && b.type() != BuildingType.TAVERN && b.type() != BuildingType.RESTAURANT)) return false;
            for (var station : b.servicePositions()) if (station.distSqr(at) < 9) return false;
            if (BlueprintTemplates.hasTemplate(b))
                for (var door : BlueprintTemplates.entrancesForBuilding(b))
                    if (door.position().distSqr(at) < 9) return false;
        }
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++)
            if (worksite(town, at.offset(dx,0,dz))) return false;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            var side = at.relative(dir);
            if (e.canStandAtPosition(side) && e.canStandAtPosition(side.relative(dir.getClockWise()))) return true;
        }
        return false;
    }

    private static void greet(ServerLevel level, SettlementRecord town, SettlementCitizenEntity e, Walk w, long now) {
        if (w.partner != null) {
            if (level.getEntity(w.partner) instanceof SettlementCitizenEntity other && available(town, e, other, now))
                turn(e, other.getX(), other.getZ());
            return;
        }
        w.nextLook = now + 24;
        if (w.departure - now < 40) return;
        for (var other : level.getEntitiesOfClass(SettlementCitizenEntity.class, e.getBoundingBox().inflate(4,1,4))) {
            if (!available(town, e, other, now)) continue;
            var friend = WALKS.get(other);
            if (friend.partner != null || friend.departure - now < 40) continue;
            w.nextLook = friend.nextLook = now;
            w.partner = other.getUUID();
            friend.partner = e.getUUID();
            turn(e, other.getX(), other.getZ());
            turn(other, e.getX(), e.getZ());
            return;
        }
    }

    private static boolean available(SettlementRecord town, SettlementCitizenEntity e, SettlementCitizenEntity other, long now) {
        var friend = WALKS.get(other);
        if (other == e || friend == null || !other.onGround() || friend.phase != CitizenWorkService.SchedulePhase.REST
                || friend.departure <= now || now - friend.seen > CitizenWorkService.WORK_INTERVAL_TICKS
                || other.activity() != CitizenActivity.IDLE || !other.isAlive() || other.isSleeping() || other.isDefending()
                || !town.id().equals(CitizenProjectionService.settlementId(other))
                || e.distanceToSqr(other) < 1 || e.distanceToSqr(other) > 16 || CitizenInteractionService.held(other)) return false;
        var c = town.citizen(CitizenProjectionService.citizenId(other));
        return c != null && c.workState() == CitizenWorkState.IDLE && !CommunityLifeService.handles(c)
                && CitizenWorkService.schedulePhase(e.level().getDayTime(), c) == CitizenWorkService.SchedulePhase.REST
                && e.hasLineOfSight(other);
    }

    private static void turn(SettlementCitizenEntity e, double x, double z) {
        float yaw = (float)(Math.toDegrees(Math.atan2(z-e.getZ(), x-e.getX())) - 90);
        float facing = Mth.approachDegrees(e.getYRot(), yaw, 60);
        e.setYRot(facing);
        e.setYHeadRot(facing);
    }
}
