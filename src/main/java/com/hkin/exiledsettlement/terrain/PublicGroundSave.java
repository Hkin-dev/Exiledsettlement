package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.settlement.DiskSaveTag;
import it.unimi.dsi.fastutil.longs.Long2DoubleLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** The public-grade solver has ordered maps of numeric column values. */
final class PublicGroundSave {
    private PublicGroundSave() { }

    private enum Value {
        HEIGHT("Y", Tag.TAG_INT), SLOPE("Y", Tag.TAG_DOUBLE), ANCHOR("Anchor", Tag.TAG_LONG),
        GROUP("Group", Tag.TAG_LONG);

        final String name;
        final int type;

        Value(String name, int type) {
            this.name = name;
            this.type = type;
        }

        long bits(Number number) {
            return type == Tag.TAG_DOUBLE ? Double.doubleToRawLongBits(number.doubleValue()) : number.longValue();
        }

        void put(CompoundTag entry, Number number) {
            switch (type) {
                case Tag.TAG_INT -> entry.putInt(name, number.intValue());
                case Tag.TAG_DOUBLE -> entry.putDouble(name, number.doubleValue());
                default -> entry.putLong(name, number.longValue());
            }
        }
    }

    @FunctionalInterface
    private interface Columns {
        void accept(String name, Value value, Map<Long, ? extends Number> rows);
    }

    private static void fields(PublicGroundService.State s, Columns target) {
        target.accept("AnchorRadii", Value.HEIGHT, s.anchorRadii);
        target.accept("Baselines", Value.HEIGHT, s.baselines);
        target.accept("Barriers", Value.HEIGHT, s.barriers);
        target.accept("Distances", Value.HEIGHT, s.distances);
        target.accept("Nearest", Value.ANCHOR, s.nearest);
        target.accept("NearestRoad", Value.ANCHOR, s.nearestRoad);
        target.accept("RoadDistances", Value.HEIGHT, s.roadDistances);
        target.accept("RoadHeights", Value.SLOPE, s.roadHeights);
        target.accept("Heights", Value.SLOPE, s.heights);
        target.accept("NextHeights", Value.SLOPE, s.nextHeights);
        target.accept("Lower", Value.SLOPE, s.lower);
        target.accept("Upper", Value.SLOPE, s.upper);
        target.accept("Anchors", Value.HEIGHT, s.anchors);
        target.accept("Goals", Value.HEIGHT, s.goals);
        target.accept("PassageGroups", Value.GROUP, s.passageGroups);
    }

    static CompoundTag save(PublicGroundService.State state, CompoundTag header) {
        fields(state, (name, value, rows) -> {
            ListTag entries = new ListTag();
            rows.forEach((column, number) -> {
                var entry = new CompoundTag();
                entry.putLong("Column", column);
                value.put(entry, number);
                entries.add(entry);
            });
            header.put(name, entries);
        });
        return header;
    }

    private record FrozenColumns(String name, Value value, Map<Long, ? extends Number> rows) {
        static FrozenColumns capture(String name, Value value, Map<Long, ? extends Number> rows) {
            // These solver maps contain only immutable numeric values. Fastutil clones the
            // backing arrays and insertion-order links with bulk copies on the server thread.
            if (rows.isEmpty()) return new FrozenColumns(name, value, Map.of());
            if (rows instanceof Long2ObjectLinkedOpenHashMap<? extends Number> objects)
                return new FrozenColumns(name, value, objects.clone());
            if (rows instanceof Long2DoubleLinkedOpenHashMap doubles)
                return new FrozenColumns(name, value, doubles.clone());
            return new FrozenColumns(name, value, new LinkedHashMap<>(rows));
        }

        void write(DataOutput out) throws IOException {
            out.writeByte(Tag.TAG_LIST);
            out.writeUTF(name);
            out.writeByte(rows.isEmpty() ? Tag.TAG_END : Tag.TAG_COMPOUND);
            out.writeInt(rows.size());
            if (rows instanceof Long2ObjectLinkedOpenHashMap<? extends Number> objects) {
                var it = objects.long2ObjectEntrySet().fastIterator();
                while (it.hasNext()) {
                    var row = it.next();
                    writeRow(out, row.getLongKey(), value.bits(row.getValue()));
                }
            } else if (rows instanceof Long2DoubleLinkedOpenHashMap doubles) {
                var it = doubles.long2DoubleEntrySet().fastIterator();
                while (it.hasNext()) {
                    var row = it.next();
                    writeRow(out, row.getLongKey(), Double.doubleToRawLongBits(row.getDoubleValue()));
                }
            } else {
                for (var row : rows.entrySet()) writeRow(out, row.getKey(), value.bits(row.getValue()));
            }
        }

        private void writeRow(DataOutput out, long column, long bits) throws IOException {
            out.writeByte(Tag.TAG_LONG);
            out.writeUTF("Column");
            out.writeLong(column);
            out.writeByte(value.type);
            out.writeUTF(value.name);
            if (value.type == Tag.TAG_INT) out.writeInt((int) bits);
            else if (value.type == Tag.TAG_DOUBLE) out.writeDouble(Double.longBitsToDouble(bits));
            else out.writeLong(bits);
            out.writeByte(Tag.TAG_END);
        }
    }

    static CompoundTag freezeForDisk(PublicGroundService.State state, CompoundTag header) {
        var fields = new ArrayList<FrozenColumns>();
        fields(state, (name, value, rows) -> fields.add(FrozenColumns.capture(name, value, rows)));
        // The worker receives only detached ordered maps and the scalar/queue snapshot.
        return DiskSaveTag.compound(out -> {
            for (String key : header.getAllKeys()) {
                Tag tag = header.get(key);
                out.writeByte(tag.getId());
                out.writeUTF(key);
                tag.write(out);
            }
            for (var field : fields) field.write(out);
            out.writeByte(Tag.TAG_END);
        });
    }
}
