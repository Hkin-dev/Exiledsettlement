package com.hkin.exiledsettlement.road;

import net.minecraft.core.BlockPos;
import java.util.List;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * Cross-sections of a three-wide road. Two edges of a hairpin can touch on
 * the map without being a crossing. Planning and acceptance must agree on
 * which lane faces meet. This only describes obligations within the road.
 * Movement across any face still needs actual collision and step checks.
 */
final class RoadStrip {
    enum Shape {
        ALONG_X, ALONG_Z, CORNER;

        boolean contains(int dx, int dz) {
            return Math.abs(dx) <= 1 && Math.abs(dz) <= 1
                    && (this == CORNER || (this == ALONG_X ? dx == 0 : dz == 0));
        }
    }

    static Shape shape(List<BlockPos> line, int index) {
        var center = line.get(index);
        var prev = line.get(Math.max(0, index - 1));
        var next = line.get(Math.min(line.size() - 1, index + 1));
        boolean alongX = prev.getX() != center.getX() || next.getX() != center.getX();
        boolean alongZ = prev.getZ() != center.getZ() || next.getZ() != center.getZ();
        if (alongX && alongZ) return Shape.CORNER;
        return alongX ? Shape.ALONG_X : Shape.ALONG_Z;
    }

    private record Rows(int first, int last) {
        boolean meets(Rows other) {
            return first <= other.last + 1 && other.first <= last + 1;
        }
    }

    private final Long2ObjectOpenHashMap<Rows> rows = new Long2ObjectOpenHashMap<>();
    private List<BlockPos> indexed;

    private static long key(BlockPos p) {
        return BlockPos.asLong(p.getX(), 0, p.getZ());
    }

    private void index(List<BlockPos> line) {
        if (indexed == line) return;
        indexed = line;
        rows.clear();
        for (int i = 0; i < line.size(); i++) {
            var p = line.get(i);
            if (i > 0) {
                var prev = line.get(i - 1);
                if (Math.abs(prev.getX() - p.getX()) + Math.abs(prev.getZ() - p.getZ()) != 1
                        || Math.abs(prev.getY() - p.getY()) > 1) {
                    rows.clear(); // Unordered historical footprints have no reliable row index.
                    return;
                }
            }
            Shape shape = shape(line, i);
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                if (!shape.contains(dx, dz)) continue;
                long key = BlockPos.asLong(p.getX()+dx, 0, p.getZ()+dz);
                var earlier = rows.get(key);
                rows.put(key, new Rows(earlier == null ? i : earlier.first, i));
            }
        }
    }

    boolean requiresJoin(List<BlockPos> line, BlockPos p, BlockPos q) {
        index(line);
        var a = rows.get(key(p));
        var b = rows.get(key(q));
        // A missing shoulder, special crossing or old area retains its strict
        // checks. Ignore a side contact only between disjoint ordered rows.
        return a == null || b == null || a.meets(b);
    }
}
