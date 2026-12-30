package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.terrain.TerrainSurface;
import com.hkin.exiledsettlement.building.BuildingRecord;
import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.*;
import java.util.List;
import java.util.*;
import com.hkin.exiledsettlement.road.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.Direction;

/** Snapshot unrelated interiors once per route, rather than scanning buildings per node. */
public final class CitizenGroundNavigation extends GroundPathNavigation {
    private List<BuildingRecord> excludedInteriors = List.of();
    private final Map<Long,List<InteriorBounds>> excludedInteriorChunks=new HashMap<>();
    private List<InteriorBounds> searchInteriors=List.of();
    private boolean searching;
    private SettlementRecord configuredSettlement;
    private BlockPos configuredOrigin, configuredTarget;
    private long configuredTick = Long.MIN_VALUE;
    private int detourAllowance;
    private List<com.hkin.exiledsettlement.terrain.TerrainProject> worksites=List.of();
    private boolean returnTrip;
    private InteriorBounds commutingMine;
    private boolean loadedRegionOnly;
    private BlockPos descentLanding;

    /** Outdoor egress surveys only inspect terrain already present on the server thread. */
    void restrictToLoadedRegion() { loadedRegionOnly = true; }
    private Set<BlockPos> roadTransit=Set.of();
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet roadColumns=new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<PathType> searchCellTypes =
            new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
    private final NeighborTypes neighborTypes = new NeighborTypes();

    /** Neighbor cubes on a walking surface overlap. Each slot records the actual coordinate
     * and the first response of its block/fluid hooks for this synchronous search only. */
    private static final class NeighborTypes {
        private static final PathType[] TYPES = PathType.values();
        private final long[] positions = new long[1024];
        private final byte[] results = new byte[1024]; // 0 = empty, 1 = no hazard, 2+ = path type
        private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        void clear() {
            Arrays.fill(results, (byte) 0);
        }

