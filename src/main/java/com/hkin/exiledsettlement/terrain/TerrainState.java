package com.hkin.exiledsettlement.terrain;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.DiskSaveTag;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.Blocks;
import java.util.*;

/** Public terrain persists independently of the building that requested it. */
public final class TerrainState {
    public boolean enabled=true,publicPaused;
    public int surveyCursor;
    public String status="等待居民修整居住区";
    public final PublicGroundService.State publicGround=new PublicGroundService.State();
    public final Map<UUID,TerrainProject> projects=new LinkedHashMap<>();
    final TerrainProjectPages.Cache projectPages=new TerrainProjectPages.Cache();
    private final Map<UUID,Long> projectOrder=new HashMap<>();
    private long nextProjectOrder;
    private final Set<UUID> bridgeProjectIds=new LinkedHashSet<>(),migrationProjectIds=new LinkedHashSet<>();
    private final Map<UUID,UUID> escapeOwnerByProject=new HashMap<>();
    private final Map<UUID,Set<UUID>> escapeProjectsByCitizen=new HashMap<>();
    /** Derived purpose membership; publish/load and changes to purpose fields call this synchronously. */
    public void indexQueryPurpose(TerrainProject p) {
        if(projects.get(p.id)!=p)return;
        projectOrder.computeIfAbsent(p.id,id->nextProjectOrder++);
        if(p.bridge)bridgeProjectIds.add(p.id);else bridgeProjectIds.remove(p.id);
        boolean legacy=!p.cancelled && (p.publicGround && p.publicGroundVersion<PublicGroundService.HEIGHT_VERSION
                || !p.road && !p.explicit && (p.layoutVersion>0 || p.name.startsWith("修整 · "))
                    && p.layoutVersion<TerrainService.LAYOUT_VERSION);
        if(legacy)migrationProjectIds.add(p.id);else migrationProjectIds.remove(p.id);
        UUID previous=escapeOwnerByProject.get(p.id);
        if(!Objects.equals(previous,p.escapingCitizen)) {
            if(previous!=null){var ids=escapeProjectsByCitizen.get(previous);if(ids!=null){ids.remove(p.id);if(ids.isEmpty())escapeProjectsByCitizen.remove(previous);}}
            if(p.escapingCitizen==null)escapeOwnerByProject.remove(p.id);
            else {escapeOwnerByProject.put(p.id,p.escapingCitizen);escapeProjectsByCitizen.computeIfAbsent(p.escapingCitizen,id->new LinkedHashSet<>()).add(p.id);}
        }
    }
    private List<TerrainProject> purposeProjects(Collection<UUID> ids) {
        if(ids.isEmpty())return List.of();
        return ids.stream().sorted(Comparator.comparingLong(id->projectOrder.getOrDefault(id,Long.MAX_VALUE)))
                .map(projects::get).filter(Objects::nonNull).toList();
    }
    public List<TerrainProject> bridgeProjects(){return purposeProjects(bridgeProjectIds);}
    public boolean hasUnfinishedBridge() {
        for (var id : bridgeProjectIds) {
            var project = projects.get(id);
            if (project != null && project.bridge && !project.completed && !project.cancelled) return true;
        }
        return false;
    }
    public List<TerrainProject> migrationCandidates(){return purposeProjects(migrationProjectIds);}
    public List<TerrainProject> escapeProjects(UUID citizen){return purposeProjects(escapeProjectsByCitizen.getOrDefault(citizen,Set.of()));}
    /** Completed cuts may still advise a resident crossing them; do not drop history. */
    public List<TerrainProject> advisoryEscapes(){return purposeProjects(escapeOwnerByProject.keySet());}
    private final Set<UUID> playerBridgeIds=new LinkedHashSet<>();
    /** Rebuilt by index/load; historic soil orders do not enter every bridge-road probe. */
    public List<TerrainProject> playerBridges(){return playerBridgeIds.stream().map(projects::get)
            .filter(p->p!=null&&p.playerBridge!=null&&!p.cancelled).toList();}
    public final Set<UUID> surveyed=new LinkedHashSet<>();
    public final Set<Long> suppressed=new LinkedHashSet<>();
    public final Map<BlockPos,UUID> cells=new it.unimi.dsi.fastutil.objects.Object2ObjectOpenCustomHashMap<>(new it.unimi.dsi.fastutil.Hash.Strategy<BlockPos>() {
        public int hashCode(BlockPos at){return at==null?0:it.unimi.dsi.fastutil.HashCommon.long2int(it.unimi.dsi.fastutil.HashCommon.mix(at.asLong()));}
        public boolean equals(BlockPos a,BlockPos b){return Objects.equals(a,b);}
    });
    private final Set<UUID> unfinishedProjects=new LinkedHashSet<>();
    private void workChanged(TerrainProject p){
        if(projects.get(p.id)!=p)return;
        indexQueryPurpose(p);
        if(!p.cancelled && !p.completed && !p.done())unfinishedProjects.add(p.id);else unfinishedProjects.remove(p.id);
    }
    /** Live frontier only; completed history does not enter admission scans. */
    public List<TerrainProject> unfinishedProjects(){return unfinishedProjects.stream().map(projects::get)
            .filter(p->p!=null && !p.cancelled && !p.completed && !p.done()).toList();}
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Set<UUID>> projectsByPosition=new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Set<UUID>> projectsByColumn=new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
    private final Map<UUID,Set<UUID>> projectsByDependency=new HashMap<>();
    private final Map<UUID,Set<UUID>> indexedDependencies=new HashMap<>();
    private final Map<UUID,List<TerrainProject>> dependencySnapshots=new HashMap<>();
    private final Set<UUID> legacyFoundationIds=new LinkedHashSet<>();
    private final Map<UUID,List<TerrainProject.Step>> indexedSteps=new HashMap<>();
    private final Set<BlockPos> connectionMembership=new HashSet<>();
    private final List<BlockPos> connectionPositions=new ArrayList<>();
    private int connectionCursor;
    private void trackConnection(BlockPos at,BlockState state){
        if(com.hkin.exiledsettlement.blueprint.BlueprintBlockStateResolver.connectionState(state)
                && connectionMembership.add(at))connectionPositions.add(at.immutable());
    }
    /** Derived, bounded maintenance for paid terrain rails, including completed and retired history. */
    public void refreshPaidConnections(net.minecraft.server.level.ServerLevel level){
        long deadline=System.nanoTime()+500_000L;
        for(int n=0;n<Math.min(32,connectionPositions.size()) && (n==0 || System.nanoTime()<deadline);n++){
            if(connectionCursor>=connectionPositions.size())connectionCursor=0;
            var at=connectionPositions.get(connectionCursor++);
            if(!level.hasChunkAt(at))continue;
            var current=level.getBlockState(at);
            if(!com.hkin.exiledsettlement.blueprint.BlueprintBlockStateResolver.connectionState(current))continue;
            var evidence=supersededPaid.get(at);
            boolean paid=evidence!=null && evidence.getBlock()==current.getBlock();
            if(!paid)paid=projectsAtStream(at).anyMatch(p->p.indices(at).stream().anyMatch(i->{
                var step=p.steps.get(i);
                return step.target().getBlock()==current.getBlock() && step.fill()
                        && (p.retiredPaid.get(i) || !p.abandoned.get(i) && (i<p.cursor || p.finished.get(i)));
            }));
            if(paid)com.hkin.exiledsettlement.blueprint.BlueprintBlockStateResolver.refreshAround(level,at);
        }
    }
    private void indexPositions(TerrainProject project){
        if(projects.get(project.id)!=project)return;
        var before=indexedSteps.put(project.id,project.steps);
        if(before==project.steps)return;
        if(before!=null)for(var step:before){var owners=projectsByPosition.get(step.position().asLong());if(owners!=null){owners.remove(project.id);if(owners.isEmpty())projectsByPosition.remove(step.position().asLong());}
            long column=BlockPos.asLong(step.position().getX(),0,step.position().getZ());var columns=projectsByColumn.get(column);if(columns!=null){columns.remove(project.id);if(columns.isEmpty())projectsByColumn.remove(column);}}
        for(var step:project.steps){trackConnection(step.position(),step.target());projectsByPosition.computeIfAbsent(step.position().asLong(),k->new LinkedHashSet<>()).add(project.id);
            projectsByColumn.computeIfAbsent(BlockPos.asLong(step.position().getX(),0,step.position().getZ()),k->new LinkedHashSet<>()).add(project.id);}
    }
    public List<TerrainProject> projectsInColumn(BlockPos at){return projectsByColumn.getOrDefault(BlockPos.asLong(at.getX(),0,at.getZ()),Set.of()).stream().map(projects::get).filter(Objects::nonNull).toList();}
    /** All overlapping historical candidates; callers still check current status/evidence. */
    public List<TerrainProject> projectsAt(BlockPos at){
        return projectsAtStream(at).toList();
    }
    /** Read-only short-circuit queries keep historical order without eagerly visiting every overlap. */
    public java.util.stream.Stream<TerrainProject> projectsAtStream(BlockPos at){
        if(at==null)return java.util.stream.Stream.empty();
        var ids=projectsByPosition.get(at.asLong());if(ids==null)return java.util.stream.Stream.empty();
        return ids.stream().map(projects::get).filter(p->p!=null && !p.indices(at).isEmpty());
    }
    /** The first live final target in the same positional-index order. placementAt
     * itself checks current membership and abandoned actions, so it needs only one
     * index lookup. Air is an authoritative target, not permission to try a later
     * project. The caller has already checked excluded's own target first. */
    com.hkin.exiledsettlement.blueprint.BlueprintPlacement firstPlannedPlacementAt(BlockPos at,TerrainProject excluded){
        if(at==null)return null;
        var ids=projectsByPosition.get(at.asLong());if(ids==null)return null;
        for(var id:ids){
            var project=projects.get(id);
            if(project==null || project==excluded || project.cancelled)continue;
            var goal=project.placementAt(at);if(goal!=null)return goal;
        }
        return null;
    }
    public List<TerrainProject> dependingOn(UUID id){
        return dependencySnapshots.computeIfAbsent(id,key->{
            var ids=projectsByDependency.get(key);if(ids==null)return List.of();
            // Membership is maintained synchronously by ProjectDependencies.
            // Keep live project objects so completion/cancellation is observed
            // immediately without rebuilding a historical list at every action.
            return ids.stream().map(projects::get).filter(Objects::nonNull).toList();
        });
    }
    /** Filter the existing dependency index, preserving the full map's original
     * publication order even when a dependency was attached later. */
    public List<TerrainProject> orderedDependents(UUID id){
        return purposeProjects(projectsByDependency.getOrDefault(id,Set.of()));
    }
    public List<TerrainProject> legacyFoundations(){
        return legacyFoundationIds.stream().map(projects::get).filter(p->p!=null && !p.cancelled && !p.road && !p.publicGround
                && p.layoutVersion>0 && p.layoutVersion<TerrainService.LAYOUT_VERSION).toList();
    }
    private void dependenciesChanged(TerrainProject p){
        if(projects.get(p.id)!=p)return;
        var before=indexedDependencies.getOrDefault(p.id,Set.of());
        before.forEach(dependencySnapshots::remove);p.dependencies.forEach(dependencySnapshots::remove);
        for(var id:before)if(!p.dependencies.contains(id)){
            var owners=projectsByDependency.get(id);if(owners!=null){owners.remove(p.id);if(owners.isEmpty())projectsByDependency.remove(id);}
        }
        for(var id:p.dependencies)if(!before.contains(id))projectsByDependency.computeIfAbsent(id,k->new LinkedHashSet<>()).add(p.id);
        indexedDependencies.put(p.id,new HashSet<>(p.dependencies));
    }
    // Derived on publish/load, never saved. Shared headroom can obscure a deck
    // in cells, so walking surfaces need their own overlap-preserving index.
    private final Map<BlockPos,Set<UUID>> bridgeSurfaces=new HashMap<>();
    private final Map<Long,Set<UUID>> bridgeColumns=new HashMap<>();
    public TerrainProject bridgeSurface(BlockPos at) {
        for(var id:bridgeSurfaces.getOrDefault(at,Set.of())) {
            var p=projects.get(id);
            if(p!=null && p.bridge && (!p.cancelled || p.completed) && p.accessSurfaces.contains(at))return p;
        }
        return null;
    }
    public boolean bridgeColumn(BlockPos at) {
        for(var id:bridgeColumns.getOrDefault(BlockPos.asLong(at.getX(),0,at.getZ()),Set.of())) {
            var p=projects.get(id);
            if(p!=null && p.bridge && (!p.cancelled || p.completed)
                    && p.bridgeDeck.stream().anyMatch(q->q.getX()==at.getX() && q.getZ()==at.getZ()))return true;
        }
        return false;
    }
    public final Map<UUID,String> blockers=new LinkedHashMap<>();
    public final Map<UUID,CompoundTag> surveys=new LinkedHashMap<>();
    public final Map<UUID,java.util.function.Supplier<CompoundTag>> surveySnapshots=new HashMap<>();
    public final Map<Long,Integer> platformPlanes=new LinkedHashMap<>();
    private record GroundPlane(UUID project,BlockPos position) { }
    private final Map<Long,GroundPlane> publicPlanes=new HashMap<>();
    final Map<Long,Map<Integer,BlockState>> supersededOriginals=new HashMap<>();
    private final Map<BlockPos,BlockState> supersededPaid=new HashMap<>();
    private DiskSaveTag.Writer frozenPayments;
    private boolean immutablePaymentKeys = true;
    private final Map<BlockPos,BlockState> escapeSupports=new LinkedHashMap<>();
    // Derived from the same payment evidence on load. An optional grade
    // cannot undermine a live personal tread in order to reach a lower plane.
    private final Map<Long,Set<BlockPos>> supportColumns=new HashMap<>();
    public void recordEscapeSupport(BlockPos at,BlockState state){
        var cell=at.immutable();
        escapeSupports.put(cell,state);
        supportColumns.computeIfAbsent(BlockPos.asLong(at.getX(),0,at.getZ()),k->new HashSet<>()).add(cell);
    }
    boolean lowerThanTread(net.minecraft.server.level.ServerLevel level,BlockPos surface){
        var column=supportColumns.get(BlockPos.asLong(surface.getX(),0,surface.getZ()));
        if(column==null || !level.hasChunkAt(surface))return false;
        for(var cell:column)if(cell.getY()>surface.getY() && escapeSupport(cell,level.getBlockState(cell)))return true;
        return false;
    }
    public boolean escapeSupport(BlockPos at,BlockState current) {
        var paid=escapeSupports.get(at);
        // Natural turf growth preserves a full dirt tread. Never infer support
        // from a receipt alone if the block is missing or has been replaced.
        return paid!=null && (current.equals(paid) || paid.is(Blocks.DIRT) && current.is(Blocks.GRASS_BLOCK));
    }
    private it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<List<BlockPos>> supersededColumns;
    public boolean supersededPaid(BlockPos at,BlockState current) {
        var target=supersededPaid.get(at);return target!=null && TerrainService.satisfied(current,target);
    }
    public boolean registeredPublicPaid(BlockPos at,BlockState current){
        return projectsAtStream(at).filter(p->!p.cancelled && p.publicGround && !p.roadReclaim)
                .anyMatch(p->p.indices(at).stream().anyMatch(i->p.steps.get(i).fill() && p.finished.get(i)
                    && !p.abandoned.get(i) && TerrainService.satisfied(current,p.steps.get(i).target())));
    }
    /** A paid fill existed here; its material may change in a later shared plan. */
    public boolean paidFillEvidence(BlockPos at){return supersededPaid.containsKey(at);}
    public Set<BlockPos> supersededPositions(){return Set.copyOf(supersededPaid.keySet());}
    public List<BlockPos> supersededColumn(BlockPos at) {
        if (supersededColumns == null) {
            supersededColumns = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
            for (var position : supersededPaid.keySet()) indexPaidColumn(position);
        }
        return supersededColumns.getOrDefault(BlockPos.asLong(at.getX(), 0, at.getZ()), List.of());
    }

