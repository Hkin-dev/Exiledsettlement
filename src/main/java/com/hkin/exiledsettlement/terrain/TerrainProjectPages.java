package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.settlement.DiskSaveTag;
import net.minecraft.nbt.*;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;
import java.util.zip.GZIPInputStream;

/** Bounded NBT batches preserve every record without a simultaneous deep-copy forest. */
public final class TerrainProjectPages {
    public static final int PAGE_SIZE=128;
    public static void save(CompoundTag target,Collection<TerrainProject> projects){
        var pages=new ListTag();var records=new ListTag();
        for(var project:projects){
            records.add(project.save());
            if(records.size()==PAGE_SIZE){pages.add(encode(records));records=new ListTag();}
        }
        if(!records.isEmpty())pages.add(encode(records));
        target.putInt("ProjectsEncoding",1);target.putInt("ProjectCount",projects.size());target.put("ProjectPages",pages);
    }
    // Small records are cheaper as one gzip member. Large records reuse the fields that
    // dominate their size when only work, payment, or ground ownership changes.
    private static final int SPLIT_GEOMETRY_SIZE = 1024;

    /** The input contains only owned NBT or immutable data. Once encoded, the
     * larger raw input can be collected even if another file snapshot shares us. */
    private static final class Member {
        private volatile byte[] compressed;
        private MemberWriter input;

        Member(MemberWriter input, boolean defer) {
            this.input = input;
            if (!defer) bytes();
        }

        byte[] bytes() {
            byte[] ready = compressed;
            return ready != null ? ready : finish();
        }

        private synchronized byte[] finish() {
            if (compressed == null) {
                compressed = encodeMember(input);
                input = null;
            }
            return compressed;
        }
    }

    private static void writeField(DataOutputStream out, String key, Tag value) throws IOException {
        out.writeByte(value.getId());
        out.writeUTF(key);
        value.write(out);
    }

    private static final class FieldMembers {
        final Map<String, Member> steps;
        final Member ground;
        final List<Member> ordered = new ArrayList<>();

        FieldMembers(TerrainProject project, FieldMembers previous, boolean sameSteps, boolean sameGround, boolean defer) {
            if (previous != null && sameSteps) {
                steps = previous.steps;
            } else {
                var fields = project.saveStepFields();
                steps = new HashMap<>();
                for (String key : TerrainProject.STEP_FIELDS) {
                    var value = fields.get(key);
                    steps.put(key, new Member(out -> writeField(out, key, value), defer));
                }
            }
            if (previous != null && sameGround) ground = previous.ground;
            else {
                var frozenGround = project.saveGroundSurfaces();
                ground = new Member(out -> writeField(out, "GroundSurfaces", frozenGround), defer);
            }
            var layout = project.saveFieldLayout();
            var pending = new ArrayList<String>();
            for (String key : layout.getAllKeys()) {
                Member saved = key.equals("GroundSurfaces") ? ground : steps.get(key);
                if (saved == null) {
                    pending.add(key);
                } else {
                    appendMetadata(layout, pending, false, defer);
                    ordered.add(saved);
                }
            }
            appendMetadata(layout, pending, true, defer);
        }

        private void appendMetadata(CompoundTag layout, List<String> pending, boolean end, boolean defer) {
            if (pending.isEmpty()) {
                if (end) ordered.add(END_MEMBER);
                return;
            }
            var keys = List.copyOf(pending);
            ordered.add(new Member(out -> {
                for (String key : keys) writeField(out, key, layout.get(key));
                if (end) out.writeByte(Tag.TAG_END);
            }, defer));
            pending.clear();
        }
    }

