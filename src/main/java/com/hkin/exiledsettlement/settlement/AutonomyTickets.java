package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.citizen.SettlementCitizenEntity;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.common.world.chunk.RegisterTicketControllersEvent;
import net.neoforged.neoforge.common.world.chunk.TicketController;
import java.util.*;

/** A separate ticket owner prevents interference with manual forcing and other mods. */
public final class AutonomyTickets {
    private static final TicketController TICKETS = new TicketController(
            ResourceLocation.fromNamespaceAndPath("exiledsettlement","autonomy"),
            (level, helper) -> Set.copyOf(helper.getEntityTickets().keySet()).forEach(helper::removeAllTickets));
    // A forced ticket and the generation work it starts have different
    // lifetimes. Only held tickets count towards a town's current allocation.
    // A retired position is a number, not another ticket or a chunk reference.
    private static final Map<ServerLevel, Allocation> ALLOCATIONS = new WeakHashMap<>();
    private static final long CLOSE_BUDGET_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(10);

    private static final class Allocation {
        final Map<UUID, Set<Long>> held = new LinkedHashMap<>();
        final Set<Long> retiring = new HashSet<>();
        long turn=Long.MIN_VALUE;
        int interval;
        List<UUID> chosen=List.of();

        private static boolean settled(ServerLevel level, long key) {
            var holder = level.getChunkSource().chunkMap.getVisibleChunkIfPresent(key);
            return holder == null || holder.isReadyForSaving();
        }

        private void releaseExcept(ServerLevel level, Map<UUID, Set<Long>> desired) {
            retiring.removeIf(key -> settled(level, key));
            for (var entry : held.entrySet()) {
                var keep = desired.getOrDefault(entry.getKey(), Set.of());
                entry.getValue().removeIf(key -> {
                    if (keep.contains(key)) return false;
                    var chunk = new ChunkPos(key);
                    TICKETS.forceChunk(level, entry.getKey(), chunk.x, chunk.z, false, true);
                    retiring.add(key);
                    return true;
                });
            }
            held.keySet().retainAll(desired.keySet());
        }

        private void reconcile(ServerLevel level, Map<UUID, Set<Long>> desired) {
            releaseExcept(level, desired);
            for (var entry : desired.entrySet()) {
                var current = held.computeIfAbsent(entry.getKey(), k -> new LinkedHashSet<>());
                int budget = 4;
                for (long key : entry.getValue()) {
                    if (current.contains(key)) continue;
                    var chunk = new ChunkPos(key);
                    if (TICKETS.forceChunk(level, entry.getKey(), chunk.x, chunk.z, true, true)) {
                        current.add(key);
                        retiring.remove(key);
                    }
                    if (--budget == 0) break;
                }
            }
        }

        private void close(ServerLevel level, long started) {
            var pending = new LinkedHashSet<>(retiring);
            held.values().forEach(pending::addAll);
            if (pending.isEmpty()) return;
            var source = level.getChunkSource();
            // In 1.21.1 closing the whole server drains the unload queue with
            // no time limit. An old unload callback can keep rescheduling
            // itself while a reused holder still has generation references.
            // Service the existing requests while their tickets are valid,
            // before vanilla starts that drain. pollTask also publishes a
            // batch submitted in the final tick. Never advance the world,
            // request a missing chunk or wait on a future with join().
            source.pollTask();
            settling: for (long key : pending) {
                while (!settled(level, key)) {
                    if (System.nanoTime() - started >= CLOSE_BUDGET_NANOS) {
                        com.hkin.exiledsettlement.ExiledSettlementMod.LOGGER.warn(
                                "Unfinished settlement chunk work during shutdown in {} near {}",
                                level.dimension().location(), new ChunkPos(key));
                        break settling;
                    }
                    net.minecraft.server.MinecraftServer.throwIfFatalException();
                    if (!source.pollTask()) level.getServer().waitForTasks();
                }
            }
            releaseExcept(level, Map.of());
        }
    }

    public static void stop(net.minecraft.server.MinecraftServer server) {
        long started = System.nanoTime();
        for (var level : server.getAllLevels()) {
            var allocation = ALLOCATIONS.remove(level);
            if (allocation != null) allocation.close(level, started);
        }
    }

    public static void register(RegisterTicketControllersEvent event) { event.register(TICKETS); }

    static int held(ServerLevel level, UUID id) {
        var allocation = ALLOCATIONS.get(level);
        return allocation == null ? 0 : allocation.held.getOrDefault(id,Set.of()).size();
    }

