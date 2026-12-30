package com.hkin.exiledsettlement.road;

import com.hkin.exiledsettlement.settlement.SettlementRecord;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;

/**
 * One elevation per horizontal road cell, including pending shoulders.
 * An order already in the queue claims its cross-section before the
 * first block is laid. Player edits and joint revisions have their own
 * validation. A single replacement may not revise another live route.
 */
final class RoadColumnPlan {
    private static final int FREE = Integer.MIN_VALUE;
    private static final int DISPUTED = Integer.MAX_VALUE;
    static final RoadColumnPlan UNBOUND = new RoadColumnPlan();
    private final Long2IntOpenHashMap heights = new Long2IntOpenHashMap();

    private RoadColumnPlan() {
        heights.defaultReturnValue(FREE);
    }

    static RoadColumnPlan otherRoutes(SettlementRecord town, AutoRoadState.Route replaced) {
        var plan = new RoadColumnPlan();
        // Use the saved, complete walking surface before the first beam.
        // Never publish these cells as real road space or earthwork.
        for (var span : town.terrain().playerBridges()) {
            if (span.cancelled || !span.playerBridge.buildingModel) continue;
            for (var p : span.accessSurfaces) plan.heights.put(key(p), p.getY());
        }
        for (var p : BridgeRoadConnections.landings(town)) plan.heights.putIfAbsent(key(p),p.getY());
        for (var route : town.autoRoads().routes.values()) {
            if (route == replaced || route.suppressed || route.p0Invalidated) continue;
            for (var cell : route.cells) {
                long column = key(cell);
                int previous = plan.heights.putIfAbsent(column, cell.getY());
                if (previous != FREE && previous != cell.getY()) plan.heights.put(column, DISPUTED);
            }
        }
        return plan;
    }

    private static long key(BlockPos at) {
        return BlockPos.asLong(at.getX(), 0, at.getZ());
    }

    boolean accepts(BlockPos cell) {
        int height = heights.get(key(cell));
        return height == FREE || height == cell.getY();
    }

    boolean accepts(AutoRoadState.Route route) {
        for (var cell : route.cells) if (!accepts(cell)) return false;
        return true;
    }

    /** Old worlds could publish two different heights before either
     * route appeared in RoadSpaceData. Replan one consumer at a time. */
    static boolean conflicting(SettlementRecord town, AutoRoadState.Route route) {
        for (var span : town.terrain().playerBridges()) {
            if (span.cancelled || !span.playerBridge.buildingModel) continue;
            for (var deck : span.accessSurfaces) {
                var at=route.cellInColumn(deck);
                if (at!=null && at.getY()!=deck.getY()) return true;
            }
        }
        for (var other : town.autoRoads().routes.values()) {
            if (other == route || other.suppressed || other.p0Invalidated) continue;
            var smaller = route.cells.size() < other.cells.size() ? route : other;
            var larger = smaller == route ? other : route;
            for (var at : smaller.cells) {
                var existing = larger.cellInColumn(at);
                if (existing != null && existing.getY() != at.getY()) return true;
            }
        }
        return false;
    }
}
