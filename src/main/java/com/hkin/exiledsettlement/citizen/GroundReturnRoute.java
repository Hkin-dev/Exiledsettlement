package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.WeakHashMap;

/** Time-sliced route over dry ground. A missing tread requires a complete route, authority and real material. */
abstract class GroundReturnRoute {
    private static final int MAX_ACTIVE_SEARCHES = 2;
    private static final int MAX_SEARCH_STATES = 4400;
    private static final int MAX_EDGES_PER_SLICE = 96;
    private static final int MAX_VALIDATIONS_PER_SLICE = 12;
    private static final long SLICE_NANOS = 800_000L;
    private static final int SEARCH_LEASE_TICKS = 120;
    private static final int SEARCH_LIMIT_TICKS = 6800;
    private static final int MOVEMENT_TIMEOUT_TICKS = 160;
    private static final int PLACEMENT_WORK_TICKS = 15;
    private static final int MAX_PAID_RISES = 2;
    private static final int PAID_RISE_PENALTY = 18;
    private static final int HORIZONTAL_MARGIN = 32;
    private static final int BELOW_ENDPOINT = 4;
    private static final int ABOVE_ENDPOINT = 8;
    private static final double MOVE_SPEED = .68;
    private static final Direction[] SIDES = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    private static final int[] HEIGHTS = {0, -1, 1, -2, -3, 2};
    private static final Map<ServerLevel, Map<GroundReturnRoute, Long>> SEARCHING = new WeakHashMap<>();

    private record Cell(BlockPos position, int paid) {}
    private record Entry(Cell cell, int steps, double estimate) {}

    private final BlockPos origin;
    private final BlockPos goal;
    private final Set<BlockPos> stations;
    private final long began;
    private final Map<Cell, Integer> distances = new HashMap<>();
    private final Map<Cell, Cell> previous = new HashMap<>();
    private final PriorityQueue<Entry> queue = new PriorityQueue<>(Comparator.comparingDouble(Entry::estimate)
            .thenComparingInt(Entry::steps).thenComparing(entry -> entry.cell().position()));
    private Entry expanding;
    private int edgeIndex;
    private boolean retired;
    private List<Cell> route;
    private int index;
    private int validationIndex = -1;
    private long lastProgress;
    private BlockPos paidBank;
    private int affordableRises = -1;

    GroundReturnRoute(BlockPos origin, BlockPos goal, List<BlockPos> stations, long now) {
        this.origin = origin.immutable();
        this.goal = goal.immutable();
        this.stations = Set.copyOf(stations);
        began = now;
        lastProgress = now;
        var start = new Cell(this.origin, 0);
        previous.put(start, start);
        distances.put(start, 0);
        queue.add(new Entry(start, 0, 0));
    }

    abstract boolean authorized(ServerLevel level, SettlementRecord town, CitizenRecord citizen, SettlementCitizenEntity actor);

    /** Permission to walk never grants permission to build. */
    boolean canPayForRise(ServerLevel level, SettlementRecord town, CitizenRecord citizen, SettlementCitizenEntity actor) {
        return authorized(level,town,citizen,actor);
    }

    boolean advance(ServerLevel level, SettlementRecord town, CitizenRecord citizen, SettlementCitizenEntity actor) {
        long now = level.getGameTime();
        if (retired || stations.isEmpty() || !authorized(level,town,citizen,actor)
                || !citizen.canWork() || actor.isSleeping() || actor.isDefending() || actor.isInWater()
                || !town.contains(actor.navigationFeetPosition())) return false;
        if (route != null) return follow(level, town, citizen, actor, now);
        if (now - began > SEARCH_LIMIT_TICKS) return false;
        if (!actor.navigationFeetPosition().equals(origin)) return false;
        if (affordableRises < 0) affordableRises = canPayForRise(level,town,citizen,actor)
                ? Math.min(MAX_PAID_RISES, stock(citizen)) : 0;

        var slots = SEARCHING.computeIfAbsent(level, unused -> new WeakHashMap<>());
        slots.entrySet().removeIf(entry -> {
            if (now - entry.getValue() <= SEARCH_LEASE_TICKS) return false;
            entry.getKey().retired = true;
            entry.getKey().clearSearch();
            return true;
        });
        if (!slots.containsKey(this) && slots.size() >= MAX_ACTIVE_SEARCHES) return true;
        slots.put(this, now);
        if (!NavigationSearchBudget.acquire(actor)) return true;
        boolean active = NavigationSearchBudget.search(level, () -> search(level, town, citizen, actor));
        if (!active || route != null) slots.remove(this);
        return active;
    }