    private void indexPaidColumn(BlockPos at) {
        long key = BlockPos.asLong(at.getX(), 0, at.getZ());
        supersededColumns.computeIfAbsent(key, ignored -> new ArrayList<>()).add(at);
    }

    private void recordSupersededPayment(BlockPos at, BlockState state) {
        BlockState previous = supersededPaid.put(at, state);
        if (previous != state) frozenPayments = null;
        if (previous == null) {
            // Nonstandard positions may be mutated through an external alias without a map edit.
            if (at.getClass() != BlockPos.class) immutablePaymentKeys = false;
            if (supersededColumns != null) indexPaidColumn(at);
        }
    }
    public boolean supersededChanged(BlockPos at,BlockState current) {
        var target=supersededPaid.get(at);return target!=null && !current.isAir() && !TerrainService.satisfied(current,target) && !currentPaid(at,current);
    }
    private boolean currentPaid(BlockPos at,BlockState current){
        var project=projects.get(cells.get(at));if(project==null || project.cancelled)return false;
        var goal=project.placementAt(at);if(goal==null || !TerrainService.satisfied(current,goal.state()))return false;
        return project.indices(at).stream().anyMatch(i->!project.abandoned.get(i) && project.steps.get(i).fill() && (i<project.cursor || project.finished.get(i)));
    }
    /** Derived from frozen projects, including after loading; cancellation removes authority. */
    public BlockPos publicPlane(BlockPos column) {
        var plane=publicPlanes.get(BlockPos.asLong(column.getX(),0,column.getZ()));
        if(plane==null)return null;
        var project=projects.get(plane.project());
        return project!=null && !project.cancelled && !project.heightSuperseded
                && project.publicGroundVersion>=PublicGroundService.HEIGHT_VERSION
                && project.groundSurfaces.contains(plane.position())?plane.position():null;
    }
    /** A finished road column records who paid for the old blocks. Outside a
     * joint height plan the active road contract owns the next target, provided
     * every live claimant in that column agrees. Never release the old physical
     * payment until normal publication has validated the replacement work. */
    public BlockPos roadPlane(SettlementRecord settlement,BlockPos column) {
        var previous=publicPlane(column);
        if(previous==null || enabled && !publicPaused)return previous;
        var plane=publicPlanes.get(BlockPos.asLong(column.getX(),0,column.getZ()));
        var order=projects.get(plane.project());
        if(!order.road || order.explicit || order.bridge || order.roadReclaim)return previous;
        BlockPos next=null;
        for(var route:settlement.autoRoads().routes.values()){
            if(route.suppressed || route.p0Invalidated)continue;
            var desired=route.cellInColumn(column);
            if(desired==null)continue;
            if(next!=null && !next.equals(desired))return previous;
            next=desired;
        }
        return next==null?previous:next;
    }
    void restoreGroundPlanes(TerrainProject owner) {
        for (var at : owner.groundSurfaces) {
            long key = BlockPos.asLong(at.getX(), 0, at.getZ());
            var plane = publicPlanes.get(key);
            if (plane != null && projects.get(plane.project()) != null && projects.get(plane.project()).cancelled)
                publicPlanes.put(key, new GroundPlane(owner.id, at));
        }
    }
    // New public columns may arrive during a retained layer survey, even in the same tick.
    long groundPublication;
    public void index(TerrainProject project) {
        if (project.publicGround && !project.road) groundPublication++;
        if(!projects.containsKey(project.id))projectOrder.remove(project.id);
        projects.put(project.id,project);
        indexQueryPurpose(project);
        if(project.playerBridge!=null)playerBridgeIds.add(project.id);else playerBridgeIds.remove(project.id);
        // Earlier column retirement marked an entire multi-column carrier obsolete.
        // Other saved, unfinished columns remain committed work, without changing any step.
        if(project.publicGround && project.heightSuperseded && !project.cancelled && !project.done()
                && project.publicGroundVersion>=PublicGroundService.HEIGHT_VERSION
                && project.hasUnfinishedGroundColumn())project.heightSuperseded=false;
        project.workChanged=()->workChanged(project);workChanged(project);
        if(!project.cancelled && !project.road && !project.publicGround && project.layoutVersion>0
                && project.layoutVersion<TerrainService.LAYOUT_VERSION)legacyFoundationIds.add(project.id);
        else legacyFoundationIds.remove(project.id);
        project.geometryChanged=()->{indexPositions(project);workChanged(project);};indexPositions(project);
        ((ProjectDependencies)project.dependencies).changed=()->dependenciesChanged(project);
        dependenciesChanged(project);
        if(project.bridge) {
            for(var at:project.accessSurfaces)bridgeSurfaces.computeIfAbsent(at,k->new LinkedHashSet<>()).add(project.id);
            for(var at:project.bridgeDeck)bridgeColumns.computeIfAbsent(BlockPos.asLong(at.getX(),0,at.getZ()),k->new LinkedHashSet<>()).add(project.id);
        }
        if(project.heightSuperseded || project.publicGround)for(int i=0;i<project.steps.size();i++){
            var step=project.steps.get(i);var at=step.position();
            supersededOriginals.computeIfAbsent(BlockPos.asLong(at.getX(),0,at.getZ()),k->new HashMap<>()).putIfAbsent(at.getY(),step.original());
            if(step.fill() && (project.retiredPaid.get(i) || project.heightSuperseded && !project.abandoned.get(i) && (i<project.cursor || project.finished.get(i)))){recordSupersededPayment(at,step.target());}
        }
        if(project.publicGround&&!project.cancelled&&!project.bridge&&project.playerBridge==null){
            project.indexedPublicEvidenceOwner=this;project.indexedPublicEvidenceSource=project.steps;project.indexedGroundRevision=project.groundSurfaceRevision();project.indexedRetirementRevision=project.retirementRevision;
        }else{project.indexedPublicEvidenceOwner=null;project.indexedPublicEvidenceSource=null;project.indexedGroundRevision=Long.MIN_VALUE;}
        if(project.publicGround && !project.cancelled)for(var p:project.groundSurfaces)publicPlanes.put(BlockPos.asLong(p.getX(),0,p.getZ()),new GroundPlane(project.id,p));
        if(!project.cancelled)for(int i=0;i<project.steps.size();i++){
            if(project.abandoned.get(i))continue;
            var at = project.steps.get(i).position();
            var previous = projects.get(cells.get(at));
            // Preserve the surviving placement as history until new work at
            // this exact position is admitted. An unfinished neighbouring cell
            // must not hide the new order, including after a save and reload.
            if (previous == project) continue;
            if (previous == null || previous.completed || previous.cancelled
                    || previous.placementAt(at) == null
                    || project.pendingAt(at) && !previous.pendingAt(at))
                cells.put(at, project.id);
        }
        else for(int i=0;i<project.cursor;i++)if(project.steps.get(i).fill())cells.putIfAbsent(project.steps.get(i).position(),project.id);
    }
    /** Column-local handoff of an already indexed public carrier. Historical
     * position/dependency membership and other columns' height ownership stay intact. */
    public void retireColumn(TerrainProject project,BlockPos at){
        var local=project.indicesInColumn(at);
        boolean localOnly=projects.get(project.id)==project&&indexedSteps.get(project.id)==project.steps
                &&project.publicGround&&!project.cancelled&&!project.bridge&&project.playerBridge==null
                &&project.indexedPublicEvidenceOwner==this&&project.indexedPublicEvidenceSource==project.steps
                &&project.indexedGroundRevision==project.groundSurfaceRevision()&&project.indexedRetirementRevision==project.retirementRevision;
        boolean superseded=project.heightSuperseded;
        project.retireColumn(at);
        // A change in whole-carrier authority or externally replaced geometry
        // still receives the original complete synchronization exactly once.
        if(!localOnly||superseded!=project.heightSuperseded)index(project);
        else{
            for(int i:local){var step=project.steps.get(i);var p=step.position();
                supersededOriginals.computeIfAbsent(BlockPos.asLong(p.getX(),0,p.getZ()),k->new HashMap<>()).putIfAbsent(p.getY(),step.original());
                if(step.fill()&&project.retiredPaid.get(i)){recordSupersededPayment(p,step.target());}
            }
            project.indexedGroundRevision=project.groundSurfaceRevision();project.indexedRetirementRevision=project.retirementRevision;workChanged(project);
        }
        for(int i:local)cells.remove(project.steps.get(i).position(),project.id);
    }
    public CompoundTag save() { return save(false); }

