package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.BuildingType;
import net.minecraft.core.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import java.util.*;

/** A saved public works order. It never registers a house or creates inventory. */
public final class TerrainProject {
    public record Step(BlockPos position, BlockState target, BlockState original) {
        public boolean fill() { return !target.isAir(); }
        public BlueprintPlacement placement() { return new BlueprintPlacement(position,target,fill()?target.getBlock().asItem():null,
                fill()?BlueprintPlacementMode.STRUCTURE:BlueprintPlacementMode.CLEARANCE); }
    }
    private int priceVersion=com.hkin.exiledsettlement.blueprint.CivilMaterials.VERSION;
    public boolean categoryPrice(){return priceVersion==com.hkin.exiledsettlement.blueprint.CivilMaterials.VERSION;}
    public net.minecraft.world.item.Item input(BlockState actual){
        return categoryPrice()?com.hkin.exiledsettlement.blueprint.CivilMaterials.charge(actual,bridge)
                :actual.getBlock().asItem();
    }
    public BlueprintPlacement placement(Step step){
        if(!categoryPrice() || !step.fill())return step.placement();
        return new BlueprintPlacement(step.position(),step.target(),input(step.target()),BlueprintPlacementMode.STRUCTURE);
    }

    public final UUID id;
    public final String name;
    public final BlockPos anchor;
    public List<Step> steps;
    /** List structure is always immutable; only exact BlockPos instances establish
     * deep immutability. Mutable positions and unknown subclasses keep their old
     * alias semantics and must still be checked value by value by derived caches. */
    private static final class GeometrySteps extends AbstractList<Step> implements RandomAccess {
        private final List<Step> values;
        private final boolean immutableGeometry;
        GeometrySteps(List<Step> source){
            values=List.copyOf(source);boolean immutable=true;
            for(var step:values)if(step.position()==null || step.position().getClass()!=BlockPos.class){immutable=false;break;}
            immutableGeometry=immutable;
        }
        @Override public Step get(int index){return values.get(index);}
        @Override public int size(){return values.size();}
        @Override public Step set(int index,Step value){throw new UnsupportedOperationException();}
        @Override public void add(int index,Step value){throw new UnsupportedOperationException();}
        @Override public boolean add(Step value){throw new UnsupportedOperationException();}
        @Override public boolean addAll(Collection<? extends Step> values){throw new UnsupportedOperationException();}
        @Override public boolean addAll(int index,Collection<? extends Step> values){throw new UnsupportedOperationException();}
        @Override public Step remove(int index){throw new UnsupportedOperationException();}
        @Override public boolean remove(Object value){throw new UnsupportedOperationException();}
        @Override public boolean removeAll(Collection<?> values){throw new UnsupportedOperationException();}
        @Override public boolean retainAll(Collection<?> values){throw new UnsupportedOperationException();}
        @Override public boolean removeIf(java.util.function.Predicate<? super Step> predicate){throw new UnsupportedOperationException();}
        @Override public void replaceAll(java.util.function.UnaryOperator<Step> operator){throw new UnsupportedOperationException();}
        @Override public void sort(Comparator<? super Step> comparator){throw new UnsupportedOperationException();}
        @Override public void clear(){throw new UnsupportedOperationException();}
        @Override protected void removeRange(int from,int to){throw new UnsupportedOperationException();}
    }
    boolean hasImmutableGeometry(){return steps instanceof GeometrySteps own && own.immutableGeometry;}
    public final Set<UUID> dependencies = new ProjectDependencies();
    public int cursor,workCursor,layoutVersion;
    private List<Step> orderedSource;private List<Integer> layerOrder;private int layerFrontier;
    public List<Integer> layerOrder(){if(orderedSource!=steps){var indices=new ArrayList<Integer>();for(int i=0;i<steps.size();i++)indices.add(i);indices.sort(Comparator.comparingInt((Integer i)->steps.get(i).fill()?1:0).thenComparingInt(i->steps.get(i).fill()?steps.get(i).position().getY():-steps.get(i).position().getY()).thenComparingInt(i->i));layerOrder=List.copyOf(indices);orderedSource=steps;layerFrontier=0;}return layerOrder;}
    public int layerFrontier(){var order=layerOrder();while(layerFrontier<order.size() && finished.get(order.get(layerFrontier)))layerFrontier++;return layerFrontier;}
    public void recordFill(int index,BlockState actual){if(steps.get(index).target().equals(actual))return;var copy=new ArrayList<>(steps);var old=copy.get(index);copy.set(index,new Step(old.position(),actual,old.original()));steps=new GeometrySteps(copy);template=null;geometryChanged.run();}

