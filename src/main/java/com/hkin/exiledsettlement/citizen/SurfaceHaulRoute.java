package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.building.BuildingRecord;
import com.hkin.exiledsettlement.building.WarehouseInventoryService;
import com.hkin.exiledsettlement.terrain.TerrainService;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Collections;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.Set;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.level.pathfinder.PathType;

/** Recover a stalled journey to the store selected by the current job. */
public final class SurfaceHaulRoute {
    private static final Map<CitizenRecord, Journey> JOURNEYS = new WeakHashMap<>();
    private static final Set<CitizenRecord> EMERGENCY_MEAL_STEPS = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Map<ServerLevel, Long> NEXT_SURVEY = new WeakHashMap<>();
    private enum Trigger { CAVE, PICKUP, STALLED_DELIVERY }
    private record StationWait(UUID store, CitizenWorkState task, CitizenProfession role, BlockPos feet, long last, long retry) {}
    private static final Map<CitizenRecord, StationWait> STATION_WAITS = new WeakHashMap<>();
    private SurfaceHaulRoute() {}

    /** Construction has no personal pickup trip. Only a real meal
     * order can ask for a path from a physical food source. */
    private record Pickup(Item item, CitizenProfession profession) {
        boolean available(ServerLevel level, SettlementRecord town, BuildingRecord source) {
            return com.hkin.exiledsettlement.settlement.ResidentFoodStock.has(level,source,item);
        }
    }

    public static void cancelMeal(CitizenRecord citizen, SettlementCitizenEntity actor) {
        var old = JOURNEYS.get(citizen);
        if (old != null && old.pickup != null) {
            JOURNEYS.remove(citizen);
            if (!actor.hasActiveConstructionMovement()) actor.stopSettlementNavigation();
        }
    }

    public static void mealEaten(CitizenRecord citizen) {
        EMERGENCY_MEAL_STEPS.remove(citizen);
    }

    private static boolean emergencyMeal(CitizenRecord citizen) {
        return citizen.canWork() && citizen.nutrition() <= 20 && !EMERGENCY_MEAL_STEPS.contains(citizen)
                && (PitEscapeService.ordinary(citizen.pitReserve()) || citizen.hasInventoryItem(PitEscapeService::ordinary));
    }

    public static boolean walkForMeal(ServerLevel level, SettlementRecord town, CitizenRecord citizen,
            SettlementCitizenEntity actor, BuildingRecord source, Item item, BlockPos station) {
        var old = JOURNEYS.get(citizen);
        double height = source.position().getY() - actor.getY();
        boolean mealReturn=town.autonomous() && citizen.nutrition()<=50;
        if (!mealReturn && (old == null || old.pickup == null) && height < 1) return false;
        int minimumRise = height < 5 && emergencyMeal(citizen) ? 2 : 5;
        var feet = actor.navigationFeetPosition();
        long now = level.getGameTime();
        if (old != null && old.pickup != null) {
            boolean same = old.storage.equals(source.id()) && old.pickup.item() == item
                    && old.pickup.profession() == citizen.profession();
            if (same && (old.pending || !old.route.isEmpty()) && now - old.pickupChecked <= 40) {
                if (!source.operational() || town.community().danger(source.position())
                        || !old.pickup.available(level,town,source)) {
                    JOURNEYS.remove(citizen);
                    if (!actor.hasActiveConstructionMovement()) actor.stopSettlementNavigation();
                    return false;
                }
                old.pickupChecked = now;
                return follow(level,town,citizen,actor,old);
            }
            if (same && now < old.retryAfter) return false;
            JOURNEYS.remove(citizen);
            if (!same && !actor.hasActiveConstructionMovement()) actor.stopSettlementNavigation();
        }
        if (!mealReturn && source.position().getY() - feet.getY() < minimumRise || !actor.onGround()
                || !stalledAtStation(citizen,source,feet,now,station == null ? 40 : 120)
                || (station != null && actor.navigationRetryStage() == 0)
                || !source.active() || !source.operational() || town.community().danger(source.position())) return false;
        var pickup = new Pickup(item,citizen.profession());
        if (!pickup.available(level,town,source)) return false;
        if (!request(level,town,citizen,actor,station,Trigger.PICKUP,source,pickup)) return false;
        return follow(level,town,citizen,actor,JOURNEYS.get(citizen));
    }