        PathType around(PathfindingContext context, int x, int y, int z) {
            // Preserve WalkNodeEvaluator.checkNeighbourBlocks' first-match order and skip the central column.
            for (int dx = -1; dx <= 1; dx++)
                for (int dy = -1; dy <= 1; dy++)
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dz == 0) continue;
                        PathType response = at(context, x + dx, y + dy, z + dz);
                        if (response != null) return response;
                    }
            return PathType.WALKABLE;
        }

        private PathType at(PathfindingContext context, int x, int y, int z) {
            int slot = (x & 15) | ((z & 15) << 4) | ((y & 3) << 8);
            long position = BlockPos.asLong(x, y, z);
            int code = results[slot] & 255;
            if (code != 0 && positions[slot] == position) return code == 1 ? null : TYPES[code - 2];

            var raw = context.getPathTypeFromState(x, y, z);
            var region = context.level();
            cursor.set(x, y, z);
            var state = region.getBlockState(cursor);
            PathType response = state.getAdjacentBlockPathType(region, cursor, null, raw);
            if (response == null) response = state.getFluidState().getAdjacentBlockPathType(region, cursor, null, raw);
            if (response == null) {
                response = switch (raw) {
                    case DAMAGE_OTHER -> PathType.DANGER_OTHER;
                    case DAMAGE_FIRE, LAVA -> PathType.DANGER_FIRE;
                    case WATER -> PathType.WATER_BORDER;
                    case DAMAGE_CAUTIOUS -> PathType.DAMAGE_CAUTIOUS;
                    default -> null;
                };
            }
            positions[slot] = position;
            results[slot] = (byte) (response == null ? 1 : response.ordinal() + 2);
            return response;
        }
    }
    /** Immutable only for one synchronous native search; never reused across world changes. */
    private record InteriorBounds(int minX,int minY,int minZ,int maxX,int maxY,int maxZ){
        static InteriorBounds of(BuildingRecord b){var min=b.minCorner();var max=b.maxCorner();return new InteriorBounds(min.getX(),min.getY(),min.getZ(),max.getX(),max.getY(),max.getZ());}
        boolean contains(int x,int y,int z){return x>=minX&&x<=maxX&&z>=minZ&&z<=maxZ&&y>=minY&&y<=maxY+1;}
        boolean blocks(int x,int y,int z){return x>minX&&x<maxX&&z>minZ&&z<maxZ&&y>=minY&&y<=maxY;}
    }
    private final List<String> roadProbeTrace=new ArrayList<>();
    public com.google.gson.JsonObject roadProbeDiagnostic(){
        var out=new com.google.gson.JsonObject();out.addProperty("origin",String.valueOf(configuredOrigin));out.addProperty("target",String.valueOf(configuredTarget));
        out.add("allowed",new com.google.gson.Gson().toJsonTree(roadTransit.stream().map(BlockPos::toShortString).sorted().toList()));
        out.add("nativeNeighbors",new com.google.gson.Gson().toJsonTree(roadProbeTrace));return out;
    }
    public void detourAllowance(int value){detourAllowance=Math.clamp(value,0,64);setMaxVisitedNodesMultiplier(1F+detourAllowance/32F);}
    @Override protected Path createPath(java.util.Set<BlockPos> targets,int regionOffset,boolean offsetUpward,int accuracy,float followRange){
        int allowance=Math.max(detourAllowance,ApartmentHomeNavigation.allowance(mob,targets));
        setMaxVisitedNodesMultiplier(1F+allowance/32F);
        snapshotSearchInteriors();
        try{return super.createPath(targets,regionOffset,offsetUpward,accuracy,followRange+allowance);}
        finally{searching=false;searchInteriors=List.of();excludedInteriorChunks.clear();searchCellTypes.clear();neighborTypes.clear();}
    }
    private void snapshotSearchInteriors(){
        searchInteriors=excludedInteriors.stream().map(InteriorBounds::of).toList();
        excludedInteriorChunks.clear();searching=true;
    }
    private void indexRoadColumns(){roadColumns.clear();for(var at:roadTransit)roadColumns.add(net.minecraft.world.level.ChunkPos.asLong(at.getX(),at.getZ()));}
    public CitizenGroundNavigation(Mob mob, Level level) { super(mob, level); }

    public void destination(SettlementRecord settlement, BlockPos origin, BlockPos target) {
        // Hundreds of road candidates can share one destination in a single
        // route search. Reuse its snapshot instead of rescanning every building.
        long now = level.getGameTime();
        if (configuredTick == now && configuredSettlement == settlement
                && origin.equals(configuredOrigin) && target.equals(configuredTarget)) return;
        configuredTick = now;
        configuredSettlement = settlement;
        configuredOrigin = origin.immutable();
        configuredTarget = target.immutable();
        commutingMine=null;
        worksites=settlement==null?List.of():settlement.terrain().playerBridges().stream()
                .filter(p->!p.completed && p.playerBridge.buildingModel).toList();
        // Work, meals and sleep share one home range. A harmless drop can
        // sever the only return route as soon as the resident changes tasks.
        returnTrip = settlement != null;
        if(settlement!=null && !mob.isInWater()){
            var c=settlement.citizen(CitizenProjectionService.citizenId(mob));
            if(c!=null && CitizenProjectionService.matches(mob,c.id())){
                if (c.profession() == CitizenProfession.MINER && c.workState() == CitizenWorkState.TO_MINE) {
                    var mine = settlement.building(c.workBuildingId());
                    if (mine != null && mine.active() && mine.type() == BuildingType.MINE && mine.customTemplate() == null
                            && contains(mine, target) && !contains(mine, origin)) commutingMine = InteriorBounds.of(mine);
                }
            }
        }
        roadTransit=connectedRoadTransit(origin,target);
        indexRoadColumns();
        roadProbeTrace.clear();
        excludedInteriors = settlement == null ? List.of() : settlement.buildings().stream()
                .filter(b -> b.active() && b.operational() && !b.type().isDynamicArea()
                        && b.type() != BuildingType.WAGON && b.type() != BuildingType.STARTER_CAMP
                        && b.type() != BuildingType.CITY_GATE && b.type() != BuildingType.CITY_WALL
                        && b.type().category() != com.hkin.exiledsettlement.building.BuildingCategory.RECREATION)
                .filter(b -> !contains(b, origin) && !contains(b, target)).toList();
        excludedInteriorChunks.clear();
    }

    /** This synchronous search keeps the original building snapshot. Filter it
     * once per visited chunk rather than once for every native path node. */
    private boolean interiorBlocked(int x,int y,int z){
        if(!searching){for(var b:excludedInteriors)if(InteriorBounds.of(b).blocks(x,y,z))return true;return false;}
        var local=excludedInteriorChunks.computeIfAbsent(net.minecraft.world.level.ChunkPos.asLong(x>>4,z>>4),key->{
            int minX=(x>>4)<<4,minZ=(z>>4)<<4;
            return searchInteriors.stream().filter(b->b.maxX>minX && b.minX<minX+15
                    && b.maxZ>minZ && b.minZ<minZ+15).toList();
        });
        for(var b:local)if(b.blocks(x,y,z))return true;
        return false;
    }

    /** A fence post or a wall intrudes into the nominal air cell
     * above it, including in workshops, barns and open terrain. */
    static boolean raisedObstacle(net.minecraft.world.level.BlockGetter level,BlockPos feet){
        var below=feet.below();
        var state=level.getBlockState(below);
        if(state.isAir())return false;
        var shape=state.getCollisionShape(level,below);
        return !shape.isEmpty() && shape.max(Direction.Axis.Y)>1.001D;
    }
    /** A loaded terrain border can contain no ticking entities.
     * Do not direct live residents over that line. Survey bodies that
     * have not entered the world still use their own loading checks. */
    static boolean canEnter(Mob body,BlockPos point){
        if(!(body.level() instanceof ServerLevel server) || !body.isAddedToLevel())return true;
        if (!CitizenSimulationArea.canEnter(body,point)) return false;
        // This gate is shared by native waypoints and construction steps.
        // Never plan a detour across the same collapsing work surface.
        var floor=point.below();
        return !TerrainSurface.unstableSediment(server,floor,server.getBlockState(floor));
    }
    public boolean permitsWaypoint(BlockPos point) {
        return canEnter(mob,point) && (roadTransit.isEmpty() || roadTransit.contains(point))
                && excludedInteriors.stream().noneMatch(b -> contains(b, point));
    }

    /** If both ends already stand on connected paid roads, keep the ordinary
     * path on that physical network instead of cutting across pits or roofs.
     * A bounded local miss leaves ordinary off-road approach/navigation intact. */
    private Set<BlockPos> connectedRoadTransit(BlockPos origin,BlockPos target){
        // A neighbourhood survey has no preferred road. Treating its
        // origin as the end of a zero-length route would cut the entire
        // reachable component down to the tile under the front door.
        if(origin.equals(target) || !(level instanceof ServerLevel server))return Set.of();
        var roads=RoadSpaceData.get(server);BlockPos start=null;var end=target.below();
        // Feet in the lower half of a stair/slab share its integer block Y;
        // a real jump can put the feet two cells over their road support.
        for(var candidate:List.of(origin.below(),origin,origin.below(2))){
            if(!roads.contains(candidate) || !AdaptiveRoadService.walkSurface(server,candidate))continue;
            var state=server.getBlockState(candidate);
            if(candidate.equals(origin) && !(state.getBlock() instanceof net.minecraft.world.level.block.StairBlock
                    || state.getBlock() instanceof net.minecraft.world.level.block.SlabBlock))continue;
            if(candidate.equals(origin.below(2)) && mob.onGround())continue;
            start=candidate;break;
        }
        if(start==null || !roads.contains(end)
                || !AdaptiveRoadService.walkSurface(server,end))return Set.of();
        var settlement=configuredSettlement!=null?configuredSettlement:
                com.hkin.exiledsettlement.settlement.SettlementSavedData.get(server).findContaining(start).orElse(null);
        var actualStart=start;
        var preferred=settlement==null?null:settlement.autoRoads().routes.values().stream()
                .filter(r->!r.suppressed && r.accessConnected && r.progress==r.cells.size()
                        && r.containsCell(actualStart) && r.containsCell(end))
                .min(Comparator.comparingInt((AutoRoadState.Route r)->r.centerline.contains(end)?0:1)
                        .thenComparingInt(r->r.centerline.contains(actualStart)?0:1)
                        .thenComparingInt(r->r.cells.size()).thenComparing(r->r.id)).orElse(null);
        Set<BlockPos> corridor=preferred==null?Set.of():Set.copyOf(preferred.cells);
        var queue=new ArrayDeque<BlockPos>();var visited=new LinkedHashSet<BlockPos>();
        queue.add(start);visited.add(start);
        while(!queue.isEmpty() && visited.size()<=256){
            var at=queue.removeFirst();
            if(at.equals(end)){
                var nodes=new HashSet<BlockPos>();
                for(var ground:visited){nodes.add(ground.above());
                    // Vanilla evaluates a stair's lower half at the block's
                    // own integer Y before finding the higher walking node.
                    // Its collision evaluator still rejects solid body space.
                    if(server.getBlockState(ground).getBlock() instanceof net.minecraft.world.level.block.StairBlock
                            || server.getBlockState(ground).getBlock() instanceof net.minecraft.world.level.block.SlabBlock)nodes.add(ground);
                }
                return Set.copyOf(nodes);
            }
            for(var direction:Direction.Plane.HORIZONTAL)for(int dy=-1;dy<=1;dy++){
                var next=at.relative(direction).offset(0,dy,0);
                if(visited.contains(next) || !roads.contains(next) || !corridor.isEmpty() && !corridor.contains(next) || !server.hasChunkAt(next)
                        || !AdaptiveRoadService.walkSurface(server,next)
                        || !RoadSurfaceProfile.joins(server,at,server.getBlockState(at),next,server.getBlockState(next),direction))continue;
                visited.add(next);queue.addLast(next);break;
            }
        }
        return Set.of();
    }
    @Override public boolean canCutCorner(PathType type){
        return roadTransit.isEmpty() && super.canCutCorner(type);
    }
    private boolean roadColumn(int x,int z){return roadColumns.contains(net.minecraft.world.level.ChunkPos.asLong(x,z));}

    private static boolean contains(BuildingRecord b, BlockPos p) {
        return p.getX() >= b.minCorner().getX() && p.getX() <= b.maxCorner().getX()
                && p.getZ() >= b.minCorner().getZ() && p.getZ() <= b.maxCorner().getZ()
                && p.getY() >= b.minCorner().getY() && p.getY() <= b.maxCorner().getY() + 1;
    }

    @Override public void tick() {
        var current=getPath();
        if (steerToLanding(current)) return;
        // A swimming start node can remain one block below a resident standing
        // on the bank edge. It is already passed horizontally; keeping it as
        // the next node makes vanilla wait forever for the resident to sink.
        if(current!=null && !current.isDone() && mob.onGround()) {
            var node=current.getNextNode();
            double dy=mob.getY()-node.y;
            if(dy>=.8 && dy<=1.1 && Math.abs(mob.getX()-node.x-.5)<.8
                    && Math.abs(mob.getZ()-node.z-.5)<.8
                    && level.getFluidState(new BlockPos(node.x,node.y,node.z)).is(net.minecraft.tags.FluidTags.WATER))current.advance();
        }
        double normalSpeed=speedModifier;
        if(!roadTransit.isEmpty() && current!=null && !current.isDone()){
            var end=current.getEndNode();
            if(end!=null && mob.onGround() && mob.distanceToSqr(end.x+.5,mob.getY(),end.z+.5)<2.25D
                    && roadTerminalAhead(end))speedModifier*=.5D;
        }
        try{super.tick();}finally{speedModifier=normalSpeed;}
    }

    /** Entering the next column does not constitute a landing. Even one
     * block down, the last path node can expire while the resident still
     * has enough momentum to slide past a one-block ledge. Retain the
     * physical tread through the fall, including the end of a segment. */
    private boolean steerToLanding(Path route) {
        if (mob.onGround()) {
            descentLanding = null;
            if (route == null || route.isDone()) return false;
            var next = route.getNextNode();
            double drop = mob.getY() - next.y;
            if (drop < .75 || mob.distanceToSqr(next.x + .5, mob.getY(), next.z + .5) > 2.25
                    || next.type == PathType.WATER || next.type == PathType.LAVA
                    || !level.getFluidState(next.asBlockPos()).isEmpty()) return false;
            descentLanding = next.asBlockPos();
            return false;
        }
        if (descentLanding == null) return false;
        var at = descentLanding;
        double dx = at.getX() + .5 - mob.getX(), dz = at.getZ() + .5 - mob.getZ();
        if (dx * dx + dz * dz > 2.25 || mob.getDeltaMovement().y > .01
                || mob.isInWater() || mob.isInLava() || mob.onClimbable() || mob.isPassenger()
                || mob.hurtTime > 0 || mob instanceof SettlementCitizenEntity c && c.hasActiveConstructionMovement()
                || !level.hasChunkAt(at) || !level.getFluidState(at).isEmpty()) {
            descentLanding = null;
            return false;
        }
        var support = at.below();
        var shape = level.getBlockState(support).getCollisionShape(level, support);
        if (shape.isEmpty() || mob.getY() < support.getY() + shape.max(Direction.Axis.Y) - .05) {
            descentLanding = null;
            return false;
        }
        // Keep gravity, collision and damage native; brake horizontal momentum over the tread.
        mob.getMoveControl().setWantedPosition(mob.getX(), mob.getY(), mob.getZ(), 0);
        var velocity = mob.getDeltaMovement();
        mob.setDeltaMovement(Math.clamp(dx * .24, -.08, .08), velocity.y, Math.clamp(dz * .24, -.08, .08));
        return true;
    }
    private boolean roadTerminalAhead(Node end){
        if(!(level instanceof ServerLevel server))return false;
        double dx=end.x+.5-mob.getX(),dz=end.z+.5-mob.getZ();
        var direction=Math.abs(dx)>Math.abs(dz)?(dx<0?Direction.WEST:Direction.EAST):(dz<0?Direction.NORTH:Direction.SOUTH);
        var ahead=end.asBlockPos().below().relative(direction);var roads=RoadSpaceData.get(server);
        for(int dy=-1;dy<=1;dy++){var at=ahead.offset(0,dy,0);
            if(roads.contains(at) && AdaptiveRoadService.walkSurface(server,at))return false;}
        return true;
    }
    @Override protected PathFinder createPathFinder(int maxVisitedNodes) {
        nodeEvaluator = new WalkNodeEvaluator() {
            @Override public PathType getPathType(PathfindingContext context, int x, int y, int z) {
                // Vanilla checks overlapping feet/head cells and revisits the feet for its final OPEN test.
                // Reuse the full vanilla/NeoForge result only inside this synchronous native search.
                if (!searching || context != this.currentContext) return super.getPathType(context,x,y,z);
                long key = BlockPos.asLong(x,y,z);
                PathType type = searchCellTypes.get(key);
                if (type == null) {
                    // OPEN above BLOCKED is the ordinary walking surface. All other support
                    // types keep vanilla's treatment of water, trapdoors, snow and ledges.
                    type = context.getPathTypeFromState(x,y,z);
                    if (type == PathType.OPEN && y > context.level().getMinBuildHeight()) {
                        PathType support = context.getPathTypeFromState(x,y-1,z);
                        if (support == PathType.BLOCKED) type = neighborTypes.around(context,x,y,z);
                        else if (support != PathType.OPEN) type = super.getPathType(context,x,y,z);
                    }
                    searchCellTypes.put(key,type);
                }
                return type;
            }
            @Override public int getNeighbors(Node[] neighbors,Node current){
                int count=super.getNeighbors(neighbors,current);
                // The native drop budget uses integer node heights. A wall's
                // support is 1.5 blocks high, so a nominal three can cause damage.
                double minimumFloor = Double.NaN;
                for (int i = 0; i < count; i++) {
                    var next = neighbors[i];
                    if (current.y - next.y < 2 || !returnTrip && next.type != PathType.WALKABLE) continue;
                    var region = currentContext.level();
                    if (Double.isNaN(minimumFloor))
                        minimumFloor = WalkNodeEvaluator.getFloorLevel(region, current.asBlockPos())
                                - (returnTrip ? 1.0 : mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.SAFE_FALL_DISTANCE));
                    // A fall may be harmless yet leave no walkable return edge.
                    if (WalkNodeEvaluator.getFloorLevel(region, next.asBlockPos()) >= minimumFloor - 1.0e-5
                            && !(returnTrip
                            && DryEgress.enclosed(region,next.asBlockPos()))) continue;
                    System.arraycopy(neighbors, i + 1, neighbors, i, count - i - 1);
                    count--;
                    i--;
                }
                if (commutingMine != null) {
                    int kept = 0;
                    for (int i = 0; i < count; i++) {
                        var next = neighbors[i];
                        if (next.y >= current.y - 1 || commutingMine.contains(next.x,next.y,next.z))
                            neighbors[kept++] = next;
                    }
                    count = kept;
                }
                int kept=0;
                for(int i=0;i<count;i++){
                    var n=neighbors[i];boolean allowed=roadTransit.isEmpty() || roadTransit.contains(n.asBlockPos());
                    // Dry transit applies to the person, not just the current
                    // job. A walk for food or leisure must not lead a worker
                    // into a channel their next job cannot leave. Keep the wet
                    // side of an existing escape path available until landfall.
                    if((n.type==PathType.WATER || !level.getFluidState(n.asBlockPos()).isEmpty())
                            && current.type!=PathType.WATER && level.getFluidState(current.asBlockPos()).isEmpty())
                        allowed=false;
                // A dry bank beside water remains accessible. The top of an
                // unfinished pier is never a transit node or a destination.
                if(allowed && !worksites.isEmpty()){
                    var feet=n.asBlockPos();
                    for(var site:worksites)if(site.playerBridge.inWorkArea(feet)
                            && (current.y-n.y>1 || com.hkin.exiledsettlement.road.BridgeAccess.risingSupport(site,feet)
                            || com.hkin.exiledsettlement.road.BridgeAccess.stagingFloor((ServerLevel)level,site,feet)
                            && !com.hkin.exiledsettlement.road.BridgeAccess.stagingFloor((ServerLevel)level,site,current.asBlockPos()))){
                        allowed=false;
                        break;
                    }
                }
                    // Native diagonal neighbours may cross a walkable natural
                    // inside corner that was never part of the paid corridor.
                    if(allowed && !roadTransit.isEmpty() && current.x!=n.x && current.z!=n.z)
                        allowed=roadColumn(current.x,n.z) && roadColumn(n.x,current.z);
                    if(com.hkin.exiledsettlement.debug.SaveAcceptanceService.enabled() && roadProbeTrace.size()<64)
                        roadProbeTrace.add(current.asBlockPos().toShortString()+" -> "+n.asBlockPos().toShortString()+" "+n.type+" allowed="+allowed);
                    if(allowed)neighbors[kept++]=n;
                }
                return kept;
            }
            @Override public PathType getPathTypeOfMob(PathfindingContext context, int x, int y, int z, Mob mob) {
                var position=new BlockPos(x,y,z);
                if(!canEnter(mob,position) || loadedRegionOnly && !level.hasChunkAt(position))return PathType.BLOCKED;
                var gate=level.getBlockState(position);
                if(gate.getBlock() instanceof com.hkin.exiledsettlement.fortification.CityGateBlock){
                    if(gate.getValue(com.hkin.exiledsettlement.fortification.CityGateBlock.MODE)==2)return PathType.BLOCKED;
                    if(gate.getValue(com.hkin.exiledsettlement.fortification.CityGateBlock.ROW)==0
                        && level.getBlockState(new BlockPos(x,y-1,z)).isFaceSturdy(level,new BlockPos(x,y-1,z),Direction.UP))return PathType.WALKABLE;
                }
                if(raisedObstacle(context.level(),position))return PathType.BLOCKED;
                if (ApartmentHomeNavigation.lowTableBlocks(mob, new BlockPos(x,y,z))) return PathType.BLOCKED;
                if(interiorBlocked(x,y,z))return PathType.BLOCKED;
                return super.getPathTypeOfMob(context, x, y, z, mob);
            }
        };
        nodeEvaluator.setCanPassDoors(true);
        return new PathFinder(nodeEvaluator, maxVisitedNodes);
    }
}