    public int stairLayoutVersion=1;
    public String connectionWarning="";
    public BlockPos escapeFor;
    public UUID escapingCitizen;
    public final BitSet finished=new BitSet();
    public final BitSet abandoned=new BitSet();
    public void abandon(int index){abandoned.set(index);mark(index);template=null;}
    public void advance(){while(cursor<steps.size() && finished.get(cursor))cursor++;}
    public void mark(int index){finished.set(index);advance();workChanged.run();}
    /** Real damage restores the order to the live publication index as well as clearing progress. */
    public void reopen(int index){finished.clear(index);cursor=Math.min(cursor,index);layerFrontier=0;completed=false;workChanged.run();}
    public int remaining(){return Math.max(0,steps.size()-cursor-finished.get(cursor,steps.size()).cardinality());}
    public boolean cancelled, completed, explicit, road;
    public UUID regionOwner;
    public boolean roadReclaim;
    public boolean publicGround;
    public boolean entranceAccess;
    public boolean bridge;
    public com.hkin.exiledsettlement.road.PlayerBridgePlan playerBridge;
    public boolean areaClearance;
    public boolean pitFill;
    public WetPitWork wetPit; // absent on historical stone-only orders
    public int bridgeReviewCursor;
    public final Set<BlockPos> bridgeBeams=new ProjectPositions(),bridgeAnchors=new ProjectPositions(),bridgeDeck=new ProjectPositions(),bridgeRails=new ProjectPositions();
    public final Set<BlockPos> bridgeOpenFaces=new ProjectPositions();
    Runnable geometryChanged=()->{};
    Runnable workChanged=()->{};
    /** Paid fills retired column by column; abandoning a target never creates payment evidence. */
    public final BitSet retiredPaid=new BitSet();
    public void retireColumn(BlockPos at){
        retirementRevision++;
        for(int i:indicesInColumn(at)){
            if(steps.get(i).fill() && finished.get(i) && !abandoned.get(i))retiredPaid.set(i);
            abandon(i);
        }
        ((GroundSurfaces)groundSurfaces).removeColumn(at);
        heightSuperseded=groundSurfaces.isEmpty();
    }
    /** Only a single, untouched, automatic surface can follow a revised grade.
     * Never rewrite earlier price formats, partial work or recorded materials. */
    public boolean unstartedRoadSurface(){
        if(!roadReclaim || !road || explicit || bridge || playerBridge!=null || !categoryPrice()
                || cancelled || completed || heightSuperseded || cursor!=0 || !finished.isEmpty()
                || !abandoned.isEmpty() || !retiredPaid.isEmpty() || steps.isEmpty() || steps.size()>2)return false;
        var removal=steps.getFirst();
        if(removal.fill() || !removal.position().equals(anchor))return false;
        if(steps.size()==1)return true;
        var fill=steps.getLast();
        return fill.position().equals(anchor) && fill.original().isAir()
                && (fill.target().is(Blocks.DIRT) || fill.target().is(Blocks.COBBLESTONE));
    }

    /** Preserve identity, ownership and the exact surveyed block on a change of intended use. */
    public boolean planRoadSurface(BlockState target){
        if(!unstartedRoadSurface() || steps.getLast().target().equals(target))return false;
        var first=steps.getFirst();
        steps=new GeometrySteps(target.isAir()?List.of(first)
                :List.of(first,new Step(anchor,target,Blocks.AIR.defaultBlockState())));
        workCursor=0;
        layerFrontier=0;
        template=null;
        positionIndices=null;
        geometryChanged.run();
        return true;
    }



