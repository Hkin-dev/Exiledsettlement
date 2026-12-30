package com.hkin.exiledsettlement.terrain;

import it.unimi.dsi.fastutil.longs.Long2DoubleLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.road.*;
import com.hkin.exiledsettlement.region.ProductionRegionService;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.nbt.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import java.util.*;

/** Surveys developed public ground. Only resident construction performs world edits. */
public final class PublicGroundService {
    public static final int HEIGHT_VERSION=13;
    private PublicGroundService() { }
    /** Runtime generation of mathematical heights; paid blocks are independent. */
    public static long roadPlanningRevision(SettlementRecord s){return s.terrain().publicGround.roadPlanningRevision;}
    public static void requestReview(SettlementRecord s){
        if(InstantTerrainService.batchActive(s)){
            var w=s.terrain().publicGround;w.reviewRequestRevision++;w.releasedConstraintReview=true;
            return;
        }
        s.terrain().publicGround.wallGround=com.hkin.exiledsettlement.fortification.FortificationGroundContract.around(s);
        if(com.hkin.exiledsettlement.debug.SaveAcceptanceService.enabled()){
            var w=s.terrain().publicGround;
            String caller=StackWalker.getInstance().walk(frames->frames.skip(1).findFirst().map(f->f.getClassName()+"."+f.getMethodName()).orElse("unknown"));
            com.hkin.exiledsettlement.ExiledSettlementMod.LOGGER.info("Public ground review: settlement={}, phase={}, cursor={}, caller={}",s.id(),w.phase,w.cursor,caller);
        }
        AutoRoadPlanner.invalidateOptional(s);PublicRoadIntegration.reset(s);var w=s.terrain().publicGround;w.signature=Long.MIN_VALUE;w.nextReview=0;w.phase=0;w.roadsIntegrated=false;
        w.releasedConstraintReview=false;w.roadPlanningRevision++;
    }
    /** Removing a temporary constraint does not invalidate its already safe solved plane. */
    public static void queueReleasedConstraintReview(SettlementRecord s){
        var w=s.terrain().publicGround;
        w.reviewRequestRevision++;
        if(w.phase==0)w.signature=Long.MIN_VALUE;
        else w.releasedConstraintReview=true;
    }
    /** A local edit queues a fresh survey after this transaction has published.
     * Keep the saved cursor: repeated player edits must not starve real work. */
    public static void queueSurfaceReview(SettlementRecord s,BlockPos at,boolean road){
        var w=s.terrain().publicGround;
        if(!road && !bounds(w,at.getX(),at.getZ()) && s.terrain().publicPlane(at)==null)return;
        // Ordinary edits change actual blocks, not the approved target heights.
        // Recheck only this column and its immediate support/connection neighbors.
        boolean queued=false;
        for(int dx=-1;dx<=1;dx++)for(int dz=-1;dz<=1;dz++){
            long k=key(at.getX()+dx,at.getZ()+dz);
            if(w.goals.containsKey(k)){w.dirtyColumns.add(k);queued=true;}
        }
        if(queued)w.reviewRequestRevision++;
        if(w.phase==0 && !w.dirtyColumns.isEmpty())w.nextReview=0;
    }
    public static boolean reviewQueued(SettlementRecord s){var w=s.terrain().publicGround;return w.releasedConstraintReview || !w.dirtyColumns.isEmpty();}
    static long reviewRequestRevision(SettlementRecord s){return s.terrain().publicGround.reviewRequestRevision;}
    record Rect(int x1,int z1,int x2,int z2,int margin) {
        boolean contains(int x,int z){return x>=x1-margin && x<=x2+margin && z>=z1-margin && z<=z2+margin;}
    }
    public static final class State {
        public int heightVersion=HEIGHT_VERSION;
        private Map<Long,Integer> wallGround;
        public long signature,nextReview,cursor;
        private long roadPlanningRevision;
        // Runtime notification sequence: observing an edit must not consume ordinary maintenance.
        private long reviewRequestRevision;
        // The building constraints captured by begin(), independent of mutable road rows.
        private long constraintSignature=Long.MIN_VALUE;
        public int phase,minX,minZ,maxX,maxZ,representative,waterCursor,planCursor;
        // Runtime deadline only: saved cursors describe work, never wall-clock time.
        long deadline=Long.MAX_VALUE;
        boolean instantSampling;
        boolean timeFor(int work){return work==0 || System.nanoTime()<deadline;}
        public boolean capacityPaused;
        public String status="等待勘察聚落公共空地";
        final List<Rect> footprints=new ArrayList<>();
        private Set<Long> footprintColumns;
        private boolean footprintAt(int x,int z){
            if(footprintColumns==null){
                footprintColumns=new HashSet<>();
                for(var r:footprints)for(int px=r.x1-r.margin;px<=r.x2+r.margin;px++)
                    for(int pz=r.z1-r.margin;pz<=r.z2+r.margin;pz++)footprintColumns.add(key(px,pz));
            }
            return footprintColumns.contains(key(x,z));
        }
        final Map<Long,Integer> anchors=new Long2ObjectLinkedOpenHashMap<>(),goals=new Long2ObjectLinkedOpenHashMap<>();
        final Map<Long,Integer> anchorRadii=new Long2ObjectLinkedOpenHashMap<>(),baselines=new Long2ObjectLinkedOpenHashMap<>();
        final List<Rect> buildings=new ArrayList<>();
        final Map<Long,Long> nearest=new Long2ObjectLinkedOpenHashMap<>();
        final Map<Long,Long> nearestRoad=new Long2ObjectLinkedOpenHashMap<>();
        final Map<Long,Integer> roadDistances=new Long2ObjectLinkedOpenHashMap<>();
        final Map<Long,Double> roadHeights=new Long2ObjectLinkedOpenHashMap<>();
        final Map<Long,Integer> distances=new Long2ObjectLinkedOpenHashMap<>(),barriers=new Long2ObjectLinkedOpenHashMap<>();
        final Map<Long,Double> heights=new Long2ObjectLinkedOpenHashMap<>(),nextHeights=new Long2ObjectLinkedOpenHashMap<>();
        final Long2DoubleLinkedOpenHashMap lower = new Long2DoubleLinkedOpenHashMap(), upper = new Long2DoubleLinkedOpenHashMap();
        final LongOpenHashSet queued = new LongOpenHashSet();
        int stableSweeps;
        boolean sourcesFinal,roadsIntegrated,releasedConstraintReview;
        int roadCursor;
        final Set<Long> integratedRoads=new LinkedHashSet<>(),roadGeneratedAnchors=new LinkedHashSet<>();
        double sweepChange;
        private List<Long> iterationKeys=List.of();
        private List<Long> publicationKeys=List.of();
        final Set<Long> dirtyColumns=new LinkedHashSet<>();
        boolean localPublication;
        // This is a cursor over the current solved plane. A restart recomputes
        // it from the remaining live orders; retirement is per column.
        private ArrayDeque<Obligation> outstanding;
        // During a restart the core and its surrounding work areas load
        // independently. A skipped live check is not an accepted grade.
        private final ArrayDeque<Obligation> unseen=new ArrayDeque<>();
        List<Long> publicationKeys(){
            if(localPublication)return publicationKeys;
            if(publicationKeys.size()!=goals.size()){
                // Preserve an in-progress old-order prefix; only unseen columns change order.
                var original=keys();int prefix=Math.clamp(planCursor,0,original.size());
                var ordered=new ArrayList<Long>(original.subList(0,prefix));
                ordered.addAll(PublicWorkAreas.interleave(original.subList(prefix,original.size())));
                publicationKeys=List.copyOf(ordered);
            }
            return publicationKeys;
        }
        List<Long> keys(){if(iterationKeys.size()!=goals.size())iterationKeys=List.copyOf(goals.keySet());return iterationKeys;}
        final Set<Long> mask=new LinkedHashSet<>(),outside=new LinkedHashSet<>(),wet=new LinkedHashSet<>(),openWater=new LinkedHashSet<>(),planned=new LinkedHashSet<>();
        final Set<Long> deferred=new LinkedHashSet<>();
        final ArrayDeque<Long> queue=new ArrayDeque<>();
        final Set<Long> seams=new LinkedHashSet<>(),seenSeams=new LinkedHashSet<>();
        final Map<Long,Direction> stairs=new LinkedHashMap<>();
        // Entire three-wide flights AND landings share one stable passage identity.
        final Map<Long,Long> passageGroups=new LinkedHashMap<>();
        long bestSeam;
        int bestDistance=Integer.MAX_VALUE;
        final Map<String,Integer> skipped=new LinkedHashMap<>();
        public CompoundTag save() {
            return PublicGroundSave.save(this, saveHeader());
        }

        public CompoundTag freezeForDisk() {
            return PublicGroundSave.freezeForDisk(this, saveHeader());
        }