    /** Exact derived snapshots, never saved and never authoritative world state. */
    private static final class Snapshot {
        final TerrainProject project;final long groundRevision;final TerrainMetadata.Snapshot metadata;
        final Member member;
        final FieldMembers fields;
        final List<TerrainProject.Step> trustedSteps;
        final long[] positions;final net.minecraft.world.level.block.state.BlockState[] targets,originals;
        Snapshot(TerrainProject p,Snapshot previous, boolean defer){
            project=p;groundRevision=p.groundSurfaceRevision();metadata=new TerrainMetadata.Snapshot(p);
            boolean sameSteps=previous!=null && previous.matchesSteps(p);
            trustedSteps=p.hasImmutableGeometry()?p.steps:null;
            if(trustedSteps!=null){positions=null;targets=null;originals=null;}
            else if(sameSteps){positions=previous.positions;targets=previous.targets;originals=previous.originals;}
            else {
                int size=p.steps.size();positions=new long[size];targets=new net.minecraft.world.level.block.state.BlockState[size];originals=targets.clone();
                for(int i=0;i<size;i++){var step=p.steps.get(i);positions[i]=step.position().asLong();targets[i]=step.target();originals[i]=step.original();}
            }
            if (p.steps.size() >= SPLIT_GEOMETRY_SIZE || p.groundSurfaces.size() >= SPLIT_GEOMETRY_SIZE) {
                fields = new FieldMembers(p, previous == null ? null : previous.fields, sameSteps,
                        previous != null && previous.groundRevision == groundRevision, defer);
                member = null;
            } else {
                fields = null;
                member = new Member(p.save()::write, defer);
            }
        }
        boolean matches(TerrainProject p){
            return project==p && groundRevision==p.groundSurfaceRevision() && metadata.matches(p) && matchesSteps(p);
        }
        private boolean matchesSteps(TerrainProject p){
            // Only the project's own immutable list of exact immutable BlockPos values
            // can bypass a value scan. Any public-list replacement rebuilds the snapshot.
            if(trustedSteps!=null)return trustedSteps==p.steps;
            if(positions.length!=p.steps.size())return false;
            // Compare values too: public callers may replace a list or mutate a mutable BlockPos.
            for(int i=0;i<positions.length;i++){var step=p.steps.get(i);if(positions[i]!=step.position().asLong()||targets[i]!=step.target()||originals[i]!=step.original())return false;}
            return true;
        }
        void appendMembers(List<Member> parts) {
            if (member == null) parts.addAll(fields.ordered);
            else parts.add(member);
        }
        CompoundTag frozenCompound() {
            var parts = new ArrayList<Member>();
            appendMembers(parts);
            // Only the private gzip bytes cross threads. Do not retain this Snapshot or its live project.
            return DiskSaveTag.compound(output -> {
                byte[] buffer = new byte[8192];
                for (var part : parts) {
                    try (var input = new GZIPInputStream(new ByteArrayInputStream(part.bytes()))) {
                        int n;
                        while ((n = input.read(buffer)) != -1) output.write(buffer, 0, n);
                    }
                }
            });
        }
        // The same field writer drives saved NBT and exact immutable snapshots.
    }
    /** Members concatenate to exactly the old root/List NBT byte stream. The cache
     * retains only per-record compressed bytes, never an additional joined page. */
    private static final Map<Integer,Member> PAGE_HEADERS = new java.util.concurrent.ConcurrentHashMap<>();
    private record Page(List<Snapshot> snapshots, List<Member> parts) {
        static Page of(List<Snapshot> snapshots) {
            var parts = new ArrayList<Member>();
            parts.add(PAGE_HEADERS.computeIfAbsent(snapshots.size(), count -> new Member(out -> {
                out.writeByte(Tag.TAG_COMPOUND); out.writeUTF("");
                out.writeByte(Tag.TAG_LIST); out.writeUTF("Projects");
                out.writeByte(Tag.TAG_COMPOUND); out.writeInt(count);
            }, true)));
            for (var snapshot : snapshots) snapshot.appendMembers(parts);
            parts.add(END_MEMBER);
            return new Page(List.copyOf(snapshots), List.copyOf(parts));
        }
        private static int length(List<Member> parts) {
            int size = 0;
            for (var part : parts) size = Math.addExact(size, part.bytes().length);
            return size;
        }
        boolean matches(List<TerrainProject> projects){if(snapshots.size()!=projects.size())return false;for(int i=0;i<projects.size();i++)if(!snapshots.get(i).matches(projects.get(i)))return false;return true;}
        CompoundTag encoded(boolean fileSnapshot) {
            var result = new CompoundTag();
            result.putInt("Count", snapshots.size());
            if (fileSnapshot) {
                // Capture only immutable data, independently of the cache and live projects.
                var frozenParts = parts;
                result.put("Data", DiskSaveTag.bytes(output -> {
                    output.writeInt(length(frozenParts));
                    for (var part : frozenParts) output.write(part.bytes());
                }));
            } else {
                byte[] data = new byte[length(parts)];
                int offset = 0;
                for (var member : parts) {
                    byte[] part = member.bytes();
                    System.arraycopy(part, 0, data, offset, part.length);
                    offset += part.length;
                }
                result.putByteArray("Data", data);
            }
            return result;
        }
    }
    public static final class Cache {
        private final List<Page> pages=new ArrayList<>();private int cursor;long encodedPages,encodedRecords;
        private IdentityHashMap<TerrainProject,Snapshot> records=new IdentityHashMap<>();
        private Page buildPage(List<TerrainProject> projects, boolean defer){
            var snapshots=new ArrayList<Snapshot>(projects.size());
            for(var project:projects){var snapshot=records.get(project);
                if(snapshot==null || !snapshot.matches(project)){snapshot=new Snapshot(project,snapshot,defer);records.put(project,snapshot);encodedRecords++;}
                snapshots.add(snapshot);
            }
            return Page.of(snapshots);
        }
        public void save(CompoundTag target,Collection<TerrainProject> source){
            save(target, source, false);
        }
        void save(CompoundTag target, Collection<TerrainProject> source, boolean fileSnapshot) {
            var projects=new ArrayList<>(source);var result=new ListTag();int pageIndex=0;
            boolean pruneRecords = false;
            for(int from=0;from<projects.size();from+=PAGE_SIZE,pageIndex++){
                var batch=projects.subList(from,Math.min(projects.size(),from+PAGE_SIZE));var old=pageIndex<pages.size()?pages.get(pageIndex):null;
                var page=old!=null&&old.matches(batch)?old:buildPage(batch,fileSnapshot);if(page!=old)encodedPages++;
                // buildPage already indexed each new snapshot. A growing last page and
                // entirely appended pages retain every previous record and its identity.
                if (page != old && old != null && !pruneRecords) {
                    pruneRecords = old.snapshots.size() > batch.size();
                    for (int i = 0; !pruneRecords && i < old.snapshots.size(); i++)
                        pruneRecords = old.snapshots.get(i).project != batch.get(i);
                }
                if(pageIndex<pages.size())pages.set(pageIndex,page);else pages.add(page);
                result.add(page.encoded(fileSnapshot));
            }
            pruneRecords |= pages.size() > pageIndex || records.size() != projects.size();
            while(pages.size()>pageIndex)pages.removeLast();
            if (pruneRecords) {
                var retained = new IdentityHashMap<TerrainProject,Snapshot>(projects.size());
                for (var page : pages) for (var snapshot : page.snapshots) retained.put(snapshot.project,snapshot);
                records = retained;
            }
            target.putInt("ProjectsEncoding",1);target.putInt("ProjectCount",projects.size());target.put("ProjectPages",result);
        }
        CompoundTag freezeProjectForDisk(TerrainProject project) {
            var snapshot = records.get(project);
            return snapshot != null && snapshot.matches(project) ? snapshot.frozenCompound() : project.save();
        }
        public void load(CompoundTag source,Consumer<TerrainProject> consumer){
            pages.clear();records.clear();cursor=0;
            visitPages(source,(encoded,values)->{
                var snapshots=new ArrayList<Snapshot>(values.size());
                for(int i=0;i<values.size();i++){
                    var p=TerrainProject.load(values.getCompound(i));consumer.accept(p);
                    // Canonicalize once during loading, including legacy record normalization.
                    // No old joined Data is retained beside the new members.
                    var snapshot=new Snapshot(p,null,false);records.put(p,snapshot);snapshots.add(snapshot);encodedRecords++;
                }
                pages.add(Page.of(snapshots));encodedPages++;
            });
        }
        /** Check one page. Re-encoding is throttled separately; save always revalidates everything. */
        boolean prepare(Map<UUID,TerrainProject> live,boolean mayEncode){
            if(pages.isEmpty())return false;if(cursor>=pages.size())cursor=0;var old=pages.get(cursor);
            var projects=new ArrayList<TerrainProject>(old.snapshots.size());
            for(var snapshot:old.snapshots){var p=live.get(snapshot.project.id);if(p==null){cursor++;return false;}projects.add(p);}
            if(old.matches(projects)){cursor++;return false;}
            if (!mayEncode || !PREPARING.compareAndSet(false, true)) return false;
            try {
                var page=buildPage(projects,true);pages.set(cursor++,page);encodedPages++;
                for(var snapshot:old.snapshots)if(live.get(snapshot.project.id)!=snapshot.project)records.remove(snapshot.project,snapshot);
                var captured = page.parts;
                net.minecraft.Util.backgroundExecutor().execute(() -> {
                    try { for (var part : captured) part.bytes(); }
                    finally { PREPARING.set(false); }
                });
                return true;
            } catch (RuntimeException | Error failure) {
                PREPARING.set(false);
                throw failure;
            }
        }
    }
    private static final java.util.concurrent.atomic.AtomicBoolean PREPARING = new java.util.concurrent.atomic.AtomicBoolean();
    @FunctionalInterface private interface MemberWriter {void write(DataOutputStream output)throws IOException;}
    private static byte[] encodeMember(MemberWriter writer){
        try(var bytes=new ByteArrayOutputStream()){
            try(var zip=new GZIPOutputStream(bytes){ {def.setLevel(Deflater.BEST_SPEED);} };
                var data=new DataOutputStream(new PageBuffer(zip))){writer.write(data);}
            return bytes.toByteArray();
        }catch(IOException failure){throw new UncheckedIOException("Could not encode terrain history record",failure);}
    }
    private static final Member END_MEMBER=new Member(out->out.writeByte(Tag.TAG_END), true);
    private static final class Preparation {int tick=-1,nextEncode,cursor;}
    private static final Map<net.minecraft.server.MinecraftServer,Preparation> PREPARATION=new WeakHashMap<>();
    public static void prepare(net.minecraft.server.level.ServerLevel level){
        if((level.getServer().getTickCount()&3)!=0)return;
        var states=new ArrayList<TerrainState>();for(var dimension:level.getServer().getAllLevels())for(var s:com.hkin.exiledsettlement.settlement.SettlementSavedData.get(dimension).settlements())if(!s.terrain().projectPages.pages.isEmpty())states.add(s.terrain());
        if(states.isEmpty())return;var clock=PREPARATION.computeIfAbsent(level.getServer(),s->new Preparation());int tick=level.getServer().getTickCount();
        if(clock.tick==tick)return;clock.tick=tick;var state=states.get(Math.floorMod(clock.cursor++,states.size()));
        // At most one page every four server ticks, and one expensive rebuild per second.
        if(state.projectPages.prepare(state.projects,tick>=clock.nextEncode))clock.nextEncode=tick+20;
    }
    private static CompoundTag encode(ListTag records){
        var root=new CompoundTag();root.put("Projects",records);
        try(var bytes=new ByteArrayOutputStream()){
            try(var zip=new GZIPOutputStream(bytes){ {def.setLevel(Deflater.BEST_SPEED);} };
                var data=new DataOutputStream(new PageBuffer(zip))){NbtIo.write(root,data);}
            var page=new CompoundTag();page.putInt("Count",records.size());page.putByteArray("Data",bytes.toByteArray());return page;
        }catch(IOException failure){throw new UncheckedIOException("Could not save terrain history batch",failure);}
    }
    /** Private to one synchronous page encoder. Avoid a lock per packed long
     * while keeping the same 8 KiB write boundaries and GZIP/NBT byte stream. */
    private static final class PageBuffer extends OutputStream {
        private final OutputStream target;private final byte[] buffer=new byte[8192];private int size;
        PageBuffer(OutputStream target){this.target=target;}
        private void drain() throws IOException {if(size>0){target.write(buffer,0,size);size=0;}}
        @Override public void write(int value) throws IOException {if(size==buffer.length)drain();buffer[size++]=(byte)value;}
        @Override public void write(byte[] source,int offset,int length) throws IOException {
            Objects.checkFromIndexSize(offset,length,source.length);
            if(length>=buffer.length){drain();target.write(source,offset,length);return;}
            if(length>buffer.length-size)drain();System.arraycopy(source,offset,buffer,size,length);size+=length;
        }
        @Override public void flush() throws IOException {drain();target.flush();}
        @Override public void close() throws IOException {try{flush();}finally{target.close();}}
    }
    public static ListTag decode(CompoundTag page){
        int count=page.getInt("Count");
        if(count<1 || count>PAGE_SIZE || !page.contains("Data",Tag.TAG_BYTE_ARRAY))throw new IllegalArgumentException("Invalid terrain history batch");
        try(var input=new ByteArrayInputStream(page.getByteArray("Data"));var zip=new GZIPInputStream(input);
            var data=new DataInputStream(new BufferedInputStream(zip))){
            var root=NbtIo.read(data,NbtAccounter.create(128L*1024*1024));
            // Reach EOF to validate the last member's trailer too. Reading only
            // the final NBT END can otherwise leave that CRC unchecked.
            if(data.read()!=-1)throw new IllegalArgumentException("Trailing terrain history data");
            var records=root.getList("Projects",Tag.TAG_COMPOUND);
            if(records.size()!=count)throw new IllegalArgumentException("Terrain history batch count mismatch");
            return records;
        }catch(IOException failure){throw new UncheckedIOException("Could not read terrain history batch",failure);}
    }
    public static void visit(CompoundTag source,Consumer<CompoundTag> consumer){visitPages(source,(page,records)->{for(int i=0;i<records.size();i++)consumer.accept(records.getCompound(i));});}
    private static void visitPages(CompoundTag source,java.util.function.BiConsumer<CompoundTag,ListTag> consumer){
        if(!source.contains("ProjectsEncoding")){
            var records=source.getList("Projects",Tag.TAG_COMPOUND);
            for(int from=0;from<records.size();from+=PAGE_SIZE){var batch=new ListTag();for(int i=from;i<Math.min(records.size(),from+PAGE_SIZE);i++)batch.add(records.getCompound(i));consumer.accept(null,batch);}
            return;
        }
        if(source.getInt("ProjectsEncoding")!=1 || !source.contains("ProjectPages",Tag.TAG_LIST))throw new IllegalArgumentException("Unsupported terrain history encoding");
        var pages=source.getList("ProjectPages",Tag.TAG_COMPOUND);int total=0;
        for(int i=0;i<pages.size();i++){var page=pages.getCompound(i);var records=decode(page);total+=records.size();consumer.accept(page,records);}
        if(total!=source.getInt("ProjectCount"))throw new IllegalArgumentException("Terrain history total count mismatch");
    }
    private TerrainProjectPages(){}
}