    public void appendBridgeRepair(List<Step> extra){if(!bridge)throw new IllegalStateException("Not a bridge");var copy=new ArrayList<>(steps);copy.addAll(extra);steps=new GeometrySteps(copy);template=null;positionIndices=null;completed=false;geometryChanged.run();}
    public void appendFoundationSupport(List<Step> extra){if(bridge || extra.isEmpty())return;var copy=new ArrayList<>(steps);copy.addAll(extra);steps=new GeometrySteps(copy);template=null;positionIndices=null;completed=false;geometryChanged.run();}
    public void restorePlanningProgress(int savedCursor,BitSet done,BitSet ignored){cursor=savedCursor;finished.clear();finished.or(done);abandoned.clear();abandoned.or(ignored);layerFrontier=0;template=null;workChanged.run();}
    public boolean hasUnfinishedGroundColumn(){
        var pendingColumns=new HashSet<Long>();
        for(int i=cursor;i<steps.size();i++)if(!finished.get(i) && !abandoned.get(i)){
            var at=steps.get(i).position();pendingColumns.add(BlockPos.asLong(at.getX(),0,at.getZ()));
        }
        return groundSurfaces.stream().anyMatch(at->pendingColumns.contains(BlockPos.asLong(at.getX(),0,at.getZ())));
    }
    public int publicGroundVersion=PublicGroundService.HEIGHT_VERSION;
    public boolean heightSuperseded;
    public final Set<BlockPos> groundSurfaces=new GroundSurfaces();
    /** Same predicate as the original ordered surface scan, with a derived column index. */
    public boolean hasGroundSurfaceAtDifferentHeight(BlockPos at){return ((GroundSurfaces)groundSurfaces).differentHeight(at);}
    long groundSurfaceRevision(){return ((GroundSurfaces)groundSurfaces).revision;}
    // Derived synchronization stamps; never serialized or used as paid evidence.
    TerrainState indexedPublicEvidenceOwner;
    List<Step> indexedPublicEvidenceSource;
    long indexedGroundRevision=Long.MIN_VALUE;
    long retirementRevision,indexedRetirementRevision;
    private static final class GroundSurfaces extends AbstractSet<BlockPos> {
        long revision;
        // Loaded histories keep their immutable ordered base. Values contains
        // only appended entries; removed base entries stay masked on re-add.
        private final it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet values=new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet(0);
        private long[] frozen;
        private int[] sorted;
        private final BitSet removed=new BitSet();private int removedCount;
        void loadRaw(long[] raw){
            if(raw.length<64){for(long p:raw)add(BlockPos.of(p));return;}
            // Histories retain exact insertion order, but need no per-coordinate Java objects.
            frozen=new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet(raw).toLongArray();ensureSorted();revision++;
        }
        long[] array(){
            if(frozen==null)return values.toLongArray();
            if(removed.isEmpty()&&values.isEmpty())return frozen.clone();
            long[] result=new long[size()];int i=0,from=0;
            // Copy unchanged spans in original order; never hash every historical coordinate.
            while(from<frozen.length){int to=removed.nextSetBit(from);if(to<0)to=frozen.length;
                System.arraycopy(frozen,from,result,i,to-from);i+=to-from;from=removed.nextClearBit(to);}
            for(long p:values)result[i++]=p;return result;
        }
        private void ensureSorted(){if(sorted==null){sorted=new int[frozen.length];for(int i=0;i<sorted.length;i++)sorted[i]=i;
            it.unimi.dsi.fastutil.ints.IntArrays.quickSort(sorted,(a,b)->Long.compare(frozen[a],frozen[b]));}}
        private int baseIndex(long key){int low=0,high=sorted.length-1;while(low<=high){int mid=(low+high)>>>1;long value=frozen[sorted[mid]];
            if(value<key)low=mid+1;else if(value>key)high=mid-1;else return sorted[mid];}return -1;}
        private void removeBase(int index){if(!removed.get(index)){removed.set(index);removedCount++;}}
        private int firstFrozenColumn(BlockPos at){
            ensureSorted();long key=at.asLong()&~4095L;int low=0,high=sorted.length;
            while(low<high){int mid=(low+high)>>>1;if(frozen[sorted[mid]]<key)low=mid+1;else high=mid;}
            return low;
        }
        private it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap columns;
        private it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<it.unimi.dsi.fastutil.ints.IntSet> multipleHeights;
        private static long column(BlockPos at){return BlockPos.asLong(at.getX(),0,at.getZ());}
        private void index(BlockPos at){
            if(columns==null||at==null)return;long key=column(at);int y=at.getY(),before=columns.get(key);
            if(before==Integer.MIN_VALUE){columns.put(key,y);return;}
            if(before==y)return;
            if(multipleHeights==null)multipleHeights=new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
            var heights=multipleHeights.get(key);if(heights==null){heights=new it.unimi.dsi.fastutil.ints.IntOpenHashSet();heights.add(before);multipleHeights.put(key,heights);}heights.add(y);
        }
        private void unindex(BlockPos at){
            if(columns==null||at==null)return;long key=column(at);var heights=multipleHeights==null?null:multipleHeights.get(key);
            if(heights==null){columns.remove(key);return;}
            heights.remove(at.getY());if(heights.isEmpty()){columns.remove(key);multipleHeights.remove(key);}else{columns.put(key,heights.iterator().nextInt());if(heights.size()==1)multipleHeights.remove(key);}
        }
        @Override public int size(){return frozen!=null?frozen.length-removedCount+values.size():values.size();}
        @Override public boolean contains(Object at){
            if(!(at instanceof BlockPos p))return false;
            if(frozen==null)return values.contains(p.asLong());
            if(values.contains(p.asLong()))return true;int index=baseIndex(p.asLong());return index>=0&&!removed.get(index);
        }
        @Override public boolean add(BlockPos at){if(frozen!=null&&contains(at))return false;if(!values.add(at.asLong()))return false;revision++;if(frozen==null)index(at);return true;}
        @Override public boolean remove(Object at){if(!contains(at))return false;long key=((BlockPos)at).asLong();if(!values.remove(key)&&frozen!=null)removeBase(baseIndex(key));revision++;if(frozen==null)unindex((BlockPos)at);return true;}
        @Override public void clear(){if(!isEmpty())revision++;frozen=null;sorted=null;values.clear();removed.clear();removedCount=0;columns=null;multipleHeights=null;}
        @Override public Iterator<BlockPos> iterator(){
            if(frozen!=null){var snapshot=frozen;var added=values.iterator();return new Iterator<>(){
                int cursor,currentBase;BlockPos current;boolean fromBase;long expected=revision;
                private void check(){if(expected!=revision)throw new ConcurrentModificationException();}
                private void skip(){cursor=removed.nextClearBit(cursor);}
                public boolean hasNext(){check();skip();return cursor<snapshot.length||added.hasNext();}
                public BlockPos next(){check();skip();fromBase=cursor<snapshot.length;currentBase=cursor;return current=BlockPos.of(fromBase?snapshot[cursor++]:added.nextLong());}
                public void remove(){check();if(current==null)throw new IllegalStateException();if(fromBase)removeBase(currentBase);else added.remove();revision++;expected=revision;current=null;}
            };}
            var source=values.iterator();return new Iterator<>(){
            private BlockPos current;private long expected=revision;
            private void check(){if(expected!=revision)throw new ConcurrentModificationException();}
            public boolean hasNext(){check();return source.hasNext();}
            public BlockPos next(){check();return current=BlockPos.of(source.nextLong());}
            public void remove(){check();source.remove();revision++;expected=revision;unindex(current);}
        };}
        @Override public Spliterator<BlockPos> spliterator(){return Spliterators.spliterator(this,Spliterator.ORDERED|Spliterator.DISTINCT);}
        private void ensureColumns(){
            if(columns!=null)return;
            columns=new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();columns.defaultReturnValue(Integer.MIN_VALUE);
            for(var p:this)index(p);
        }
        void removeColumn(BlockPos at){
            if(frozen!=null){
                int from=firstFrozenColumn(at),to=from;long key=at.asLong()&~4095L;
                while(to<sorted.length&&(frozen[sorted[to]]&~4095L)==key)to++;
                // Base arrays stay immutable. Record only this column's removals.
                for(int i=from;i<to;i++)remove(BlockPos.of(frozen[sorted[i]]));
                for(long value:values.toLongArray())if((value&~4095L)==key)remove(BlockPos.of(value));return;
            }
            if(size()<32){removeIf(p->p.getX()==at.getX()&&p.getZ()==at.getZ());return;}
            ensureColumns();long key=column(at);int y=columns.get(key);if(y==Integer.MIN_VALUE)return;
            var heights=multipleHeights==null?null:multipleHeights.get(key);
            if(heights==null){remove(at.atY(y));return;}
            // Removing heights changes the derived set, so capture this column only.
            for(int height:heights.toIntArray())remove(at.atY(height));
        }
        boolean differentHeight(BlockPos at){
            if(frozen!=null){
                // A frozen history needs only packed binary search, not a second full hash index.
                int i=firstFrozenColumn(at);long key=at.asLong()&~4095L;
                for(;i<sorted.length&&(frozen[sorted[i]]&~4095L)==key;i++)if(frozen[sorted[i]]!=at.asLong()&&!removed.get(sorted[i]))return true;
                for(long value:values)if((value&~4095L)==key&&value!=at.asLong())return true;
                return false;
            }
            // Most historical orders contain one surface; do not allocate an index for them.
            if(columns==null&&size()<32)return stream().anyMatch(p->p.getX()==at.getX()&&p.getZ()==at.getZ()&&p.getY()!=at.getY());
            ensureColumns();
            long key=column(at);int y=columns.get(key);return y!=Integer.MIN_VALUE&&(y!=at.getY()||multipleHeights!=null&&multipleHeights.containsKey(key));
        }
    }
    public final Set<BlockPos> accessSurfaces=new ProjectPositions();
    private BuildingBlueprintTemplate template;
    private it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<List<Integer>> positionIndices;
    private int indexedMinY,indexedMaxY;
    public List<Integer> indices(BlockPos at){
        if(at==null)return List.of();
        if(positionIndices==null){indexedMinY=Integer.MAX_VALUE;indexedMaxY=Integer.MIN_VALUE;positionIndices=new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();for(int i=0;i<steps.size();i++){
            int y=steps.get(i).position().getY();indexedMinY=Math.min(indexedMinY,y);indexedMaxY=Math.max(indexedMaxY,y);
            long key=steps.get(i).position().asLong();var local=positionIndices.get(key);
            if(local==null){local=new it.unimi.dsi.fastutil.ints.IntArrayList(1);positionIndices.put(key,local);}local.add(i);
        }}return positionIndices.getOrDefault(at.asLong(),List.of());
    }
    /** Ordered step indices in just this column. Reuse the existing position
     * index and the bounded BlockPos height range instead of another per-column object graph. */
    public List<Integer> indicesInColumn(BlockPos at){
        var local=new ArrayList<Integer>();
        if(steps.size()<32){for(int i=0;i<steps.size();i++){var p=steps.get(i).position();if(p.getX()==at.getX()&&p.getZ()==at.getZ())local.add(i);}return local;}
        indices(at); // lazily constructs both the position index and its actual height bounds
        for(int y=indexedMinY;y<=indexedMaxY;y++)local.addAll(indices(at.atY(y)));
        local.sort(Integer::compare);return local;
    }
    /** Exact template targets in one column, including duplicate dig/fill positions. */
    public List<BlueprintPlacement> columnPlacements(BlockPos at){
        var targets=new LinkedHashMap<BlockPos,BlueprintPlacement>();
        for(int i:indicesInColumn(at))if(!abandoned.get(i)){var step=steps.get(i);targets.put(step.position(),placement(step));}
        return List.copyOf(targets.values());
    }
    public TerrainProject(UUID id,String name,BlockPos anchor,List<Step> steps) {
        this.id=id;this.name=name;this.anchor=anchor.immutable();this.steps=new GeometrySteps(steps);
    }
    public boolean done() { return cursor>=steps.size(); }