    static boolean checkingPickup(ServerLevel level, CitizenRecord citizen) {
        var journey = JOURNEYS.get(citizen);
        if (journey == null || journey.pickup == null || journey.pickupChecked != level.getGameTime()
                || journey.pickup.profession() != citizen.profession()) return false;
        return true;
    }

    static boolean mayMakeHaulStep(ServerLevel level, CitizenRecord citizen) {
        if (citizen.profession() == CitizenProfession.WORKER)
            return citizen.workState() == CitizenWorkState.TO_WAREHOUSE || checkingPickup(level,citizen);
        if (!checkingPickup(level,citizen)) return false;
        return emergencyMeal(citizen);
    }

    static boolean deliveryWithoutStation(ServerLevel level, SettlementRecord settlement, CitizenRecord citizen,
            SettlementCitizenEntity actor, BuildingRecord store) {
        return stalledDelivery(level,settlement,citizen,actor,store,null);
    }

    /** The same delivery may lose its reserved station across a reload. Wait for
     * actual lack of progress in this job, then look for a usable destination.
     * A short net rise does not rule out a steep bank in the middle of a trip. */
    static boolean stalledDelivery(ServerLevel level, SettlementRecord settlement, CitizenRecord citizen,
            SettlementCitizenEntity actor, BuildingRecord store, BlockPos station) {
        if (citizen.workState()!=CitizenWorkState.TO_WAREHOUSE || !store.id().equals(citizen.targetBuildingId())
                || citizen.carriedItem().isEmpty() || !actor.onGround()) return false;
        var feet=actor.navigationFeetPosition();
        int delay=station==null && !level.canSeeSky(feet) ? 40 : 120;
        if (!stalledAtStation(citizen,store,feet,level.getGameTime(),delay)
                || station!=null && actor.navigationRetryStage()==0 && !actor.getNavigation().isDone()) return false;
        return request(level,settlement,citizen,actor,station,Trigger.STALLED_DELIVERY,store,null)
                && follow(level,settlement,citizen,actor,JOURNEYS.get(citizen));
    }

    private static boolean stalledAtStation(CitizenRecord citizen, BuildingRecord store, BlockPos feet,
            long now, int delay) {
        var wait = STATION_WAITS.get(citizen);
        if (wait == null || !wait.store().equals(store.id()) || wait.task()!=citizen.workState()
                || wait.role()!=citizen.profession() || now < wait.last() || now-wait.last()>100
                || feet.distSqr(wait.feet()) > 4) {
            STATION_WAITS.put(citizen,new StationWait(store.id(),citizen.workState(),citizen.profession(),feet.immutable(),now,now+delay));
            return false;
        }
        boolean examine = now >= wait.retry();
        STATION_WAITS.put(citizen,new StationWait(store.id(),citizen.workState(),citizen.profession(),wait.feet(),now,examine ? now+200 : wait.retry()));
        return examine;
    }

    /** Delivery is a round trip for every profession. A paid return may
     * only follow the active delivery, never a previous job or a pickup.
     * The caller rechecks the receiving inventory while the route runs. */
    private static final class DeliveryReturn extends GroundReturnRoute {
        private final UUID store;
        private final CitizenProfession role;

        DeliveryReturn(SettlementCitizenEntity actor, CitizenRecord citizen, Journey journey,
                       List<BlockPos> stations, long now) {
            super(actor.navigationFeetPosition(), journey.goal, stations, now);
            store = journey.storage;
            role = citizen.profession();
        }

        @Override
        boolean authorized(ServerLevel level, SettlementRecord town, CitizenRecord citizen, SettlementCitizenEntity actor) {
            var warehouse = town.building(store);
            return town.autonomous() && citizen.workState() == CitizenWorkState.TO_WAREHOUSE
                    && store.equals(citizen.targetBuildingId()) && citizen.profession() == role
                    && !citizen.carriedItem().isEmpty() && warehouse != null && warehouse.operational()
                    && !town.community().danger(warehouse.position())
                    && citizen.pitEscape.exit == null && citizen.workerAccess.block == null
                    && citizen.workerAccess.fillSite == null && !actor.isPassenger()
                    && !actor.isConstructionAccessRetreating() && !CitizenInteractionService.held(actor);
        }
    }