    private boolean search(ServerLevel level, SettlementRecord town, CitizenRecord citizen, SettlementCitizenEntity actor) {
        long started = System.nanoTime();
        var navigation = new CitizenGroundNavigation(actor, level);
        navigation.restrictToLoadedRegion();
        navigation.destination(town, origin, goal);
        for (int visited = 0; visited < MAX_EDGES_PER_SLICE; visited++) {
            if (expanding == null) {
                if (queue.isEmpty() || distances.size() >= MAX_SEARCH_STATES) return false;
                var next = queue.remove();
                if (distances.get(next.cell()) != next.steps()) continue;
                if (stations.contains(next.cell().position())) return selectRoute(next.cell(), level.getGameTime());
                expanding = next;
                edgeIndex = 0;
            }
            Direction side = SIDES[edgeIndex / HEIGHTS.length];
            int rise = HEIGHTS[edgeIndex % HEIGHTS.length];
            consider(level, town, citizen, actor, navigation, side, rise);
            if (++edgeIndex == SIDES.length * HEIGHTS.length) expanding = null;
            if (System.nanoTime() - started >= SLICE_NANOS) break;
        }
        return true;
    }

    private void consider(ServerLevel level, SettlementRecord town, CitizenRecord citizen, SettlementCitizenEntity actor,
                          CitizenGroundNavigation navigation, Direction side, int rise) {
        var from = expanding.cell();
        boolean paid = rise == 2;
        if (paid && from.paid() >= affordableRises || distances.size() >= MAX_SEARCH_STATES) return;
        var position = from.position().relative(side).above(rise);
        var next = new Cell(position, from.paid() + (paid ? 1 : 0));
        int steps = expanding.steps() + 1 + Math.max(0, -rise-1);
        if (!inBounds(position) || distances.getOrDefault(next, Integer.MAX_VALUE) <= steps) return;
        // A cheaper route to the same footing with more supplies left can
        // follow every remaining edge. Don't spend the search budget twice.
        for (int used = 0; used < next.paid(); used++) {
            int limit = steps + PAID_RISE_PENALTY * (next.paid() - used);
            if (distances.getOrDefault(new Cell(position, used), Integer.MAX_VALUE) <= limit) return;
        }
        if (!standing(level, town, actor, position) || !navigation.permitsWaypoint(position)) return;
        if (!transition(level, town, citizen, actor, from, next)) return;
        previous.put(next, from);
        distances.put(next, steps);
        double cost = steps + PAID_RISE_PENALTY * next.paid() + Math.sqrt(position.distSqr(goal));
        queue.add(new Entry(next, steps, cost));
    }

    private boolean inBounds(BlockPos p) {
        return p.getY() >= Math.min(origin.getY(),goal.getY()) - BELOW_ENDPOINT
                && p.getY() <= Math.max(origin.getY(),goal.getY()) + ABOVE_ENDPOINT
                && p.getX() >= Math.min(origin.getX(), goal.getX()) - HORIZONTAL_MARGIN
                && p.getX() <= Math.max(origin.getX(), goal.getX()) + HORIZONTAL_MARGIN
                && p.getZ() >= Math.min(origin.getZ(), goal.getZ()) - HORIZONTAL_MARGIN
                && p.getZ() <= Math.max(origin.getZ(), goal.getZ()) + HORIZONTAL_MARGIN;
    }

    private boolean selectRoute(Cell end, long now) {
        var ordered = new LinkedList<Cell>();
        for (var node = end; ; node = previous.get(node)) {
            ordered.addFirst(node);
            if (previous.get(node).equals(node)) break;
        }
        clearSearch();
        if (ordered.size() < 2) return false;
        route = List.copyOf(ordered);
        index = 1;
        lastProgress = now;
        return true;
    }

    private void clearSearch() {
        queue.clear();
        distances.clear();
        previous.clear();
        expanding = null;
    }