    public CompoundTag freezeProjectForDisk(TerrainProject project) {
        return projectPages.freezeProjectForDisk(project);
    }

    private ListTag savePayments(boolean fileSnapshot) {
        if (!fileSnapshot || !immutablePaymentKeys || supersededPaid.isEmpty()) return saveStates(supersededPaid, fileSnapshot);
        if (frozenPayments == null) frozenPayments = freezeStates(supersededPaid);
        return DiskSaveTag.list(frozenPayments);
    }

    private static ListTag saveStates(Map<BlockPos,BlockState> states, boolean fileSnapshot) {
        if (states.isEmpty()) return new ListTag();
        if (!fileSnapshot) {
            var list = new ListTag();
            states.forEach((at, state) -> {
                var entry = new CompoundTag();
                entry.putLong("At", at.asLong());
                entry.put("State", NbtUtils.writeBlockState(state));
                list.add(entry);
            });
            return list;
        }
        return DiskSaveTag.list(freezeStates(states));
    }

    private static DiskSaveTag.Writer freezeStates(Map<BlockPos,BlockState> states) {
        // Capture the exact iteration order and values now. Paid evidence has tens of
        // thousands of positions but usually only a handful of distinct block states.
        long[] positions = new long[states.size()];
        BlockState[] values = new BlockState[positions.length];
        int i = 0;
        for (var entry : states.entrySet()) {
            positions[i] = entry.getKey().asLong();
            values[i++] = entry.getValue();
        }
        return output -> {
            var byState = new IdentityHashMap<BlockState, byte[]>();
            output.writeByte(Tag.TAG_COMPOUND);
            output.writeInt(positions.length);
            for (int j = 0; j < positions.length; j++) {
                output.writeByte(Tag.TAG_LONG);
                output.writeUTF("At");
                output.writeLong(positions[j]);
                output.write(byState.computeIfAbsent(values[j], TerrainState::encodeStateTail));
            }
        };
    }

