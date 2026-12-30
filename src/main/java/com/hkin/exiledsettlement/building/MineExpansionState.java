package com.hkin.exiledsettlement.building;

import com.hkin.exiledsettlement.blueprint.BuildingBlueprintTemplate;
import net.minecraft.nbt.CompoundTag;
import java.util.HashSet;
import java.util.Set;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.*;

/** Per-mine, bounded work history. No offline credit and no shared worker multiplier. */
public final class MineExpansionState {
    public int cursor, work;
    public long lastAction = -200;
    public String reason = "";
    private int contactCursor = -1;
    public boolean stoppedAtStructure() { return contactCursor == cursor; }
    void stopAtStructure(String message) {
        contactCursor=cursor;
        reason=message;
        work=0;
        waterproofPending=List.of();
        waterproofForCursor=cursor;
    }
    public final Set<Long> playerEdits = new HashSet<>();
    /** Actual installed support, with the excavation cursor at which it was installed. */
    public final Map<Long,Integer> waterproofSupports = new LinkedHashMap<>();
    public List<BlockPos> waterproofPending = List.of();
    public int waterproofForCursor = -1, waterproofMinY = Integer.MAX_VALUE;
    public long waterproofMaterials;
    private int lastSupportCursor = -1;
    public boolean placedSupportAtCurrentStep() { return lastSupportCursor == cursor; }
    public void supportBuilt(BlockPos at,boolean paid) {
        waterproofSupports.put(at.asLong(),cursor);lastSupportCursor=cursor;waterproofMinY=Math.min(waterproofMinY,at.getY());
        if(paid)waterproofMaterials++;cached=null;
    }
    transient BuildingBlueprintTemplate cached;
    transient int cachedCursor = -1;

    public CompoundTag save() {
        var tag = new CompoundTag();
        tag.putInt("Version", 2); tag.putInt("Cursor", cursor); tag.putInt("Work", work);
        tag.putLong("LastAction", lastAction); tag.putString("Reason", reason);
        if(stoppedAtStructure())tag.putInt("StructureContact",cursor);
        tag.putLongArray("PlayerEdits", playerEdits.stream().mapToLong(Long::longValue).toArray());
        var water=new CompoundTag();water.putInt("Version",1);water.putInt("ForCursor",waterproofForCursor);
        water.putLong("MaterialsConsumed",waterproofMaterials);
        water.putLongArray("Pending",waterproofPending.stream().mapToLong(BlockPos::asLong).toArray());
        var supports=new ListTag();waterproofSupports.forEach((at,cursor)->{var cell=new CompoundTag();cell.putLong("At",at);cell.putInt("BeforeStep",cursor);supports.add(cell);});
        water.put("Supports",supports);tag.put("Waterproofing",water);
        return tag;
    }
    public void load(CompoundTag tag) {
        cursor = tag.getInt("Version")==2 ? Math.clamp(tag.getInt("Cursor"), 0, MineExpansionService.steps().size()) : 0;
        work = Math.clamp(tag.getInt("Work"), 0, 2);
        lastAction = tag.contains("LastAction") ? tag.getLong("LastAction") : -200;
        reason = tag.getString("Reason");
        contactCursor=tag.contains("StructureContact",Tag.TAG_INT) ? tag.getInt("StructureContact") : -1;
        playerEdits.clear();
        for (long p : tag.getLongArray("PlayerEdits")) playerEdits.add(p);
        waterproofSupports.clear();waterproofPending=List.of();waterproofForCursor=-1;waterproofMinY=Integer.MAX_VALUE;waterproofMaterials=0;lastSupportCursor=-1;
        if(tag.contains("Waterproofing",Tag.TAG_COMPOUND)){
            var water=tag.getCompound("Waterproofing");
            if(water.getInt("Version")!=1)throw new IllegalArgumentException("Unsupported mine waterproofing version");
            waterproofForCursor=water.getInt("ForCursor");waterproofMaterials=Math.max(0,water.getLong("MaterialsConsumed"));
            long[] pending=water.getLongArray("Pending");if(pending.length>24)throw new IllegalArgumentException("Mine waterproofing plan too large");
            waterproofPending=Arrays.stream(pending).mapToObj(BlockPos::of).toList();
            var supports=water.getList("Supports",Tag.TAG_COMPOUND);
            for(int i=0;i<supports.size();i++){var cell=supports.getCompound(i);long at=cell.getLong("At");int before=cell.getInt("BeforeStep");
                if(before<0||before>MineExpansionService.steps().size())throw new IllegalArgumentException("Invalid mine support cursor");
                waterproofSupports.put(at,before);lastSupportCursor=Math.max(lastSupportCursor,before);
                waterproofMinY=Math.min(waterproofMinY,BlockPos.of(at).getY());
            }
        }
        cached = null; cachedCursor = -1;
    }
}
