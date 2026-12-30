package com.hkin.exiledsettlement.road;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.util.LinkedHashMap;
import java.util.function.ToIntFunction;

/**
 * Distances on the registered road surfaces. All positions are supports, including bridge decks.
 * Only a ranking hint for reachable waypoints. This index never reads or loads world blocks.
 */
final class RoadDirections {
    private static final int MAX_EXITS = 8;
    private static final int MAX_VISITED = 4096;
    private static final Direction[] SIDES = Direction.Plane.HORIZONTAL.stream().toArray(Direction[]::new);
    private final LinkedHashMap<Long, Field> exits = new LinkedHashMap<>(16, .75f, true);

    void invalidate() {
        exits.clear();
    }

    ToIntFunction<BlockPos> towards(LongSet road, BlockPos entry, BlockPos exit) {
        if (exit == null || !road.contains(exit.asLong()) || !road.contains(entry.asLong()))
            return ignored -> Integer.MAX_VALUE;
        var field = exits.computeIfAbsent(exit.asLong(), Field::new);
        if (exits.size() > MAX_EXITS) exits.pollFirstEntry();
        if (!field.reach(road, entry.asLong())) return ignored -> Integer.MAX_VALUE;
        return pos -> field.steps.get(pos.asLong());
    }

    /** Flood backwards only as far as needed. All shorter distances are then known. */
    private static final class Field {
        private final Long2IntOpenHashMap steps = new Long2IntOpenHashMap();
        private final LongArrayFIFOQueue frontier = new LongArrayFIFOQueue();

        Field(long exit) {
            steps.defaultReturnValue(Integer.MAX_VALUE);
            steps.put(exit, 0);
            frontier.enqueue(exit);
        }

        boolean reach(LongSet road, long entry) {
            while (!steps.containsKey(entry) && !frontier.isEmpty() && steps.size() < MAX_VISITED) {
                long at = frontier.dequeueLong();
                int nextCost = steps.get(at) + 1;
                for (Direction side : SIDES) {
                    int x = BlockPos.getX(at) + side.getStepX();
                    int z = BlockPos.getZ(at) + side.getStepZ();
                    for (int dy = -1; dy <= 1; dy++) {
                        long next = BlockPos.asLong(x, BlockPos.getY(at) + dy, z);
                        if (steps.containsKey(next) || !road.contains(next)) continue;
                        steps.put(next, nextCost);
                        frontier.enqueue(next);
                        if (steps.size() == MAX_VISITED) return steps.containsKey(entry);
                    }
                }
            }
            return steps.containsKey(entry);
        }
    }
}