    private static final class Journey {
        final UUID storage;
        final BlockPos goal;
        final Pickup pickup;
        long pickupChecked;
        List<BlockPos> route = List.of();
        int index, surfaceRetries;
        long lastAdvance, retryAfter, nextCargoCheck;
        boolean pending = true, outside;
        Survey survey, bankSurvey;
        GroundReturnRoute returnRoute;
        Map<BlockPos,BlockPos> banks = Map.of();
        BlockPos bank, landing;
        List<BlockPos> afterRise = List.of();
        Journey(UUID storage, BlockPos goal, long now, Pickup pickup) {
            this.storage = storage;
            this.goal = goal.immutable();
            this.pickup = pickup;
            this.pickupChecked = now;
            lastAdvance = now;
        }
    }

    private static boolean retryChangedSurface(ServerLevel level, SettlementRecord settlement,
            SettlementCitizenEntity actor, Journey journey, long now) {
        var feet = actor.navigationFeetPosition();
        if (!journey.outside || journey.surfaceRetries >= 3 || !actor.onGround()
                || !level.hasChunkAt(feet) || !settlement.contains(feet) || settlement.community().danger(feet)) return false;
        // A colleague may have just placed a paid step under this route. The hauler can
        // already be above the cave mouth; resume from today's standing block.
        journey.surfaceRetries++;
        journey.pending = true;
        journey.index = 0;
        journey.route = List.of();
        journey.survey = null;
        journey.bankSurvey = null;
        journey.banks = Map.of();
        journey.bank = journey.landing = null;
        journey.afterRise = List.of();
        journey.retryAfter = now + 40;
        journey.lastAdvance = now;
        actor.stopSettlementNavigation();
        return true;
    }

    static boolean request(ServerLevel level, SettlementRecord settlement, CitizenRecord citizen,
            SettlementCitizenEntity actor, BlockPos goal) {
        if (citizen.workState() != CitizenWorkState.TO_WAREHOUSE || citizen.targetBuildingId() == null) return false;
        return request(level,settlement,citizen,actor,goal,Trigger.CAVE,settlement.building(citizen.targetBuildingId()),null);
    }

