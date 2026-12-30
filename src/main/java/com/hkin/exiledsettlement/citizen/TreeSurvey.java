package com.hkin.exiledsettlement.citizen;

import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import java.util.*;

/** Read-only, bounded tree identity shared by planning and real felling. No entity or loot effects. */
public final class TreeSurvey {
    private TreeSurvey() {}
    private static final int LIMIT=4096;
    public enum Kind { TREE, ORDINARY, PENDING, BLOCKED }
    public record Result(Kind kind, BlockPos root, Map<BlockPos,BlockState> parts, String reason,
                         boolean sharedLeaf) {
        public Result(Kind kind, BlockPos root, Map<BlockPos,BlockState> parts, String reason) {
            this(kind,root,parts,reason,false);
        }
        public boolean tree(){return kind==Kind.TREE;}
    }
    private static Result result(Kind kind,String reason){return new Result(kind,null,Map.of(),reason);}
    private static final Map<ServerLevel,Cache> CACHES=new WeakHashMap<>();
    private static final class Cache {
        final Map<BlockPos,Scan> scans=new LinkedHashMap<>();
        long tick=Long.MIN_VALUE, mutation;
        int budget, weight;
        // A frontier may contain many ambiguous canopy cells. Expiring the first
        // verdict while its neighbours are still being examined defeats sliced
        // planning. Keep positive and negative evidence under the same limits.
        static final int MAX_CELLS=32768, MAX_OBSERVATIONS=MAX_CELLS*64;
        final Map<Scan,Integer> retained=new LinkedHashMap<>(128,.75f,true);
        void forget(Scan scan) {
            var n=retained.remove(scan);
            if(n!=null)weight-=n;
            scans.remove(scan.at,scan);
            if(scan.done!=null)for(var p:scan.done.parts().keySet())scans.remove(p,scan);
        }
        void trim() {
            while(scans.size()>MAX_CELLS || weight>MAX_OBSERVATIONS) {
                if(retained.isEmpty())scans.remove(scans.keySet().iterator().next());
                else forget(retained.keySet().iterator().next());
            }
        }
        void retain(Scan scan){
            scan.freeze();
            weight+=scan.positions.length;
            retained.put(scan,scan.positions.length);
            if(scan.done.tree())index(scan);
            trim();
        }
        void index(Scan scan){
            for(var p:scan.done.parts().keySet()){
                var previous=scans.put(p,scan);
                if(previous!=null && previous!=scan)previous.indexed=false;
            }
            scan.indexed=true;
        }
    }
    public static boolean leaf(BlockState s){return s.is(BlockTags.LEAVES) && (!s.hasProperty(LeavesBlock.PERSISTENT) || !s.getValue(LeavesBlock.PERSISTENT));}
    private static boolean rootWood(BlockState s){return s.is(Blocks.MANGROVE_ROOTS)||s.is(Blocks.MUDDY_MANGROVE_ROOTS);}
    static boolean mushroom(BlockState s){return s.is(Blocks.MUSHROOM_STEM) || s.is(Blocks.RED_MUSHROOM_BLOCK) || s.is(Blocks.BROWN_MUSHROOM_BLOCK);}
    public static boolean candidate(BlockState s){return wood(s)||leaf(s)||mushroom(s);}
    private static boolean wood(BlockState s){return s.is(BlockTags.LOGS)||rootWood(s);}
    private static boolean sameWood(BlockState a,BlockState b){
        if(rootWood(a)||rootWood(b))return (rootWood(a)||a.is(Blocks.MANGROVE_LOG))&&(rootWood(b)||b.is(Blocks.MANGROVE_LOG));
        return a.getBlock()==b.getBlock();
    }
    /** Excavation may not remove the evidence for the next whole-tree
     * operation. A tree ceases to own the soil as soon as it is felled. */
    public static boolean supportsTree(ServerLevel level, BlockPos at, BlockState soil) {
        return supportedTree(level,at,soil)!=null;
    }
    /** Return the dependency itself so planning can order it before the dig.
     * The execution guard asks exactly the same question about the live soil. */
    public static @org.jetbrains.annotations.Nullable Result supportedTree(ServerLevel level,BlockPos at,BlockState soil) {
        if (!soil.is(BlockTags.DIRT) && !soil.is(Blocks.MUD)) return null;
        var above=at.above();
        if (!wood(level.getBlockState(above)) && !level.getBlockState(above).is(Blocks.MUSHROOM_STEM)) return null;
        var identity=inspect(level,above);
        return identity.tree() && identity.parts().containsKey(above) ? identity : null;
    }
    /** Planning can yield; execution always requests a fresh complete survey. Cache never grants permission. */
    public static Result inspect(ServerLevel level,BlockPos at){
        return query(level,at,false);
    }
    public static Result prepare(ServerLevel level,BlockPos at){return query(level,at,true);}
    private static Result query(ServerLevel level,BlockPos at,boolean sliced){
        long start=TreeWorkMetrics.ENABLED?System.nanoTime():0;
        try{return queryWork(level,at,sliced);}finally{TreeWorkMetrics.record(sliced?"survey_sliced":"survey_cached",start);}
    }
    private static Result queryWork(ServerLevel level,BlockPos at,boolean sliced){
        if(!level.hasChunkAt(at))return result(Kind.BLOCKED,"BLUEPRINT_AREA_NOT_LOADED");
        if(!candidate(level.getBlockState(at)))return result(Kind.ORDINARY,"");
        var cache=CACHES.computeIfAbsent(level,k->new Cache());
        if(cache.tick!=level.getGameTime()){cache.tick=level.getGameTime();cache.budget=256;}
        var scan=cache.scans.get(at);
        if(scan!=null && scan.done!=null){
            if(!scan.valid(level)){cache.forget(scan);scan=null;}
            else cache.retained.get(scan); // mark its entire evidence set recently used
        }
        if(scan==null){
            scan=new Scan(at);cache.scans.put(at.immutable(),scan);cache.trim();
        }
        if(scan.done==null){
            if(sliced){int n=Math.min(128,cache.budget);cache.budget-=scan.advance(level,n);}
            else while(scan.done==null)scan.advance(level,256);
            if(scan.done==null)return result(Kind.PENDING,"TREE_SURVEY_PENDING");
            // A sliced search may have crossed a terrain edit. Only a consistent
            // snapshot can be reused. Execution still performs a new live survey.
            if(!scan.valid(level)){
                cache.forget(scan);
                return sliced?result(Kind.PENDING,"TREE_SURVEY_PENDING"):fresh(level,at);
            }
            cache.retain(scan);
        }
        var answer=scan.done;
        if(answer.tree()&&!scan.indexed)cache.index(scan);
        return answer.tree()&&!answer.parts().containsKey(at)?result(Kind.BLOCKED,"TREE_IDENTITY_UNCERTAIN"):answer;
    }
    public static Result fresh(ServerLevel level,BlockPos at){
        long start=TreeWorkMetrics.ENABLED?System.nanoTime():0;
        try{var scan=new Scan(at);while(scan.done==null)scan.advance(level,256);return scan.done;}
        finally{TreeWorkMetrics.record("survey_fresh",start);}
    }
    /** Prefetch one search frontier before the road search removes that node from its queue. */
    public static boolean prepareArea(ServerLevel level,BlockPos center){
        return prepareArea(level,center,p->false);
    }
    public static boolean prepareArea(ServerLevel level,BlockPos center,java.util.function.Predicate<BlockPos> registeredStructure){
        for(int x=-2;x<=2;x++)for(int z=-2;z<=2;z++)for(int y=-1;y<=5;y++){
            var p=center.offset(x,y,z);
            if(level.hasChunkAt(p)&&candidate(level.getBlockState(p))&&!registeredStructure.test(p)&&prepare(level,p).kind()==Kind.PENDING)return false;
        }return true;
    }
    /** One synchronous, read-only candidate traversal. Keep normal contains()
     * semantics; only terrain's tree expansion shares this local snapshot.
     * Never retain this view across actual work/world writes. */
    /** A live Set with a cheap mutation stamp, used only for dispatch occupancy. */
    public static Set<BlockPos> mutableClaims(){return new DispatchClaims();}
    private static final class DispatchClaims extends AbstractSet<BlockPos>{
        final Set<BlockPos> values=new HashSet<>();long revision;
        public int size(){return values.size();}
        public boolean contains(Object p){return values.contains(p);}
        public boolean add(BlockPos p){if(!values.add(p))return false;revision++;return true;}
        public boolean remove(Object p){if(!values.remove(p))return false;revision++;return true;}
        public void clear(){if(!values.isEmpty()){values.clear();revision++;}}
        public Iterator<BlockPos> iterator(){var delegate=values.iterator();return new Iterator<>(){
            public boolean hasNext(){return delegate.hasNext();}
            public BlockPos next(){return delegate.next();}
            public void remove(){delegate.remove();revision++;}
        };}
    }
    public static Set<BlockPos> claimsForPlanningPass(ServerLevel level,Set<BlockPos> positions){
        return new PlanningClaims(level,positions);
    }
    private static final class PlanningClaims extends AbstractSet<BlockPos>{
        final ServerLevel level;final Set<BlockPos> original;
        Set<BlockPos> snapshot,expanded;Cache cache;long tick=Long.MIN_VALUE,revision,mutation;
        PlanningClaims(ServerLevel level,Set<BlockPos> original){this.level=level;this.original=original;}
        public Iterator<BlockPos> iterator(){return Collections.unmodifiableSet(original).iterator();}
        public int size(){return original.size();}
        public boolean contains(Object at){return original.contains(at);}
        Set<BlockPos> expanded(){
            if(expanded==null || tick!=level.getGameTime() || cache!=CACHES.get(level) || cache!=null && mutation!=cache.mutation || (original instanceof DispatchClaims tracked?revision!=tracked.revision:!snapshot.equals(original))){
                snapshot=Set.copyOf(original);expanded=Collections.unmodifiableSet(claimed(level,snapshot));
                tick=level.getGameTime();cache=CACHES.get(level);mutation=cache==null?0:cache.mutation;
                if(original instanceof DispatchClaims tracked)revision=tracked.revision;
            }
            return expanded;
        }
    }
    public static Set<BlockPos> claimed(ServerLevel level,Set<BlockPos> positions){
        if(positions instanceof PlanningClaims prepared && prepared.level==level)return prepared.expanded();
        var expanded=new HashSet<>(positions);
        Set<Result> expandedTrees=Collections.newSetFromMap(new IdentityHashMap<>());
        for(var p:positions){
            if(expanded.size()>32768)break;
            var tree=inspect(level,p);
            if(tree.tree()&&expandedTrees.add(tree))expanded.addAll(tree.parts().keySet());
        }
        return expanded;
    }
    public static void invalidate(ServerLevel level){CACHES.remove(level);}
    /** A completed felling makes same-tick validations stale, not every
     * unrelated survey or the dimension's remaining work budget. */
    static void terrainChanged(ServerLevel level){
        var cache=CACHES.get(level);
        if(cache!=null)cache.mutation++;
    }

