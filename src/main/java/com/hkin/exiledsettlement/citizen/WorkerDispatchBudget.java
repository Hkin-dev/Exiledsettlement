package com.hkin.exiledsettlement.citizen;

import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;
import java.util.*;

/** Cooperative admission for idle workers' ordinary automatic job selection.
 * Active jobs, specialist work, survival, manual jobs and P0/P1 run before this gate. */
public final class WorkerDispatchBudget {
    static final long NANOS_PER_TICK=4_000_000L;
    private static final Map<ServerLevel,Slice> LEVELS=new WeakHashMap<>();
    private static final class Slice {
        long tick=Long.MIN_VALUE,nanos;int admitted;
        final Set<UUID> served=new HashSet<>();
        final Map<CitizenRecord,Long> waiting=new WeakHashMap<>();
    }
    private static boolean eligible(CitizenRecord c){return c.alive() && c.canWork() && c.profession()==CitizenProfession.WORKER
            && c.workState()==CitizenWorkState.IDLE && c.preferredWorksiteId()==null;}
    private static Slice slice(ServerLevel level){
        var s=LEVELS.computeIfAbsent(level,k->new Slice());long now=level.getGameTime();
        boolean next=s.tick!=now;
        if(next){s.tick=now;s.nanos=0;s.admitted=0;}
        s.waiting.entrySet().removeIf(e->!eligible(e.getKey()) || now-e.getValue()>16);
        if(next&&s.waiting.isEmpty())s.served.clear();
        return s;
    }
    @Nullable public static Ticket begin(ServerLevel level,CitizenRecord c){
        if(!eligible(c))return null;
        var s=slice(level);
        if(s.served.contains(c.id())&&!s.waiting.isEmpty())return null;
        if(s.nanos>=NANOS_PER_TICK){s.waiting.put(c,level.getGameTime());return null;}
        s.waiting.remove(c);s.served.add(c.id());s.admitted++;
        return new Ticket(s);
    }
    static void charge(ServerLevel level,long nanos){slice(level).nanos+=Math.max(0,nanos);}
    public static Snapshot snapshot(ServerLevel level){var s=slice(level);return new Snapshot(s.nanos,s.admitted,s.waiting.size());}
    public record Snapshot(long nanos,int admitted,int waiting){}
    public static final class Ticket implements AutoCloseable{
        private final Slice slice;private final long started=System.nanoTime();private boolean closed;
        private Ticket(Slice slice){this.slice=slice;}
        public void close(){if(!closed){closed=true;slice.nanos+=Math.max(0,System.nanoTime()-started);}}
    }
    private WorkerDispatchBudget(){}
}