    private static boolean request(ServerLevel level, SettlementRecord settlement, CitizenRecord citizen,
            SettlementCitizenEntity actor, BlockPos suggested, Trigger trigger, BuildingRecord storage, Pickup pickup) {
        if (storage == null || actor.isSleeping() || actor.isDefending() || CitizenInteractionService.held(actor)
                || actor.isInWater() || actor.hasActiveConstructionMovement() || !actor.onGround()
                || citizen.pitEscape.exit != null || citizen.workerAccess.block != null || citizen.workerAccess.advance != null)
            return false;
        long now = level.getGameTime();
        var existing = JOURNEYS.get(citizen);
        if (existing != null && existing.storage.equals(storage.id()) && Objects.equals(existing.pickup,pickup)) {
            if (existing.retryAfter > now) return false;
            if ((existing.pending || !existing.route.isEmpty()) && now - existing.lastAdvance <= 160) return true;
        }
        var origin = actor.navigationFeetPosition();
        if (!level.dimensionType().hasSkyLight() || !settlement.contains(origin) || !level.hasChunkAt(origin))
            return false;
        if (!storage.operational() || !storage.type().isStorage() && !(pickup != null && storage.type().isHouse()))
            return false;
        // The failed approach may point at a door or an arbitrary intermediate
        // waypoint. Route to the same actual loading positions that a supply
        // survey can prove. A camp barrel can be served from the open yard.
        var goals = new SupplyPassage(level,settlement,0).stations(storage,actor);
        if (goals.isEmpty()) return false;
        var goal = suggested != null && goals.contains(suggested) ? suggested
                : goals.stream().min(Comparator.comparingDouble(origin::distSqr)).orElseThrow();
        // Underground recovery first needs a real exit. On the surface,
        // the stationary delivery itself is the evidence for a new route.
        // No rescue permission is inherited by a later pickup or another task.
        boolean surfaceDelivery = trigger==Trigger.STALLED_DELIVERY && settlement.autonomous()
                && Survey.surfaceTravel(level,storage,origin);
        boolean shallowMeal = pickup!=null && storage.position().getY()-origin.getY()<5
                && emergencyMeal(citizen);
        boolean mealReturn=pickup!=null && settlement.autonomous() && citizen.nutrition()<=50;
        if (!surfaceDelivery && !mealReturn) {
            int minimumRise=shallowMeal ? 2 : 5;
            if (goal.getY()-origin.getY()<minimumRise || storage.position().getY()-origin.getY()<minimumRise)
                return false;
            if (trigger==Trigger.CAVE && (level.canSeeSky(origin)
                    || level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,origin.getX(),origin.getZ())-origin.getY()<6))
                return false;
        }
        var journey = new Journey(storage.id(), goal, now,pickup);
        journey.outside = surfaceDelivery || shallowMeal || level.canSeeSky(origin);
        // Surface trips and high-bank rescues have a real destination.
        // Search all the way to a legal station, including sheltered
        // landings. Sky exposure is not a condition for reaching a store.
        if((surfaceDelivery || mealReturn) && goal.getY()<=origin.getY()+1){
            journey.returnRoute=mealReturn
                    ? new MealReturnRoute(origin,goal,goals,now)
                    : new DeliveryReturn(actor,citizen,journey,goals,now);
            actor.stopSettlementNavigation();
        }
        JOURNEYS.put(citizen, journey);
        return true;
    }

    /** Each slice takes a fresh view of already-loaded chunk data and uses the resident's own walking rules. */
    private static final class Survey {
        final BlockPos origin;
        final Queue<BlockPos> queue;
        final BuildingRecord storage;
        final Map<BlockPos, Integer> depth = new HashMap<>();
        final Map<BlockPos, BlockPos> parents = new HashMap<>();
        boolean done, banksChecked;
        BlockPos lowExit;
        List<BlockPos> rim;
        int rimIndex;
        final Map<BlockPos,BlockPos> candidates = new LinkedHashMap<>();
        Survey(BlockPos origin, BlockPos goal, BuildingRecord storage) {
            this.origin = origin.immutable();
            this.storage = storage;
            queue = storage == null ? new ArrayDeque<>() : new PriorityQueue<>(Comparator.comparingDouble(
                    (BlockPos at) -> depth.get(at) + 1.3 * Math.sqrt(at.distSqr(goal))).thenComparing(BlockPos::compareTo));
            seed(this.origin);
        }

        void seed(BlockPos root) {
            depth.put(root, 0);
            parents.put(root, root);
            queue.add(root);
        }

        void seedBanks(Map<BlockPos,BlockPos> banks) {
            queue.clear();
            parents.clear();
            depth.clear();
            for (var landing : banks.keySet()) seed(landing);
        }

        List<BlockPos> route(BlockPos destination) {
            var route = new LinkedList<BlockPos>();
            var p = destination;
            while (!parents.get(p).equals(p)) {
                route.addFirst(p);
                p = parents.get(p);
            }
            route.addFirst(p);
            return List.copyOf(route);
        }

        void checkBanks(ServerLevel level, SettlementRecord settlement, CitizenRecord citizen, SettlementCitizenEntity actor) {
            if (storage == null || !queue.isEmpty() || parents.size() > 128 || !mayMakeHaulStep(level,citizen)) {
                banksChecked = true;
                return;
            }
            if (rim == null) rim = parents.keySet().stream().sorted(Comparator.comparingInt((BlockPos p) -> depth.get(p))
                    .thenComparing(BlockPos::compareTo)).toList();
            long started = System.nanoTime();
            while (rimIndex < rim.size()) {
                var bank = rim.get(rimIndex++);
                for (var side : Direction.Plane.HORIZONTAL) {
                    var landing = bank.relative(side).above(2);
                    if (parents.containsKey(landing) || candidates.containsKey(landing) || !level.hasChunkAt(landing)
                            || !surfaceTravel(level,storage,landing) || !actor.canStandAtPosition(landing)) continue;
                    boolean privateStep = PitEscapeService.allowedHaulRise(level,settlement,citizen,actor,bank,landing);
                    if (privateStep || actor.canTraverseRecordedConstructionEdge(bank.above(),landing)
                            && level.getBlockState(bank.above()).isAir() && level.getBlockState(bank.above(2)).isAir()
                            && ResidentExitFoundation.eligible(level,settlement,bank) != null) candidates.put(landing,bank);
                }
                if (System.nanoTime()-started >= 1_000_000L) break;
            }
            banksChecked = rimIndex == rim.size();
        }

        List<BlockPos> advance(ServerLevel level, SettlementRecord settlement, SettlementCitizenEntity actor, BlockPos goal) {
            var navigation = new CitizenGroundNavigation(actor, level);
            navigation.restrictToLoadedRegion();
            navigation.destination(settlement, origin, goal);
            var walker = (WalkNodeEvaluator) navigation.getNodeEvaluator();
            var live = actor.getNavigation().getNodeEvaluator();
            walker.setCanOpenDoors(live.canOpenDoors());
            walker.setCanPassDoors(live.canPassDoors());
            walker.setCanFloat(live.canFloat());
            walker.setCanWalkOverFences(live.canWalkOverFences());
            var low = storage == null ? origin : BlockPos.min(origin,goal);
            var high = storage == null ? origin : BlockPos.max(origin,goal);
            var region = new PathNavigationRegion(level, low.offset(-44,-8,-44), high.offset(44,48,44));
            var context = new PathfindingContext(region, actor);
            walker.prepare(region, actor);
            try {
                var neighbours = new Node[32];
                long started = System.nanoTime();
                int processed = 0;
                int limit = storage == null ? 768 : 3072;
                while (!queue.isEmpty() && parents.size() < limit && processed++ < 32) {
                    var at = queue.remove();
                    if (!level.hasChunksAt(at.offset(-2,-2,-2), at.offset(2,2,2))) continue;
                    var node = new Node(at.getX(), at.getY(), at.getZ());
                    node.type = walker.getPathTypeOfMob(context, node.x, node.y, node.z, actor);
                    if (!safe(node.type)) continue;
                    node.costMalus = actor.getPathfindingMalus(node.type);
                    if (storage != null ? at.equals(goal) : surface(level, settlement, actor, origin, at)
                            && surface(level, settlement, actor, origin, parents.get(at))) {
                        done = true;
                        return route(at);
                    }
                    // Some caves open at their own elevation. First look for the higher bank;
                    // when it does not exist, walk to daylight and survey the actual outside connection.
                    if(storage==null && at.getY()>=origin.getY() && level.canSeeSky(at)
                            && level.canSeeSky(parents.get(at)) && TerrainService.natural(level.getBlockState(at.below()))
                            && actor.canStandAtPosition(at)
                            && (lowExit==null || at.getY()>lowExit.getY()
                                || at.getY()==lowExit.getY() && at.distSqr(goal)<lowExit.distSqr(goal))) lowExit=at;
                    int count = walker.getNeighbors(neighbours, node);
                    for (int i = 0; i < count; i++) {
                        var next = neighbours[i];
                        var p = next.asBlockPos();
                        if (!safe(next.type) || parents.containsKey(p) || !level.hasChunkAt(p)
                                || p.getX() < low.getX() - 40 || p.getX() > high.getX() + 40
                                || p.getZ() < low.getZ() - 40 || p.getZ() > high.getZ() + 40
                                || p.getY() < low.getY() - 5 || p.getY() > high.getY() + 45
                                || storage != null && !surfaceTravel(level, storage, p)
                                || !settlement.contains(p) || settlement.community().danger(p) || !navigation.permitsWaypoint(p))
                            continue;
                        parents.put(p, at);
                        depth.put(p, depth.get(at) + 1);
                        queue.add(p);
                    }
                    if (System.nanoTime() - started >= 1_000_000L) break;
                }
                done = queue.isEmpty() || parents.size() >= limit;
                if(done && storage==null && lowExit!=null)return route(lowExit);
                return List.of();
            } finally {
                walker.done();
            }
        }
        private static boolean surfaceTravel(ServerLevel level, BuildingRecord storage, BlockPos at) {
            if (at.getX() >= storage.minCorner().getX()-2 && at.getX() <= storage.maxCorner().getX()+2
                    && at.getZ() >= storage.minCorner().getZ()-2 && at.getZ() <= storage.maxCorner().getZ()+2
                    && at.getY() >= storage.minCorner().getY()) return true;
            return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, at.getX(), at.getZ()) - at.getY() <= 3;
        }
        private static boolean safe(PathType type) {
            return type == PathType.WALKABLE || type == PathType.OPEN || type == PathType.WALKABLE_DOOR || type == PathType.DOOR_OPEN;
        }
    }

    private static boolean surface(ServerLevel level, SettlementRecord settlement, SettlementCitizenEntity actor,
            BlockPos start, BlockPos at) {
        return at.getY() >= start.getY() + 5 && at.getY() <= start.getY() + 48 && level.hasChunkAt(at)
                && level.canSeeSky(at) && settlement.contains(at) && !settlement.community().danger(at)
                && TerrainService.natural(level.getBlockState(at.below())) && level.getFluidState(at).isEmpty()
                && actor.canStandAtPosition(at);
    }

    static boolean follow(ServerLevel level, SettlementRecord settlement, CitizenRecord citizen, SettlementCitizenEntity actor) {
        var journey = JOURNEYS.get(citizen);
        // A pickup only advances from the job which has just rechecked its own source.
        if (journey == null || journey.pickup != null) return false;
        return follow(level,settlement,citizen,actor,journey);
    }

    private static boolean follow(ServerLevel level, SettlementRecord settlement, CitizenRecord citizen,
            SettlementCitizenEntity actor, Journey journey) {
        if (!journey.pending && journey.route.isEmpty()) return false;
        long now = level.getGameTime();
        if (journey.pickup == null && (citizen.workState() != CitizenWorkState.TO_WAREHOUSE || !Objects.equals(journey.storage, citizen.targetBuildingId()))
                || actor.isSleeping() || actor.isDefending() || CitizenInteractionService.held(actor)) {
            journey.pending = false;
            journey.survey = null;
            journey.route = List.of();
            journey.retryAfter = now + 200;
            return false;
        }
        var warehouse = settlement.building(journey.storage);
        if (warehouse == null || !warehouse.active() || !warehouse.operational()
                || !warehouse.type().isStorage() && !(journey.pickup != null && warehouse.type().isHouse())
                || WarehouseInventoryService.canInteract(level, warehouse, actor)) {
            JOURNEYS.remove(citizen);
            return false;
        }
        if (journey.pickup == null && now >= journey.nextCargoCheck) {
            if (!WarehouseInventoryService.canAccept(level,warehouse,citizen.carriedItem())) {
                JOURNEYS.remove(citizen);
                return false;
            }
            journey.nextCargoCheck=now+40;
        }
        if (journey.returnRoute != null) {
            journey.lastAdvance = now;
            if (journey.returnRoute.advance(level, settlement, citizen, actor)) return true;
            journey.returnRoute = null;
            journey.pending = false;
            journey.retryAfter = now + 600;
            return false;
        }
        if (now - journey.lastAdvance > 160) {
            if (!journey.pending && retryChangedSurface(level,settlement,actor,journey,now)) return true;
            journey.pending = false;
            journey.survey = null;
            journey.route = List.of();
            journey.retryAfter = now + 200;
            return false;
        }
        if (journey.pending) {
            if (now < journey.retryAfter) return true;
            if (journey.survey == null) {
                if (now < NEXT_SURVEY.getOrDefault(level, 0L)) return true;
                NEXT_SURVEY.put(level, now + 30);
                journey.survey = new Survey(actor.navigationFeetPosition(), journey.goal, journey.outside ? warehouse : null);
                actor.stopSettlementNavigation();
            }
            if (!NavigationSearchBudget.acquire(actor)) return true;
            if (!journey.survey.done) {
                journey.route = NavigationSearchBudget.search(level, () -> journey.survey.advance(level, settlement, actor, journey.goal));
                journey.lastAdvance = now;
                if (!journey.survey.done) return true;
                if (journey.route.isEmpty() && journey.outside && journey.bankSurvey==null) return true;
            }
            if (journey.route.isEmpty() && journey.outside && journey.bankSurvey == null) {
                NavigationSearchBudget.search(level, () -> {
                    journey.survey.checkBanks(level,settlement,citizen,actor);
                    return null;
                });
                journey.lastAdvance=now;
                if (!journey.survey.banksChecked) return true;
                journey.banks = journey.survey.candidates;
                if (!journey.banks.isEmpty()) {
                    journey.bankSurvey = journey.survey;
                    journey.survey = new Survey(actor.navigationFeetPosition(),journey.goal,warehouse);
                    journey.survey.seedBanks(journey.banks);
                    return true;
                }
            }
            journey.survey = null;
            journey.pending = false;
            if (journey.route.isEmpty()) {
                boolean meal = journey.pickup != null
                        && MealReturnRoute.eligible(actor, citizen, warehouse.position());
                boolean delivery = journey.pickup == null && settlement.autonomous() && actor.onGround()
                        && (PitEscapeService.ordinary(citizen.pitReserve()) || citizen.hasInventoryItem(PitEscapeService::ordinary));
                if (meal || delivery) {
                    var goals = new SupplyPassage(level,settlement,0).stations(warehouse,actor);
                    journey.returnRoute = meal
                            ? new MealReturnRoute(actor.navigationFeetPosition(), journey.goal, goals, now)
                            : new DeliveryReturn(actor, citizen, journey, goals, now);
                    journey.pending = true;
                    return true;
                }
                journey.bankSurvey = null;
                journey.banks = Map.of();
                journey.retryAfter = now + 600;
                return false;
            }
            if (journey.bankSurvey != null) {
                journey.afterRise = journey.route;
                journey.landing = journey.afterRise.getFirst();
                journey.bank = journey.banks.get(journey.landing);
                journey.route = journey.bankSurvey.route(journey.bank);
                journey.banks = Map.of();
                journey.bankSurvey = null;
            }
        }
        if (actor.hasActiveConstructionMovement()) return true;
        for (int i = journey.index; i < Math.min(journey.index + 6, journey.route.size()); i++) {
            var p = journey.route.get(i);
            if (Math.abs(actor.getY() - p.getY()) < .8 && actor.distanceToSqr(p.getX() + .5, actor.getY(), p.getZ() + .5) < 1.05) {
                journey.index = i + 1;
                journey.lastAdvance = now;
                break;
            }
        }
        if (journey.index == journey.route.size()) {
            if (journey.bank != null) {
                if (!actor.navigationFeetPosition().equals(journey.bank)) {
                    actor.navigateTo(journey.bank,.68);
                    return true;
                }
                if (!actor.onGround() || actor.hasActiveConstructionMovement()) return true;
                if (!actor.isCenteredOnConstructionBlock(journey.bank)) {
                    actor.beginConstructionCentering(journey.bank,.65);
                    return true;
                }
                if (now-journey.lastAdvance<10) return true;
                boolean useful = journey.pickup != null ? journey.pickup.available(level,settlement,warehouse)
                        : WarehouseInventoryService.canAccept(level,warehouse,citizen.carriedItem());
                var original = useful ? ResidentExitFoundation.eligible(level,settlement,journey.bank) : null;
                if (original != null) {
                    ResidentExitFoundation.signal(level,settlement,citizen,original,journey.bank);
                    boolean ownShift = citizen.profession()==CitizenProfession.WORKER
                            && CitizenWorkService.schedulePhase(level.getDayTime(),citizen)==CitizenWorkService.SchedulePhase.WORK
                            && (com.hkin.exiledsettlement.debug.ForceWorkDebugService.enabled(level,settlement)
                                || !settlement.community().emergencySupply())
                            && !com.hkin.exiledsettlement.settlement.CommunityLifeService.handles(citizen);
                    if (ownShift && CitizenWorkService.blueprintWorkAllowed(settlement,citizen,original,journey.bank)
                            && ResidentExitFoundation.availableTo(settlement,citizen,original,journey.bank)
                            && WorkerAccessService.requestFoundationRaise(level,settlement,citizen,actor,original,journey.bank.getY())) {
                        JOURNEYS.remove(citizen);
                        return true;
                    }
                    journey.bank = null;
                    journey.afterRise = List.of();
                    journey.route = List.of();
                    journey.retryAfter = now+120;
                    return false;
                }
                if (!useful
                        || !PitEscapeService.placeHaulRise(level,settlement,citizen,actor,journey.bank,journey.landing)) {
                    if (retryChangedSurface(level,settlement,actor,journey,now)) return true;
                    journey.route=List.of();
                    journey.afterRise=List.of();
                    journey.bank=null;
                    journey.retryAfter=now+600;
                    return false;
                }
                if (citizen.profession()!=CitizenProfession.WORKER) EMERGENCY_MEAL_STEPS.add(citizen);
                journey.bank=null;
                journey.route=journey.afterRise;
                journey.afterRise=List.of();
                journey.index=0;
                journey.lastAdvance=now;
                actor.beginAdjacentConstructionMovement(journey.landing,.65);
                return true;
            }
            if (journey.outside) {
                JOURNEYS.remove(citizen);
                return false;
            }
            journey.outside = true;
            journey.pending = true;
            journey.index = 0;
            journey.route = List.of();
            return true;
        }
        var next = journey.route.get(Math.min(journey.index + 2, journey.route.size() - 1));
        if (!level.hasChunkAt(next) || settlement.community().danger(next) || !actor.canStandAtPosition(next)) {
            if (retryChangedSurface(level,settlement,actor,journey,now)) return true;
            journey.route = List.of();
            journey.retryAfter = now + 40;
            return false;
        }
        actor.navigateTo(next, .68);
        return true;
    }
}
