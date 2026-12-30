package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.blueprint.BlueprintBlockStateResolver;
import com.hkin.exiledsettlement.road.*;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import java.util.*;

/** Batched debug terrain evolution; synchronous geometry helpers are retained for regression fixtures. */
public final class InstantTerrainService {
    private record ModeKey(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,UUID settlement) {}
    private static final class Mode { Result last; Committed committed; Batch batch; Probe probe; Set<UUID> unresolved=Set.of(); long rounds,stamp,blocks,nextScan,reviewRevision; boolean attempted; String error=""; }
    /** One physical endpoint for a layout. Damage is not a new road-selection input. */
    private record Committed(Map<Long,Integer> goals,Map<Long,Direction> stairs,
                             Map<Long,BlockPos> targets,Map<Long,BlockState> surfaces,
                             Map<BlockPos,BlockState> rails,Set<UUID> unresolved) {}
    private static final Map<net.minecraft.server.MinecraftServer,Map<ModeKey,Mode>> MODES=new WeakHashMap<>();
    private static Mode mode(ServerLevel level,SettlementRecord s){return MODES.getOrDefault(level.getServer(),Map.of()).get(new ModeKey(level.dimension(),s.id()));}
    public static boolean enabled(ServerLevel level,SettlementRecord s){return mode(level,s)!=null;}
    public static void disable(ServerLevel level,SettlementRecord s){
        var modes=MODES.get(level.getServer());if(modes==null)return;
        var m=mode(level,s);if(m!=null && m.batch!=null)m.batch.cancel(level,s);
        modes.remove(new ModeKey(level.dimension(),s.id()));if(modes.isEmpty())MODES.remove(level.getServer());
    }
    public static Result enable(ServerLevel level,SettlementRecord s){
        var modes=MODES.computeIfAbsent(level.getServer(),ignored->new HashMap<>());
        var mode=modes.computeIfAbsent(new ModeKey(level.dimension(),s.id()),ignored->new Mode());
        if(!mode.error.isEmpty()){mode.error="";mode.attempted=false;mode.probe=null;}
        // Only enqueue. Repeating ON must neither execute nor restart a pending transaction.
        return mode.last;
    }
    public static long rounds(ServerLevel level,SettlementRecord s){var m=mode(level,s);return m==null?0:m.rounds;}
    public static String status(ServerLevel level,SettlementRecord s){
        return statusMessage(level,s).getString();
    }
    public static net.minecraft.network.chat.Component statusMessage(ServerLevel level,SettlementRecord s){
        var m=mode(level,s);String prefix="message.exiledsettlement.debug.terrain_evolve.";
        if(m==null)return net.minecraft.network.chat.Component.translatable(prefix+"continuous_off");
        if(!m.error.isEmpty())return net.minecraft.network.chat.Component.translatable(prefix+"continuous_error",m.error);
        if(m.batch!=null)return net.minecraft.network.chat.Component.translatable(prefix+"batch_progress",m.batch.label(),m.batch.units,m.batch.changed);
        if(!m.attempted)return net.minecraft.network.chat.Component.translatable(prefix+"batch_queued");
        return net.minecraft.network.chat.Component.translatable(prefix+"continuous_on",m.rounds,
                m.last==null?0:m.last.columns(),m.last==null?0:m.last.changedBlocks(),m.last==null?0:m.last.failedRoads());
    }
    public static void tick(ServerLevel level,SettlementRecord s){tickBatch(level,s);}
    private static void tick(ServerLevel level,SettlementRecord s,boolean requested){
        var m=mode(level,s);if(m==null || active(s))return;
        long reviewRevision=PublicGroundService.reviewRequestRevision(s);
        boolean newReview=PublicGroundService.reviewQueued(s) && reviewRevision!=m.reviewRevision;
        if(!requested && level.getGameTime()<m.nextScan && !newReview)return;
        // This is only an idle-world probe interval; a solve itself has no tick/work quota.
        m.nextScan=level.getGameTime()+20;
        long stamp=PublicGroundService.inputSignature(level,s),blocks=surfaceStamp(level,s);
        // A no-op edit is still an observed request. Keep the ordinary request intact for OFF,
        // but do not let it bypass the idle interval again until a new notification arrives.
        m.reviewRevision=reviewRevision;
        boolean retry=requested && (!m.error.isEmpty() || m.last!=null && m.last.failedRoads()>0);
        if(m.attempted && stamp==m.stamp && blocks==m.blocks && !retry)return;
        boolean repair=m.committed!=null && stamp==m.stamp && m.error.isEmpty() && !retry;
        m.attempted=true;
        try{
            m.last=repair?repair(level,s,m.committed):finish(level,s);m.rounds++;m.error="";
            m.committed=capture(level,s);
            m.stamp=PublicGroundService.inputSignature(level,s);m.blocks=surfaceStamp(level,s);
            m.reviewRevision=PublicGroundService.reviewRequestRevision(s);
        }catch(RuntimeException e){
            m.error=e.getClass().getSimpleName()+": "+e.getMessage();
            com.hkin.exiledsettlement.ExiledSettlementMod.LOGGER.error("Continuous terrain evolution failed for {}",s.id(),e);
            // Preserve the switch and diagnostics, but do not throw on every server tick.
            m.stamp=stamp;m.blocks=blocks;m.nextScan=level.getGameTime()+20;
            m.reviewRevision=PublicGroundService.reviewRequestRevision(s);
        }
    }
    private static final class TickBudget { int tick=-1; long used; }
    private static final Map<net.minecraft.server.MinecraftServer,TickBudget> BUDGETS=new WeakHashMap<>();
    private static final Set<SettlementRecord> BATCHES=Collections.newSetFromMap(new WeakHashMap<>());
    static boolean batchActive(SettlementRecord s){return BATCHES.contains(s);}
    public static boolean busy(ServerLevel level,SettlementRecord s){var m=mode(level,s);return m!=null && (!m.attempted || m.batch!=null);}
    private static void tickBatch(ServerLevel level,SettlementRecord s){
        var m=mode(level,s);if(m==null || !s.active() || s.community().evacuation || !level.hasChunkAt(s.corePosition()))return;
        var budget=BUDGETS.computeIfAbsent(level.getServer(),ignored->new TickBudget());
        if(budget.tick!=level.getServer().getTickCount()){budget.tick=level.getServer().getTickCount();budget.used=0;}
        long start=System.nanoTime(),left=8_000_000L-budget.used;if(left<=0)return;
        long deadline=start+left;var previous=ACTIVE.get();ACTIVE.set(s);
        try{
            if(!m.error.isEmpty())return;
            if(m.batch!=null){
                // New/cancelled real buildings invalidate the layout, but housekeeping
                // reviews must not reset a solver in the middle of its continuation.
                if(PublicGroundService.constraintSignature(s)!=m.batch.layoutStamp){
                    m.batch.cancel(level,s);m.batch=new Batch(level,s,null);return;
                }
                if(m.batch.advance(level,s,deadline)){
                    m.last=m.batch.result();m.committed=m.batch.committed();m.unresolved=m.committed.unresolved();m.blocks=m.batch.baselineHash;
                    m.stamp=PublicGroundService.inputSignature(level,s);BATCHES.remove(s);
                    m.batch=null;m.rounds++;m.attempted=true;
                    m.probe=null;m.nextScan=level.getGameTime()+20;
                }
                return;
            }
            if(!com.hkin.exiledsettlement.debug.TerrainEvolveDebugService.advanceBatch(level,s,Math.min(deadline,start+4_000_000L)))return;
            if(System.nanoTime()>=deadline)return;
            if(m.probe!=null){
                if(!m.probe.advance(level,s,deadline))return;
                long blocks=m.probe.hash;boolean baseline=m.probe.baseline;m.probe=null;
                if(baseline){m.blocks=blocks;m.nextScan=level.getGameTime()+20;return;}
                long stamp=PublicGroundService.inputSignature(level,s);
                if(stamp!=m.stamp || blocks!=m.blocks)m.batch=new Batch(level,s,stamp==m.stamp?m.committed:null);
                else m.nextScan=level.getGameTime()+20;
                return;
            }
            if(!m.attempted){m.batch=new Batch(level,s,null);return;}
            if(level.getGameTime()<m.nextScan)return;
            long stamp=PublicGroundService.inputSignature(level,s);
            if(stamp!=m.stamp)m.batch=new Batch(level,s,null);
            else m.probe=new Probe(s);
        }catch(RuntimeException e){
            if(m.batch!=null)m.batch.cancel(level,s);m.batch=null;
            m.error=e.getClass().getSimpleName()+": "+e.getMessage();
            com.hkin.exiledsettlement.ExiledSettlementMod.LOGGER.error("Batched terrain evolution failed for {}",s.id(),e);
        }finally{budget.used+=System.nanoTime()-start;if(previous==null)ACTIVE.remove();else ACTIVE.set(previous);}
    }
    /** World reads also yield; a large idle settlement must not scan all columns in one tick. */
    private static final class Probe {
        final Iterator<Long> keys; long hash=1; boolean baseline;
        Probe(SettlementRecord s){var all=new LinkedHashSet<>(s.terrain().publicGround.mask);all.addAll(s.terrain().publicGround.goals.keySet());keys=all.iterator();}
        boolean advance(ServerLevel level,SettlementRecord s,long deadline){
            for(int n=0;n<256 && keys.hasNext() && System.nanoTime()<deadline;n++)hash=surfaceColumnStamp(level,s,keys.next(),hash);
            return !keys.hasNext();
        }
    }
    /** All continuations run on the server thread. Physical changes are recorded before every yield. */
    private static final class Batch {
        final Committed repair;
        final long layoutStamp;
        final Map<String,AutoRoadState.Route> oldRoutes;
        final Map<BlockPos,TerrainProject.Step> edits=new LinkedHashMap<>();
        final Map<Long,BlockPos> targets=new LinkedHashMap<>();
        final Map<Long,BlockState> surfaces=new LinkedHashMap<>();
        final Map<BlockPos,BlockState> rails=new LinkedHashMap<>();
        final Set<UUID> failed=new LinkedHashSet<>(),unresolved=new LinkedHashSet<>();
        final long started=System.nanoTime();
        Iterator<TerrainProject> retirement;
        Iterator<BlockPos> positions=Collections.emptyIterator();
        Iterator<Map.Entry<Long,Integer>> goals=Collections.emptyIterator();
        Iterator<AutoRoadState.Route> routes=Collections.emptyIterator();
        AutoRoadState.Route route;
        AutoRoadPlanner.InstantBatch planner;
        ApplyBatch apply;
        TerrainProject carrier;
        Probe finalProbe;long baselineHash;
        int phase,units,changed,roadCells; long nanos;
        boolean done;
        Batch(ServerLevel level,SettlementRecord s,Committed repair){
            layoutStamp=PublicGroundService.constraintSignature(s);BATCHES.add(s);
            this.repair=repair;oldRoutes=new LinkedHashMap<>(s.autoRoads().routes);
            if(repair!=null){
                targets.putAll(repair.targets());surfaces.putAll(repair.surfaces());unresolved.addAll(repair.unresolved());failed.addAll(unresolved);
                apply=new ApplyBatch(level,s,this);phase=8;
            }else retirement=List.copyOf(s.terrain().projects.values()).iterator();
        }
        String label(){return switch(phase){case 0,1->"准备工程";case 2,3,7->"分批规划地形";case 5->"规划道路 "+(planner==null?0:planner.cursor())+"/"+(planner==null?0:planner.size());case 4,6,8->"更新地表";case 9->"整理护栏";default->"核对与记录";};}
        boolean advance(ServerLevel level,SettlementRecord s,long deadline){
            long start=System.nanoTime();var w=s.terrain().publicGround;
            try{
                int operations=0;
                while(!done && operations++<512 && edits.size()<256 && System.nanoTime()<deadline){
                    units++;
                    switch(phase){
                    case 0 -> {
                        if(retirement.hasNext()){
                            var p=retirement.next();
                            if((p.publicGround||p.road||p.roadReclaim)&&!p.bridge&&!p.explicit&&(!p.cancelled||!p.heightSuperseded)){
                                p.cancelled=true;p.heightSuperseded=true;s.terrain().index(p);
                                var site=s.blueprint(p.id);if(site!=null)s.removeBlueprint(site.markerPosition());
                            }
                        }else{
                            AutoRoadPlanner.invalidate(s);PublicRoadIntegration.reset(s);
                            for(var r:oldRoutes.values())r.constructionGradeFixed=false;
                            s.autoRoads().routes.entrySet().removeIf(e->!e.getValue().manualBridge);
                            positions=oldRoutes.values().stream().filter(r->!r.manualBridge).flatMap(r->java.util.stream.Stream.concat(r.cells.stream(),r.retired.stream())).iterator();phase=1;
                        }
                    }
                    case 1 -> {
                        if(positions.hasNext()){var p=positions.next();var roads=RoadSpaceData.get(level);if(!roads.manual(p)&&roads.levelAt(p)<=1)roads.remove(p);}
                        else phase=2;
                    }
                    case 2 -> {PublicGroundService.beginInstantBatch(level,s);phase=3;}
                    case 3,7 -> {
                        if(PublicGroundService.advanceInstantBatch(level,s,deadline)){
                            apply=new ApplyBatch(level,s,this);phase=phase==3?4:8;
                        }else return false;
                    }
                    case 4,6,8 -> {
                        if(apply.advance(level,s,deadline)){
                            apply=null;
                            if(phase==4){planner=new AutoRoadPlanner.InstantBatch(level,s,oldRoutes);phase=5;}
                            else if(phase==6)phase=5;
                            else{goals=w.goals.entrySet().iterator();phase=9;}
                        }else return false;
                    }
                    case 5 -> {
                        if(planner.advance(level,s,deadline)){apply=new ApplyBatch(level,s,this);phase=6;}
                        else if(planner.done()){
                            failed.addAll(planner.failed());unresolved.addAll(planner.failed());
                            PublicGroundService.beginInstantBatch(level,s);phase=7;
                        }else return false;
                    }
                    case 9 -> {
                        if(goals.hasNext()){
                            var e=goals.next();var p=BlockPos.of(e.getKey()).atY(e.getValue());if(reserved(s,p))continue;
                            var rail=p.above();
                            if(PublicEdgeSafety.needed(level,s,p)){write(level,rail,railTarget(level,rail));rails.put(rail,level.getBlockState(rail));}
                            else if(repair!=null && repair.rails().containsKey(rail)&&level.getBlockState(rail).is(Blocks.COBBLESTONE_WALL))write(level,rail,Blocks.AIR.defaultBlockState());
                        }else{
                            flush(level,s);carrier=new TerrainProject(UUID.randomUUID(),"测试：分批完成地形与道路",s.corePosition(),List.of());
                            carrier.publicGround=true;carrier.completed=true;carrier.layoutVersion=TerrainService.LAYOUT_VERSION;
                            goals=w.goals.entrySet().iterator();phase=10;
                        }
                    }
                    case 10 -> {
                        if(goals.hasNext()){
                            var e=goals.next();var p=BlockPos.of(e.getKey()).atY(e.getValue());if(!reserved(s,p)&&level.hasChunkAt(p))carrier.groundSurfaces.add(p);
                        }else{
                            if(repair==null)s.terrain().index(carrier);
                            routes=List.copyOf(s.autoRoads().routes.values()).iterator();route=null;phase=11;
                        }
                    }
                    case 11 -> {
                        if(route!=null && positions.hasNext()){
                            var p=positions.next();
                            if(level.hasChunkAt(p)&&(!reserved(s,p)||com.hkin.exiledsettlement.fortification.FortificationService.roadReady(level,s,p))&&RoadSurfaceProfile.usable(level,p)){
                                route.mark(p);RoadSpaceData.get(level).addAll(List.of(p));roadCells++;
                            }
                        }else if(route!=null){
                            route.advance();route.admitted.or(route.completed);route.earthworkCursor=route.progress;
                            String blocker=RoadEarthworkService.accessBlocker(level,s,route);
                            route.accessConnected=route.progress==route.cells.size()&&blocker.isEmpty();
                            if(!route.accessConnected)failed.add(route.building);
                            route.status=route.accessConnected?"测试分批完成":"通路未完成："+blocker;route=null;
                        }else if(routes.hasNext()){
                            var next=routes.next();if(next.suppressed||next.p0Invalidated||next.manualBridge)continue;
                            route=next;route.completed.clear();route.repairs.clear();positions=route.cells.iterator();
                        }else{positions=targets.values().iterator();phase=12;}
                    }
                    case 12 -> {
                        if(positions.hasNext()){var p=positions.next();if(level.hasChunkAt(p))surfaces.put(column(p),level.getBlockState(p));}
                        else{
                            w.planned.clear();w.planned.addAll(w.goals.keySet());w.phase=0;w.planCursor=w.goals.size();w.capacityPaused=false;w.nextReview=level.getGameTime()+1200;
                            PublicGroundService.acknowledgeInstantRepair(level,s);
                            w.status="分批完成："+targets.size()+"列，"+changed+"处变化；未连通道路 "+failed.size()+"条";
                            s.terrain().status=w.status;SettlementSavedData.get(level).touch();finalProbe=new Probe(s);phase=13;
                        }
                    }
                    case 13 -> {if(finalProbe.advance(level,s,deadline)){baselineHash=finalProbe.hash;done=true;}else return false;}
                    default -> throw new IllegalStateException("Invalid batch stage "+phase);
                    }
                }
                return done;
            }finally{flush(level,s);nanos+=System.nanoTime()-start;}
        }
        void write(ServerLevel level,BlockPos p,BlockState target){
            if(!level.hasChunkAt(p)||level.isOutsideBuildHeight(p))return;
            var before=level.getBlockState(p);if(before.equals(target))return;
            if(level.setBlock(p,target,2)){
                edits.putIfAbsent(p,new TerrainProject.Step(p,target,before));changed++;
            }
        }
        void flush(ServerLevel level,SettlementRecord s){
            if(edits.isEmpty())return;
            var steps=new ArrayList<TerrainProject.Step>();
            for(var e:edits.entrySet()){BlueprintBlockStateResolver.refreshAround(level,e.getKey());steps.add(new TerrainProject.Step(e.getKey(),level.getBlockState(e.getKey()),e.getValue().original()));}
            var p=new TerrainProject(UUID.randomUUID(),"测试：分批地形变更记录",s.corePosition(),steps);p.publicGround=true;p.completed=true;p.layoutVersion=TerrainService.LAYOUT_VERSION;p.finished.set(0,steps.size());p.cursor=steps.size();
            // A local repair records only its actual columns, not another copy of the entire settlement.
            for(var at:edits.keySet()){var ground=targets.get(column(at));if(ground!=null)p.groundSurfaces.add(ground);}
            s.terrain().index(p);edits.clear();SettlementSavedData.get(level).touch();
        }
        void cancel(ServerLevel level,SettlementRecord s){
            BATCHES.remove(s);
            flush(level,s);oldRoutes.forEach((key,value)->s.autoRoads().routes.putIfAbsent(key,value));
            PublicGroundService.requestReview(s);
        }
        Result result(){return new Result(targets.size(),changed,roadCells,failed.size(),nanos/1_000_000,(System.nanoTime()-started)/1_000_000);}
        Committed committed(){return new Committed(Map.copyOf(modeGoals),Map.copyOf(modeStairs),Map.copyOf(targets),Map.copyOf(surfaces),Map.copyOf(rails),Set.copyOf(unresolved));}
        final Map<Long,Integer> modeGoals=new LinkedHashMap<>();
        final Map<Long,Direction> modeStairs=new LinkedHashMap<>();
    }
    /** One position per continuation, including tall cut/fill columns. */
    private static final class ApplyBatch {
        final Batch owner;
        final Iterator<Map.Entry<Long,Integer>> goals;
        final Iterator<AutoRoadState.Route> routes;
        Iterator<BlockPos> cells=Collections.emptyIterator(),retired=Collections.emptyIterator(),decorations=Collections.emptyIterator();
        Iterator<BlockPos> columns=Collections.emptyIterator();
        AutoRoadState.Route route;BlockPos p;int phase,y,top,face,bottom;
        ApplyBatch(ServerLevel level,SettlementRecord s,Batch owner){
            this.owner=owner;goals=s.terrain().publicGround.goals.entrySet().iterator();routes=List.copyOf(s.autoRoads().routes.values()).iterator();
            if(owner.repair!=null){columns=owner.targets.values().iterator();phase=4;}
            else{owner.targets.clear();owner.surfaces.clear();}
        }
        boolean advance(ServerLevel level,SettlementRecord s,long deadline){
            var w=s.terrain().publicGround;var roads=RoadSpaceData.get(level);
            for(int work=0;work<8192 && owner.edits.size()<256 && System.nanoTime()<deadline;work++){
                switch(phase){
                case 0 -> {
                    if(goals.hasNext()){
                        var e=goals.next();var at=BlockPos.of(e.getKey()).atY(e.getValue());if(reserved(s,at)||!level.hasChunkAt(at))continue;
                        owner.targets.put(e.getKey(),at);var facing=w.stairs.get(e.getKey());
                        owner.surfaces.put(e.getKey(),facing!=null&&!w.anchors.containsKey(e.getKey())?Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING,facing):Blocks.GRASS_BLOCK.defaultBlockState());
                    }else phase=1;
                }
                case 1 -> {
                    if(cells.hasNext()){
                        var at=cells.next();if(reserved(s,at)||!level.hasChunkAt(at))continue;
                        var target=RoadEarthworkService.surfaceTarget(level,s,route,at);owner.targets.put(column(at),at);
                        owner.surfaces.put(column(at),target==null?level.getBlockState(at):target.is(Blocks.DIRT)?Blocks.DIRT_PATH.defaultBlockState():target);
                    }else if(routes.hasNext()){
                        route=routes.next();if(route.suppressed||route.p0Invalidated||route.manualBridge)continue;cells=route.cells.iterator();
                    }else{
                        retired=s.autoRoads().routes.values().stream().filter(r->!r.manualBridge).flatMap(r->r.retired.stream()).toList().iterator();phase=2;
                    }
                }
                case 2 -> {
                    if(p!=null){
                        var below=p.below();var state=level.getBlockState(below);
                        if(below.getY()>level.getMinBuildHeight()&&(state.is(Blocks.COBBLESTONE)||state.getBlock() instanceof StairBlock)){owner.write(level,below,Blocks.AIR.defaultBlockState());p=below;}
                        else{if(TerrainSurface.ground(level,below))owner.write(level,below,Blocks.GRASS_BLOCK.defaultBlockState());p=null;}
                    }else if(retired.hasNext()){
                        var old=retired.next();if(owner.targets.containsKey(column(old))||reserved(s,old)||!level.hasChunkAt(old))continue;
                        owner.write(level,old,Blocks.AIR.defaultBlockState());roads.remove(old);p=old;
                    }else{
                        for(var r:s.autoRoads().routes.values())if(!r.manualBridge)r.retired.clear();
                        decorations=List.copyOf(roads.decorationPositions()).iterator();phase=3;
                    }
                }
                case 3 -> {
                    if(decorations.hasNext()){var old=decorations.next();var at=owner.targets.get(column(old));if(at!=null&&!old.equals(at))roads.remove(old);}
                    else{columns=owner.targets.values().iterator();phase=4;}
                }
                case 4 -> {
                    if(!columns.hasNext()){owner.modeGoals.clear();owner.modeGoals.putAll(w.goals);owner.modeStairs.clear();owner.modeStairs.putAll(w.stairs);return true;}
                    p=columns.next();if(reserved(s,p)||!level.hasChunkAt(p))continue;
                    top=level.getHeight(Heightmap.Types.WORLD_SURFACE,p.getX(),p.getZ())-1;y=top;phase=5;
                }
                case 5 -> {
                    if(y>p.getY()){
                        var at=p.atY(y--);if(owner.repair==null||!owner.repair.rails().containsKey(at))owner.write(level,at,Blocks.AIR.defaultBlockState());
                    }else{
                        face=p.getY();for(var d:Direction.Plane.HORIZONTAL){var n=p.relative(d);var goal=owner.targets.get(column(n));face=Math.min(face,(goal==null?PublicGroundService.currentGround(level,n):goal.getY())+1);}
                        bottom=Math.min(p.getY()-1,face-1);phase=6;
                    }
                }
                case 6 -> {
                    if(bottom>level.getMinBuildHeight()&&!TerrainSurface.ground(level,p.atY(bottom)))bottom--;
                    else{y=bottom+1;phase=7;}
                }
                case 7 -> {
                    if(y<p.getY()){owner.write(level,p.atY(y),y>=face?Blocks.COBBLESTONE.defaultBlockState():Blocks.DIRT.defaultBlockState());y++;}
                    else{owner.write(level,p,owner.surfaces.get(column(p)));phase=4;}
                }
                default -> throw new IllegalStateException("Invalid apply stage "+phase);
                }
            }
            return false;
        }
    }
    static BlockState railTarget(ServerLevel level,BlockPos at){
        return BlueprintBlockStateResolver.resolve(level,new com.hkin.exiledsettlement.blueprint.BlueprintPlacement(at,Blocks.COBBLESTONE_WALL.defaultBlockState(),net.minecraft.world.item.Items.COBBLESTONE_WALL));
    }
    private static long surfaceStamp(ServerLevel level,SettlementRecord s){
        long h=1;
        var w=s.terrain().publicGround;
        // Preserve the original ordered union without allocating a full copy every probe.
        for(long k:w.mask)h=surfaceColumnStamp(level,s,k,h);
        for(long k:w.goals.keySet())if(!w.mask.contains(k))h=surfaceColumnStamp(level,s,k,h);
        return h;
    }
    private static long surfaceColumnStamp(ServerLevel level,SettlementRecord s,long k,long h){
        var p=BlockPos.of(k);if(reserved(s,p))return h;
        if(!level.hasChunkAt(p))return 31*h+k;
        int height=level.getHeight(Heightmap.Types.WORLD_SURFACE,p.getX(),p.getZ());
        var goal=s.terrain().publicGround.goals.get(k);
        p=p.atY(goal==null?height-1:goal);
        h=31*h+height;
        for(int y=-1;y<=4;y++){
            var state=level.getBlockState(p.above(y));
            if(state.is(Blocks.GRASS_BLOCK))state=Blocks.DIRT.defaultBlockState();
            h=31*h+Block.getId(state);
        }
        return h;
    }
    private static final ThreadLocal<SettlementRecord> ACTIVE=new ThreadLocal<>();
    public static boolean active(SettlementRecord s){return ACTIVE.get()==s;}
    public static boolean reserved(SettlementRecord s,BlockPos p){
        if(p.getX()==s.corePosition().getX() && p.getZ()==s.corePosition().getZ() || BridgeService.column(s,p))return true;
        for(var b:s.buildings())if(b.active() && b.containsColumn(p))return true;
        for(var b:s.formalBlueprints())if(!b.cancellationQueued() && b.containsColumn(p))return true;
        return false;
    }
    public record Result(int columns,int changedBlocks,int roadCells,int failedRoads,long planningMillis,long totalMillis){}
    public static Result finish(ServerLevel level,SettlementRecord s){
        long start=System.nanoTime(),planning=0;
        var previous=ACTIVE.get();ACTIVE.set(s);var w=s.terrain().publicGround;w.instantSampling=true;
        var changes=new LinkedHashMap<BlockPos,TerrainProject.Step>();
        try{
            AutoRoadPlanner.invalidate(s);PublicRoadIntegration.reset(s);
            // Retire stale public targets before solving; they must not pin or replay old elevations.
            for(var project:List.copyOf(s.terrain().projects.values()))
                if((project.publicGround || project.road || project.roadReclaim) && !project.bridge && !project.explicit){
                    project.cancelled=true;project.heightSuperseded=true;s.terrain().index(project);
                    var site=s.blueprint(project.id);if(site!=null)s.removeBlueprint(site.markerPosition());
                }
            for(var r:s.autoRoads().routes.values())r.constructionGradeFixed=false;
            var oldRoutes=new LinkedHashMap<>(s.autoRoads().routes);
            s.autoRoads().routes.entrySet().removeIf(e->!e.getValue().manualBridge);
            var registry=RoadSpaceData.get(level);
            for(var r:oldRoutes.values())if(!r.manualBridge){
                for(var p:r.cells)if(!registry.manual(p) && registry.levelAt(p)<=1)registry.remove(p);
                for(var p:r.retired)if(!registry.manual(p) && registry.levelAt(p)<=1)registry.remove(p);
            }
            long mark=System.nanoTime();PublicGroundService.solveInstant(level,s);planning+=System.nanoTime()-mark;
            apply(level,s,changes);
            long[] applicationNanos={0};mark=System.nanoTime();var failed=AutoRoadPlanner.finishInstant(level,s,oldRoutes,()->{
                long before=System.nanoTime();apply(level,s,changes);applicationNanos[0]+=System.nanoTime()-before;
            });
            PublicGroundService.solveInstant(level,s);planning+=System.nanoTime()-mark-applicationNanos[0];
            apply(level,s,changes);
            // Surface-dependent rails are evaluated only after every final ground column exists.
            for(var e:w.goals.entrySet()){
                var p=BlockPos.of(e.getKey()).atY(e.getValue());if(reserved(s,p))continue;
                if(PublicEdgeSafety.needed(level,s,p))put(level,changes,p.above(),Blocks.COBBLESTONE_WALL.defaultBlockState());
            }
            return complete(level,s,changes,failed,planning,start,true);
        }finally{w.instantSampling=false;if(previous==null)ACTIVE.remove();else ACTIVE.set(previous);}
    }
    private static Committed capture(ServerLevel level,SettlementRecord s){
        var w=s.terrain().publicGround;var targets=new LinkedHashMap<Long,BlockPos>();
        for(var e:w.goals.entrySet()){
            var p=BlockPos.of(e.getKey()).atY(e.getValue());if(!reserved(s,p))targets.put(e.getKey(),p);
        }
        for(var route:s.autoRoads().routes.values())if(!route.suppressed && !route.p0Invalidated && !route.manualBridge)
            for(var p:route.cells)if(!reserved(s,p))targets.put(column(p),p);
        var surfaces=new LinkedHashMap<Long,BlockState>();targets.forEach((k,p)->surfaces.put(k,level.getBlockState(p)));
        var rails=new LinkedHashMap<BlockPos,BlockState>();
        for(var e:w.goals.entrySet()){
            var p=BlockPos.of(e.getKey()).atY(e.getValue());if(reserved(s,p))continue;
            var rail=p.above();var state=level.getBlockState(rail);
            if(state.is(Blocks.COBBLESTONE_WALL) && PublicEdgeSafety.needed(level,s,p))rails.put(rail,state);
        }
        var owner=mode(level,s);var unresolved=owner==null?Set.<UUID>of():owner.unresolved;
        return new Committed(Collections.unmodifiableMap(new LinkedHashMap<>(w.goals)),Collections.unmodifiableMap(new LinkedHashMap<>(w.stairs)),Collections.unmodifiableMap(targets),
                Collections.unmodifiableMap(surfaces),Collections.unmodifiableMap(rails),Set.copyOf(unresolved));
    }
    private static Result repair(ServerLevel level,SettlementRecord s,Committed committed){
        long start=System.nanoTime();var previous=ACTIVE.get();ACTIVE.set(s);
        var changes=new LinkedHashMap<BlockPos,TerrainProject.Step>();var w=s.terrain().publicGround;
        try{
            // Reapply the committed endpoint directly. Never erase the road graph or fit
            // a new graph to the soil produced by our previous invocation.
            w.goals.clear();w.goals.putAll(committed.goals());w.stairs.clear();w.stairs.putAll(committed.stairs());
            apply(level,s,changes,committed);
            // Hazard changes may add/remove rails without choosing another ground or
            // road endpoint. Existing owned rails stay in place during the repair.
            for(var e:w.goals.entrySet()){
                var p=BlockPos.of(e.getKey()).atY(e.getValue());if(reserved(s,p))continue;
                var rail=p.above();
                if(PublicEdgeSafety.needed(level,s,p))put(level,changes,rail,Blocks.COBBLESTONE_WALL.defaultBlockState());
                else if(committed.rails().containsKey(rail) && level.getBlockState(rail).is(Blocks.COBBLESTONE_WALL))
                    put(level,changes,rail,Blocks.AIR.defaultBlockState());
            }
            PublicGroundService.acknowledgeInstantRepair(level,s);
            return complete(level,s,changes,new LinkedHashSet<>(committed.unresolved()),0,start,false);
        }finally{if(previous==null)ACTIVE.remove();else ACTIVE.set(previous);}
    }
    private static Result complete(ServerLevel level,SettlementRecord s,Map<BlockPos,TerrainProject.Step> changes,
                                   Set<UUID> failed,long planning,long start,boolean recordEmpty){
            var w=s.terrain().publicGround;
            for(var p:changes.keySet())BlueprintBlockStateResolver.refreshAround(level,p);
            var steps=new ArrayList<TerrainProject.Step>();
            int changedBlocks=0;
            for(var e:changes.entrySet()){
                var actual=level.getBlockState(e.getKey());if(!actual.equals(e.getValue().original()))changedBlocks++;
                steps.add(new TerrainProject.Step(e.getKey(),actual,e.getValue().original()));
            }
            var project=new TerrainProject(UUID.randomUUID(),"测试：直接完成地形与道路",s.corePosition(),steps);
            project.publicGround=true;project.layoutVersion=TerrainService.LAYOUT_VERSION;project.completed=true;
            project.finished.set(0,steps.size());project.cursor=steps.size();
            for(var e:w.goals.entrySet()){
                var p=BlockPos.of(e.getKey()).atY(e.getValue());if(!reserved(s,p))project.groundSurfaces.add(p);
            }
            int roadCells=0;var roads=RoadSpaceData.get(level);
            for(var r:s.autoRoads().routes.values())if(!r.suppressed && !r.p0Invalidated && !r.manualBridge){
                r.completed.clear();r.repairs.clear();
                for(var p:r.cells)if((!reserved(s,p) || com.hkin.exiledsettlement.fortification.FortificationService.roadReady(level,s,p)) && RoadSurfaceProfile.usable(level,p)){
                    r.mark(p);roads.addAll(List.of(p));if(!reserved(s,p))project.accessSurfaces.add(p);roadCells++;
                }
                r.advance();r.admitted.or(r.completed);r.earthworkCursor=r.progress;
                String blocker=RoadEarthworkService.accessBlocker(level,s,r);
                r.accessConnected=r.progress==r.cells.size() && blocker.isEmpty();
                if(!r.accessConnected)failed.add(r.building);
                r.status=r.accessConnected?"测试直接完成":"通路未完成："+blocker;
                if(!r.accessConnected)com.hkin.exiledsettlement.ExiledSettlementMod.LOGGER.info("Instant route incomplete: end={}, progress={}/{}, blocker={}",r.entrance,r.progress,r.cells.size(),blocker);
            }
            if(recordEmpty){var owner=mode(level,s);if(owner!=null){
                var unresolved=new LinkedHashSet<UUID>();
                for(var id:failed)if(s.autoRoads().routes.values().stream().noneMatch(r->r.building.equals(id) && !r.suppressed && !r.p0Invalidated))unresolved.add(id);
                owner.unresolved=Set.copyOf(unresolved);
            }}
            // A full replacement still carries every paid surface. An unchanged repair
            // keeps that carrier rather than appending another empty history record.
            if(recordEmpty || changedBlocks>0)s.terrain().index(project);
            w.planned.clear();w.planned.addAll(w.goals.keySet());w.phase=0;w.planCursor=w.goals.size();
            w.capacityPaused=false;w.nextReview=level.getGameTime()+1200;
            w.status="测试直接完成："+project.groundSurfaces.size()+"列，"+changedBlocks+"处方块变化";
            s.terrain().status=w.status;SettlementSavedData.get(level).touch();
            return new Result(project.groundSurfaces.size(),changedBlocks,roadCells,failed.size(),planning/1_000_000,(System.nanoTime()-start)/1_000_000);
    }
    private static long column(BlockPos p){return BlockPos.asLong(p.getX(),0,p.getZ());}
    private static void apply(ServerLevel level,SettlementRecord s,Map<BlockPos,TerrainProject.Step> changes){
        apply(level,s,changes,null);
    }
    private static void apply(ServerLevel level,SettlementRecord s,Map<BlockPos,TerrainProject.Step> changes,Committed committed){
        var w=s.terrain().publicGround;var targets=new LinkedHashMap<Long,BlockPos>();
        var surfaces=new HashMap<Long,BlockState>();var roads=RoadSpaceData.get(level);
        if(committed!=null){targets.putAll(committed.targets());surfaces.putAll(committed.surfaces());}
        else {
        for(var e:w.goals.entrySet()){
            var p=BlockPos.of(e.getKey()).atY(e.getValue());if(reserved(s,p))continue;
            targets.put(e.getKey(),p);var facing=w.stairs.get(e.getKey());
            surfaces.put(e.getKey(),facing!=null && !w.anchors.containsKey(e.getKey())
                    ?Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING,facing):Blocks.GRASS_BLOCK.defaultBlockState());
        }
        for(var r:s.autoRoads().routes.values())if(!r.suppressed && !r.p0Invalidated && !r.manualBridge){
            for(var p:r.cells){if(reserved(s,p))continue;level.getChunkAt(p);
                targets.put(column(p),p);var target=RoadEarthworkService.surfaceTarget(level,s,r,p);
                surfaces.put(column(p),target==null?level.getBlockState(p):target.is(Blocks.DIRT)?Blocks.DIRT_PATH.defaultBlockState():target);
            }
        }
        }
        // Reclaim against the complete new network, never against a partially collected route list.
        for(var r:s.autoRoads().routes.values())if(!r.manualBridge){
            for(var p:List.copyOf(r.retired))if(!targets.containsKey(column(p)) && !reserved(s,p)){
                put(level,changes,p,Blocks.AIR.defaultBlockState());
                var below=p.below();
                while(below.getY()>level.getMinBuildHeight() && (level.getBlockState(below).is(Blocks.COBBLESTONE)
                        || level.getBlockState(below).getBlock() instanceof StairBlock)){
                    put(level,changes,below,Blocks.AIR.defaultBlockState());below=below.below();
                }
                if(TerrainSurface.ground(level,below))put(level,changes,below,Blocks.GRASS_BLOCK.defaultBlockState());
                roads.remove(p);
            }
            r.retired.clear();
        }
        for(var old:List.copyOf(roads.decorationPositions())){
            var p=targets.get(column(old));if(p!=null && !old.equals(p))roads.remove(old);
        }
        for(var e:targets.entrySet()){
            var p=e.getValue();int top=level.getHeight(Heightmap.Types.WORLD_SURFACE,p.getX(),p.getZ())-1;
            for(int y=top;y>p.getY();y--){var at=p.atY(y);
                if(committed==null || !committed.rails().containsKey(at))put(level,changes,at,Blocks.AIR.defaultBlockState());}
            int face=p.getY();
            for(var d:Direction.Plane.HORIZONTAL){var n=p.relative(d);var goal=targets.get(column(n));int y=goal==null?PublicGroundService.currentGround(level,n):goal.getY();face=Math.min(face,y+1);}
            int bottom=Math.min(p.getY()-1,face-1);
            while(bottom>level.getMinBuildHeight() && !TerrainSurface.ground(level,p.atY(bottom)))bottom--;
            for(int y=bottom+1;y<p.getY();y++)put(level,changes,p.atY(y),y>=face?Blocks.COBBLESTONE.defaultBlockState():Blocks.DIRT.defaultBlockState());
            put(level,changes,p,surfaces.get(e.getKey()));
        }
    }
    private static void put(ServerLevel level,Map<BlockPos,TerrainProject.Step> changes,BlockPos p,BlockState target){
        var actual=level.getBlockState(p);if(actual.equals(target))return;
        changes.putIfAbsent(p,new TerrainProject.Step(p,target,actual));level.setBlock(p,target,2);
    }
    private InstantTerrainService(){}
}
