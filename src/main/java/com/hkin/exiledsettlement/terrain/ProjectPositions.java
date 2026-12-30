package com.hkin.exiledsettlement.terrain;

import net.minecraft.core.BlockPos;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.SequencedSet;

/** Project coordinates retain LinkedHashSet's encounter order. A packed array can act
 * as an exact snapshot token only while every stored position and mutation path is known. */
final class ProjectPositions extends LinkedHashSet<BlockPos> {
    private long[] frozen;
    private boolean mutablePosition;
    private boolean reverseViewExposed;

    @Override public boolean add(BlockPos position) {
        if (!super.add(position)) return false;
        changed(position);
        return true;
    }

    private void changed(BlockPos position) {
        frozen = null;
        mutablePosition |= position == null || position.getClass() != BlockPos.class;
    }

    @Override public void addFirst(BlockPos position) {
        super.addFirst(position);
        changed(position);
    }

    @Override public void addLast(BlockPos position) {
        super.addLast(position);
        changed(position);
    }

    @Override public boolean remove(Object position) {
        if (!super.remove(position)) return false;
        frozen = null;
        return true;
    }

    @Override public BlockPos removeFirst() {
        BlockPos removed = super.removeFirst();
        frozen = null;
        return removed;
    }

    @Override public BlockPos removeLast() {
        BlockPos removed = super.removeLast();
        frozen = null;
        return removed;
    }

    @Override public void clear() {
        super.clear();
        frozen = null;
        mutablePosition = false;
    }

    @Override public Iterator<BlockPos> iterator() {
        var iterator = super.iterator();
        return new Iterator<>() {
            @Override public boolean hasNext() { return iterator.hasNext(); }
            @Override public BlockPos next() { return iterator.next(); }
            @Override public void remove() {
                iterator.remove();
                frozen = null;
            }
        };
    }

    @Override public SequencedSet<BlockPos> reversed() {
        // JDK reverse views can mutate the backing map directly. Preserve the live view
        // and use the value comparator thereafter, including if the caller retains the view.
        reverseViewExposed = true;
        frozen = null;
        return super.reversed();
    }

    /** Private immutable values; ordinary caller-owned NBT must clone this array. */
    long[] snapshot() {
        if (frozen != null) return frozen;
        long[] packed = new long[size()];
        int i = 0;
        for (var positions = super.iterator(); positions.hasNext();)
            packed[i++] = positions.next().asLong();
        if (!mutablePosition && !reverseViewExposed) frozen = packed;
        return packed;
    }

    boolean matches(long[] previous) {
        if (previous == frozen) return true;
        if (previous.length != size()) return false;
        int i = 0;
        for (var positions = super.iterator(); positions.hasNext();)
            if (previous[i++] != positions.next().asLong()) return false;
        // Net-zero edits can recover the previous exact token, in its original order.
        if (!mutablePosition && !reverseViewExposed) frozen = previous;
        return true;
    }
}
