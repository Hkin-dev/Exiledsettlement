package com.hkin.exiledsettlement.settlement;

import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import java.io.DataOutput;
import java.io.IOException;

/** Write-only values for SavedData's private file snapshot. The engine copies them
 * on the server thread, then writes ordinary NBT payloads on its ordered I/O worker.
 * A writer must own immutable input and must never consult live simulation data.
 * Public in-memory save methods return standard, independently mutable NBT instead. */
public final class DiskSaveTag {
    @FunctionalInterface
    public interface Writer {
        void write(DataOutput output) throws IOException;
    }

    public static CompoundTag compound(Writer writer) {
        return new CompoundTag() {
            @Override public void write(DataOutput output) throws IOException { writer.write(output); }
            @Override public CompoundTag copy() { return this; }
        };
    }

    public static ListTag list(Writer writer) {
        return new ListTag() {
            @Override public void write(DataOutput output) throws IOException { writer.write(output); }
            @Override public ListTag copy() { return this; }
        };
    }

    public static ByteArrayTag bytes(Writer writer) {
        return new ByteArrayTag(new byte[0]) {
            @Override public void write(DataOutput output) throws IOException { writer.write(output); }
            @Override public Tag copy() { return this; }
        };
    }

    private DiskSaveTag() {}
}
