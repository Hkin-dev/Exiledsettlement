package com.hkin.exiledsettlement.terrain;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.*;
import java.util.*;

/** One field writer shared by persistence and exact, allocation-light cache validation. */
final class TerrainMetadata {
    private static final long[] EMPTY_POSITIONS = new long[0];
    private static final UUID[] EMPTY_DEPENDENCIES = new UUID[0];
    final CompoundTag tag;
    private final ArrayList<Object> captured;
    private final Object[] expected;
    private int cursor;
    private boolean equal=true;
    TerrainMetadata(CompoundTag tag){this.tag=tag;captured=null;expected=null;}
    private TerrainMetadata(){tag=null;captured=new ArrayList<>();expected=null;}
    private TerrainMetadata(Object[] expected){tag=null;captured=null;this.expected=expected;}
    static final class Snapshot {
        private final Object[] fields;
        Snapshot(TerrainProject project){var writer=new TerrainMetadata();project.visitMetadata(writer);fields=writer.captured.toArray();}
        boolean matches(TerrainProject project){var writer=new TerrainMetadata(fields);project.visitMetadata(writer);return writer.equal&&writer.cursor==fields.length;}
    }
    private Object previous(String key){
        if(cursor+1>=expected.length){equal=false;cursor=expected.length;return null;}
        if(!key.equals(expected[cursor]))equal=false;cursor+=2;return expected[cursor-1];
    }
    private void value(String key,Object value){
        if(captured!=null){captured.add(key);captured.add(value);}
        else if(!Objects.equals(previous(key),value))equal=false;
    }
    void putUUID(String key,UUID value){if(tag!=null)tag.putUUID(key,value);else value(key,value);}
    void putString(String key,String value){if(tag!=null)tag.putString(key,value);else value(key,value);}
    void putLong(String key,long value){if(tag!=null)tag.putLong(key,value);else value(key,value);}
    void putInt(String key,int value){if(tag!=null)tag.putInt(key,value);else value(key,value);}
    void putBoolean(String key,boolean value){if(tag!=null)tag.putBoolean(key,value);else value(key,value);}
    void put(String key,Tag value){if(tag!=null)tag.put(key,value);else value(key,captured!=null?value.copy():value);}
    void putLongArray(String key,long[] value){
        if(tag!=null){tag.putLongArray(key,value);return;}
        if(captured!=null){value(key,value.clone());return;}
        var old=previous(key);if(!(old instanceof long[] array)||!Arrays.equals(array,value))equal=false;
    }
    void putIntArray(String key,int[] value){
        if(tag!=null){tag.putIntArray(key,value);return;}
        if(captured!=null){value(key,value.clone());return;}
        var old=previous(key);if(!(old instanceof int[] array)||!Arrays.equals(array,value))equal=false;
    }
    void positions(String key,Collection<BlockPos> positions){
        if (positions.isEmpty()) {
            if (tag != null) tag.putLongArray(key, EMPTY_POSITIONS);
            else if (captured != null) value(key, EMPTY_POSITIONS);
            else if (!(previous(key) instanceof long[] saved) || saved.length != 0) equal = false;
            return;
        }
        if (positions instanceof ProjectPositions tracked) {
            if (tag != null) tag.putLongArray(key, tracked.snapshot().clone());
            else if (captured != null) value(key, tracked.snapshot());
            else if (!(previous(key) instanceof long[] saved) || !tracked.matches(saved)) equal = false;
            return;
        }
        if(tag!=null||captured!=null){var array=new long[positions.size()];int n=0;for(var at:positions)array[n++]=at.asLong();
            if(tag!=null)tag.putLongArray(key,array);else value(key,array);return;}
        var old=previous(key);if(!(old instanceof long[] array)||array.length!=positions.size()){equal=false;return;}
        int n=0;for(var at:positions)if(array[n++]!=at.asLong()){equal=false;return;}
    }
    void bits(String key,BitSet bits){
        if(tag!=null){tag.putLongArray(key,bits.toLongArray());return;}
        value(key,captured!=null?bits.clone():bits);
    }
    void dependencies(Collection<UUID> dependencies){
        if (dependencies.isEmpty()) {
            if (tag != null) tag.put("Dependencies", new ListTag());
            else if (captured != null) value("Dependencies", EMPTY_DEPENDENCIES);
            else if (!(previous("Dependencies") instanceof UUID[] saved) || saved.length != 0) equal = false;
            return;
        }
        if(tag!=null){var list=new ListTag();for(var id:dependencies){var entry=new CompoundTag();entry.putUUID("Id",id);list.add(entry);}tag.put("Dependencies",list);return;}
        if(captured!=null){value("Dependencies",dependencies.toArray(UUID[]::new));return;}
        var old=previous("Dependencies");if(!(old instanceof UUID[] array)||array.length!=dependencies.size()){equal=false;return;}
        int n=0;for(var id:dependencies)if(!array[n++].equals(id)){equal=false;return;}
    }
}