    private static final int DAY_TICKS = 24000;
    private static final int DAY_PARTS = 4;

    /** A pass is the shortest sequence of whole groups that grants the same
     * number of turns to every town, including when the last group wraps.
     * Rotate only at a pass boundary so that equality survives every shift.
     *
     * Check for a group returning to nearly the same time of day after
     * fewer than four passes. Slow drift (less than 1/16 day per cycle)
     * can strand a town in the same work or sleep windows for weeks.
     * Interleave enough starting groups to spread these visits over at
     * least four windows. Keep the world clock as the only state. */
    static int first(long time, int count, int slots, int interval) {
        if (slots <= 0 || slots >= count) return 0;
        int a = count, b = slots;
        while (b != 0) {
            int remainder = a % b;
            a = b;
            b = remainder;
        }
        long pass = count / a;
        long turn = Math.floorDiv(time, interval);
        if (interval < DAY_TICKS) {
            for (int passes = 1; passes < DAY_PARTS; passes++) {
                long cycle = passes * pass;
                long drift = (cycle * interval + DAY_TICKS / 2) % DAY_TICKS - DAY_TICKS / 2;
                if (Math.abs(drift) >= DAY_TICKS / (DAY_PARTS * DAY_PARTS)) continue;
                // Split the existing windows evenly. Moving the start forward
                // by a group brings its next visit one interval earlier.
                int windows = passes * Math.ceilDiv(DAY_PARTS, passes);
                long step = Math.max(1L, (DAY_TICKS / windows + drift + interval / 2) / interval);
                turn += Math.floorDiv(turn, cycle) * step;
                break;
            }
        }
        return Math.floorMod(turn * slots, count);
    }

    private static final int OUTLYING_CHUNKS = 4;
    private static final int OUTLYING_TURN = 600;

    // A chase or detour can cross the last entity-ticking chunk by one block.
    // Follow actual residents only, never proposed destinations. When their
    // entities unload, their saved last positions allow the same route to resume.
    private static void includeTravelers(ServerLevel level, SettlementRecord town, ChunkPos center,
                                         Set<Long> primary, long time) {
        var outside = new LinkedHashSet<Long>();
        // Bound the effect of obsolete positions in an imported save. A lodge
        // can send a hunter 48 blocks out, with another chunk for a detour.
        int limit = Math.min(12, town.boundaryRadiusChunks()) + 4;
        for (var citizen : town.citizens()) {
            if (!citizen.alive() || citizen.arrivalPositionPending()) continue;
            var entity = citizen.entityId() == null ? null : level.getEntity(citizen.entityId());
            var pos = entity instanceof SettlementCitizenEntity body ? body.blockPosition() : citizen.lastPosition();
            long chunk = ChunkPos.asLong(pos);
            if (primary.contains(chunk)) continue;
            if (Math.abs((pos.getX() >> 4) - center.x) <= limit
                    && Math.abs((pos.getZ() >> 4) - center.z) <= limit) outside.add(chunk);
        }
        if (outside.size() <= OUTLYING_CHUNKS) {
            primary.addAll(outside);
            return;
        }
        // More travelers than places: share the budget between distinct
        // occupied chunks. The town itself must still be on the active roster.
        var chunks = new ArrayList<>(outside);
        int start = Math.floorMod(Math.floorDiv(time, OUTLYING_TURN) * OUTLYING_CHUNKS, chunks.size());
        for (int i = 0; i < OUTLYING_CHUNKS; ++i) primary.add(chunks.get((start+i) % chunks.size()));
    }