    private boolean follow(ServerLevel level, SettlementRecord town, CitizenRecord citizen, SettlementCitizenEntity actor, long now) {
        if (actor.hasActiveConstructionMovement()) return true;
        if (index == route.size() || now - lastProgress > MOVEMENT_TIMEOUT_TICKS) return false;
        var feet = actor.navigationFeetPosition();
        var before = route.get(index - 1);
        var next = route.get(index);
        if (feet.equals(next.position()) && actor.onGround()) {
            index++;
            validationIndex = -1;
            paidBank = null;
            lastProgress = now;
            return true;
        }
        if (!actor.onGround()) return true;
        if (!standing(level, town, actor, next.position())) return false;
        if (before.position().equals(paidBank) && feet.equals(paidBank.above())) {
            if (!town.terrain().escapeSupport(paidBank, level.getBlockState(paidBank))) return false;
            return walk(actor, feet, next.position());
        }
        if (!feet.equals(before.position())) return false;
        if (feet.getY()-next.position().getY()>1) {
            if(actor.beginReturnDescent(town,next.position(),MOVE_SPEED))return true;
            return !actor.isCenteredOnConstructionBlock(feet) && actor.canStandAtPosition(feet)
                    && DryEgress.descent(level,town,actor,feet,next.position())
                    && actor.beginConstructionCentering(feet,MOVE_SPEED);
        }
        if (next.paid() == before.paid()) return walk(actor, feet, next.position());
        return pay(level, town, citizen, actor, before, next, now);
    }

    private static boolean walk(SettlementCitizenEntity actor, BlockPos from, BlockPos to) {
        return actor.canTraverseRecordedConstructionEdge(from, to) && actor.beginAdjacentConstructionMovement(to, MOVE_SPEED);
    }

    private static int stock(CitizenRecord citizen) {
        return citizen.inventory().stream().filter(PitEscapeService::ordinary)
                .mapToInt(net.minecraft.world.item.ItemStack::getCount).sum();
    }

    private boolean pay(ServerLevel level, SettlementRecord town, CitizenRecord citizen, SettlementCitizenEntity actor,
                        Cell before, Cell next, long now) {
        var bank = before.position();
        if (!actor.isCenteredOnConstructionBlock(bank)) return actor.beginConstructionCentering(bank, .65);
        if (now - lastProgress < PLACEMENT_WORK_TICKS) return true;
        int remaining = route.getLast().paid() - before.paid();
        if (stock(citizen) < remaining) return false;
        if (validationIndex < 0) validationIndex = index;
        if (validationIndex < route.size()) {
            if (!NavigationSearchBudget.acquire(actor)) return true;
            if (!NavigationSearchBudget.search(level, () -> validateAhead(level, town, citizen, actor))) return false;
            lastProgress = now - PLACEMENT_WORK_TICKS;
            if (validationIndex < route.size()) return true;
        }
        if (!canPayForRise(level,town,citizen,actor)) return false;
        if (!PitEscapeService.placeRise(level, town, citizen, actor, bank, next.position())) return false;
        paidBank = bank;
        lastProgress = now;
        return true;
    }

    private boolean validateAhead(ServerLevel level, SettlementRecord town, CitizenRecord citizen, SettlementCitizenEntity actor) {
        long start = System.nanoTime();
        for (int count = 0; count < MAX_VALIDATIONS_PER_SLICE && validationIndex < route.size(); count++) {
            var before = route.get(validationIndex - 1);
            var next = route.get(validationIndex++);
            if (!standing(level, town, actor, next.position()) || !transition(level, town, citizen, actor, before, next)) return false;
            if (System.nanoTime() - start >= SLICE_NANOS) break;
        }
        return true;
    }

    private static boolean transition(ServerLevel level, SettlementRecord town, CitizenRecord citizen,
                                      SettlementCitizenEntity actor, Cell from, Cell to) {
        if (to.paid() > from.paid()) return PitEscapeService.safeRise(level, town, citizen, actor, from.position(), to.position());
        if (from.position().getY()-to.position().getY()>1)
            return DryEgress.descent(level,town,actor,from.position(),to.position());
        return actor.canTraverseRecordedConstructionEdge(from.position(), to.position());
    }

    private static boolean standing(ServerLevel level, SettlementRecord town, SettlementCitizenEntity actor, BlockPos pos) {
        return level.hasChunksAt(pos.offset(-2, -2, -2), pos.offset(2, 2, 2)) && town.contains(pos)
                && !town.community().danger(pos) && level.getFluidState(pos).isEmpty()
                && level.getFluidState(pos.below()).isEmpty() && actor.canStandAtPosition(pos);
    }
}