    /** A dig and a later fill can share a position. Only the last outstanding
     * action releases that position, irrespective of work in adjacent cells. */
    public boolean pendingAt(BlockPos at) {
        if (cancelled || completed || done()) return false;
        for (int i : indices(at))
            if (i >= cursor && !finished.get(i) && !abandoned.get(i)) return true;
        return false;
    }
    public Step next() { return done()?null:steps.get(cursor); }
    /** The compiled template's final target, without compiling unrelated columns. */
    public BlueprintPlacement placementAt(BlockPos at) {
        var local=indices(at);
        for(int n=local.size()-1;n>=0;n--){int i=local.get(n);if(!abandoned.get(i))return placement(steps.get(i));}
        return null;
    }
    public BuildingBlueprintTemplate template() {
        if(template!=null)return template;
        int minX=anchor.getX(),maxX=minX,minY=anchor.getY(),maxY=minY,minZ=anchor.getZ(),maxZ=minZ;
        Map<BlockPos,BlueprintPlacement> targets=new LinkedHashMap<>();
        for(int index=0;index<steps.size();index++) {if(abandoned.get(index))continue;var step=steps.get(index);var p=step.position();minX=Math.min(minX,p.getX());maxX=Math.max(maxX,p.getX());
            minY=Math.min(minY,p.getY());maxY=Math.max(maxY,p.getY());minZ=Math.min(minZ,p.getZ());maxZ=Math.max(maxZ,p.getZ());
            targets.put(p,placement(step));}
        template=new BuildingBlueprintTemplate(BuildingType.HOUSE,anchor,Direction.NORTH,maxX-minX+1,maxZ-minZ+1,maxY-minY+1,
                new BlockPos(minX,minY,minZ),new BlockPos(maxX,maxY,maxZ),0,List.copyOf(targets.values()),List.of()).asTerrainWork();
        return template;
    }
    public CompoundTag save() {
        return save(true);
    }
    CompoundTag saveMetadata(){return save(false);}
    CompoundTag saveFieldLayout(){
        var writer=new TerrainMetadata(new CompoundTag());
        writeFields(writer,false,true);
        return writer.tag;
    }
    CompoundTag saveStepFields(){
        var writer=new TerrainMetadata(new CompoundTag());
        writeStepFields(writer);
        return writer.tag;
    }
    LongArrayTag saveGroundSurfaces(){return new LongArrayTag(((GroundSurfaces)groundSurfaces).array());}
    private CompoundTag save(boolean geometry) {
        var writer=new TerrainMetadata(new CompoundTag());writeFields(writer,geometry,false);return writer.tag;
    }
    void visitMetadata(TerrainMetadata writer){writeFields(writer,false,false);}
    private void writeFields(TerrainMetadata t,boolean geometry,boolean fieldLayout) {
        // Optional fields preserve the existing public-project save format.
        t.putUUID("Id",id);t.putString("Name",name);t.putLong("Anchor",anchor.asLong());
        if(regionOwner!=null)t.putUUID("RegionOwner",regionOwner);
        if(playerBridge!=null)t.put("PlayerBridge",playerBridge.save());
        if(wetPit!=null)t.put("WetPit",wetPit.save());
        if(priceVersion!=0)t.putInt("TerrainPrice",priceVersion);
        t.putBoolean("PitFill",pitFill);t.putBoolean("Bridge",bridge);t.putBoolean("AreaClearance",areaClearance);t.putBoolean("EntranceAccess",entranceAccess);t.putInt("BridgeReviewCursor",bridgeReviewCursor);
        t.positions("BridgeBeams",bridgeBeams);t.positions("BridgeAnchors",bridgeAnchors);
        t.positions("BridgeDeck",bridgeDeck);t.positions("BridgeRails",bridgeRails);
        t.positions("BridgeOpenFaces",bridgeOpenFaces);
        if(escapeFor!=null)t.putLong("EscapeFor",escapeFor.asLong());if(escapingCitizen!=null)t.putUUID("EscapingCitizen",escapingCitizen);
        t.putInt("PublicGroundVersion",publicGroundVersion);t.putBoolean("HeightSuperseded",heightSuperseded);
        if(geometry)t.put("GroundSurfaces",saveGroundSurfaces());
        else if(fieldLayout)t.put("GroundSurfaces",ByteTag.ZERO);
        t.putBoolean("PublicGround",publicGround);t.putBoolean("RoadReclaim",roadReclaim);t.positions("AccessSurfaces",accessSurfaces);
        t.putInt("Version",4);t.putInt("LayoutVersion",layoutVersion);t.putInt("StairLayoutVersion",stairLayoutVersion);t.putString("ConnectionWarning",connectionWarning);t.bits("Finished",finished);t.putInt("WorkCursor",workCursor);t.putInt("Cursor",cursor);t.putBoolean("Cancelled",cancelled);t.putBoolean("Completed",completed);t.putBoolean("Explicit",explicit);t.putBoolean("Road",road);
        // Preserve every ordered step and actual paid material, but store each
        // repeated block state once. Vanilla save snapshots deep-copy NBT; two
        // nested block-state compounds per step made long histories exhaust
        // the heap even though only a small frontier was still being worked.
        t.bits("Abandoned",abandoned);t.bits("RetiredPaid",retiredPaid);
        if(geometry)writeStepFields(t);
        else if(fieldLayout){
            // Reserve the usual insertion points so vanilla writes every field in its original order.
            for(String key:STEP_FIELDS)t.put(key,ByteTag.ZERO);
        }
        t.dependencies(dependencies);
    }
    static final List<String> STEP_FIELDS=List.of("StepPalette","StepPositions","StepTargets","StepOriginals");
    private void writeStepFields(TerrainMetadata t) {
        var palette=new LinkedHashMap<BlockState,Integer>();var states=new ListTag();
        long[] positions=new long[steps.size()];int[] targets=new int[steps.size()],originals=new int[steps.size()];
        for(int i=0;i<steps.size();i++){
            var step=steps.get(i);positions[i]=step.position().asLong();
            targets[i]=palette.computeIfAbsent(step.target(),state->{states.add(NbtUtils.writeBlockState(state));return palette.size();});
            originals[i]=palette.computeIfAbsent(step.original(),state->{states.add(NbtUtils.writeBlockState(state));return palette.size();});
        }
        t.put("StepPalette",states);t.putLongArray("StepPositions",positions);t.putIntArray("StepTargets",targets);t.putIntArray("StepOriginals",originals);
    }
    public static TerrainProject load(CompoundTag t) {
        if(t.getInt("Version")>4)throw new IllegalArgumentException("Unsupported terrain work version");
        var steps=new ArrayList<Step>();
        if(t.getInt("Version")==4){
            var encoded=t.getList("StepPalette",Tag.TAG_COMPOUND);var palette=new ArrayList<BlockState>();
            for(int i=0;i<encoded.size();i++)palette.add(NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(),encoded.getCompound(i)));
            var positions=t.getLongArray("StepPositions");var targets=t.getIntArray("StepTargets");var originals=t.getIntArray("StepOriginals");
            if(targets.length!=positions.length || originals.length!=positions.length)throw new IllegalArgumentException("Terrain step array length mismatch");
            for(int i=0;i<positions.length;i++){
                if(targets[i]<0 || targets[i]>=palette.size() || originals[i]<0 || originals[i]>=palette.size())throw new IllegalArgumentException("Terrain step palette index invalid");
                steps.add(new Step(BlockPos.of(positions[i]),palette.get(targets[i]),palette.get(originals[i])));
            }
        }else{
        var list=t.getList("Steps",Tag.TAG_COMPOUND);
        if(t.contains("Pages")){list=new ListTag();var pages=t.getList("Pages",Tag.TAG_COMPOUND);for(int i=0;i<pages.size();i++)list.addAll(pages.getCompound(i).getList("Steps",Tag.TAG_COMPOUND));}
        for(int i=0;i<list.size();i++){var a=list.getCompound(i);steps.add(new Step(BlockPos.of(a.getLong("At")),
                NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(),a.getCompound("Target")),
                NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(),a.getCompound("Original"))));}
        }
        var p=new TerrainProject(t.getUUID("Id"),t.getString("Name"),BlockPos.of(t.getLong("Anchor")),steps);
        p.priceVersion=t.getInt("TerrainPrice");
        if(t.hasUUID("RegionOwner"))p.regionOwner=t.getUUID("RegionOwner");
        p.pitFill=t.getBoolean("PitFill");p.bridge=t.getBoolean("Bridge");p.areaClearance=t.getBoolean("AreaClearance");p.bridgeReviewCursor=Math.max(0,t.getInt("BridgeReviewCursor"));
        for(long at:t.getLongArray("BridgeBeams"))p.bridgeBeams.add(BlockPos.of(at));for(long at:t.getLongArray("BridgeAnchors"))p.bridgeAnchors.add(BlockPos.of(at));
        for(long at:t.getLongArray("BridgeDeck"))p.bridgeDeck.add(BlockPos.of(at));for(long at:t.getLongArray("BridgeRails"))p.bridgeRails.add(BlockPos.of(at));
        for(long at:t.getLongArray("BridgeOpenFaces"))p.bridgeOpenFaces.add(BlockPos.of(at));
        p.stairLayoutVersion=t.getInt("StairLayoutVersion");
        if(t.contains("EscapeFor"))p.escapeFor=BlockPos.of(t.getLong("EscapeFor"));if(t.hasUUID("EscapingCitizen"))p.escapingCitizen=t.getUUID("EscapingCitizen");
        p.publicGround=t.getBoolean("PublicGround");p.entranceAccess=t.getBoolean("EntranceAccess");p.roadReclaim=t.getBoolean("RoadReclaim");for(long at:t.getLongArray("AccessSurfaces"))p.accessSurfaces.add(BlockPos.of(at));
        p.publicGroundVersion=t.contains("PublicGroundVersion")?t.getInt("PublicGroundVersion"):1;p.heightSuperseded=t.getBoolean("HeightSuperseded");
        ((GroundSurfaces)p.groundSurfaces).loadRaw(t.getLongArray("GroundSurfaces"));
        p.abandoned.or(BitSet.valueOf(t.getLongArray("Abandoned")));p.layoutVersion=t.getInt("LayoutVersion");p.connectionWarning=t.getString("ConnectionWarning");p.cursor=Math.clamp(t.getInt("Cursor"),0,steps.size());p.finished.or(BitSet.valueOf(t.getLongArray("Finished")));p.finished.set(0,p.cursor);p.workCursor=t.getInt("WorkCursor");p.advance();p.cancelled=t.getBoolean("Cancelled");p.completed=t.getBoolean("Completed");p.explicit=t.getBoolean("Explicit");p.road=t.getBoolean("Road");
        if(t.contains("WetPit"))p.wetPit=WetPitWork.load(p,t.getCompound("WetPit"));
        if(t.contains("PlayerBridge"))p.playerBridge=com.hkin.exiledsettlement.road.PlayerBridgePlan.load(t.getCompound("PlayerBridge"),p);
        p.retiredPaid.or(BitSet.valueOf(t.getLongArray("RetiredPaid")));
        var deps=t.getList("Dependencies",Tag.TAG_COMPOUND);for(int i=0;i<deps.size();i++)p.dependencies.add(deps.getCompound(i).getUUID("Id"));return p;
    }
}
