package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.building.CampStorageAccess;
import com.hkin.exiledsettlement.building.PublicStores;
import com.hkin.exiledsettlement.building.SettlementInventoryService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.terrain.TerrainService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/** Bounded first arrival search; never generates terrain or changes blocks to make room. */
public final class CitizenArrivalService {
    private static final int PER_RESIDENT = 48;
    private static final int PER_TICK = 256;
    private static final int WALK_BUDGET = 512;
    static final int TOWNS_PER_TICK = 2;
    private static final class Frame {
        final Map<UUID, List<BlockPos>> connected = new HashMap<>();
        final int tick;
        int attempts;
        final Map<UUID, List<ChunkPos>> chunks = new HashMap<>();
        Frame(int tick) { this.tick = tick; }
    }
    private static final Map<ServerLevel, Frame> FRAMES = new WeakHashMap<>();
    private CitizenArrivalService() { }

    @Nullable
    static BlockPos choose(ServerLevel level, SettlementRecord settlement, SettlementCitizenEntity body) {
        int tick = level.getServer().getTickCount();
        Frame frame = FRAMES.get(level);
        if (frame == null || frame.tick != tick) {
            frame = new Frame(tick);
            FRAMES.put(level, frame);
        }
        if (frame.attempts >= PER_TICK) return null;
        List<ChunkPos> chunks = List.of();
        List<BlockPos> connected = List.of();
        int limit = PER_RESIDENT, start = 0;
        if (settlement.autonomous()) {
            if (frame.connected.size() >= TOWNS_PER_TICK && !frame.connected.containsKey(settlement.id())) return null;
            connected = frame.connected.computeIfAbsent(settlement.id(), ignored -> arrivalGround(level, settlement, body));
            if (connected.isEmpty()) return null;
            limit = Math.min(limit, connected.size());
            start = level.random.nextInt(connected.size());
        } else {
            chunks = frame.chunks.computeIfAbsent(settlement.id(), ignored -> loadedChunks(level, settlement));
            if (chunks.isEmpty()) return null;
        }
        for (int attempt = 0; attempt < limit && frame.attempts < PER_TICK; attempt++, frame.attempts++) {
            BlockPos known = connected.isEmpty() ? null : connected.get((start + attempt) % connected.size());
            ChunkPos chunk = known == null ? chunks.get(level.random.nextInt(chunks.size())) : new ChunkPos(known);
            int x = known == null ? chunk.getMinBlockX() + level.random.nextInt(16) : known.getX();
            int z = known == null ? chunk.getMinBlockZ() + level.random.nextInt(16) : known.getZ();
            // The tick snapshot is only an enumeration aid. Recheck live availability and ownership.
            if (!level.hasChunk(chunk.x, chunk.z) || !level.areEntitiesLoaded(chunk.toLong())
                    || !settlement.ownsChunk(chunk.x, chunk.z)) continue;
            BlockPos at = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
            if (known != null && !at.equals(known)) continue;
            if (!level.isPositionEntityTicking(at) || !safeGround(level, at)
                    || excluded(settlement, at) || !hasExit(level, settlement, at)) continue;
            body.moveTo(x + 0.5D, at.getY(), z + 0.5D, 0.0F, 0.0F);
            if (!level.noCollision(body) || !level.getEntitiesOfClass(LivingEntity.class,
                    body.getBoundingBox().inflate(0.2D), Entity -> Entity.isAlive()).isEmpty()) continue;
            frame.attempts++;
            return at;
        }
        return null;
    }