        private CompoundTag saveHeader() {
            var t=new CompoundTag();t.putInt("Version",3);t.putInt("HeightVersion",heightVersion);t.putLong("Signature",signature);t.putLong("NextReview",nextReview);t.putLong("Cursor",cursor);
            t.putLong("ConstraintSignature",constraintSignature);
            t.putInt("StableSweeps",stableSweeps);t.putDouble("SweepChange",sweepChange);
            t.putBoolean("SourcesFinal",sourcesFinal);t.putBoolean("RoadsIntegrated",roadsIntegrated);t.putInt("RoadCursor",roadCursor);t.putLongArray("IntegratedRoads",array(integratedRoads));t.putLongArray("RoadGeneratedAnchors",array(roadGeneratedAnchors));
            t.putBoolean("ReleasedConstraintReview",releasedConstraintReview);
            t.putLongArray("PublicationKeys",array(publicationKeys));
            t.putLongArray("DirtyColumns",array(dirtyColumns));t.putBoolean("LocalPublication",localPublication);
            var bs=new ListTag();for(var r:buildings){var a=new CompoundTag();a.putIntArray("Bounds",new int[]{r.x1,r.z1,r.x2,r.z2});bs.add(a);}t.put("Buildings",bs);
            t.putInt("Phase",phase);t.putInt("MinX",minX);t.putInt("MinZ",minZ);t.putInt("MaxX",maxX);t.putInt("MaxZ",maxZ);t.putInt("Representative",representative);t.putInt("WaterCursor",waterCursor);t.putInt("PlanCursor",planCursor);t.putString("Status",status);
            var rs=new ListTag();for(var r:footprints){var a=new CompoundTag();a.putIntArray("Bounds",new int[]{r.x1,r.z1,r.x2,r.z2,r.margin});rs.add(a);}t.put("Footprints",rs);
            t.putLongArray("Mask",array(mask));t.putLongArray("Outside",array(outside));t.putLongArray("Wet",array(wet));t.putLongArray("OpenWater",array(openWater));t.putLongArray("Planned",array(planned));t.putLongArray("Queue",array(queue));
            t.putLongArray("Seams",array(seams));t.putLongArray("SeenSeams",array(seenSeams));t.putLong("BestSeam",bestSeam);t.putInt("BestDistance",bestDistance);
            t.putLongArray("Deferred",array(deferred));
            var stairTags=new ListTag();stairs.forEach((k,d)->{var a=new CompoundTag();a.putLong("Column",k);a.putString("Facing",d.getName());stairTags.add(a);});t.put("Stairs",stairTags);
            var errors=new CompoundTag();skipped.forEach(errors::putInt);t.put("Skipped",errors);return t;
        }
        public void load(CompoundTag t){
            wallGround=null;
            // Older snapshots may have acknowledged a building without capturing its anchors.
            constraintSignature=t.contains("ConstraintSignature")?t.getLong("ConstraintSignature"):Long.MIN_VALUE;
            heightVersion=t.contains("HeightVersion")?t.getInt("HeightVersion"):1;readPlanes(t.getList("AnchorRadii",10),anchorRadii);readPlanes(t.getList("Baselines",10),baselines);
            readPlanes(t.getList("Barriers",10),barriers);readPlanes(t.getList("Distances",10),distances);stableSweeps=t.getInt("StableSweeps");sweepChange=t.getDouble("SweepChange");
            var ns=t.getList("Nearest",10);for(int i=0;i<ns.size();i++){var a=ns.getCompound(i);nearest.put(a.getLong("Column"),a.getLong("Anchor"));}
            var roads=t.getList("NearestRoad",10);for(int i=0;i<roads.size();i++){var a=roads.getCompound(i);nearestRoad.put(a.getLong("Column"),a.getLong("Anchor"));}
            readPlanes(t.getList("RoadDistances",10),roadDistances);readHeights(t.getList("RoadHeights",10),roadHeights);
            sourcesFinal=t.getBoolean("SourcesFinal");roadsIntegrated=t.getBoolean("RoadsIntegrated");roadCursor=t.getInt("RoadCursor");readSet(t,"IntegratedRoads",integratedRoads);readSet(t,"RoadGeneratedAnchors",roadGeneratedAnchors);
            releasedConstraintReview=t.getBoolean("ReleasedConstraintReview");
            publicationKeys=java.util.Arrays.stream(t.getLongArray("PublicationKeys")).boxed().toList();
            readSet(t,"DirtyColumns",dirtyColumns);localPublication=t.getBoolean("LocalPublication");
            readHeights(t.getList("Heights",10),heights);readHeights(t.getList("NextHeights",10),nextHeights);
            readHeights(t.getList("Lower",10),lower);readHeights(t.getList("Upper",10),upper);
            var bs=t.getList("Buildings",10);for(int i=0;i<bs.size();i++){var a=bs.getCompound(i).getIntArray("Bounds");if(a.length==4)buildings.add(new Rect(a[0],a[1],a[2],a[3],0));}
            signature=t.getLong("Signature");nextReview=t.getLong("NextReview");cursor=t.getLong("Cursor");phase=t.getInt("Phase");minX=t.getInt("MinX");minZ=t.getInt("MinZ");maxX=t.getInt("MaxX");maxZ=t.getInt("MaxZ");representative=t.getInt("Representative");waterCursor=t.getInt("WaterCursor");planCursor=t.getInt("PlanCursor");if(t.contains("Status"))status=t.getString("Status");
            if(!t.contains("ConstraintSignature"))nextReview=0;
            var list=t.getList("Footprints",10);for(int i=0;i<list.size();i++){var a=list.getCompound(i).getIntArray("Bounds");if(a.length==5)footprints.add(new Rect(a[0],a[1],a[2],a[3],a[4]));}
            readPlanes(t.getList("Anchors",10),anchors);readPlanes(t.getList("Goals",10),goals);readSet(t,"Mask",mask);readSet(t,"Outside",outside);readSet(t,"Wet",wet);readSet(t,"OpenWater",openWater);readSet(t,"Planned",planned);for(long k:t.getLongArray("Queue"))queue.add(k);
            var errors=t.getCompound("Skipped");for(var k:errors.getAllKeys())skipped.put(k,errors.getInt(k));
            readSet(t,"Seams",seams);readSet(t,"SeenSeams",seenSeams);bestSeam=t.getLong("BestSeam");bestDistance=t.contains("BestDistance")?t.getInt("BestDistance"):Integer.MAX_VALUE;
            readSet(t,"Deferred",deferred);
            queued.addAll(queue);
            var stairTags=t.getList("Stairs",10);for(int i=0;i<stairTags.size();i++){var a=stairTags.getCompound(i);var d=Direction.byName(a.getString("Facing"));if(d!=null)stairs.put(a.getLong("Column"),d);}
            passageGroups.clear();var passageTags=t.getList("PassageGroups",10);for(int i=0;i<passageTags.size();i++){var a=passageTags.getCompound(i);passageGroups.put(a.getLong("Column"),a.getLong("Group"));}
        }
        private static void readHeights(ListTag list,Map<Long,Double> out){for(int i=0;i<list.size();i++){var a=list.getCompound(i);out.put(a.getLong("Column"),a.getDouble("Y"));}}
        private static void readPlanes(ListTag list,Map<Long,Integer> out){for(int i=0;i<list.size();i++){var a=list.getCompound(i);out.put(a.getLong("Column"),a.getInt("Y"));}}
        private static long[] array(Collection<Long> values){return values.stream().mapToLong(Long::longValue).toArray();}
        private static void readSet(CompoundTag t,String name,Set<Long> out){for(long k:t.getLongArray(name))out.add(k);}
    }
    private static long key(int x,int z){return BlockPos.asLong(x,0,z);}
    private static boolean bounds(State w,int x,int z){return x>=w.minX && x<=w.maxX && z>=w.minZ && z<=w.maxZ;}
    static long constraintSignature(SettlementRecord s){
        long h=Objects.hash(s.corePosition(),TerrainConfig.PUBLIC_CHECKPOINT_WEIGHT.get(),TerrainConfig.PUBLIC_ROAD_WEIGHT.get(),TerrainConfig.PUBLIC_GRADE_RUN.get(),TerrainConfig.PUBLIC_CLIFF_RISE.get(),TerrainConfig.PUBLIC_MARGIN.get(),TerrainConfig.PUBLIC_GAP.get(),TerrainConfig.PUBLIC_EDGE_DROP.get());for(var b:s.buildings())if(b.active() && !b.demolitionQueued())h=31*h+Objects.hash(b.id(),b.minCorner(),b.maxCorner(),regionSignature(b.region()),siteSignature(b.productionSite()));
        for(var b:s.formalBlueprints())if(!b.cancellationQueued()){var t=BlueprintTemplates.create(b);h=31*h+Objects.hash(b.id(),t.minCorner(),t.maxCorner(),regionSignature(b.region()),siteSignature(b.productionSite()));}
        for(var b:s.buildings())if(b.active()&&!b.demolitionQueued()&&com.hkin.exiledsettlement.fortification.FortificationService.type(b.type()))
            h=31*h+Objects.hash(com.hkin.exiledsettlement.fortification.FortificationGroundContract.VERSION,com.hkin.exiledsettlement.fortification.FortificationGroundContract.feet(BlueprintTemplates.createForBuilding(b)));
        for(var b:s.formalBlueprints())if(!b.cancellationQueued()&&com.hkin.exiledsettlement.fortification.FortificationService.type(b.type()))
            h=31*h+Objects.hash(com.hkin.exiledsettlement.fortification.FortificationGroundContract.VERSION,com.hkin.exiledsettlement.fortification.FortificationGroundContract.feet(BlueprintTemplates.create(b)));
        var landings=BridgeRoadConnections.landings(s);
        if(!landings.isEmpty())h=31*h+BridgeBankGrading.VERSION;
        for(var landing:landings)h=31*h+landing.asLong();
        return h;
    }
    private static long signature(ServerLevel level,SettlementRecord s){
        long h=constraintSignature(s);
        for(var r:s.autoRoads().routes.values())if(!r.suppressed && !r.p0Invalidated)for(var p:r.cells)h=31*h+key(p.getX(),p.getZ());
        for(var p:RoadSpaceData.get(level).decorationPositions())if(s.contains(p) && level.hasChunkAt(p) && fixedRoad(level,s,p)){
            h=31*h+p.asLong();var actual=level.getBlockState(p);
            if(actual.getBlock() instanceof StairBlock || actual.getBlock() instanceof SlabBlock)
                h=31*h+actual.toString().hashCode();
        }
        return h;
    }
    /** Current inputs for the continuous debug owner; includes elevation and shape, not just X/Z. */
    static long inputSignature(ServerLevel level,SettlementRecord s){
        long h=signature(level,s);
        for(var r:s.autoRoads().routes.values())h=31*h+Objects.hash(r.building,r.entrance,r.cells,r.centerline,r.suppressed,r.p0Invalidated);
        return h;
    }
    /** An unchanged-layout repair republishes the same solved plane, not a new survey. */
    static void acknowledgeInstantRepair(ServerLevel level,SettlementRecord s){
        var w=s.terrain().publicGround;
        w.signature=signature(level,s);w.constraintSignature=constraintSignature(s);w.roadsIntegrated=true;
    }
    /** Fixed road grades constrain their surroundings; exclusive automatic roads follow the shared plane. */
    public static boolean fixedRoad(ServerLevel level,SettlementRecord s,BlockPos p){
        var roads=RoadSpaceData.get(level);
        return com.hkin.exiledsettlement.road.AdaptiveRoadService.walkSurface(level,p)
                && (roads.manual(p) || roads.levelAt(p)>1 || com.hkin.exiledsettlement.road.PlayerRoadEdits.retained(level,p)
                    || com.hkin.exiledsettlement.road.AdaptiveRoadService.fixedPassage(level,s,p));
    }
    private static int regionSignature(com.hkin.exiledsettlement.region.ProductionRegion r) {
        return r==null?0:Objects.hash(r.surveyed,r.planeY(),r.cells.keySet());
    }
    private static int siteSignature(com.hkin.exiledsettlement.region.ProductionSiteSnapshot site) {
        return site==null?0:Objects.hash(site.planeY(),site.cells().stream().map(c->c.ground()).collect(java.util.stream.Collectors.toSet()));
    }
    private static void addAnchor(State w,long k,int y) {
        if(w.barriers.getOrDefault(k,0)==15)return;
        var previous=w.anchors.putIfAbsent(k,y);
        if(previous!=null && previous!=y){w.anchors.remove(k);w.barriers.put(k,15);}
    }
    /** Exact membership and its eight-neighbor ring; merged notches remain public ground. */
    static void regionCheckpoints(State w,com.hkin.exiledsettlement.region.ProductionRegion r) {
        if(r==null || !r.surveyed || r.cells.isEmpty())return;
        var footprint=new HashSet<Long>(r.cells.keySet());
        for(long k:r.cells.keySet()) {
            var p=BlockPos.of(k);
            for(int dx=-1;dx<=1;dx++)for(int dz=-1;dz<=1;dz++) {
                long n=key(p.getX()+dx,p.getZ()+dz);
                if(!r.cells.containsKey(n)){footprint.add(n);addAnchor(w,n,r.planeY());}
            }
        }
        // Row runs keep the persisted mask compact without filling missing production cells.
        var rows=new TreeMap<Integer,SortedSet<Integer>>();
        for(long k:footprint){var p=BlockPos.of(k);rows.computeIfAbsent(p.getZ(),z->new TreeSet<>()).add(p.getX());}
        rows.forEach((z,xs)->{int start=xs.first(),last=start;for(int x:xs){if(x>last+1){w.footprints.add(new Rect(start,z,last,z,0));start=x;}last=x;}w.footprints.add(new Rect(start,z,last,z,0));});
        w.buildings.add(new Rect(r.min().getX(),r.min().getZ(),r.max().getX(),r.max().getZ(),0));
        w.footprintColumns=null;
    }
    /** Frozen workplaces constrain only their outside ring; productive columns remain protected. */
    private static void siteCheckpoints(State w,com.hkin.exiledsettlement.region.ProductionSiteSnapshot site) {
        if(site.cells().isEmpty())return;
        var membership=new HashSet<Long>();for(var c:site.cells())membership.add(key(c.ground().getX(),c.ground().getZ()));
        var footprint=new HashSet<Long>(membership);
        for(long k:membership){var p=BlockPos.of(k);for(int dx=-1;dx<=1;dx++)for(int dz=-1;dz<=1;dz++){
            long n=key(p.getX()+dx,p.getZ()+dz);if(!membership.contains(n)){footprint.add(n);addAnchor(w,n,site.planeY());}
        }}
        var rows=new TreeMap<Integer,SortedSet<Integer>>();
        for(long k:footprint){var p=BlockPos.of(k);rows.computeIfAbsent(p.getZ(),z->new TreeSet<>()).add(p.getX());}
        rows.forEach((z,xs)->{int start=xs.first(),last=start;for(int x:xs){if(x>last+1){w.footprints.add(new Rect(start,z,last,z,0));start=x;}last=x;}w.footprints.add(new Rect(start,z,last,z,0));});
        var t=site.template();w.buildings.add(new Rect(t.minCorner().getX(),t.minCorner().getZ(),t.maxCorner().getX(),t.maxCorner().getZ(),0));
        w.footprintColumns=null;
    }
    private record HouseLayout(BuildingType type,int version,Direction facing) {}
    private record HouseGround(BlockPos min,BlockPos max,int entranceY,List<BlockPos> stairs) {}
    private static final Map<HouseLayout,HouseGround> HOUSE_GROUND=new HashMap<>();

    private static boolean fixedFootprint(SettlementRecord s, BuildingRecord b){
        return b.active() && !b.demolitionQueued() && b.region()==null && b.productionSite()==null
                && (!b.type().isDynamicArea() || BlueprintTemplates.fixedProduction(b.type(),b.templateVersion()))
                && !com.hkin.exiledsettlement.decoration.DecorationService.owned(s,b.id());
    }

    /** The player can survey a bridge before the first grading pass. Use
     * the exact same fixed perimeter as that pass, without publishing it. */
    public static Integer landingCheckpoint(SettlementRecord town, BlockPos port){
        Integer known=checkpointAt(town,port);
        if(known!=null || !town.terrain().enabled)return known;
        State nearby=null;
        for(var b:town.buildings()){
            var min=b.minCorner();var max=b.maxCorner();
            if(port.getX()<min.getX()-1 || port.getX()>max.getX()+1
                    || port.getZ()<min.getZ()-1 || port.getZ()>max.getZ()+1
                    || !fixedFootprint(town,b) || !BlueprintTemplates.hasTemplate(b))continue;
            if(nearby==null)nearby=new State();
            buildingCheckpoints(nearby,b);
        }
        return nearby==null?null:nearby.anchors.get(key(port.getX(),port.getZ()));
    }

    private static void buildingCheckpoints(State w,BuildingRecord building) {
        if(!BlueprintTemplates.hasReviewedHouseLayout(building)){
            checkpoints(w,BlueprintTemplates.createForBuilding(building));
            return;
        }
        var key=new HouseLayout(building.type(),building.templateVersion(),building.facing());
        var origin=building.position();
        var shape=HOUSE_GROUND.computeIfAbsent(key,ignored->{
            var t=BlueprintTemplates.createForBuilding(building);
            int ground=entranceGround(t);
            var stairs=new ArrayList<BlockPos>();
            for(var p:t.placements())if(entranceStair(t,p,ground))stairs.add(p.position().subtract(origin));
            return new HouseGround(t.minCorner().subtract(origin),t.maxCorner().subtract(origin),
                    ground-origin.getY(),List.copyOf(stairs));
        });
        for(var stair:shape.stairs()){
            var at=origin.offset(stair);
            w.anchors.put(key(at.getX(),at.getZ()),at.getY());
        }
        outsideRing(w,origin.offset(shape.min()),origin.offset(shape.max()),origin.getY()+shape.entranceY());
    }

    private static int entranceGround(BuildingBlueprintTemplate t) {
        return t.entrances().stream().mapToInt(e->e.position().getY()-1).min().orElse(t.anchor().getY()-1);
    }

    private static boolean entranceStair(BuildingBlueprintTemplate t,BlueprintPlacement p,int ground) {
        return p.position().getY()<=ground && p.state().getBlock() instanceof StairBlock
                && t.entrances().stream().anyMatch(e->e.position().distManhattan(p.position())<=8);
    }