    private static final class Scan {
        final BlockPos at;
        Map<BlockPos,BlockState> observed=new LinkedHashMap<>();
        Set<BlockPos> visited=new HashSet<>(),logs=new LinkedHashSet<>();
        Map<BlockPos,Integer> distance=new HashMap<>(),halo=new HashMap<>(),other=new HashMap<>();
        ArrayDeque<BlockPos> queue=new ArrayDeque<>();
        BlockState family; BlockPos root,seed,unloaded; int stage;
        long validated=Long.MIN_VALUE,mutation;
        BlockPos[] positions;
        BlockState[] states;
        Result done;
        boolean indexed;
        void freeze(){
            positions=observed.keySet().toArray(BlockPos[]::new);
            states=observed.values().toArray(BlockState[]::new);
            observed=null;visited=logs=null;distance=halo=other=null;queue=null;
        }
        Scan(BlockPos p){at=p.immutable();queue.add(at);visited.add(at);distance.put(at,0);}
        BlockState read(ServerLevel l,BlockPos p){
            if(l.isOutsideBuildHeight(p))return Blocks.AIR.defaultBlockState();
            if(!l.hasChunkAt(p)){unloaded=p.immutable();done=result(Kind.BLOCKED,"BLUEPRINT_AREA_NOT_LOADED");return Blocks.AIR.defaultBlockState();}
            var state=l.getBlockState(p);observed.putIfAbsent(p.immutable(),state);return state;
        }
        boolean valid(ServerLevel l){
            // An unavailable chunk is a dependency too. Never load it to
            // answer a query, and reconsider once it actually becomes available.
            if(unloaded!=null && l.hasChunkAt(unloaded))return false;
            var cache=CACHES.get(l);
            long version=cache==null?0:cache.mutation;
            if(validated==l.getGameTime() && mutation==version)return true;
            if(positions!=null){
                for(int i=0;i<positions.length;i++)
                    if(!l.hasChunkAt(positions[i]) || !l.getBlockState(positions[i]).equals(states[i]))return false;
            }else for(var e:observed.entrySet())
                if(!l.hasChunkAt(e.getKey()) || !l.getBlockState(e.getKey()).equals(e.getValue()))return false;
            validated=l.getGameTime();mutation=version;return true;
        }
        int advance(ServerLevel l,int budget){
            int used=0;
            while(done==null && used<budget){
                used++;
                if(queue.isEmpty()){next(l);continue;}
                var p=queue.removeFirst();var state=read(l,p);if(done!=null)break;
                if(stage==0 && p.equals(at) && mushroom(state))stage=5;
                if(stage==5){
                    if(!mushroom(state))continue;
                    logs.add(p);
                    if(logs.size()>57){done=result(Kind.BLOCKED,"TREE_IDENTITY_UNCERTAIN");continue;}
                    for(int x=-1;x<=1;x++)for(int y=-1;y<=1;y++)for(int z=-1;z<=1;z++){
                        var n=p.offset(x,y,z);
                        if(visited.add(n))queue.add(n);
                    }
                }else if(stage==0){
                    if(wood(state)){family=state;seed=p;stage=1;queue.clear();visited.clear();visited.add(p);queue.add(p);distance.clear();continue;}
                    if(!leaf(state)){done=result(Kind.ORDINARY,"");continue;}
                    int d=distance.get(p);if(d>=7)continue;
                    for(var dir:Direction.values()){var n=p.relative(dir);var s=read(l,n);
                        if((wood(s)||leaf(s))&&visited.add(n)){distance.put(n,d+1);queue.add(n);}}
                    if(visited.size()>LIMIT)done=result(Kind.BLOCKED,"FORESTRY_TREE_TOO_LARGE");
                }else if(stage==1){
                    if(!wood(state)||!sameWood(state,family))continue;
                    logs.add(p);
                    if(logs.size()>LIMIT){done=result(Kind.BLOCKED,"FORESTRY_TREE_TOO_LARGE");continue;}
                    for(int x=-1;x<=1;x++)for(int y=-1;y<=1;y++)for(int z=-1;z<=1;z++){
                        var n=p.offset(x,y,z);if(visited.add(n))queue.add(n);
                    }
                }else if(stage==2){
                    int d=distance.get(p)+1;if(d>7)continue;
                    for(var dir:Direction.values()){var n=p.relative(dir);if(distance.containsKey(n))continue;
                        if(leaf(read(l,n))){distance.put(n,d);queue.add(n);}}
                    if(distance.size()-logs.size()>LIMIT)done=result(Kind.BLOCKED,"FORESTRY_TREE_TOO_LARGE");
                }else if(stage==3){
                    int d=halo.get(p)+1;
                    for(var dir:Direction.values()){var n=p.relative(dir);if(logs.contains(n))continue;var s=read(l,n);
                        if(wood(s))other.put(p,1);
                        else if(d<=6&&leaf(s)&&!halo.containsKey(n)){halo.put(n,d);queue.add(n);}}
                    if(halo.size()>LIMIT)done=result(Kind.BLOCKED,"FORESTRY_TREE_TOO_LARGE");
                }else if(stage==4){
                    int d=other.get(p)+1;if(d>7)continue;
                    for(var dir:Direction.values()){var n=p.relative(dir);
                        if(halo.containsKey(n)&&d<other.getOrDefault(n,8)){other.put(n,d);queue.add(n);}}
                }
            }
            if(unloaded!=null)done=result(Kind.BLOCKED,"BLUEPRINT_AREA_NOT_LOADED");
            return used;
        }
        // Giant mushrooms are one natural obstruction too. The crown is
        // diagonally attached. Require one uninterrupted vertical stem, a
        // rooted base, and the complete vanilla cap, including the corners.
        // A loose block, a clipped cap or a mixed structure grants no permit.
        private Result fungus(ServerLevel level){
            var unknown=result(Kind.BLOCKED,"TREE_IDENTITY_UNCERTAIN");
            var stems=logs.stream().filter(p->observed.get(p).is(Blocks.MUSHROOM_STEM)).toList();
            int height=stems.size();
            if(height!=4 && height!=5 && height!=6 && height!=8 && height!=10 && height!=12)return unknown;
            var base=stems.stream().min(Comparator.comparingInt(BlockPos::getY)).orElseThrow();
            var soil=read(level,base.below());
            if(!soil.is(BlockTags.DIRT) && !soil.is(BlockTags.MUSHROOM_GROW_BLOCK))return unknown;
            var parts=new LinkedHashMap<BlockPos,BlockState>();
            for(int i=0;i<height;i++){
                var pos=base.above(i);
                if(!logs.contains(pos) || !observed.get(pos).is(Blocks.MUSHROOM_STEM))return unknown;
                var stem=observed.get(pos);
                if(stem.getValue(HugeMushroomBlock.UP) || stem.getValue(HugeMushroomBlock.DOWN))return unknown;
                parts.put(pos,stem);
            }
            var top=base.above(height);
            if(!logs.contains(top))return unknown;
            boolean red=observed.get(top).is(Blocks.RED_MUSHROOM_BLOCK);
            for(int row=red?-3:0;row<=0;row++){
                int r=red?(row<0?2:1):3;
                for(int x=-r;x<=r;x++)for(int z=-r;z<=r;z++){
                    boolean edgeX=Math.abs(x)==r,edgeZ=Math.abs(z)==r;
                    if(red ? row<0 && edgeX==edgeZ : edgeX && edgeZ)continue;
                    var part=top.offset(x,row,z);
                    if(!logs.contains(part) || !observed.get(part).is(red?Blocks.RED_MUSHROOM_BLOCK:Blocks.BROWN_MUSHROOM_BLOCK))return unknown;
                    parts.put(part,observed.get(part));
                }
            }
            return parts.size()==logs.size() && valid(level)
                    ? new Result(Kind.TREE,base,Collections.unmodifiableMap(parts),"") : unknown;
        }
        void next(ServerLevel l){
            if(stage==5){done=fungus(l);return;}
            if(stage==0){done=result(Kind.ORDINARY,"");return;}
            if(stage==1){
                var roots=logs.stream().filter(p->{var s=read(l,p.below());return s.is(BlockTags.DIRT)||s.is(Blocks.MUD);}).toList();
                if(done!=null)return;
                root=roots.stream().min(Comparator.comparingDouble((BlockPos p)->p.distSqr(at)).thenComparingLong(BlockPos::asLong)).orElse(null);
                if(root==null){distance.clear();for(var p:logs){distance.put(p,0);queue.add(p);}stage=2;return;}
                var own=new ArrayList<BlockPos>();own.add(root);
                // Four adjacent independent oaks are never treated as a giant trunk.
                if(family.is(Blocks.DARK_OAK_LOG)||family.is(Blocks.SPRUCE_LOG)||family.is(Blocks.JUNGLE_LOG)){
                    outer:for(int x=-1;x<=0;x++)for(int z=-1;z<=0;z++){
                        var square=List.of(root.offset(x,0,z),root.offset(x+1,0,z),root.offset(x,0,z+1),root.offset(x+1,0,z+1));
                        if(square.stream().allMatch(p->roots.contains(p)&&logs.contains(p.above())&&logs.contains(p.above(2)))){own.clear();own.addAll(square);break outer;}
                    }
                }
                if(rootWood(family)||family.is(Blocks.MANGROVE_LOG)){
                    // Root networks can touch between different mangroves. Partition from
                    // actual log stems, never treat all connected root feet as one tree.
                    var stems=logs.stream().filter(p->observed.get(p).is(Blocks.MANGROVE_LOG)
                            && (!logs.contains(p.below()) || rootWood(observed.get(p.below())))).toList();
                    if(stems.isEmpty()){done=result(Kind.BLOCKED,"TREE_IDENTITY_UNCERTAIN");return;}
                    var fromTarget=distances(logs,List.of(seed));
                    var stem=stems.stream().min(Comparator.comparingInt(p->fromTarget.getOrDefault(p,Integer.MAX_VALUE))).orElseThrow();
                    if(stems.size()>1){
                        var a=distances(logs,List.of(stem));var b=distances(logs,stems.stream().filter(p->!p.equals(stem)).toList());
                        logs.removeIf(p->a.getOrDefault(p,Integer.MAX_VALUE)>=b.getOrDefault(p,Integer.MAX_VALUE));
                    }
                    own.clear();for(var p:roots)if(logs.contains(p))own.add(p);
                    if(own.isEmpty()){done=result(Kind.BLOCKED,"TREE_IDENTITY_UNCERTAIN");return;}
                }
                var remaining=roots.stream().filter(p->logs.contains(p)&&!own.contains(p)).toList();
                if(!remaining.isEmpty()){
                    var a=distances(logs,own);var b=distances(logs,remaining);
                    logs.removeIf(p->a.getOrDefault(p,Integer.MAX_VALUE)>=b.getOrDefault(p,Integer.MAX_VALUE));
                }
                root=own.stream().min(Comparator.comparingLong(BlockPos::asLong)).orElse(root);
                distance.clear();for(var p:logs){distance.put(p,0);queue.add(p);}stage=2;
            }else if(stage==2){
                for(var p:distance.keySet())if(!logs.contains(p)){halo.put(p,0);queue.add(p);}
                if(halo.isEmpty()){done=result(Kind.ORDINARY,"");return;}stage=3;
            }else if(stage==3){queue.addAll(other.keySet());stage=4;
            }else{
                var parts=new LinkedHashMap<BlockPos,BlockState>();
                distance.forEach((p,d)->{if(d>0&&other.getOrDefault(p,8)>d)parts.put(p,observed.get(p));});
                if(root==null){done=result(Kind.BLOCKED,"TREE_IDENTITY_UNCERTAIN");return;}
                for(var p:logs)parts.put(p,observed.get(p));
                if(!valid(l)){done=result(Kind.BLOCKED,"CONSTRUCTION_TARGET_CHANGED");return;}
                if(!parts.containsKey(at)){
                    // A canopy boundary has two equally close supports. Neither stem
                    // may be felled on the strength of that leaf. Distinguish it from
                    // an incomplete survey, a missing root or a changed block.
                    int own=distance.getOrDefault(at,0);
                    boolean tie=own>0 && own<=6 && other.getOrDefault(at,8)==own
                            && leaf(observed.get(at));
                    done=new Result(Kind.BLOCKED,null,Map.of(),"TREE_IDENTITY_UNCERTAIN",tie);
                    return;
                }
                done=new Result(Kind.TREE,root,Collections.unmodifiableMap(parts),"");
            }
        }
    }
    private static Map<BlockPos,Integer> distances(Set<BlockPos> logs,List<BlockPos> roots){
        record Node(BlockPos p,int d) {}
        var out=new HashMap<BlockPos,Integer>();var q=new PriorityQueue<Node>(Comparator.comparingInt(Node::d));
        for(var p:roots){out.put(p,0);q.add(new Node(p,0));}
        while(!q.isEmpty()){var entry=q.remove();var p=entry.p();if(entry.d()!=out.get(p))continue;
            for(int x=-1;x<=1;x++)for(int y=-1;y<=1;y++)for(int z=-1;z<=1;z++){
                var n=p.offset(x,y,z);int d=entry.d()+1+3*(Math.abs(x)+Math.abs(z));
                if(logs.contains(n)&&d<out.getOrDefault(n,Integer.MAX_VALUE)){out.put(n,d);q.add(new Node(n,d));}
            }
        }return out;
    }
}