    private static byte[] encodeStateTail(BlockState state) {
        var bytes = new java.io.ByteArrayOutputStream();
        try (var output = new java.io.DataOutputStream(bytes)) {
            output.writeByte(Tag.TAG_COMPOUND);
            output.writeUTF("State");
            NbtUtils.writeBlockState(state).write(output);
            output.writeByte(Tag.TAG_END);
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
        return bytes.toByteArray();
    }

    public CompoundTag save(boolean fileSnapshot) {
        var t=new CompoundTag();t.putInt("DefaultOnVersion",1);t.putBoolean("Enabled",enabled);t.putBoolean("PublicPaused",publicPaused);t.putInt("SurveyCursor",surveyCursor);t.putString("Status",status);t.put("PublicGround",fileSnapshot ? publicGround.freezeForDisk() : publicGround.save());
        t.put("SupersededPaidEvidence", savePayments(fileSnapshot));
        t.put("EscapeSupports", saveStates(escapeSupports, fileSnapshot));
        projectPages.save(t,projects.values(),fileSnapshot);
        var pending=new ListTag();surveys.forEach((id,tag)->pending.add(surveySnapshots.containsKey(id)?surveySnapshots.get(id).get():tag.copy()));t.put("Surveys",pending);
        var ids=new ListTag();surveyed.forEach(id->{var a=new CompoundTag();a.putUUID("Id",id);ids.add(a);});t.put("Surveyed",ids);
        t.putLongArray("Suppressed",suppressed.stream().mapToLong(Long::longValue).toArray());
        var planes=new ListTag();platformPlanes.forEach((column,y)->{var a=new CompoundTag();a.putLong("Column",column);a.putInt("Y",y);planes.add(a);});t.put("PlatformPlanes",planes);return t;
    }
    public void load(CompoundTag t) {
        if(t.contains("PublicGround"))publicGround.load(t.getCompound("PublicGround"));
        enabled=!t.contains("DefaultOnVersion") || t.getBoolean("Enabled");publicPaused=t.contains("DefaultOnVersion") && t.getBoolean("PublicPaused");surveyCursor=t.getInt("SurveyCursor");if(t.contains("Status"))status=t.getString("Status");
        projectPages.load(t,this::index);
        var evidence=t.getList("SupersededPaidEvidence",Tag.TAG_COMPOUND);for(int i=0;i<evidence.size();i++){var a=evidence.getCompound(i);supersededPaid.putIfAbsent(BlockPos.of(a.getLong("At")),NbtUtils.readBlockState(net.minecraft.core.registries.BuiltInRegistries.BLOCK.asLookup(),a.getCompound("State")));}supersededColumns=null;
        frozenPayments = null;
        if (immutablePaymentKeys && !supersededPaid.isEmpty()) frozenPayments = freezeStates(supersededPaid);
        supersededPaid.forEach(this::trackConnection);
        escapeSupports.clear();supportColumns.clear();var escape=t.getList("EscapeSupports",Tag.TAG_COMPOUND);for(int i=0;i<escape.size();i++){var a=escape.getCompound(i);recordEscapeSupport(BlockPos.of(a.getLong("At")),NbtUtils.readBlockState(net.minecraft.core.registries.BuiltInRegistries.BLOCK.asLookup(),a.getCompound("State")));}
        var pending=t.getList("Surveys",Tag.TAG_COMPOUND);for(int i=0;i<pending.size();i++){var a=pending.getCompound(i);surveys.put(a.getUUID("Dependency"),a);}
        var ids=t.getList("Surveyed",Tag.TAG_COMPOUND);for(int i=0;i<ids.size();i++)surveyed.add(ids.getCompound(i).getUUID("Id"));
        for(long at:t.getLongArray("Suppressed"))suppressed.add(at);
        var planes=t.getList("PlatformPlanes",Tag.TAG_COMPOUND);for(int i=0;i<planes.size();i++){var a=planes.getCompound(i);platformPlanes.put(a.getLong("Column"),a.getInt("Y"));}
    }
}