    private static void checkpoints(State w,BuildingBlueprintTemplate t){
        if(com.hkin.exiledsettlement.fortification.FortificationService.type(t.type())){
            if(com.hkin.exiledsettlement.fortification.FortificationGroundContract.feet(t).size()<com.hkin.exiledsettlement.fortification.FortificationService.columns(t).size())
                skip(w,"旧城防部分构件缺少可靠墙脚基准，保留待处理");
            for(long key:com.hkin.exiledsettlement.fortification.FortificationService.columns(t)){
                var at=BlockPos.of(key);w.buildings.add(new Rect(at.getX(),at.getZ(),at.getX(),at.getZ(),0));
                w.footprints.add(new Rect(at.getX(),at.getZ(),at.getX(),at.getZ(),0));
            }
            if(t.type()==com.hkin.exiledsettlement.building.BuildingType.CITY_GATE)
                for(var e:t.entrances())addAnchor(w,key(e.position().getX(),e.position().getZ()),e.position().getY()-1);
            return;
        }
        int y=entranceGround(t);
        for(var placement:t.placements())if(entranceStair(t,placement,y))
            w.anchors.put(key(placement.position().getX(),placement.position().getZ()),placement.position().getY());
        outsideRing(w,t.minCorner(),t.maxCorner(),y);
    }
    private static void outsideRing(State w,BlockPos a,BlockPos b,int y) {
        w.buildings.add(new Rect(a.getX(),a.getZ(),b.getX(),b.getZ(),0));
        w.footprints.add(new Rect(a.getX(),a.getZ(),b.getX(),b.getZ(),TerrainConfig.PUBLIC_MARGIN.get()));
        for(int x=a.getX()-1;x<=b.getX()+1;x++)for(int z=a.getZ()-1;z<=b.getZ()+1;z++){
            if(x>=a.getX() && x<=b.getX() && z>=a.getZ() && z<=b.getZ())continue;
            addAnchor(w,key(x,z),y);
        }
    }
    private static void begin(ServerLevel level,SettlementRecord s,State w,long signature){
        w.roadPlanningRevision++;
        w.localPublication=false;w.dirtyColumns.clear();w.outstanding=null;
        w.constraintSignature=constraintSignature(s);
        AutoRoadPlanner.invalidateOptional(s);PublicRoadIntegration.reset(s);w.roadsIntegrated=false;w.roadCursor=0;w.integratedRoads.clear();w.roadGeneratedAnchors.clear();w.signature=signature;w.phase=1;w.cursor=0;w.waterCursor=0;w.planCursor=0;w.footprints.clear();w.anchors.clear();w.goals.clear();w.mask.clear();w.outside.clear();w.wet.clear();w.openWater.clear();w.planned.clear();w.queue.clear();w.skipped.clear();
        w.seams.clear();w.seenSeams.clear();w.stairs.clear();w.passageGroups.clear();w.bestDistance=Integer.MAX_VALUE;
        w.deferred.clear();w.footprintColumns=null;
        w.anchorRadii.clear();w.baselines.clear();
        w.nearestRoad.clear();w.roadDistances.clear();w.roadHeights.clear();
        w.buildings.clear();w.nearest.clear();w.distances.clear();w.barriers.clear();w.heights.clear();w.nextHeights.clear();w.lower.clear();w.upper.clear();w.queued.clear();w.iterationKeys=List.of();w.publicationKeys=List.of();w.stableSweeps=0;w.sweepChange=0;
        var core=s.corePosition();w.footprints.add(new Rect(core.getX(),core.getZ(),core.getX(),core.getZ(),6));w.anchors.put(key(core.getX(),core.getZ()),core.getY()-1);
        for(var b:s.buildings())if(fixedFootprint(s,b)) {
            if(!BlueprintTemplates.hasTemplate(b)) {
                w.footprints.add(new Rect(b.minCorner().getX(),b.minCorner().getZ(),b.maxCorner().getX(),b.maxCorner().getZ(),TerrainConfig.PUBLIC_MARGIN.get()));
                continue;
            }
            buildingCheckpoints(w,b);
        }
        for(var b:s.blueprints())if(b.terrainProject()==null && !b.cancellationQueued() && b.region()==null && b.productionSite()==null
                && (!b.type().isDynamicArea() || BlueprintTemplates.fixedProduction(b.type(),b.templateVersion())) && !com.hkin.exiledsettlement.decoration.DecorationService.owned(s,b.id()))checkpoints(w,BlueprintTemplates.create(b));
        var seenRegions=Collections.newSetFromMap(new IdentityHashMap<com.hkin.exiledsettlement.region.ProductionRegion,Boolean>());
        for(var b:s.buildings())if(b.active() && !b.demolitionQueued() && b.region()!=null && seenRegions.add(b.region()))regionCheckpoints(w,b.region());
        for(var b:s.formalBlueprints())if(!b.cancellationQueued() && b.region()!=null && seenRegions.add(b.region()))regionCheckpoints(w,b.region());
        var seenSites=Collections.newSetFromMap(new IdentityHashMap<com.hkin.exiledsettlement.region.ProductionSiteSnapshot,Boolean>());
        for(var b:s.buildings())if(b.active() && !b.demolitionQueued() && b.productionSite()!=null && seenSites.add(b.productionSite()))siteCheckpoints(w,b.productionSite());
        for(var b:s.formalBlueprints())if(!b.cancellationQueued() && b.productionSite()!=null && seenSites.add(b.productionSite()))siteCheckpoints(w,b.productionSite());
        for(var r:s.autoRoads().routes.values())if(!r.suppressed && !r.p0Invalidated)for(var p:r.cells)w.footprints.add(new Rect(p.getX(),p.getZ(),p.getX(),p.getZ(),4));
        // Both banks influence the public grade even before the road
        // search finishes. Do not draw a footprint between the two ends.
        for(var p:BridgeRoadConnections.landings(s))if(s.contains(p))
            w.footprints.add(new Rect(p.getX(),p.getZ(),p.getX(),p.getZ(),4));
        // Widen surveyed shoulders without changing exact protected workplace membership.
        for(var b:w.buildings)w.footprints.add(new Rect(b.x1,b.z1,b.x2,b.z2,TerrainConfig.PUBLIC_MARGIN.get()));
        w.wallGround=com.hkin.exiledsettlement.fortification.FortificationGroundContract.around(s);
        for(var route:s.autoRoads().routes.values())if(!route.manualBridge&&!AutoRoadService.fixedConstructionGrade(s,route)&&!route.suppressed
                &&route.cells.stream().anyMatch(p->{var y=w.wallGround.get(key(p.getX(),p.getZ()));return y!=null&&y!=p.getY();})){
            route.p0Invalidated=true;route.reviewAfter=0;route.status="旧路基会埋住城墙，保留实际方块与付费记录，等待按墙脚重新接路";
        }
        for(long k:w.wallGround.keySet()){var p=BlockPos.of(k);w.footprints.add(new Rect(p.getX(),p.getZ(),p.getX(),p.getZ(),0));}
        w.minX=w.footprints.stream().mapToInt(r->r.x1-r.margin).min().orElse(core.getX())-1;w.maxX=w.footprints.stream().mapToInt(r->r.x2+r.margin).max().orElse(core.getX())+1;
        w.minZ=w.footprints.stream().mapToInt(r->r.z1-r.margin).min().orElse(core.getZ())-1;w.maxZ=w.footprints.stream().mapToInt(r->r.z2+r.margin).max().orElse(core.getZ())+1;
        for(var p:RoadSpaceData.get(level).decorationPositions())if(bounds(w,p.getX(),p.getZ()) && level.hasChunkAt(p)
                && !com.hkin.exiledsettlement.road.BridgeService.column(s,p)
                && fixedRoad(level,s,p)){
            double surface=0;for(var side:Direction.Plane.HORIZONTAL)surface+=com.hkin.exiledsettlement.road.RoadSurfaceProfile.edgeHeight(level,p,level.getBlockState(p),side)-1;
            w.roadHeights.put(key(p.getX(),p.getZ()),surface/4);
            if(!fixedRoad(level,s,p))continue;
            long k=key(p.getX(),p.getZ());var previous=w.anchors.putIfAbsent(k,p.getY());
            if(previous!=null && previous!=p.getY())skip(w,"固定道路与建筑外圈标高冲突");
            var state=level.getBlockState(p);
            if(state.getBlock() instanceof StairBlock || state.getBlock() instanceof SlabBlock)
                for(var d:Direction.Plane.HORIZONTAL){var n=p.relative(d);
                    if(!bounds(w,n.getX(),n.getZ()) || RoadSpaceData.get(level).columnHeight(n)!=null)continue;
                    int landing=com.hkin.exiledsettlement.road.RoadSurfaceProfile.landingGround(level,p,d);
                    var old=w.anchors.putIfAbsent(key(n.getX(),n.getZ()),landing);
                    if(old!=null && old!=landing)skip(w,"台阶方向落脚面与固定地坪冲突");
                }
        }
        pinConstructionGrades(s,w);
        for(var project:s.terrain().projects.values())if(project.escapeFor!=null && !project.cancelled)
            for(var p:project.accessSurfaces)w.anchors.put(key(p.getX(),p.getZ()),p.getY());
        var wallGrades=new HashMap<>(w.wallGround);
        for(var e:w.wallGround.entrySet()){
            var p=BlockPos.of(e.getKey()).atY(e.getValue());
            if(InstantTerrainService.reserved(s,p)){wallGrades.remove(e.getKey());skip(w,"墙脚过渡与已登记设施冲突，保留设施");continue;}
            var road=RoadSpaceData.get(level).columnHeight(p);
            if(road!=null && road!=p.getY() && fixedRoad(level,s,p.atY(road))){wallGrades.remove(e.getKey());skip(w,"墙脚与固定道路高度冲突，需调整连接");continue;}
            w.anchors.put(e.getKey(),e.getValue());w.barriers.remove(e.getKey());
            if(w.roadHeights.containsKey(e.getKey()))w.roadHeights.put(e.getKey(),(double)e.getValue());
        }
        w.wallGround=Map.copyOf(wallGrades);
        w.representative=core.getY()-1;w.status="正在固定建筑外圈一格检查点并识别内部空地";
    }
    static void pinConstructionGrades(SettlementRecord s,State w){
        for(var r:s.autoRoads().routes.values())if(AutoRoadService.fixedConstructionGrade(s,r))for(var p:r.cells){
            long k=key(p.getX(),p.getZ());w.anchors.putIfAbsent(k,p.getY());w.roadHeights.put(k,(double)p.getY());
        }
        for(var p:BridgeRoadConnections.landings(s)){
            long k=key(p.getX(),p.getZ());
            if(bounds(w,p.getX(),p.getZ()) && s.contains(p) && !BridgeService.column(s,p)){
                var pinned=w.anchors.putIfAbsent(k,p.getY());
                if(pinned==null || pinned==p.getY())w.roadHeights.put(k,(double)p.getY());
            }
        }
    }
    public static boolean planningTickDue(long tick,int phase){
        return phase!=0 || tick%10==0;
    }
    private static boolean migrate(SettlementRecord s,State w){
        int migrated=0;
        for(var project:s.terrain().migrationCandidates())if(!project.cancelled && (project.publicGround && project.publicGroundVersion<HEIGHT_VERSION
                || !project.road && !project.explicit && (project.layoutVersion>0 || project.name.startsWith("修整 · ")) && project.layoutVersion<TerrainService.LAYOUT_VERSION
                    && project.dependencies.stream().noneMatch(id->{var b=s.blueprint(id);return b!=null && !b.cancellationQueued() && b.terrainProject()==null;}))){
            project.heightSuperseded=true;project.cancelled=true;s.terrain().index(project);
            w.heightVersion=1;
            var site=s.blueprint(project.id);if(site!=null)site.queueCancellation();
            w.status="正在停止旧碎片高度目标，保留实际施工记录供居民修整";
            if(++migrated>=16)return true;
        }
        if(migrated>0)return true;
        if(w.heightVersion<HEIGHT_VERSION){w.heightVersion=HEIGHT_VERSION;w.phase=0;w.signature=Long.MIN_VALUE;w.nextReview=0;}
        return false;
    }
    public static void tick(ServerLevel level,SettlementRecord s){
        if(!s.active() || s.community().evacuation || !level.hasChunkAt(s.corePosition()))return;
        if(InstantTerrainService.enabled(level,s)){
            InstantTerrainService.tick(level,s);
            return;
        }
        int evolve=com.hkin.exiledsettlement.debug.TerrainEvolveDebugService.multiplier(level,s);
        int multiplier=Math.max(evolve,com.hkin.exiledsettlement.debug.TerrainComputeDebugService.multiplier(level,s));
        long now=System.nanoTime(), budget=com.hkin.exiledsettlement.debug.TerrainComputeDebugService.budgetNanos(multiplier);
        // One shared soft budget; reserve half for physical work while evolution is enabled.
        if(s.terrain().enabled && !s.terrain().publicPaused && planningTickDue(level.getGameTime(),s.terrain().publicGround.phase))
            planTick(level,s,multiplier,now+(evolve>0?budget/2:budget));
        com.hkin.exiledsettlement.debug.TerrainEvolveDebugService.tick(level,s,now+budget);
    }
    /** Explicit test-world command: run the complete solve without scheduler/admission slices. */
    static void solveInstant(ServerLevel level,SettlementRecord s){
        var w=s.terrain().publicGround;
        w.heightVersion=HEIGHT_VERSION;
        begin(level,s,w,signature(level,s));
        for(int x=(w.minX-8)>>4;x<=(w.maxX+8)>>4;x++)
            for(int z=(w.minZ-8)>>4;z<=(w.maxZ+8)>>4;z++)level.getChunk(x,z);
        w.deadline=Long.MAX_VALUE;
        while(w.phase!=5 || !w.roadsIntegrated)advancePlanning(level,s,Long.MAX_VALUE);
    }
    /** Resumable equivalent of the instant solver; unknown chunks remain deferred. */
    static void beginInstantBatch(ServerLevel level,SettlementRecord s){
        s.terrain().publicGround.heightVersion=HEIGHT_VERSION;
        begin(level,s,s.terrain().publicGround,signature(level,s));
    }
    static boolean advanceInstantBatch(ServerLevel level,SettlementRecord s,long deadline){
        var w=s.terrain().publicGround;w.deadline=deadline;w.instantSampling=false;
        try {
            while(w.phase!=5 || !w.roadsIntegrated){
                if(System.nanoTime()>=deadline)return false;
                advancePlanning(level,s,deadline);
            }
            return true;
        }finally{w.deadline=Long.MAX_VALUE;}
    }
    private static void planTick(ServerLevel level,SettlementRecord s,int multiplier,long deadline){
        int slices = (Math.floorMod(level.getDayTime(),24000L) >= 13000 ? TerrainConfig.NIGHT_PLANNING_SLICES.get() : 4)*multiplier;
        var w=s.terrain().publicGround;w.deadline=deadline;
        try {
        if(migrate(s,w)){SettlementSavedData.get(level).touch();return;}
        int worldSlices=0;
        for (int slice=0; slice<slices; slice++) {
            if(!planningTickDue(level.getGameTime(),s.terrain().publicGround.phase))break;
            int phase=w.phase;
            advancePlanning(level,s,deadline);
            // Default retains one world slice; the explicit debug multiplier
            // admits more slices under one shared soft deadline. No solver reset.
            if(phase<6 || w.phase<6)worldSlices++;
            if(worldSlices>=multiplier || System.nanoTime()>=deadline || w.phase==5 && w.capacityPaused || w.phase==0)break;
        }
        }finally{w.deadline=Long.MAX_VALUE;}
        if(s.terrain().surveys.isEmpty())s.terrain().status=s.terrain().publicGround.status;
    }
    private static void advancePlanning(ServerLevel level,SettlementRecord s,long deadline){
        var w=s.terrain().publicGround;long now=level.getGameTime();
        if(w.phase==0){
            if(committed(w) && (w.outstanding==null || !w.outstanding.isEmpty() || !w.unseen.isEmpty())){
                if(!reconcile(level,s,w))return;
            }
            if(now<w.nextReview)return;long hash=signature(level,s);
            if(hash==w.signature && w.constraintSignature==constraintSignature(s) && w.roadsIntegrated && !w.goals.isEmpty()
                    && w.deferred.stream().noneMatch(k->observable(level,BlockPos.of(k)))){
                // Geometry signatures do not describe current blocks. Recheck the committed
                // plane in bounded publication slices, without letting a new pothole lower it.
                w.phase=5;w.planCursor=0;w.outstanding=null;w.localPublication=!w.dirtyColumns.isEmpty();
                w.publicationKeys=w.localPublication?List.copyOf(w.dirtyColumns):List.of();w.dirtyColumns.clear();
                if(!w.localPublication)w.planned.clear();w.skipped.clear();
                w.status=w.localPublication?"正在复查局部地形变化":"正在复查既定公共地坪的实际缺口";
            }else{
                // Existing orders keep their own frozen targets; new development can be appended independently.
                begin(level,s,w,hash);
            }
        }
        if(w.phase==1)scan(level,s,w);
        else if(w.phase==2)outside(w);
        else if(w.phase==3)water(w);
        else if(w.phase==4)grade(level,s,w);
        else if(w.phase==5){if(!w.roadsIntegrated){w.phase=14;w.roadCursor=0;}else build(level,s,w);}
        else if(w.phase==14)integrateRoads(level,s,w,deadline);
        else if(w.phase==6)seams(w);
        else if(w.phase==7)passages(s,w);
        else if(w.phase==8)spread(w);
        else if(w.phase==9)divide(w);
        else if(w.phase==10)relax(w);
        else if(w.phase==11)envelopes(w);
        else if(w.phase==12)spreadRoads(w);
        else if(w.phase==13)initializeRoadRegions(w);
        if(w.phase==1 || w.phase==4){
            long total=((long)w.maxX-w.minX+1)*((long)w.maxZ-w.minZ+1);
            w.status=(w.phase==1?"正在识别公共空地：":"正在采样公共空地：")+w.cursor+"/"+total+"列";
        }
        else if(w.phase==11)w.status="正在核对固定地坪之间的实际缓坡空间：待核对 "+w.queue.size()+"列";
        else if(w.phase==10)w.status="正在收敛联合地坪：本轮 "+w.planCursor+"/"+w.goals.size()+"列，稳定检查 "+w.stableSweeps+"/2";
        else if(w.phase==8 || w.phase==12)w.status="正在传播检查点与道路高度：待核对 "+w.queue.size()+"列";
        else if(w.phase==13)w.status="正在初始化独立通路区域："+w.planCursor+"/"+w.goals.size()+"列";
        else if(w.phase==5 && w.roadsIntegrated && !w.capacityPaused)w.status=(w.localPublication?"正在复查局部地形：":"正在发布居民挖填工程：")+w.planCursor+"/"+w.publicationKeys().size()+"列";
        SettlementSavedData.get(level).touch();
    }
    private static void scan(ServerLevel level,SettlementRecord s,State w){
        long width=(long)w.maxX-w.minX+1,total=width*((long)w.maxZ-w.minZ+1);
        for(int budget=0;budget<TerrainConfig.PUBLIC_SCAN_COLUMNS.get() && w.cursor<total && w.timeFor(budget);budget++){
            int x=(int)(w.minX+w.cursor%width),z=(int)(w.minZ+w.cursor/width);var p=new BlockPos(x,0,z);
            if(!level.hasChunkAt(p)){w.deferred.add(key(x,z));w.cursor++;continue;}
            long k=key(x,z);if(w.footprintAt(x,z) || surrounded(w,x,z))w.mask.add(k);
            int y=level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z)-1;var at=p.atY(y);
            while(y>level.getMinBuildHeight() && (level.getBlockState(at).getBlock() instanceof BushBlock || level.getBlockState(at).is(Blocks.SNOW)) && level.getBlockState(at).getFluidState().isEmpty())at=p.atY(--y);
            if(TerrainService.replaceableWater(level.getBlockState(at))){w.wet.add(k);
                for(var b:s.buildings())if(b.active() && (b.type()==BuildingType.FISHING_HUT && b.position().distManhattan(at.atY(b.position().getY()))<=16
                        || (b.type().isDynamicArea() || b.type()==BuildingType.WELL || b.type()==BuildingType.LEISURE_GARDEN) && x>=b.minCorner().getX() && x<=b.maxCorner().getX() && z>=b.minCorner().getZ() && z<=b.maxCorner().getZ())){w.openWater.add(k);break;}
            }
            w.cursor++;
        }
        if(w.cursor<total)return;
        for(int x=w.minX;x<=w.maxX;x++){enqueueOutside(w,key(x,w.minZ));enqueueOutside(w,key(x,w.maxZ));}
        for(int z=w.minZ;z<=w.maxZ;z++){enqueueOutside(w,key(w.minX,z));enqueueOutside(w,key(w.maxX,z));}
        for(long k:w.deferred)enqueueOutside(w,k);
        w.phase=2;w.status="正在识别被建筑和道路围合的公共空地";
    }
    /** Facing edges include two-building courtyards; remote buildings do not enclose wilderness. */
    static boolean surrounded(State w,int x,int z){
        int reach=TerrainConfig.PUBLIC_GAP.get();
        var near=new ArrayList<Rect>();var angles=new ArrayList<Double>();
        for(var b:w.buildings){
            int dx=Math.max(0,Math.max(b.x1-x,x-b.x2)),dz=Math.max(0,Math.max(b.z1-z,z-b.z2));
            if(dx+dz>reach)continue;
            near.add(b);angles.add(Math.atan2((b.z1+b.z2)*.5-z,(b.x1+b.x2)*.5-x));
        }
        for(int i=0;i<near.size();i++)for(int j=i+1;j<near.size();j++){
            var a=near.get(i);var b=near.get(j);
            int gapX=Math.max(a.x1,b.x1)-Math.min(a.x2,b.x2)-1;
            int gapZ=Math.max(a.z1,b.z1)-Math.min(a.z2,b.z2)-1;
            if(gapX>=0 && gapX<=reach && x>Math.min(a.x2,b.x2) && x<Math.max(a.x1,b.x1)
                    && z>=Math.max(a.z1,b.z1)-2 && z<=Math.min(a.z2,b.z2)+2)return true;
            if(gapZ>=0 && gapZ<=reach && z>Math.min(a.z2,b.z2) && z<Math.max(a.z1,b.z1)
                    && x>=Math.max(a.x1,b.x1)-2 && x<=Math.min(a.x2,b.x2)+2)return true;
        }
        if(angles.size()<3)return false;
        angles.sort(Double::compare);double gap=angles.getFirst()+Math.PI*2-angles.getLast();
        for(int i=1;i<angles.size();i++)gap=Math.max(gap,angles.get(i)-angles.get(i-1));
        return gap<Math.PI-1e-9;
    }
    private static void enqueueOutside(State w,long k){if(!w.mask.contains(k) && w.outside.add(k))w.queue.add(k);}
    private static void outside(State w){
        for(int budget=0;budget<512 && !w.queue.isEmpty() && w.timeFor(budget);budget++){var p=BlockPos.of(w.queue.removeFirst());for(var d:Direction.Plane.HORIZONTAL){var n=p.relative(d);if(bounds(w,n.getX(),n.getZ()))enqueueOutside(w,n.asLong());}}
        if(!w.queue.isEmpty())return;
        // A connected wet component crossing the developed boundary remains a river/pond.
        w.queue.addAll(w.openWater);
        for(long k:w.wet){var p=BlockPos.of(k);boolean unknownEdge=false;for(var d:Direction.Plane.HORIZONTAL)if(w.deferred.contains(p.relative(d).asLong())){unknownEdge=true;break;}
            if((w.outside.contains(k) || unknownEdge) && w.openWater.add(k))w.queue.add(k);
        }
        w.phase=3;w.status="正在区分内部水坑与贯穿水体";
    }
    private static void water(State w){
        for(int budget=0;budget<512 && !w.queue.isEmpty() && w.timeFor(budget);budget++){var p=BlockPos.of(w.queue.removeFirst());for(var d:Direction.Plane.HORIZONTAL){long k=p.relative(d).asLong();if(w.wet.contains(k) && w.openWater.add(k))w.queue.add(k);}}
        if(w.queue.isEmpty()){w.phase=4;w.cursor=0;w.status="正在统一公共空地标高";}
    }
    public record ComplexityScan(int centerX,int centerZ,int radius,int excludedColumns,int unknownColumns,
                                 int missingTargets,int mismatchedColumns,int maximumHeightError,boolean planReady,
                                 GroundComplexity.Metrics actual,GroundComplexity.Metrics planned) { }
    /** Read current surfaces, not the historical pre-fill references used during surveying.
     * A bounded local diagnostic: at most 625 columns and 16 surface probes per column.
     * Never loads a chunk, moves an entity, or edits the plan/world. */
    public static ComplexityScan scanComplexity(ServerLevel level,SettlementRecord s,BlockPos center){
        var w=s.terrain().publicGround;var actual=new LinkedHashMap<Long,Integer>();var planned=new LinkedHashMap<Long,Integer>();
        int ignored=0,unknown=0,missing=0,mismatch=0,maxError=0,radius=12;
        for(int x=center.getX()-radius;x<=center.getX()+radius;x++)for(int z=center.getZ()-radius;z<=center.getZ()+radius;z++){
            long k=key(x,z);var at=new BlockPos(x,center.getY(),z);
            if(!level.hasChunkAt(at)){unknown++;continue;}
            if((!w.mask.contains(k) && !w.baselines.containsKey(k) && !w.goals.containsKey(k))
                    || w.outside.contains(k) || w.openWater.contains(k) || !excluded(level,s,at).isEmpty()
                    || w.anchors.containsKey(k) || w.stairs.containsKey(k) || roadColumn(level,s,at)){ignored++;continue;}
            int top=level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z)-1;
            Integer y=null;
            for(int depth=0;depth<16 && top-depth>=level.getMinBuildHeight();depth++){
                var p=at.atY(top-depth);var state=level.getBlockState(p);
                boolean paid=s.terrain().registeredPublicPaid(p,state)||s.terrain().supersededPaid(p,state);
                if(state.isAir() || TerrainService.soft(state) || TerrainSurface.barrier(state))continue;
                if(state.getFluidState().isEmpty() && TerrainSurface.ground(level,p)
                        && (natural(state)||state.is(Blocks.DIRT_PATH)||paid))y=p.getY();
                break;
            }
            if(y==null){unknown++;continue;}
            actual.put(k,y);Integer target=w.goals.get(k);
            if(target==null)missing++;else{planned.put(k,target);int error=Math.abs(y-target);if(error>0)mismatch++;maxError=Math.max(maxError,error);}
        }
        return new ComplexityScan(center.getX(),center.getZ(),radius,ignored,unknown,missing,mismatch,maxError,
                w.heightVersion==HEIGHT_VERSION && !w.goals.isEmpty() && w.roadsIntegrated && (w.phase==0||w.phase==5),
                GroundComplexity.measure(actual),GroundComplexity.measure(planned));
    }
    private static String excluded(ServerLevel level,SettlementRecord s,BlockPos p){
        if(InstantTerrainService.active(s))return InstantTerrainService.reserved(s,p)?"建筑或桥梁占地":"";
        if(com.hkin.exiledsettlement.road.BridgeService.column(s,p))return "桥梁保留河道与冻结高程";
        if(!s.contains(p) || s.community().danger(p) || s.decorations().forbidden(p))return "领地或禁放保护";
        if(p.getX()==s.corePosition().getX() && p.getZ()==s.corePosition().getZ())return "聚落核心";
        for(var b:s.buildings())if(b.active() && b.containsColumn(p))return "建筑、生产区域或水景";
        for(var b:s.formalBlueprints())if(!b.cancellationQueued() && b.containsColumn(p))return "建筑预留";
        if(FishingGround.inUse(level,s,p) && !roadColumn(level,s,p))return "保留渔屋水面与作业岸线";
        return "";
    }
    private static void skip(State w,String reason){w.skipped.merge(reason,1,Integer::sum);}
    private record Surface(int y,boolean wet) { }
    /** Terrain below upright barriers; recognising it never grants permission to clear them. */
    static int currentGround(ServerLevel level,BlockPos column){
        int y=level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,column.getX(),column.getZ())-1;
        while(y>=level.getMinBuildHeight()){
            var state=level.getBlockState(column.atY(y));
            if(!state.isAir() && !TerrainSurface.barrier(state) && !TerrainService.soft(state))return y;
            y--;
        }
        return level.getMinBuildHeight()-1;
    }
    /** Read terrain before superseded public fills; roofs and player facilities are not samples. */
    private static Surface reference(ServerLevel level,SettlementRecord s,int x,int z){
        var seed=new BlockPos(x,0,z);if(!level.hasChunkAt(seed))return null;
        if(InstantTerrainService.active(s)){
            int y=currentGround(level,seed);
            return y<level.getMinBuildHeight()?null:new Surface(y,TerrainService.replaceableWater(level.getBlockState(seed.atY(y))));
        }
        var originals=s.terrain().supersededOriginals.get(key(x,z));
        int top=level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z)-1;
        if(originals!=null)for(var e:originals.entrySet())if(!e.getValue().isAir())top=Math.max(top,e.getKey());
        for(int y=top;y>=level.getMinBuildHeight();y--){var p=seed.atY(y);var actual=level.getBlockState(p);
            if(!TerrainSurface.barrier(actual) && s.terrain().supersededChanged(p,actual) && !natural(actual))return null;
            var state=originals==null?actual:originals.getOrDefault(y,actual);
            if(state.isAir() || TerrainSurface.barrier(state) || TerrainService.soft(state) || com.hkin.exiledsettlement.citizen.ResidentTreeFelling.plannable(level,s,p))continue;
            if(TerrainService.replaceableWater(state))return new Surface(y,true);
            if(TerrainSurface.ground(level,p,state) && (natural(state) || state.getBlock() instanceof StairBlock
                    || state.getBlock() instanceof SlabBlock || state.is(Blocks.DIRT_PATH)))return new Surface(y,false);
            // A recorded obsolete cap is not an unknown facility and cannot hide the ground beneath it.
            if(s.terrain().supersededPaid(p,actual))continue;
            return null;
        }
        return null;
    }
    public record HeightSample(int height,double weight) {}
    public static double sampleWeight(int dx,int dz){return 1.0/(1.0+dx*dx+dz*dz);}
    public static int weightedHeight(List<HeightSample> samples){
        var sorted=samples.stream().sorted(Comparator.comparingInt(HeightSample::height)).toList();
        double half=sorted.stream().mapToDouble(HeightSample::weight).sum()/2,seen=0;
        for(var sample:sorted){seen+=sample.weight();if(seen>=half)return sample.height();}
        throw new IllegalArgumentException("Empty height samples");
    }
    private static Surface reference(ServerLevel level,SettlementRecord s,int x,int z,Map<Long,Surface> samples){
        long k=key(x,z);if(!samples.containsKey(k))samples.put(k,reference(level,s,x,z));return samples.get(k);
    }
    private static Integer localHeight(ServerLevel level,SettlementRecord s,int x,int z,Map<Long,Surface> samples){
        var center=reference(level,s,x,z,samples);var heights=new ArrayList<HeightSample>();
        for(int dx=-2;dx<=2;dx++)for(int dz=-2;dz<=2;dz++){
            var sample=reference(level,s,x+dx,z+dz,samples);if(sample==null || sample.wet())continue;
            heights.add(new HeightSample(sample.y(),sampleWeight(dx,dz)));
        }
        if(heights.isEmpty())return center!=null && !center.wet()?center.y():null;
        return weightedHeight(heights);
    }
    /** Cheap rejected columns do not spend the bounded world-sampling budget. */
    static List<Long> gradeBatch(State w){
        long width=(long)w.maxX-w.minX+1,total=width*((long)w.maxZ-w.minZ+1);
        int limit=w.instantSampling?Math.toIntExact(total):TerrainConfig.PUBLIC_SAMPLE_COLUMNS.get();
        var batch=new ArrayList<Long>(limit);
        for(int visits=0;visits<Math.max(512,limit) && batch.size()<limit && w.cursor<total;visits++){
            int x=(int)(w.minX+w.cursor%width),z=(int)(w.minZ+w.cursor/width);w.cursor++;
            long k=key(x,z);if(!w.outside.contains(k))batch.add(k);
        }
        return batch;
    }
    private static void grade(ServerLevel level,SettlementRecord s,State w){
        long total=((long)w.maxX-w.minX+1)*((long)w.maxZ-w.minZ+1);
        // Neighboring 5x5 windows reuse reads only inside this synchronous batch.
        // Later ticks and restored surveys always read the current world again.
        var samples=new HashMap<Long,Surface>();
        var batch=gradeBatch(w);
        for(int i=0;i<batch.size();i++){
            long k=batch.get(i);
            if(!w.timeFor(i)){
                // gradeBatch reserves its cursor up front. Return the unprocessed
                // suffix so no column disappears when the time budget expires.
                var pending=BlockPos.of(k);w.cursor=((long)pending.getZ()-w.minZ)*((long)w.maxX-w.minX+1)+pending.getX()-w.minX;return;
            }
            var column=BlockPos.of(k);int x=column.getX(),z=column.getZ();
            if(!observable(level,column)){w.deferred.add(k);continue;}
            var p=new BlockPos(x,w.representative,z);String reason=excluded(level,s,p);if(!reason.isEmpty() && !(x==s.corePosition().getX() && z==s.corePosition().getZ())){skip(w,reason);continue;}
            if(w.openWater.contains(k)){skip(w,"保留贯穿水体");continue;}
            var local=localHeight(level,s,x,z,samples);if(local==null)local=w.anchors.get(k);if(local==null && w.roadHeights.containsKey(k))local=(int)Math.floor(w.roadHeights.get(k)+.5);
            if(local==null){skip(w,"附近没有可用干地参考");continue;}w.baselines.put(k,local);
            w.goals.put(k,w.anchors.getOrDefault(k,local));
        }
        if(w.cursor>=total){startSources(w);w.status="正在划分检查点与道路的平缓融合区域";}
    }
    static void startSources(State w){
        startSources(w,false);
    }
    private static void startSources(State w,boolean finalPass){
        w.sourcesFinal=finalPass;
        w.phase=8;w.planCursor=0;w.queue.clear();w.nearest.clear();w.distances.clear();w.nearestRoad.clear();w.roadDistances.clear();
        for(long k:w.anchors.keySet())if(w.goals.containsKey(k)){w.nearest.put(k,k);w.distances.put(k,0);w.queue.add(k);}
    }
    private static int bit(Direction d){return 1<<d.get2DDataValue();}
    private static void block(State w,long k,Direction d){long n=BlockPos.of(k).relative(d).asLong();w.barriers.merge(k,bit(d),(a,b)->a|b);w.barriers.merge(n,bit(d.getOpposite()),(a,b)->a|b);}
    private static boolean blocked(State w,long k,Direction d){return (w.barriers.getOrDefault(k,0)&bit(d))!=0;}
    static void spread(State w){
        for(int budget=0;budget<512 && !w.queue.isEmpty() && w.timeFor(budget);budget++){
            long k=w.queue.removeFirst();var p=BlockPos.of(k);
            for(var d:Direction.Plane.HORIZONTAL){long n=p.relative(d).asLong();if(!w.goals.containsKey(n) || blocked(w,k,d))continue;
                // Existing pits and pillars must not sever access to a legitimate grade.
                // Only incompatible fixed grades create retaining boundaries in divide/envelopes.
                if(w.nearest.containsKey(n))continue;w.nearest.put(n,w.nearest.get(k));w.distances.put(n,w.distances.get(k)+1);w.queue.add(n);
            }
        }
        if(w.queue.isEmpty()){w.phase=12;w.planCursor=0;
            for(long k:w.roadHeights.keySet())if(w.goals.containsKey(k)){w.nearestRoad.put(k,k);w.roadDistances.put(k,0);w.queue.add(k);}
        }
    }
    static void spreadRoads(State w){
        for(int budget=0;budget<512 && !w.queue.isEmpty() && w.timeFor(budget);budget++){
            long k=w.queue.removeFirst();var p=BlockPos.of(k);
            for(var d:Direction.Plane.HORIZONTAL){long n=p.relative(d).asLong();if(!w.goals.containsKey(n) || blocked(w,k,d))continue;
                if(w.nearestRoad.containsKey(n))continue;w.nearestRoad.put(n,w.nearestRoad.get(k));w.roadDistances.put(n,w.roadDistances.get(k)+1);w.queue.add(n);
            }
        }
        if(w.queue.isEmpty()){if(w.sourcesFinal)initializeHeights(w);else {w.phase=9;w.planCursor=0;}}
    }
    static void divide(State w){
        var keys=w.keys();
        for(int budget=0;budget<256 && w.planCursor<keys.size() && w.timeFor(budget);budget++){
            long k=keys.get(w.planCursor++);var a=w.nearest.get(k);var p=BlockPos.of(k);
            for(var d:Direction.Plane.HORIZONTAL){long n=p.relative(d).asLong();var b=w.nearest.get(n);if(a==null || b==null || a.equals(b))continue;
                int dy=Math.abs(w.anchors.get(a)-w.anchors.get(b));
                if(dy>0 && w.distances.get(k)+w.distances.get(n)+1<dy*TerrainConfig.PUBLIC_GRADE_RUN.get())block(w,k,d);
            }
            w.heights.put(k,(double)(a==null?w.goals.get(k):w.anchors.get(a)));
        }
        if(w.planCursor>=keys.size()){startEnvelopes(w);w.status="正在核对固定地坪之间的实际缓坡空间";}
    }
    static void startEnvelopes(State w){
        w.phase=11;w.planCursor=0;w.lower.clear();w.upper.clear();w.queue.clear();w.queued.clear();
        w.anchors.forEach((k,y)->{if(w.goals.containsKey(k)){w.lower.put(k.longValue(), (double)y);w.upper.put(k.longValue(), (double)y);w.queue.add(k);w.queued.add(k);}});
    }
    /** Feasible slope envelopes. Conflicting fixed levels form a retaining boundary,
     * rather than silently forcing a cliff inside the supposedly smooth region. */
    static void envelopes(State w){
        double rise=1D/TerrainConfig.PUBLIC_GRADE_RUN.get();
        for(int budget=0;budget<512 && !w.queue.isEmpty() && w.timeFor(budget);budget++){
            long k = w.queue.removeFirst();
            w.queued.remove(k);
            double fromLow = w.lower.get(k) - rise;
            double fromHigh = w.upper.get(k) + rise;
            int barriers = w.barriers.getOrDefault(k, 0);
            for (var d : Direction.Plane.HORIZONTAL) {
                long n = BlockPos.offset(k, d);
                if ((barriers & bit(d)) != 0 || !w.goals.containsKey(n)) continue;
                double previousLow = w.lower.getOrDefault(n, Double.NEGATIVE_INFINITY);
                double previousHigh = w.upper.getOrDefault(n, Double.POSITIVE_INFINITY);
                double low = Math.max(previousLow, fromLow);
                double high = Math.min(previousHigh, fromHigh);
                if (low > high + 1e-7) {
                    block(w, k, d);
                    startEnvelopes(w);
                    return;
                }
                if (low > previousLow + 1e-7 || high < previousHigh - 1e-7) {
                    w.lower.put(n, low);
                    w.upper.put(n, high);
                    if (w.queued.add(n)) w.queue.add(n);
                }
            }
        }
        if(!w.queue.isEmpty())return;
        // Recompute source reachability after all retaining boundaries are final.
        startSources(w,true);
    }
    private static void initializeHeights(State w){
        // Removing terrain attraction must not silently turn unsourced islands into
        // original-terrain grading. Defer them until a real checkpoint/road exists.
        w.goals.keySet().removeIf(k->!w.lower.containsKey(k) && !w.nearestRoad.containsKey(k));
        w.heights.clear();w.nextHeights.clear();w.iterationKeys=List.of();
        for(long k:w.goals.keySet())if(w.lower.containsKey(k))w.heights.put(k,(w.lower.get(k)+w.upper.get(k))*.5);
        w.phase=13;w.planCursor=0;w.queue.clear();w.stableSweeps=0;w.sweepChange=0;
    }
    /** Each road-only component starts on its own feasible plane, never another region's mean. */
    static void initializeRoadRegions(State w){
        var keys=w.keys();
        for(int budget=0;budget<512 && w.timeFor(budget);budget++){
            if(w.queue.isEmpty()){
                if(w.planCursor>=keys.size()){w.phase=10;w.planCursor=0;return;}
                long k=keys.get(w.planCursor++);if(w.heights.containsKey(k))continue;
                w.heights.put(k,w.roadHeights.get(w.nearestRoad.get(k)));w.queue.add(k);
            }
            long k=w.queue.removeFirst();var p=BlockPos.of(k);
            for(var d:Direction.Plane.HORIZONTAL){long n=p.relative(d).asLong();
                if(w.goals.containsKey(n) && !blocked(w,k,d) && !w.heights.containsKey(n)){w.heights.put(n,w.heights.get(k));w.queue.add(n);}
            }
        }
    }
    static void relax(State w){
        var keys=w.keys();
        for(int budget=0;budget<512 && w.planCursor<keys.size() && w.timeFor(budget);budget++){
            long k=keys.get(w.planCursor++);double y=w.heights.get(k);
            if(w.anchors.containsKey(k))y=w.anchors.get(k);
            else {double sum=0,count=0;var p=BlockPos.of(k);
                var a=w.nearest.get(k);if(a!=null && !w.roadHeights.containsKey(a)){
                    double weight=sourceWeight(TerrainConfig.PUBLIC_CHECKPOINT_WEIGHT.get(),w.distances.get(k));sum+=w.anchors.get(a)*weight;count+=weight;
                }
                var road=w.nearestRoad.get(k);if(road!=null){double weight=sourceWeight(TerrainConfig.PUBLIC_ROAD_WEIGHT.get(),w.roadDistances.get(k));sum+=w.roadHeights.get(road)*weight;count+=weight;}
                double low=w.lower.getOrDefault(k,Double.NEGATIVE_INFINITY),high=w.upper.getOrDefault(k,Double.POSITIVE_INFINITY),rise=1D/TerrainConfig.PUBLIC_GRADE_RUN.get();
                for(var d:Direction.Plane.HORIZONTAL){long n=p.relative(d).asLong();var height=w.heights.get(n);if(height!=null && !blocked(w,k,d)){sum+=height;count++;low=Math.max(low,height-rise);high=Math.min(high,height+rise);}}
                // In-place constrained coordinate descent preserves the feasible slope
                // after every update. Terrain and retaining walls have zero attraction.
                if(count>0 && low<=high+1e-7)y=Math.clamp(sum/count,low,Math.max(low,high));
            }
            w.nextHeights.put(k,y);w.sweepChange=Math.max(w.sweepChange,Math.abs(y-w.heights.get(k)));
            w.heights.put(k,y);
        }
        if(w.planCursor<keys.size())return;
        w.heights.clear();w.heights.putAll(w.nextHeights);w.nextHeights.clear();w.planCursor=0;
        w.stableSweeps=w.sweepChange<.02?w.stableSweeps+1:0;w.sweepChange=0;
        if(w.stableSweeps<2)return;
        w.roadPlanningRevision++;
        w.heights.forEach((k,y)->w.goals.put(k,w.anchors.getOrDefault(k,(int)Math.floor(y+.5))));
        w.phase=6;w.planCursor=0;w.waterCursor=0;w.seams.clear();w.seenSeams.clear();w.stairs.clear();w.passageGroups.clear();w.status="融合高度已确定，正在整理台地与三格通路";
    }
    static double sourceWeight(double weight,int distance){double reach=distance+1D;return weight/(reach*reach);}
    /** The first solution is provisional. Road rows are fitted before any new soil is published. */
    private static void integrateRoads(ServerLevel level,SettlementRecord s,State w,long deadline){
        var keys=new ArrayList<>(s.autoRoads().routes.keySet());
        if(w.roadCursor<keys.size()){
            if(PublicRoadIntegration.advance(level,s,keys.get(w.roadCursor),deadline))w.roadCursor++;
            w.status="公共地面与道路联合求解：已核对 "+w.roadCursor+"/"+keys.size()+" 条路线";return;
        }
        for(var route:s.autoRoads().routes.values())if(!route.suppressed && !route.p0Invalidated)for(var p:route.cells){
            long k=key(p.getX(),p.getZ());if(!w.goals.containsKey(k) || BridgeService.column(s,p))continue;
            var fixed=w.anchors.get(k);if(fixed!=null && fixed!=p.getY()){route.reviewAfter=0;route.status="联合高度冲突，保留实际通路并优先寻找安全改线";skip(w,"道路与固定检查点冲突，保留检查点");continue;}
            if(fixed==null)w.roadGeneratedAnchors.add(k);
            w.anchors.put(k,p.getY());w.roadHeights.put(k,(double)p.getY());w.integratedRoads.add(k);
        }
        // Road integration can update its own rows, but must not acknowledge buildings
        // added/cancelled since begin(). Finish this bounded pass, then recapture them.
        if(w.constraintSignature!=constraintSignature(s))w.releasedConstraintReview=true;
        BridgeBankGrading.join(s,w);
        w.roadsIntegrated=true;w.signature=signature(level,s);startSources(w);
        w.status="通路横坡与台阶已核对，正在将周边地面接入同一高度方案";
    }
    public static boolean planning(SettlementRecord s){var w=s.terrain().publicGround;return s.terrain().enabled && !s.terrain().publicPaused && (w.heightVersion!=HEIGHT_VERSION || !w.roadsIntegrated || w.phase!=0 && w.phase!=5);}

    /** Solved publication and admission capacity do not block read-only route computation. */
    public static boolean routePlanningPaused(SettlementRecord s){return planning(s);}

    /** One resident work owner per position, used by both public-ground and road scheduling. */
    public static boolean publishRoadColumn(ServerLevel level,SettlementRecord s,AutoRoadState.Route route,BlockPos at){
        return publishRoadColumn(level,s,route,at,OptionalWorkBudget.snapshot(s));
    }
    public static boolean publishRoadColumn(ServerLevel level,SettlementRecord s,AutoRoadState.Route route,BlockPos at,OptionalWorkBudget capacity){
        var w=s.terrain().publicGround;
        if(route.p0Invalidated || !AutoRoadService.earthworkPlanningReady(s,route) || BridgeService.column(s,at))return false;
        boolean publishing=committedRoad(s,at);
        try(var scope=RoadEarthworkService.planningScope(s,publishing)){if(!RoadEarthworkService.plannable(level,s,at))return false;}
        var y=targetAt(s,at);if(s.terrain().enabled && !s.terrain().publicPaused && y!=null && y!=at.getY() && !publishing){route.reviewAfter=0;route.status="等待公共通路高程联合复查";return false;}
        // Paid paving needs only its headroom repaired. Do not rebuild its
        // supports or retire an unrelated shared earthwork column.
        var clearance=roadClearanceSteps(level,s,route,at);
        if(clearance!=null && !clearance.isEmpty()){
            if(!roadClearanceConflict(level,s,route,clearance).isEmpty())return false;
            if(!capacity.column(level.getGameTime(),route,at,clearance)){route.status=capacity.status();return false;}
            AdaptiveRoadService.releaseCompletedRoadTargets(s,clearance);
            var project=ProductionRegionService.publish(level,s,route.id,"道路四格净空修复",at,clearance);
            if(project!=null){project.publicGround=true;project.road=true;project.explicit=false;project.groundSurfaces.add(at);s.terrain().index(project);}
            for(var step:clearance){var owner=s.terrain().projects.get(s.terrain().cells.get(step.position()));
                if(owner!=null && !owner.cancelled){owner.dependencies.add(route.id);owner.road=true;}}
            capacity.reserve(clearance,null);return true;
        }
        // Fixed/manual/player surfaces keep their actual material and geometry.
        var desired=RoadEarthworkService.surfaceTarget(level,s,route,at);
        if(desired==null)return RoadEarthworkService.surfaceReady(level,s,route,at);
        var steps=column(level,s,w,at,desired,true);if(steps==null)return false;
        if(!route.manualBridge && !capacity.column(level.getGameTime(),route,at,steps)){route.status=capacity.status();return false;}
        retireRoadColumn(s,at,desired);
        retireOldColumn(s,at);
        var project=ProductionRegionService.publish(level,s,route.id,"公共地面与通路挖填",at,steps);
        if(project!=null){project.publicGround=true;project.road=true;project.explicit=false;project.groundSurfaces.add(at);s.terrain().index(project);}
        // Matching work can have been reused without creating a second carrier.
        for(var step:steps){var owner=s.terrain().projects.get(s.terrain().cells.get(step.position()));
            if(owner!=null && !owner.cancelled){owner.dependencies.add(route.id);owner.road=true;
                if(AutoRoadService.required(s,route))owner.dependencies.add(route.building);}}
        if(!route.manualBridge)capacity.reserve(steps,null);
        return true;
    }
    /** A retired or still-installed plane records the OLD work.
     * Once a joint solve and the live corridor agree on a replacement,
     * discovery, publication and repair must all target that same plane.
     * Keep fixed obstacles and the ordinary permission checks intact. */
    public static boolean committedRoad(SettlementRecord s,BlockPos p){
        var w=s.terrain().publicGround;
        if(!s.terrain().enabled || s.terrain().publicPaused || !w.roadsIntegrated
                || w.heightVersion!=HEIGHT_VERSION || w.phase!=0 && w.phase!=5)return false;
        long k=key(p.getX(),p.getZ());
        if(!w.integratedRoads.contains(k) || !Objects.equals(w.goals.get(k),p.getY()))return false;
        boolean used=false;
        for(var route:s.autoRoads().routes.values()){
            if(route.suppressed || route.p0Invalidated)continue;
            var at=route.cellInColumn(p);
            if(at==null)continue;
            if(!at.equals(p))return false;
            used=true;
        }
        return used;
    }
    public static Integer targetAt(SettlementRecord s,BlockPos p){
        var fixed=AutoRoadService.fixedConstructionSurface(s,p);if(fixed!=null)return wallGrade(s,p,fixed.getY());
        var w=s.terrain().publicGround;
        var committed=s.terrain().roadPlane(s,p);
        if(committed!=null){
            var goal=w.goals.get(key(p.getX(),p.getZ()));
            if(goal!=null && goal!=committed.getY() && committedRoad(s,p.atY(goal)))return wallGrade(s,p,goal);
            return wallGrade(s,p,committed.getY());
        }
        if(w.heightVersion==HEIGHT_VERSION && (w.phase==5 || w.phase==0))return wallGrade(s,p,w.goals.get(key(p.getX(),p.getZ())));
        // Solving a future revision must not invalidate the currently published
        // physical columns and connected roads before replacement publication.
        return null;
    }
    /** Mathematical alternatives use the future grade without authorizing construction on it. */
    public static Integer planningTargetAt(SettlementRecord s,BlockPos p){
        var fixed=AutoRoadService.fixedConstructionSurface(s,p);if(fixed!=null)return wallGrade(s,p,fixed.getY());
        var w=s.terrain().publicGround;
        return w.heightVersion==HEIGHT_VERSION && (w.phase==0 || w.phase==5 || w.phase==14)
                ?wallGrade(s,p,w.goals.get(key(p.getX(),p.getZ()))):targetAt(s,p);
    }
    private static Integer wallGrade(SettlementRecord s,BlockPos p,Integer y){
        var limit=wallTargetAt(s,p);
        if(limit==null)return y;
        return limit;
    }
    /** Hard wall-foot constraint shared by road search and actual road earthwork. */
    public static Integer wallTargetAt(SettlementRecord s,BlockPos p){
        var w=s.terrain().publicGround;if(w.wallGround==null)w.wallGround=com.hkin.exiledsettlement.fortification.FortificationGroundContract.around(s);
        return w.wallGround.get(key(p.getX(),p.getZ()));
    }
    private record Obligation(UUID project, BlockPos surface) { }
    private static boolean committed(State w){
        return w.heightVersion==HEIGHT_VERSION && w.roadsIntegrated && (w.phase==0 || w.phase==5);
    }
    /** Public smoothing is an intention. Fixed structures, access roads
     * and work owned by others still have their own reservations. */
    public static boolean acceptsPersonalStep(ServerLevel level,SettlementRecord s,BlockPos at){
        var y=targetAt(s,at);
        if(y==null || at.getY()<=y)return true;
        if(!s.autonomous() || !observable(level,at) || !excluded(level,s,at).isEmpty() || roadColumn(level,s,at)
                || checkpointAt(s,at)!=null)return false;
        for(var p:s.terrain().projectsInColumn(at))
            if(!p.cancelled && !p.completed && !p.heightSuperseded && !TerrainChildLifecycle.plannedByTown(s,p))
                return false;
        return true;
    }
    public static void personalStepPlaced(SettlementRecord s,BlockPos at) {
        var y=targetAt(s,at);
        if(y==null || y>=at.getY())return;
        s.terrain().publicGround.outstanding=null;
        queueSurfaceReview(s,at,false);
    }
    // A water face has an adjacent stand with a one-cell safety margin.
    // Never interpret absent neighbours as a clear, unused work surface.
    private static boolean observable(ServerLevel level,BlockPos at) {
        return level.hasChunksAt(at.offset(-2,0,-2),at.offset(2,0,2));
    }
    // The same target predicate governs admission, retirement and each worker action.
    private static boolean retained(ServerLevel level,SettlementRecord s,State w,TerrainProject p,BlockPos surface){
        // A new facility can claim an old, already funded column. Retire
        // that optional intent through the regular refund lifecycle.
        if(TerrainChildLifecycle.plannedByTown(s,p) && (s.terrain().lowerThanTread(level,surface)
                || FishingGround.inUse(level,s,surface)))return false;
        long k=key(surface.getX(),surface.getZ());
        if(!Objects.equals(w.goals.get(k),surface.getY()))return false;
        var cap=p.placementAt(surface);
        var facing=w.anchors.containsKey(k)?null:w.stairs.get(k);
        if(facing==null)return cap==null || !(cap.state().getBlock() instanceof StairBlock);
        return cap!=null && TerrainService.satisfied(cap.state(),
                Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING,facing));
    }
    /** Retire withdrawn work BEFORE measuring available capacity, including columns
     * missing from the new publication list. Unobserved columns retain their claims. */
    private static boolean reconcile(ServerLevel level,SettlementRecord s,State w){
        if(!committed(w))return false;
        if(w.outstanding==null){
            w.outstanding=new ArrayDeque<>();
            w.unseen.clear();
            for(var p:s.terrain().unfinishedProjects())if(TerrainChildLifecycle.plannedByTown(s,p))
                for(var at:p.groundSurfaces)w.outstanding.addLast(new Obligation(p.id,at));
        }
        // A bounded, rotating queue lets one unloaded area wait without
        // pinning unrelated publication. Still recheck while at capacity:
        // dropping superseded intent is what releases its occupied slot.
        for(int count=Math.min(24,w.unseen.size());count>0;count--){
            var entry=w.unseen.removeFirst();
            if(observable(level,entry.surface()))w.outstanding.addLast(entry);
            else w.unseen.addLast(entry);
        }
        for(int i=0;i<64 && !w.outstanding.isEmpty() && w.timeFor(i);i++){
            var entry=w.outstanding.removeFirst();
            var p=s.terrain().projects.get(entry.project());
            var at=entry.surface();long k=key(at.getX(),at.getZ());
            if(!TerrainChildLifecycle.plannedByTown(s,p) || !p.groundSurfaces.contains(at)
                    || w.deferred.contains(k))continue;
            if(!observable(level,at)){w.unseen.addLast(entry);continue;}
            if(retained(level,s,w,p,at))continue;
            TerrainChildLifecycle.retireSurface(s,p,at);
            SettlementSavedData.get(level).touch();
        }
        if(w.outstanding.isEmpty())return true;
        w.status="正在核对旧地坪工程，还剩 "+w.outstanding.size()+" 列";
        w.capacityPaused=false;
        return false;
    }
    /** Revalidate both excavation and placement, including work claimed before a revision. */
    static String workGuard(ServerLevel level,SettlementRecord s,TerrainProject project,TerrainProject.Step step){
        if(project==null || !project.publicGround || project.road || project.bridge || project.areaClearance)return "";
        var w=s.terrain().publicGround;
        boolean publishing=committed(w);
        if(!publishing && s.terrain().publicPlane(step.position())==null)return "CONSTRUCTION_TARGET_CHANGED";
        var at=step.position();var y=targetAt(s,at);
        if(y==null)return "CONSTRUCTION_TARGET_CHANGED";
        // Some older carriers have no per-column surface evidence. They still
        // cannot place soil above a frozen wall foot while a revision is pending.
        if(step.fill() && at.getY()>y && FarmEarthworkPlan.soil(step.target())
                && w.wallGround.containsKey(key(at.getX(),at.getZ())))return "CONSTRUCTION_TARGET_CHANGED";
        if(!observable(level,at))return "BLUEPRINT_AREA_NOT_LOADED";
        if(!excluded(level,s,at).isEmpty())return "PROTECTED_AREA";
        if(step.fill() && step.target().getBlock() instanceof WallBlock
                && !PublicEdgeSafety.needed(level,s,at.below()))return "CONSTRUCTION_TARGET_CHANGED";
        for(var surface:project.groundSurfaces)if(surface.getX()==at.getX() && surface.getZ()==at.getZ() && surface.getY()!=y)return "CONSTRUCTION_TARGET_CHANGED";
        if(publishing)for(var surface:project.groundSurfaces)
            if(surface.getX()==at.getX() && surface.getZ()==at.getZ() && !retained(level,s,w,project,surface))
                return "CONSTRUCTION_TARGET_CHANGED";
        // A material replacement may have a paired dig; a pure clearance may never remove support.
        var finalGoal=project.placementAt(at);
        if(!step.fill() && at.getY()<=y && (finalGoal==null || finalGoal.state().isAir()))return "CONSTRUCTION_TARGET_CHANGED";
        return "";
    }
    /** A fully solved public column can also need paving without any earthwork carrier. */
    public static boolean hasSolvedColumn(SettlementRecord s,BlockPos at) {
        var w=s.terrain().publicGround;
        return w.heightVersion==HEIGHT_VERSION && w.roadsIntegrated && (w.phase==0 || w.phase==5)
                && java.util.Objects.equals(w.goals.get(key(at.getX(),at.getZ())),at.getY());
    }
    public static Integer checkpointAt(SettlementRecord s,BlockPos p){var fixed=AutoRoadService.fixedConstructionSurface(s,p);if(fixed!=null)return fixed.getY();var w=s.terrain().publicGround;long k=key(p.getX(),p.getZ());return w.heightVersion==HEIGHT_VERSION && !w.roadGeneratedAnchors.contains(k)?w.anchors.get(k):null;}
    private static Direction lowerSide(State w,long k){var y=w.goals.get(k);if(y==null)return null;var p=BlockPos.of(k);for(var d:Direction.Plane.HORIZONTAL){var low=w.goals.get(p.relative(d).asLong());if(low!=null && low==y-1)return d;}return null;}
    static boolean continuousSlope(State w,long key,Direction downhill) {
        var origin=BlockPos.of(key);Integer y=w.goals.get(key);if(y==null || downhill==null)return false;
        // A plateau splits a slope. Two separated rises are not a staircase.
        int low=y, high=y, last=y;
        for(int i=1;i<=3;i++){var h=w.goals.get(origin.relative(downhill,i).asLong());if(h==null || h!=last-1)break;low=h;last=h;}
        last=y;
        for(int i=1;i<=3;i++){var h=w.goals.get(origin.relative(downhill.getOpposite(),i).asLong());if(h==null || h!=last+1)break;high=h;last=h;}
        return high-low>=2;
    }
    /** The complete two-wide run is selected once, not independently at each elevation. */
    static List<Long> stairRun(State w,long key,Direction downhill,Direction lane){
        var p=BlockPos.of(key);
        while(stairEdge(w,p.relative(downhill.getOpposite()),downhill,lane))p=p.relative(downhill.getOpposite());
        var result=new ArrayList<Long>();
        while(stairEdge(w,p,downhill,lane)){
            result.add(p.asLong());result.add(p.relative(lane).asLong());p=p.relative(downhill);
        }
        return result.size()>=4?result:List.of();
    }
    private static boolean stairEdge(State w,BlockPos p,Direction downhill,Direction lane){
        var y=w.goals.get(p.asLong());if(y==null || w.anchors.containsKey(p.asLong()) || w.anchors.containsKey(p.relative(lane).asLong()))return false;
        return Objects.equals(w.goals.get(p.relative(lane).asLong()),y)
                && Objects.equals(w.goals.get(p.relative(downhill).asLong()),y-1)
                && Objects.equals(w.goals.get(p.relative(lane).relative(downhill).asLong()),y-1);
    }
    private static boolean eligibleRun(State w,long key,Direction downhill,Direction lane){
        var p=BlockPos.of(key);return stairEdge(w,p,downhill,lane)
                && (stairEdge(w,p.relative(downhill),downhill,lane) || stairEdge(w,p.relative(downhill.getOpposite()),downhill,lane));
    }
    static void seams(State w){
        if(w.waterCursor==0){
            var columns=w.keys();
            for(int count=0;count<128 && w.planCursor<columns.size() && w.timeFor(count);count++)
                PublicPassages.terraceColumn(w,columns.get(w.planCursor++));
            if(w.planCursor>=columns.size()){w.waterCursor=1;w.planCursor=0;}
            return;
        }
        var entries=w.keys();for(int budget=0;budget<256 && w.planCursor<entries.size() && w.timeFor(budget);budget++){long k=entries.get(w.planCursor++);var at=BlockPos.of(k);for(var d:Direction.Plane.HORIZONTAL){var low=w.goals.get(at.relative(d).asLong());if(low!=null && low<w.goals.get(k)){w.seams.add(k);break;}}}
        if(w.planCursor>=entries.size()){w.phase=7;w.planCursor=0;}
    }
    static void passages(SettlementRecord s,State w){
        if(PublicPassages.advance(w)){
            w.roadPlanningRevision++;
            w.phase=5;w.planCursor=0;w.publicationKeys=List.of();w.outstanding=null;
            if(!s.terrain().playerBridges().isEmpty())
                w.publicationKeys=BridgeBankGrading.publishOrder(s,w.publicationKeys());
            w.status="公共通路已按三格净宽及分段平台规划，正在发布挖填工程";
        }
    }
    private static boolean natural(BlockState state){return TerrainService.natural(state) && !(state.getBlock() instanceof CropBlock) && !(state.getBlock() instanceof StemBlock) && !(state.getBlock() instanceof AttachedStemBlock) && !state.is(Blocks.FARMLAND);}
    private static void build(ServerLevel level,SettlementRecord s,State w){
        if(!reconcile(level,s,w))return;
        var entries=w.publicationKeys();var capacity=OptionalWorkBudget.snapshot(s);
        w.capacityPaused=false;
        // Let released quota accumulate for an actual paid-road obstruction.
        // Existing jobs continue; protected or already-published cuts do not
        // reserve admission or block optional publication.
        if(unpublishedRoadClearance(level,s)){w.capacityPaused=true;w.status="优先发布已铺道路四格净空修复；现有工程继续施工";return;}
        for(int budget=0;budget<TerrainConfig.PUBLIC_PUBLISH_COLUMNS.get() && w.planCursor<entries.size() && w.timeFor(budget);budget++){
            long key=entries.get(w.planCursor);var at=BlockPos.of(key).atY(w.goals.get(key));if(!observable(level,at)){w.planCursor++;w.deferred.add(key);skip(w,"局部等待加载");continue;}
            String reason=excluded(level,s,at);if(!reason.isEmpty()){w.planCursor++;skip(w,reason);continue;}
            if(roadColumn(level,s,at)){
                var route=s.autoRoads().routes.values().stream().filter(r->!r.suppressed && !r.p0Invalidated && r.cellInColumn(at)!=null).findFirst().orElse(null);
                if(route!=null && AutoRoadService.allowed(s) && AutoRoadService.routeAllowed(s,route)
                        && !publishRoadColumn(level,s,route,route.cellInColumn(at),capacity)){
                    if(capacity.denied()){w.capacityPaused=true;w.status=capacity.status();return;}
                }
                w.planCursor++;
                continue;
            }
            if(s.terrain().lowerThanTread(level,at)){w.planCursor++;skip(w,"保留居民退路");continue;}
            var steps=column(level,s,w,at,null,false);if(steps==null){w.planCursor++;continue;}
            if(!capacity.fits(steps,null)){w.capacityPaused=true;w.status=capacity.status();return;}
            retireOldColumn(s,at);
            retireChangedRail(level,s,at,steps);
            if(steps.stream().anyMatch(step->step.position().equals(at) && step.target().is(Blocks.COBBLESTONE)))retireSoilWallCap(s,at);
            if(!steps.isEmpty()){
                var project=ProductionRegionService.publish(level,s,s.id(),"公共地面与通路挖填",at,steps);
                if(project!=null){project.publicGround=true;project.explicit=false;project.layoutVersion=TerrainService.LAYOUT_VERSION;project.groundSurfaces.add(at);s.terrain().index(project);}
                capacity.reserve(steps,null);
            }
            w.planned.add(key);w.planCursor++;
        }
        if(w.planCursor>=entries.size()){
            if(w.constraintSignature!=constraintSignature(s))w.releasedConstraintReview=true;
            w.phase=0;w.nextReview=w.dirtyColumns.isEmpty() && !w.releasedConstraintReview?level.getGameTime()+1200:0;w.localPublication=false;
            if(w.releasedConstraintReview){w.signature=Long.MIN_VALUE;w.releasedConstraintReview=false;}
            w.status="公共空地规划已发布：目标 "+w.goals.size()+"列；无高度来源待定 "+Math.max(0,w.baselines.size()-w.goals.size())+"列；保留外部水体 "+w.openWater.size()+"列；实际地面需扫描复核";
            if(w.skipped.keySet().stream().anyMatch(x->x.startsWith("旧城防")))w.status+="；部分旧城防缺少可靠墙脚基准，保留待处理";
        }
    }
    private static List<TerrainProject.Step> roadClearanceSteps(ServerLevel level,SettlementRecord s,AutoRoadState.Route route,BlockPos at){
        if (!level.hasChunkAt(at)) return null;
        var steps=new ArrayList<TerrainProject.Step>();
        for(int h=RoadEarthworkService.ROAD_CLEARANCE_HEIGHT;h>=1;h--){var p=at.above(h);
            var state=level.getBlockState(p);if(state.isAir())continue;
            if (steps.isEmpty() && (!AutoRoadService.pavementIntact(level,s,route,at)
                    || !RoadEarthworkService.permitted(level,s,at))) return null;
            if(!state.getFluidState().isEmpty() || (!natural(state) && !RoadEarthworkService.undergrowth(state) && !com.hkin.exiledsettlement.citizen.ResidentTreeFelling.plannable(level,s,p) && !RoadEarthworkService.ownedPublicObstacle(level,s,p)) || state.hasBlockEntity()
                    || (s.terrain().supersededChanged(p,state) && !natural(state)) || s.terrain().suppressed.contains(p.asLong()))return null;
            steps.add(new TerrainProject.Step(p,Blocks.AIR.defaultBlockState(),state));}
        return steps;
    }
    private static boolean unpublishedRoadClearance(ServerLevel level,SettlementRecord s){
        if(!AutoRoadService.allowed(s))return false;
        for(var route:s.autoRoads().routes.values())if(!route.suppressed && !route.p0Invalidated){
            int budget=32;
            for(int i=route.repairs.nextSetBit(0);i>=0 && i<route.cells.size() && budget-->0;i=route.repairs.nextSetBit(i+1)){
                var steps=roadClearanceSteps(level,s,route,route.cells.get(i));
                if(steps==null || steps.isEmpty() || !roadClearanceConflict(level,s,route,steps).isEmpty())continue;
                if (steps.stream().anyMatch(step -> !TerrainService.pendingAt(s, step.position()))) {
                    // A route without a publishable repair needs no entrance survey.
                    if (AutoRoadService.parentValid(level, s, route)) return true;
                    break;
                }
            }
        }
        return false;
    }
    private static String roadClearanceConflict(ServerLevel level,SettlementRecord s,AutoRoadState.Route route,List<TerrainProject.Step> steps){
        // Transfer only completed, unchanged public barriers. Pending work and player
        // replacements keep their owner; this preview itself never releases a target.
        var checked=steps.stream().filter(step->{
            var owner=s.terrain().projects.get(s.terrain().cells.get(step.position()));
            return owner==null || !owner.publicGround || !owner.done()
                    || !RoadEarthworkService.ownedPublicObstacle(level,s,step.position());
        }).toList();
        return ProductionRegionService.conflict(s,route.id,checked);
    }
    static boolean roadColumn(ServerLevel level,SettlementRecord s,BlockPos at){
        if(RoadSpaceData.get(level).columnHeight(at)!=null)return true;
        return s.autoRoads().routes.values().stream().anyMatch(r->!r.suppressed && !r.p0Invalidated && r.cellInColumn(at)!=null);
    }
    private static void retireRoadColumn(SettlementRecord s,BlockPos at,BlockState desired){
        for(var project:s.terrain().projectsInColumn(at))if(!project.cancelled && !project.bridge && !project.roadReclaim && (project.road || project.publicGround)){
            var placements=project.columnPlacements(at).stream().filter(p->!p.state().isAir()).toList();
            if(placements.isEmpty())continue;
            int top=placements.stream().mapToInt(p->p.position().getY()).max().orElse(at.getY());
            var cap=project.placementAt(at);
            if(top==at.getY() && cap!=null && TerrainService.satisfied(cap.state(),desired))continue;
            // Do not release a pure support column below the requested road cap.
            if(top<at.getY() && cap==null)continue;
            s.terrain().retireColumn(project,at);
        }
    }
    static void retireOldColumn(SettlementRecord s,BlockPos at){
        for(var project:s.terrain().projectsInColumn(at))if(project.publicGround && !project.cancelled
                && (project.hasGroundSurfaceAtDifferentHeight(at) || changedStairTarget(s,project,at))){
            // Preserve paid block evidence before abandoning the former target.
            s.terrain().retireColumn(project,at);
        }
    }
    private static boolean changedRail(TerrainProject p,BlockPos at,List<TerrainProject.Step> steps){
        var old=p.placementAt(at.above());
        return p.publicGround && !p.road && old!=null && old.state().getBlock() instanceof WallBlock
                && steps.stream().anyMatch(step->step.position().equals(at.above()) && !step.fill());
    }
    private static void retireChangedRail(ServerLevel level,SettlementRecord s,BlockPos at,List<TerrainProject.Step> steps){
        for(var p:s.terrain().projectsInColumn(at))if(!p.cancelled && p.publicGround && !p.road
                && (changedRail(p,at,steps) || !PublicEdgeSafety.needed(level,s,at)
                    && p.placementAt(at.above())!=null
                    && p.placementAt(at.above()).state().getBlock() instanceof WallBlock)){
            s.terrain().retireColumn(p,at);
        }
    }
    private static boolean soilWallCap(TerrainProject project,BlockPos at){
        if(!project.publicGround || project.road || project.bridge || project.roadReclaim || project.cancelled || !project.groundSurfaces.contains(at))return false;
        var cap=project.placementAt(at);
        return cap!=null && cap.state().is(Blocks.DIRT);
    }
    private static void retireSoilWallCap(SettlementRecord s,BlockPos at){
        for(var project:s.terrain().projectsInColumn(at))if(soilWallCap(project,at)){
            s.terrain().retireColumn(project,at);
        }
    }
    private static boolean changedStairTarget(SettlementRecord s,TerrainProject project,BlockPos at){
        // Road caps are compared against their route in retireRoadColumn, not the
        // independent public-ground staircase map (which may be empty).
        if(project.road)return false;
        var placement=project.placementAt(at);if(placement==null)return false;
        var facing=s.terrain().publicGround.stairs.get(key(at.getX(),at.getZ()));
        if(facing==null)return placement.state().getBlock() instanceof StairBlock || placement.state().is(BuriedFillMaterials.WALL);
        return !BlueprintService.matchesPlacedState(placement.state(),Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING,facing));
    }
    /** A bare public square needs a walkable grade. It has no crop
     * or timber soil requirement. Preserve an undisturbed mineral
     * surface at exactly that level, including a sand bank only if
     * the entire falling column rests on a durable bearing layer.
     * This grants no permission to excavate, pave, plant or build. */
    static boolean existingGrade(ServerLevel level,SettlementRecord town,BlockPos at,BlockState state){
        return town!=null && town.natural() && town.autonomous()
                && (TerrainSurface.rock(state) || state.is(Blocks.SAND)
                    || state.is(Blocks.RED_SAND) || state.is(Blocks.GRAVEL))
                && !state.hasBlockEntity() && state.getFluidState().isEmpty()
                && state.isCollisionShapeFullBlock(level,at) && TerrainSurface.bearing(level,at);
    }
    private static boolean frozenApproach(ServerLevel level, SettlementRecord town, boolean road, BlockPos at, BlockPos cell) {
        return road && cell.getY()<=at.getY() && TerrainSurface.frozenWater(level,cell)
                && com.hkin.exiledsettlement.road.BridgeRoadConnections.approachGap(level,town,at);
    }
    /** The exposed face belongs to the published ground, including under an outgoing road. */
    private static int faceBase(ServerLevel level,SettlementRecord s,State w,BlockPos at){
        int base=at.getY();
        for(var d:Direction.Plane.HORIZONTAL){
            var n=at.relative(d);
            if(!level.hasChunkAt(n))return Integer.MIN_VALUE;
            var desired=w.goals.get(key(n.getX(),n.getZ()));
            var fixed=AutoRoadService.fixedConstructionSurface(s,n);
            int ground=fixed!=null?fixed.getY():desired!=null?desired:currentGround(level,n);
            if(at.getY()-ground>=2)base=Math.min(base,ground+1);
        }
        return base;
    }

    private static BlockState fillAt(BlockPos surface,int faceBase,int y){
        return faceBase<surface.getY() && y<surface.getY() ? Blocks.COBBLESTONE.defaultBlockState()
                : Blocks.DIRT.defaultBlockState();
    }

    /**
     * Return only the final use of a redundant road cell. Other cells in
     * this column still belong to the ordinary ground survey. Neither an
     * earlier receipt nor an unpublished plane authorizes lowering a road.
     */
    public static BlockState afterRoad(ServerLevel level,SettlementRecord s,BlockPos old){
        var ground=s.terrain();
        var w=ground.publicGround;
        var soil=Blocks.DIRT.defaultBlockState();
        if(!ground.enabled)return soil;
        if(!committed(w) || !observable(level,old))return null;
        long column=key(old.getX(),old.getZ());
        var goal=wallGrade(s,old,w.goals.get(column));
        if(goal==null || goal==old.getY() || w.outside.contains(column) || w.openWater.contains(column))return soil;
        var surface=old.atY(goal);
        if(!excluded(level,s,surface).isEmpty() || ground.lowerThanTread(level,surface))return soil;
        if(goal < old.getY()){
            // Clear the old surface directly only onto real dry ground.
            // Never uncover a hole, fluid or unstable sediment to save soil.
            var support=old.below();
            var floor=level.getBlockState(support);
            if(!TerrainSurface.columnBase(level,support,floor)
                    || floor.getBlock() instanceof FallingBlock
                    && !TerrainSurface.bearing(level,support))return soil;
            if(!TerrainSurface.dryOpening(level,old) || level.getBlockState(old.above()).getBlock() instanceof FallingBlock)return soil;
            return Blocks.AIR.defaultBlockState();
        }
        int base=faceBase(level,s,w,surface);
        if(base==Integer.MIN_VALUE)return null;
        return old.getY()>=base ? fillAt(surface,base,old.getY()) : soil;
    }


    private static List<TerrainProject.Step> column(ServerLevel level,SettlementRecord s,State w,BlockPos at,BlockState roadTarget,boolean road){
        if(!road && !w.stairs.containsKey(key(at.getX(),at.getZ()))
                && level.getBlockState(at).getBlock() instanceof StairBlock
                && (s.terrain().registeredPublicPaid(at,level.getBlockState(at)) || s.terrain().supersededPaid(at,level.getBlockState(at)))
                && !PublicPassages.replacementReady(level,w,at)){
            skip(w,"保留旧台阶，等待替代通路实际接通");return null;
        }
        boolean rail=!road && PublicEdgeSafety.needed(level,s,at);
        var clears=new ArrayList<TerrainProject.Step>();var fills=new ArrayList<TerrainProject.Step>();int top=level.getHeight(Heightmap.Types.WORLD_SURFACE,at.getX(),at.getZ())-1;
        if(road)top=Math.max(at.getY()+RoadEarthworkService.clearanceHeight(s,at),s.terrain().supersededColumn(at).stream().mapToInt(BlockPos::getY).max().orElse(at.getY()+2));
        for(int y=top;y>at.getY();y--){var p=at.atY(y);var state=level.getBlockState(p);if(state.isAir())continue;if(!road && state.getBlock() instanceof StairBlock && !w.stairs.containsKey(key(at.getX(),at.getZ())) && (s.terrain().registeredPublicPaid(p,state) || s.terrain().supersededPaid(p,state)) && !PublicPassages.replacementReady(level,w,at)){skip(w,"保留旧台阶，等待替代通路实际接通");return null;}if(rail && p.equals(at.above()) && state.is(Blocks.COBBLESTONE_WALL) && (s.terrain().registeredPublicPaid(p,state) || s.terrain().supersededPaid(p,state)))continue;if((s.terrain().supersededChanged(p,state) && !natural(state)) || !(natural(state) || road && (RoadEarthworkService.undergrowth(state) || com.hkin.exiledsettlement.citizen.ResidentTreeFelling.plannable(level,s,p)) || s.terrain().supersededPaid(p,state) || s.terrain().registeredPublicPaid(p,state) || road && AdaptiveRoadService.editableSurface(level,s,p)) || !state.getFluidState().isEmpty()){skip(w,"保留设施或高于地坪的水");return null;}clears.add(new TerrainProject.Step(p,Blocks.AIR.defaultBlockState(),state));}
        int faceBottom=faceBase(level,s,w,at);
        if(faceBottom==Integer.MIN_VALUE){
            for(var side:Direction.Plane.HORIZONTAL){
                var n=at.relative(side);
                if(!level.hasChunkAt(n))w.deferred.add(key(n.getX(),n.getZ()));
            }
            skip(w,"相邻范围等待加载");return null;
        }
        boolean retaining=faceBottom<at.getY();
        int bottom=Math.min(at.getY()-1,faceBottom-1);while(bottom>=level.getMinBuildHeight()){
            var p=at.atY(bottom);var state=level.getBlockState(p);if(bottom<faceBottom && TerrainSurface.columnBase(level,p,state))break;
            if((s.terrain().supersededChanged(p,state) && !natural(state)) || !natural(state) && !(road && com.hkin.exiledsettlement.citizen.ResidentTreeFelling.plannable(level,s,p)) && !TerrainService.replaceableWater(state) && !frozenApproach(level,s,road,at,p) && !s.terrain().supersededPaid(p,state) && !s.terrain().registeredPublicPaid(p,state) && !(road && AdaptiveRoadService.editableSurface(level,s,p))){skip(w,"保留地下设施");return null;}bottom--;
        }
        if(bottom<level.getMinBuildHeight()){skip(w,"无连续实际支撑");return null;}
        for(int y=bottom+1;y<=at.getY();y++){
            var p=at.atY(y);var state=level.getBlockState(p);var target=fillAt(at,faceBottom,y);
            var facing=w.stairs.get(key(at.getX(),at.getZ()));
            if(!road && y==at.getY() && facing!=null && !w.anchors.containsKey(key(at.getX(),at.getZ())))target=Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING,facing);
            if(road && y==at.getY())target=roadTarget;
            if(!road && y==at.getY() && target.is(Blocks.DIRT) && existingGrade(level,s,p,state))continue;
            // Reuse approved stone already present; a periodic review must not rebuild it as cobblestone.
            if(retaining && (!road || y<at.getY()) && target.is(Blocks.COBBLESTONE) && BuriedFillMaterials.existingWall(level,s,p,state))continue;
            if(TerrainService.satisfied(state,target))continue;
            if((s.terrain().supersededChanged(p,state) && !natural(state))){skip(w,"保留旧土石位置的非地形设施");return null;}
            // Preview precedes retirement. A still-registered paid cap is just as
            // recoverable as retired evidence; unknown/player-changed stairs are not.
            if(!natural(state) && !(road && com.hkin.exiledsettlement.citizen.ResidentTreeFelling.plannable(level,s,p)) && !TerrainService.replaceableWater(state) && !frozenApproach(level,s,road,at,p) && !s.terrain().supersededPaid(p,state) && !s.terrain().registeredPublicPaid(p,state) && !(road && AdaptiveRoadService.editableSurface(level,s,p))){skip(w,"保留地面设施");return null;}
            boolean wet=TerrainService.replaceableWater(state);
            if(!state.isAir() && !wet)clears.add(new TerrainProject.Step(p,Blocks.AIR.defaultBlockState(),state));
            // A staircase cannot displace water by itself. The temporary
            // solid is paid before it can be removed, even after a thaw.
            var original=wet?state:Blocks.AIR.defaultBlockState();
            if((wet || frozenApproach(level,s,road,at,p)) && target.getBlock() instanceof StairBlock){
                fills.add(new TerrainProject.Step(p,Blocks.DIRT.defaultBlockState(),original));
                fills.add(new TerrainProject.Step(p,Blocks.AIR.defaultBlockState(),Blocks.DIRT.defaultBlockState()));
                fills.add(new TerrainProject.Step(p,target,Blocks.AIR.defaultBlockState()));
            }else fills.add(new TerrainProject.Step(p,target,original));
        }
        if(rail){
            var p=at.above();var actual=level.getBlockState(p);
            if(!actual.is(Blocks.COBBLESTONE_WALL))fills.add(new TerrainProject.Step(p,Blocks.COBBLESTONE_WALL.defaultBlockState(),Blocks.AIR.defaultBlockState()));
        }
        clears.sort(Comparator.comparingInt((TerrainProject.Step a)->a.position().getY()).reversed());clears.addAll(fills);
        for(var step:clears)if(s.terrain().suppressed.contains(step.position().asLong())){skip(w,"玩家移除保留");return null;}
        AdaptiveRoadService.releaseCompletedRoadTargets(s,clears);
        boolean stoneCap=clears.stream().anyMatch(step->step.position().equals(at) && step.target().is(Blocks.COBBLESTONE));
        // Preview replacement capacity before retiring any current column.
        // Only the old target in this exact column can be transferred below.
        var checked=clears.stream().filter(step->{var p=s.terrain().projects.get(s.terrain().cells.get(step.position()));
            if(p==null || p.cancelled || p.bridge || p.roadReclaim)return true;
            if(!road && (changedRail(p,at,clears) || stoneCap && soilWallCap(p,at)))return false;
            if(p.publicGround && (p.hasGroundSurfaceAtDifferentHeight(at) || changedStairTarget(s,p,at)))return false;
            if(road && (p.road || p.publicGround)){
                var oldTop=p.columnPlacements(at).stream().filter(g->!g.state().isAir()).mapToInt(g->g.position().getY()).max().orElse(Integer.MIN_VALUE);
                var cap=p.placementAt(at);return oldTop<at.getY() && cap==null || oldTop==at.getY() && cap!=null && TerrainService.satisfied(cap.state(),roadTarget);
            }
            return true;
        }).toList();
        String conflict=ProductionRegionService.conflict(s,checked);
        if(!conflict.isEmpty()){skip(w,conflict);w.deferred.add(key(at.getX(),at.getZ()));return null;}
        return clears;
    }
    public static int unpublishedColumns(SettlementRecord s) {
        var w=s.terrain().publicGround;
        return Math.max(0,w.goals.size()-w.planCursor);
    }
    public static List<String> report(SettlementRecord s){var w=s.terrain().publicGround;return List.of("公共空地："+w.status,"覆盖建筑群外缘、相邻楼间空地及道路两侧；地表覆土、临崖防护，内部水坑由居民填实。", "局部等待加载 "+w.deferred.size()+"列，不阻挡其他空地工程；保留或等待："+w.skipped);}
    public static com.google.gson.JsonObject observation(ServerLevel level,SettlementRecord s){
        var w=s.terrain().publicGround;var out=new com.google.gson.JsonObject();out.addProperty("phase",w.phase);out.addProperty("cursor",w.cursor);out.addProperty("planCursor",w.planCursor);out.addProperty("signature",w.signature);out.addProperty("status",w.status);out.addProperty("initialWet",w.wet.size());out.addProperty("openWater",w.openWater.size());out.addProperty("candidateColumns",w.goals.size());out.addProperty("plannedColumns",w.planned.size());
        out.addProperty("roadsIntegrated",w.roadsIntegrated);out.addProperty("integratedRoadColumns",w.integratedRoads.size());out.addProperty("roadIntegrationCursor",w.roadCursor);
        out.addProperty("releasedConstraintReviewQueued",w.releasedConstraintReview);
        var capacity=OptionalWorkBudget.snapshot(s);out.addProperty("optionalPendingBlocks",capacity.pending());out.addProperty("optionalPendingLimit",capacity.limit());out.addProperty("optionalPlanningPaused",w.capacityPaused || capacity.full());
        out.addProperty("terrainWeight",0);out.addProperty("wallWeight",0);out.addProperty("checkpointWeight",TerrainConfig.PUBLIC_CHECKPOINT_WEIGHT.get());out.addProperty("roadWeight",TerrainConfig.PUBLIC_ROAD_WEIGHT.get());out.addProperty("roadHeightSources",w.roadHeights.size());
        var legacy=new com.google.gson.JsonArray();
        for(var p:s.terrain().supersededPositions().stream().sorted().toList()){
            var y=targetAt(s,p);if(y==null || p.getY()<=y || !level.hasChunkAt(p))continue;
            var actual=level.getBlockState(p);if(actual.isAir() || !s.terrain().supersededPaid(p,actual))continue;
            var j=new com.google.gson.JsonObject();j.addProperty("x",p.getX());j.addProperty("y",p.getY());j.addProperty("z",p.getZ());
            j.addProperty("goalY",y);j.addProperty("actual",actual.toString());j.addProperty("roadColumn",roadColumn(level,s,p));
            j.addProperty("protected",!excluded(level,s,p).isEmpty());j.addProperty("pending",TerrainService.pendingAt(s,p));legacy.add(j);
        }
        out.add("obsoleteAboveGround",legacy);
        out.addProperty("fixedRoadCheckpoints",RoadSpaceData.get(level).decorationPositions().stream()
                .filter(p->fixedRoad(level,s,p) && Objects.equals(w.anchors.get(key(p.getX(),p.getZ())),p.getY())).count());
        out.addProperty("heightVersion",w.heightVersion);out.addProperty("supersededOrders",s.terrain().projects.values().stream().filter(p->p.heightSuperseded).count());
        out.addProperty("checkpoints",w.anchors.size());out.addProperty("blockedEdges",w.barriers.values().stream().mapToInt(Integer::bitCount).sum()/2);out.addProperty("stableSweeps",w.stableSweeps);
        var checkpoints=new com.google.gson.JsonArray();w.anchors.forEach((k,y)->{var p=BlockPos.of(k);var a=new com.google.gson.JsonObject();a.addProperty("x",p.getX());a.addProperty("z",p.getZ());a.addProperty("y",y);a.addProperty("target",w.goals.getOrDefault(k,y));checkpoints.add(a);});out.add("checkpointHeights",checkpoints);
        var local=new com.google.gson.JsonArray();w.baselines.forEach((k,y)->{var p=BlockPos.of(k);var a=new com.google.gson.JsonObject();a.addProperty("x",p.getX());a.addProperty("z",p.getZ());a.addProperty("y",y);a.addProperty("target",w.goals.getOrDefault(k,y));local.add(a);});out.add("localHeights",local);
        out.addProperty("deferredColumns",w.deferred.size());
        var skipped=new com.google.gson.JsonObject();w.skipped.forEach(skipped::addProperty);out.add("skipped",skipped);
        var goals=new LinkedHashMap<>(w.goals);var planned=new HashSet<>(w.planned);var wet=new HashSet<>(w.wet);var expected=new HashMap<Long,BlockState>();
        for(var project:s.terrain().projects.values())if(project.publicGround && !project.cancelled){for(var p:project.groundSurfaces){long k=key(p.getX(),p.getZ());goals.put(k,p.getY());planned.add(k);var goal=project.placementAt(p);if(goal!=null)expected.put(k,goal.state());}for(var step:project.steps)if(project.groundSurfaces.contains(step.position()) && TerrainService.replaceableWater(step.original()))wet.add(key(step.position().getX(),step.position().getZ()));}
        out.addProperty("publishedSurfaces",planned.size());
        var actual=new com.google.gson.JsonArray();for(var e:goals.entrySet()){var p=BlockPos.of(e.getKey()).atY(e.getValue());var a=new com.google.gson.JsonObject();var xyz=new com.google.gson.JsonArray();xyz.add(p.getX());xyz.add(p.getY());xyz.add(p.getZ());a.add("position",xyz);a.addProperty("planned",planned.contains(e.getKey()));a.addProperty("initialWet",wet.contains(e.getKey()));a.addProperty("loaded",level.hasChunkAt(p));if(level.hasChunkAt(p)){a.addProperty("actual",level.getBlockState(p).toString());a.addProperty("above",level.getBlockState(p.above()).toString());var state=level.getBlockState(p);var facing=w.stairs.get(e.getKey());var desired=expected.get(e.getKey());boolean ground=desired!=null?TerrainService.satisfied(state,desired):facing!=null?BlueprintService.matchesPlacedState(state,Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING,facing)):TerrainService.satisfied(state,Blocks.DIRT.defaultBlockState()) || state.is(Blocks.COBBLESTONE) || existingGrade(level,s,p,state);a.addProperty("surfaceReady",ground && level.getBlockState(p.above()).getFluidState().isEmpty() && level.getBlockState(p.above(2)).getFluidState().isEmpty() && level.getBlockState(p.above()).getCollisionShape(level,p.above()).isEmpty() && level.getBlockState(p.above(2)).getCollisionShape(level,p.above(2)).isEmpty());}actual.add(a);}out.add("surfaces",actual);return out;
    }
}