    /** Count tickets, not chunks retained by the distance manager during
     * unload. Subtract our own references, even for overlapping travellers.
     * This controller never removes an external or manual ticket. */
    private static Set<Long> independentTickets(ServerLevel level, Allocation allocation) {
        var result=new HashSet<Long>(level.getForcedChunks());
        var data=level.getDataStorage().get(net.minecraft.world.level.ForcedChunksSavedData.factory(),"chunks");
        if(data==null)return result;
        var references=new HashMap<Long,Integer>();
        for(var cells:allocation.held.values())for(long cell:cells)references.merge(cell,-1,Integer::sum);
        for(var cells:data.getEntityForcedChunks().getTickingChunks().values())
            for(long key:cells)references.merge(key,1,Integer::sum);
        references.forEach((key,count)->{if(count>0)result.add(key);});
        for(var cells:data.getBlockForcedChunks().getTickingChunks().values())result.addAll(cells);
        return result;
    }
    private static boolean nearPlayer(ServerLevel level,ChunkPos at) {
        int radius=level.getServer().getPlayerList().getSimulationDistance();
        for(var player:level.players()){
            var center=player.chunkPosition();
            // Require observed entity ticking as well. A render-distance rim
            // or an idle spectator alone cannot sustain the work area.
            if(!player.isSpectator() && Math.max(Math.abs(center.x-at.x),Math.abs(center.z-at.z))<radius)return true;
        }
        return false;
    }
    private static Set<Long> area(ServerLevel level,SettlementRecord town,long time) {
        var center = new ChunkPos(town.corePosition());
        int radius = Math.min(4, town.boundaryRadiusChunks());
        var keys = new LinkedHashSet<Long>();
        for (int r = 0; r <= radius; r++)
            for (int x = -r; x <= r; x++) for (int z = -r; z <= r; z++)
                if (Math.max(Math.abs(x),Math.abs(z)) == r)
                    keys.add(ChunkPos.asLong(center.x+x, center.z+z));
        includeTravelers(level, town, center, keys, time);
        return keys;
    }
    private record Candidate(SettlementRecord town,Set<Long> keys) {
        UUID id(){return town.id();}
        SimulationShare history(){return town.ledger().background();}
    }
    public static void tick(ServerLevel level) {
        long time=level.getGameTime();
        if(time%20!=0 || !level.getServer().tickRateManager().runsNormally())return;
        var allocation=ALLOCATIONS.computeIfAbsent(level,unused->new Allocation());
        var data=SettlementSavedData.get(level);
        var towns=data.settlements().stream().filter(s->s.active() && s.autonomous() && s.aliveCitizenCount()>0)
                .sorted(Comparator.comparing(SettlementRecord::id)).toList();
        if(towns.isEmpty() && allocation.held.isEmpty())return;
        int interval=AutonomyConfig.INTERVAL.get();
        var external=independentTickets(level,allocation);
        var eligible=new ArrayList<Candidate>();
        int served=0;
        for(var town:towns) {
            var candidate=new Candidate(town,area(level,town,time));
            var history=candidate.history();
            boolean selected=allocation.held.containsKey(town.id());
            boolean ready=true;
            boolean outside=true;
            for(long key:candidate.keys()) {
                var chunk=new ChunkPos(key);
                if(!level.isPositionEntityTicking(chunk.getMiddleBlockPosition(town.corePosition().getY()))){
                    ready=false;break;
                }
                if(!external.contains(key) && !nearPlayer(level,chunk))outside=false;
            }
            // A ticket from another source without public attribution is
            // accepted only while we hold none, after our unload grace period.
            boolean covered=ready && (outside || !selected && !history.recentlyHeld(time));
            if(history.inspect(time,level.getDayTime(),selected,ready,covered,town.ledger().ticks(),interval))served++;
            if(history.eligible(time))eligible.add(candidate);
        }
        int slots=Math.min(AutonomyConfig.SLOTS.get(),eligible.size());
        var byId=new LinkedHashMap<UUID,Candidate>();
        for(var candidate:eligible){
            byId.put(candidate.id(),candidate);
            candidate.history().share((double)served/eligible.size(),SimulationShare.daylight(level.getDayTime()),interval);
        }
        long turn=Math.floorDiv(time,interval);
        boolean fresh=allocation.turn!=turn || allocation.interval!=interval;
        var chosen=new ArrayList<UUID>(slots);
        if(!fresh)for(var id:allocation.chosen)if(byId.containsKey(id) && chosen.size()<slots)chosen.add(id);
        if(chosen.size()<slots) {
            Collections.rotate(eligible,-first(time,eligible.size(),slots,interval));
            // Preserve staggered turn order for ties, then compensate for
            // missed real shifts instead of paying a town with night hours.
            boolean working=SimulationShare.daylight(level.getDayTime()+(interval-Math.floorMod(time,interval))/2);
            eligible.sort(Comparator.comparingDouble((Candidate c)->c.history().priority(working)).reversed());
            for(var c:eligible) {
                if(!chosen.contains(c.id()))chosen.add(c.id());
                if(chosen.size()==slots)break;
            }
        }
        allocation.turn=turn;allocation.interval=interval;allocation.chosen=List.copyOf(chosen);
        var desired=new LinkedHashMap<UUID,Set<Long>>();
        for(var id:chosen)desired.put(id,byId.get(id).keys());
        allocation.reconcile(level,desired);
        if(!towns.isEmpty() && time%200==0)data.touch();
    }
}