    /**
     * Start at real loading stations and expand outwards. Each discovered
     * foothold has a chain of dry, reversible steps to supplies. A valid local
     * exit alone cannot tell a ravine floor from the settlement above it.
     * Legacy towns without a camp store use their core interaction stations.
     */
    static List<BlockPos> arrivalGround(ServerLevel level, SettlementRecord town,
                                                 SettlementCitizenEntity body) {
        return supplyGround(level,town,body).stream()
                .filter(at->level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, at.getX(), at.getZ()) == at.getY()
                        && !excluded(town,at))
                .toList();
    }

    /** The inhabited end of a public route. A settlement can outlive its
     * wagon. Its core access points still provide a real pedestrian origin.
     * This does not give a core any storage or authorize virtual withdrawals. */
    public record Access(BlockPos center, List<BlockPos> stations) { }

    public static Access access(ServerLevel level, SettlementRecord town, SettlementCitizenEntity body) {
        var camp = town.buildings().stream().filter(b -> b.active() && b.operational()
                && !b.demolitionQueued() && CampStorageAccess.applies(b)).findFirst().orElse(null);
        var center = camp == null ? town.corePosition() : camp.position();
        if (!level.hasChunksAt(center.offset(-6, -1, -6), center.offset(6, 1, 6))) {
            return new Access(center, List.of());
        }
        var stations = camp == null
                ? SettlementCoreInteractionService.interactionCandidates(level, center, body)
                : CampStorageAccess.stations(level, camp, body);
        if (!stations.isEmpty() || camp != null) return new Access(center, List.copyOf(stations));

        // Core-less settlements with a real warehouse can still route people.
        // Keep one connected origin. Never join islands through the stock list.
        var passage = new SupplyPassage(level, town, 1280);
        var stores = SettlementInventoryService.warehouses(town).stream()
                .filter(b -> PublicStores.eligible(level, town, b))
                .sorted(java.util.Comparator.comparingDouble(b -> b.position().distSqr(center))).toList();
        for (var store : stores) {
            var doors = passage.publicThresholds(store, body);
            if (!doors.isEmpty()) return new Access(doors.getFirst(), doors);
        }
        return new Access(center, List.of());
    }

    /** Loaded, dry component of the actual loading stations. The walk
     * graph can extend below a roof or overhang, unlike initial arrivals.
     * Neither a nearby cliff top nor a dry island proves access. */
    public static List<BlockPos> supplyGround(ServerLevel level, SettlementRecord town,
                                               SettlementCitizenEntity body) {
        return supplyGround(level, town, body, access(level, town, body));
    }

    public static List<BlockPos> supplyGround(ServerLevel level, SettlementRecord town,
                                               SettlementCitizenEntity body, Access access) {
        var center = access.center();
        var stations = access.stations();
        if (stations.isEmpty()) return List.of();
        var nav = new CitizenGroundNavigation(body, level);
        nav.destination(town, center, center);
        var reached = new HashSet<BlockPos>();
        var queue = new ArrayList<BlockPos>();
        for (var station : stations) {
            if (Math.abs(station.getY() - center.getY()) <= 1 && connectedFloor(level, town, nav, body, station)
                    && reached.add(station)) queue.add(station);
        }
        for (int i = 0; i < queue.size() && i < WALK_BUDGET; i++) {
            var from = queue.get(i);
            if (queue.size() >= WALK_BUDGET) continue;
            for (var direction : Direction.Plane.HORIZONTAL) {
                if (queue.size() >= WALK_BUDGET) break;
                var side = from.relative(direction);
                for (int rise = -1; rise <= 1; rise++) {
                    var next = side.above(rise);
                    if (reached.contains(next) || !connectedFloor(level, town, nav, body, next)
                            || !body.canTraverseRecordedConstructionEdge(from, next)
                            || !body.canTraverseRecordedConstructionEdge(next, from)) continue;
                    reached.add(next);
                    queue.add(next);
                    break;
                }
            }
        }
        return List.copyOf(queue);
    }

    private static boolean connectedFloor(ServerLevel level, SettlementRecord town, CitizenGroundNavigation nav,
                                          SettlementCitizenEntity body, BlockPos at) {
        return town.contains(at) && level.hasChunksAt(at.offset(-1, -1, -1), at.offset(1, 2, 1))
                && level.isPositionEntityTicking(at) && level.areEntitiesLoaded(ChunkPos.asLong(at))
                && safeGround(level, at) && !town.community().danger(at)
                && nav.permitsWaypoint(at) && body.canStandAtPosition(at);
    }

    private static List<ChunkPos> loadedChunks(ServerLevel level, SettlementRecord settlement) {
        var keys = new LinkedHashSet<Long>();
        ChunkPos core = new ChunkPos(settlement.corePosition());
        int radius = settlement.boundaryRadiusChunks();
        for (int x = core.x - radius; x <= core.x + radius; x++)
            for (int z = core.z - radius; z <= core.z + radius; z++) keys.add(ChunkPos.asLong(x, z));
        keys.addAll(settlement.claimedChunkKeys());
        var loaded = new ArrayList<ChunkPos>();
        for (long key : keys) {
            ChunkPos chunk = new ChunkPos(key);
            if (level.hasChunk(chunk.x, chunk.z) && level.areEntitiesLoaded(key)
                    && level.isPositionEntityTicking(chunk.getMiddleBlockPosition(settlement.corePosition().getY()))) loaded.add(chunk);
        }
        return loaded;
    }

    /**
     * A saved indoor, underground or porch position is already a location.
     * A blocked position is not a request for the highest block in its column:
     * that could place a miner on a roof many floors above the actual station.
     * Try a small loaded neighbourhood on the same level, then adjacent levels.
     * Retain the resident and retry if that area is not yet safe.
     */
    @Nullable
    static BlockPos restore(ServerLevel level,SettlementRecord town,SettlementCitizenEntity body,BlockPos requested){
        if(!level.hasChunkAt(requested))return null;
        if(level.getFluidState(requested).isEmpty() && level.getFluidState(requested.above()).isEmpty()
                && level.getBlockState(requested).getCollisionShape(level,requested).isEmpty()
                && level.getBlockState(requested.above()).getCollisionShape(level,requested.above()).isEmpty()
                && (level.getBlockState(requested.below()).isFaceSturdy(level,requested.below(),Direction.UP)
                || body.canStandAtPosition(requested)))return requested;
        BlockPos best=null;
        int bestCost=Integer.MAX_VALUE;
        for(var at:BlockPos.withinManhattan(requested,5,2,5)){
            int cost=at.distManhattan(requested)+2*Math.abs(at.getY()-requested.getY());
            if(cost>=bestCost || !town.contains(at) || !level.hasChunkAt(at)
                    || !level.areEntitiesLoaded(ChunkPos.asLong(at)) || !level.isPositionEntityTicking(at)
                    || !safeGround(level,at) || excluded(town,at) || !hasExit(level,town,at))continue;
            body.moveTo(at.getX()+.5,at.getY(),at.getZ()+.5,0,0);
            if(!level.noCollision(body) || !level.getEntitiesOfClass(LivingEntity.class,
                    body.getBoundingBox().inflate(.1),LivingEntity::isAlive).isEmpty())continue;
            best=at.immutable();
            bestCost=cost;
            if(cost==1)break;
        }
        return best;
    }

    private static boolean excluded(SettlementRecord settlement, BlockPos at) {
        if (settlement.community().danger(at) || settlement.decorations().forbidden(at)
                || TerrainService.pendingAt(settlement, at) || TerrainService.pendingAt(settlement, at.below())) return true;
        for (var building : settlement.buildings()) if (building.containsColumn(at)) return true;
        for (var site : settlement.formalBlueprints()) if (site.containsColumn(at)) return true;
        return false;
    }

    private static boolean hasExit(ServerLevel level, SettlementRecord settlement, BlockPos at) {
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockPos next = at.relative(direction);
            if (!level.hasChunkAt(next) || !level.isPositionEntityTicking(next) || !settlement.contains(next)) continue;
            for (int dy = 0; dy <= 1; dy++) {
                if (safeGround(level, next.above(dy)) && !excluded(settlement, next.above(dy))) return true;
                if (dy != 0 && safeGround(level, next.below(dy)) && !excluded(settlement, next.below(dy))) return true;
            }
        }
        return false;
    }

    private static boolean safeGround(ServerLevel level, BlockPos at) {
        if (level.isOutsideBuildHeight(at.below()) || level.isOutsideBuildHeight(at.above())
                || !level.hasChunkAt(at)) return false;
        BlockPos ground = at.below();
        var support = level.getBlockState(ground);
        if (!(support.isFaceSturdy(level, ground, Direction.UP) || support.is(Blocks.DIRT_PATH))
                || support.is(Blocks.BEDROCK) || support.is(BlockTags.LEAVES) || support.is(BlockTags.LOGS)
                || hazardous(level, ground)) return false;
        for (BlockPos p : List.of(at, at.above()))
            if (!level.getFluidState(p).isEmpty() || !level.getBlockState(p).getCollisionShape(level, p).isEmpty()
                    || hazardous(level, p)) return false;
        // Keep a margin from damage blocks rather than landing beside fire or cactus.
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockPos edge = at.relative(direction);
            if (!level.hasChunkAt(edge) || hazardous(level, edge) || hazardous(level, edge.below())) return false;
        }
        return true;
    }

    private static boolean hazardous(ServerLevel level, BlockPos at) {
        var state = level.getBlockState(at);
        return !level.getFluidState(at).isEmpty() || state.is(BlockTags.FIRE) || state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CAMPFIRE) || state.is(Blocks.SOUL_CAMPFIRE) || state.is(Blocks.CACTUS)
                || state.is(Blocks.SWEET_BERRY_BUSH) || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.WITHER_ROSE);
    }
}
