package com.hkin.exiledsettlement.building;

import com.hkin.exiledsettlement.settlement.DiskSaveTag;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.world.level.block.state.BlockState;
import java.util.*;

/** Evidence and physical goals are saved together; an empty old save has no inferred damage. */
public final class MobRecoveryState {
    public enum Status { OBSERVING, PENDING, DONE, UNCHANGED, CONFLICT, UNSUPPORTED, SKIPPED }
    public static final class Cell {
        public final BlockPos pos;
        public final BlockState original;
        public BlockState damaged;
        private Status status=Status.OBSERVING;
        private Incident incident;
        public Status status(){return status;}
        public void status(Status value){
            Objects.requireNonNull(value);
            if(status==value)return;
            if(incident!=null){
                if(status==Status.PENDING)incident.pendingCount--;
                if(value==Status.PENDING)incident.pendingCount++;
                if(status==Status.PENDING || value==Status.PENDING)incident.pending=null;
            }
            status=value;
        }
        public String reason="";
        public boolean blockEntity;
        public boolean scopeChecked;
        public int routeFailures;
        public long retryAt;
        public Cell(BlockPos pos,BlockState original){this.pos=pos.immutable();this.original=original;this.damaged=original;}
    }
    public static final class Incident {
        public final UUID id,source;
        public final String cause;
        public final long time;
        private final Map<BlockPos,Cell> records=new LinkedHashMap<>();
        public final Map<BlockPos,Cell> cells=Collections.unmodifiableMap(records);
        private int pendingCount;
        private List<Cell> pending;
        private void put(Cell c){
            if(c.incident!=null && c.incident!=this)throw new IllegalArgumentException("Recovery cell already belongs to another incident");
            var old=records.put(c.pos,c);
            if(old!=null){if(old.status==Status.PENDING)pendingCount--;old.incident=null;}
            c.incident=this;if(c.status==Status.PENDING)pendingCount++;pending=null;
        }
        /** Stable height order, including original insertion order at equal heights.
         * Status changes invalidate immediately; historical evidence is never discarded. */
        public List<Cell> pendingCells(){
            if(pendingCount==0)return List.of();
            if(pending==null)pending=records.values().stream().filter(c->c.status==Status.PENDING).sorted(Comparator.comparingInt(c->c.pos.getY())).toList();
            return pending;
        }
        public Incident(UUID id,UUID source,String cause,long time){this.id=id;this.source=source;this.cause=cause;this.time=time;}
        public boolean unresolved(){return cells.values().stream().anyMatch(c->c.status!=Status.DONE && c.status!=Status.UNCHANGED && c.status!=Status.SKIPPED);}
    }
    public final Map<UUID,Incident> incidents=new LinkedHashMap<>();
    private final Map<BlockPos,Incident> owners=new HashMap<>();
    public final Deque<Map.Entry<Incident,Cell>> observations=new ArrayDeque<>();
    public final Deque<Map.Entry<Incident,Cell>> scopeReviews=new ArrayDeque<>();
    public Incident owner(BlockPos p){return owners.get(p);}
    public void index(Incident event,Cell c){
        if(c.status==Status.DONE || c.status==Status.UNCHANGED || c.status==Status.SKIPPED)owners.remove(c.pos,event);
        else owners.put(c.pos,event);
    }
    public void add(Incident event,Cell c){event.put(c);index(event,c);observations.add(Map.entry(event,c));}
    private record SavedCell(long position, BlockState original, BlockState damaged, Status status, String reason,
                             boolean blockEntity, boolean scopeChecked, int routeFailures, long retryAt) {
        SavedCell(Cell cell) {
            this(cell.pos.asLong(), cell.original, cell.damaged, cell.status, cell.reason, cell.blockEntity,
                    cell.scopeChecked, cell.routeFailures, cell.retryAt);
        }

        CompoundTag toTag() {
            var tag = new CompoundTag();
            tag.putLong("Pos", position);
            tag.put("Original", NbtUtils.writeBlockState(original));
            tag.put("Damaged", NbtUtils.writeBlockState(damaged));
            tag.putString("Status", status.name());
            tag.putString("Reason", reason);
            tag.putBoolean("BlockEntity", blockEntity);
            tag.putBoolean("ScopeChecked", scopeChecked);
            tag.putInt("RouteFailures", routeFailures);
            tag.putLong("RetryAt", retryAt);
            return tag;
        }
    }

    private record SavedIncident(UUID id, UUID source, String cause, long time, SavedCell[] cells) {
        SavedIncident(Incident incident) {
            this(incident.id, incident.source, incident.cause, incident.time,
                    incident.cells.values().stream().map(SavedCell::new).toArray(SavedCell[]::new));
        }

        CompoundTag toTag() {
            var tag = new CompoundTag();
            tag.putUUID("Id", id);
            tag.putUUID("Source", source);
            tag.putString("Cause", cause);
            tag.putLong("Time", time);
            var records = new ListTag();
            for (var cell : cells) records.add(cell.toTag());
            tag.put("Cells", records);
            return tag;
        }
    }

    private SavedIncident[] snapshot() {
        return incidents.values().stream().map(SavedIncident::new).toArray(SavedIncident[]::new);
    }

    private static CompoundTag encode(SavedIncident[] incidents) {
        var root = new CompoundTag();
        root.putInt("Version", 2);
        var entries = new ListTag();
        for (var incident : incidents) entries.add(incident.toTag());
        root.put("Incidents", entries);
        return root;
    }

    public CompoundTag save() {
        return encode(snapshot());
    }

    public CompoundTag freezeForDisk() {
        var incidents = snapshot();
        return DiskSaveTag.compound(out -> encode(incidents).write(out));
    }
    public void load(CompoundTag root){
        incidents.clear();owners.clear();observations.clear();scopeReviews.clear();
        var list=root.getList("Incidents",Tag.TAG_COMPOUND);
        for(int i=0;i<list.size();i++){
            var t=list.getCompound(i);var e=new Incident(t.getUUID("Id"),t.getUUID("Source"),t.getString("Cause"),t.getLong("Time"));
            incidents.put(e.id,e);var cells=t.getList("Cells",Tag.TAG_COMPOUND);
            for(int j=0;j<cells.size();j++){
                var ctag=cells.getCompound(j);var c=new Cell(BlockPos.of(ctag.getLong("Pos")),NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(),ctag.getCompound("Original")));
                c.damaged=NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(),ctag.getCompound("Damaged"));
                try{c.status=Status.valueOf(ctag.getString("Status"));}catch(IllegalArgumentException ex){c.status=Status.UNSUPPORTED;c.reason="RECOVERY_RECORD_UNKNOWN";}
                if(c.reason.isEmpty())c.reason=ctag.getString("Reason");c.blockEntity=ctag.getBoolean("BlockEntity");c.retryAt=ctag.getLong("RetryAt");
                c.scopeChecked=ctag.getBoolean("ScopeChecked");c.routeFailures=Math.clamp(ctag.getInt("RouteFailures"),0,6);
                e.put(c);index(e,c);if(c.status==Status.OBSERVING)observations.add(Map.entry(e,c));
                else if(c.status==Status.PENDING && !c.scopeChecked)scopeReviews.add(Map.entry(e,c));
            }
        }
    }
}
