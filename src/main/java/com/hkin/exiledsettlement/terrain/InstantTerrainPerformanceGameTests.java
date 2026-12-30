package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.road.AutoRoadPlanner;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.lang.reflect.InvocationTargetException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Fresh detached scenes; the legacy oracle and existing nextScan field also run against 0.18.1. */
@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_performance")
@PrefixGameTestTemplate(false)
public final class InstantTerrainPerformanceGameTests {
    private static int serial;
    private record Scene(ServerLevel level,SettlementRecord settlement,BlockPos origin,Set<Long> forcedChunks) {}

    @net.neoforged.bus.api.SubscribeEvent
    public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent event){
        if("performance0181".equals(System.getProperty("exiledsettlement.testSuite")))
            event.register(InstantTerrainPerformanceGameTests.class);
    }

    private static Scene scene(GameTestHelper helper){
        var level=helper.getLevel();var at=new BlockPos(4100000+serial++*128,80,4100000);
        var forcedChunks=new LinkedHashSet<Long>();
        for(int x=-12;x<=12;x++)for(int z=-12;z<=12;z++){
            var p=at.offset(x,0,z);level.getChunkAt(p);
            var chunk=new net.minecraft.world.level.ChunkPos(p);
            if(!level.getForcedChunks().contains(chunk.toLong())){
                level.setChunkForced(chunk.x,chunk.z,true);forcedChunks.add(chunk.toLong());
            }
            for(int y=-3;y<=5;y++)level.setBlock(p.above(y),
                    (y==-3?Blocks.STONE:y<0?Blocks.DIRT:Blocks.AIR).defaultBlockState(),2);
        }
        var settlement=new SettlementRecord(UUID.randomUUID(),"Detached instant probe performance",at,UUID.randomUUID());
        settlement.terrain().enabled=true;settlement.autoRoads().enabled=false;
        settlement.decorations().enabled=false;settlement.community().stewardEnabled=false;
        return new Scene(level,settlement,at,forcedChunks);
    }

    private static void clean(Scene scene){
        InstantTerrainService.disable(scene.level,scene.settlement);
        AutoRoadPlanner.invalidate(scene.settlement);scene.settlement.deactivate();
        for(long key:scene.forcedChunks){var chunk=new net.minecraft.world.level.ChunkPos(key);scene.level.setChunkForced(chunk.x,chunk.z,false);}
    }

    private static void check(Scene scene,Runnable body){
        try{body.run();}catch(RuntimeException|AssertionError e){clean(scene);throw e;}
    }

    private static void passed(GameTestHelper helper,Scene scene,String name){
        clean(scene);System.out.println("PERF0181_PASS "+name);helper.succeed();
    }

    private static Object invoke(Class<?> owner,String name,Class<?>[] types,Object... arguments){
        try{var method=owner.getDeclaredMethod(name,types);method.setAccessible(true);return method.invoke(null,arguments);}
        catch(InvocationTargetException e){throw new RuntimeException(e.getCause());}
        catch(ReflectiveOperationException e){throw new RuntimeException(e);}
    }

    private static Object mode(Scene scene){
        return invoke(InstantTerrainService.class,"mode",new Class<?>[]{ServerLevel.class,SettlementRecord.class},scene.level,scene.settlement);
    }

    private static Object modeValue(Scene scene,String name){
        try{var mode=mode(scene);var field=mode.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(mode);}
        catch(ReflectiveOperationException e){throw new RuntimeException(e);}
    }

    private static long nextScan(Scene scene){return (long)modeValue(scene,"nextScan");}

    private static BlockPos enable(GameTestHelper helper,Scene scene){
        var result=InstantTerrainService.enable(scene.level,scene.settlement);
        helper.assertTrue(result!=null && result.columns()>0,"Initial detached solve failed: "+result);
        var w=scene.settlement.terrain().publicGround;
        return w.goals.entrySet().stream().map(e->BlockPos.of(e.getKey()).atY(e.getValue()))
                .filter(p->!InstantTerrainService.reserved(scene.settlement,p) && scene.level.getBlockState(p).is(Blocks.GRASS_BLOCK))
                .findFirst().orElseThrow();
    }

    private static void equivalentEdit(Scene scene,BlockPos at){
        scene.level.setBlock(at,scene.level.getBlockState(at).is(Blocks.GRASS_BLOCK)
                ?Blocks.DIRT.defaultBlockState():Blocks.GRASS_BLOCK.defaultBlockState(),2);
        PublicGroundService.queueSurfaceReview(scene.settlement,at,false);
    }

    @GameTest(templateNamespace="exiledsettlement_performance",template="empty",timeoutTicks=120)
    public static void unchangedDirtyRequestDoesNotScanEveryTick(GameTestHelper helper){
        var f=scene(helper);check(f,()->{
            var at=enable(helper,f);long rounds=InstantTerrainService.rounds(f.level,f.settlement);
            equivalentEdit(f,at);InstantTerrainService.tick(f.level,f.settlement);
            long acknowledged=nextScan(f);
            helper.runAfterDelay(1,()->check(f,()->{
                InstantTerrainService.tick(f.level,f.settlement);
                helper.assertTrue(nextScan(f)==acknowledged,"Unchanged dirty request triggered a full probe on the next tick");
                helper.assertTrue(PublicGroundService.reviewQueued(f.settlement),"Probe consumed ordinary-mode maintenance");
                equivalentEdit(f,at);InstantTerrainService.tick(f.level,f.settlement);
                long fresh=nextScan(f);
                helper.assertTrue(fresh>acknowledged && fresh==f.level.getGameTime()+20,
                        "Fresh notification in the same dirty column did not trigger a probe");
                helper.assertTrue(InstantTerrainService.rounds(f.level,f.settlement)==rounds,"Equivalent edits rebuilt unchanged terrain");
                helper.runAfterDelay(1,()->check(f,()->{
                    InstantTerrainService.tick(f.level,f.settlement);
                    helper.assertTrue(nextScan(f)==fresh,"Repeated dirty request bypassed the idle interval");
                    f.level.setBlock(at,Blocks.AIR.defaultBlockState(),2);
                    PublicGroundService.queueSurfaceReview(f.settlement,at,false);
                    InstantTerrainService.tick(f.level,f.settlement);
                    helper.assertTrue(f.level.getBlockState(at).is(Blocks.GRASS_BLOCK)
                            && InstantTerrainService.rounds(f.level,f.settlement)==rounds+1,
                            "New damage in the same dirty column did not trigger immediate real repair");
                    passed(helper,f,"instant_noop_dirty_request");
                }));
            }));
        });
    }

    @GameTest(templateNamespace="exiledsettlement_performance",template="empty",timeoutTicks=120)
    public static void pendingDirtyRequestRetainsTwentyTickIdleCadence(GameTestHelper helper){
        var f=scene(helper);check(f,()->{
            var at=enable(helper,f);equivalentEdit(f,at);InstantTerrainService.tick(f.level,f.settlement);
            long start=f.level.getGameTime(),rounds=InstantTerrainService.rounds(f.level,f.settlement);
            long[] last={nextScan(f)},probes={0},intervalViolations={0},sampledTicks={0},lastTick={start};
            System.out.println("PERF0181_IDLE_INITIAL "+idleDiagnostic(f,at));
            helper.onEachTick(()->check(f,()->{
                long tick=f.level.getGameTime();if(tick<=lastTick[0])return;
                helper.assertTrue(tick==lastTick[0]+1,"Idle probe sample skipped a server tick");
                lastTick[0]=tick;sampledTicks[0]++;
                long beforeRounds=InstantTerrainService.rounds(f.level,f.settlement);
                int beforeDirty=f.settlement.terrain().publicGround.dirtyColumns.size();
                InstantTerrainService.tick(f.level,f.settlement);long next=nextScan(f);
                if(next!=last[0]){
                    probes[0]++;if(next-last[0]!=20)intervalViolations[0]++;last[0]=next;
                    System.out.println("PERF0181_IDLE_PROBE elapsed="+(tick-start)+" beforeRounds="+beforeRounds
                            +" beforeDirty="+beforeDirty+" after={"+idleDiagnostic(f,at)+"}");
                }
                if(tick-start>=64){
                    long finalRounds=InstantTerrainService.rounds(f.level,f.settlement);
                    System.out.println("PERF0181_IDLE sampledTicks="+sampledTicks[0]+" probeCount="+probes[0]
                            +" intervalViolations="+intervalViolations[0]+" initialRounds="+rounds+" finalRounds="+finalRounds);
                    helper.assertTrue(sampledTicks[0]==64,"Expected 64 consecutive sample ticks");
                    helper.assertTrue(probes[0]==3,"Expected three idle probes in 64 ticks, got "+probes[0]);
                    helper.assertTrue(intervalViolations[0]==0,"Idle probe cadence is not twenty ticks");
                    helper.assertTrue(finalRounds==rounds,"Unchanged terrain was rebuilt during the idle sample");
                    helper.assertTrue(PublicGroundService.reviewQueued(f.settlement),"Pending ordinary review disappeared");
                    passed(helper,f,"instant_idle_cadence");
                }
            }));
        });
    }

    @GameTest(templateNamespace="exiledsettlement_performance",template="empty",timeoutTicks=120)
    public static void offRetainsOrdinaryReviewAndReenableStartsFresh(GameTestHelper helper){
        var f=scene(helper);check(f,()->{
            var at=enable(helper,f);equivalentEdit(f,at);InstantTerrainService.tick(f.level,f.settlement);
            var w=f.settlement.terrain().publicGround;var pending=new LinkedHashSet<>(w.dirtyColumns);
            InstantTerrainService.disable(f.level,f.settlement);
            helper.assertTrue(w.dirtyColumns.equals(pending) && !pending.isEmpty(),"OFF discarded ordinary dirty columns");
            PublicGroundService.requestReview(f.settlement);
            invoke(PublicGroundService.class,"advancePlanning",new Class<?>[]{ServerLevel.class,SettlementRecord.class,long.class},
                    f.level,f.settlement,Long.MAX_VALUE);
            helper.assertTrue(w.signature!=Long.MIN_VALUE && w.phase!=0,"Ordinary planner did not take over pending review");
            var result=InstantTerrainService.enable(f.level,f.settlement);
            helper.assertTrue(result!=null && InstantTerrainService.rounds(f.level,f.settlement)==1,"Reenabled switch retained stale mode state");
            long next=nextScan(f);
            helper.runAfterDelay(1,()->check(f,()->{
                InstantTerrainService.tick(f.level,f.settlement);
                helper.assertTrue(nextScan(f)==next,"Fresh mode unexpectedly rescanned unchanged terrain");
                passed(helper,f,"instant_off_ordinary_handoff_reenable");
            }));
        });
    }

    @GameTest(templateNamespace="exiledsettlement_performance",template="empty",timeoutTicks=120)
    public static void releasedAndFullReviewKeepTheirExistingSemantics(GameTestHelper helper){
        var f=scene(helper);check(f,()->{
            enable(helper,f);var w=f.settlement.terrain().publicGround;long next=nextScan(f);
            PublicGroundService.queueReleasedConstraintReview(f.settlement);
            helper.assertTrue(w.phase==0 && w.signature==Long.MIN_VALUE && !PublicGroundService.reviewQueued(f.settlement),
                    "Phase-zero release changed its ordinary review semantics");
            PublicGroundService.requestReview(f.settlement);
            helper.runAfterDelay(1,()->check(f,()->{
                InstantTerrainService.tick(f.level,f.settlement);
                helper.assertTrue(nextScan(f)==next,"Full/phase-zero review changed the preexisting twenty-tick polling behavior");
                w.phase=5;PublicGroundService.queueReleasedConstraintReview(f.settlement);
                helper.assertTrue(w.releasedConstraintReview,"Active publication release was not retained");
                InstantTerrainService.tick(f.level,f.settlement);long observed=nextScan(f);
                helper.assertTrue(observed>next,"Fresh released constraint was not probed");
                helper.runAfterDelay(1,()->check(f,()->{
                    InstantTerrainService.tick(f.level,f.settlement);
                    helper.assertTrue(nextScan(f)==observed && w.releasedConstraintReview,
                            "Observed release repeatedly bypasses cadence or loses ordinary review");
                    passed(helper,f,"instant_release_full_review");
                }));
            }));
        });
    }

    @GameTest(templateNamespace="exiledsettlement_performance",template="empty",timeoutTicks=120)
    public static void failedSolveWaitsAndExplicitRetryRecovers(GameTestHelper helper){
        var f=scene(helper);check(f,()->{
            var at=enable(helper,f);long rounds=InstantTerrainService.rounds(f.level,f.settlement);
            // A surface edit now repairs the committed plane. Add a real layout
            // change so this exception fixture still exercises the full-solve branch.
            var marker=f.origin.offset(4,0,4);
            f.settlement.addBlueprint(BuildingType.HOUSE,marker,marker.north(2),net.minecraft.core.Direction.NORTH,f.settlement.ownerId(),false)
                    .withCustomTemplate(com.hkin.exiledsettlement.blueprint.CustomTemplateSnapshot.create("Exception layout trigger",BuildingType.HOUSE,marker,net.minecraft.core.Direction.NORTH,
                            List.of(new com.hkin.exiledsettlement.blueprint.BlueprintPlacement(marker,Blocks.OAK_PLANKS.defaultBlockState(),net.minecraft.world.item.Items.OAK_PLANKS)),
                            List.of(new com.hkin.exiledsettlement.blueprint.BlueprintEntrance(marker.north(),net.minecraft.core.Direction.NORTH))));
            var malformed=UUID.randomUUID();f.settlement.terrain().projects.put(malformed,null);
            f.level.setBlock(at,Blocks.STONE.defaultBlockState(),2);PublicGroundService.queueSurfaceReview(f.settlement,at,false);
            InstantTerrainService.tick(f.level,f.settlement);
            helper.assertTrue(!((String)modeValue(f,"error")).isEmpty(),"Malformed test project did not exercise the actual exception handler");
            helper.assertTrue(InstantTerrainService.rounds(f.level,f.settlement)==rounds,"Failed solve counted as complete");
            f.settlement.terrain().projects.remove(malformed);long next=nextScan(f);
            helper.runAfterDelay(1,()->check(f,()->{
                InstantTerrainService.tick(f.level,f.settlement);
                helper.assertTrue(nextScan(f)==next,"Unchanged failed input was reprobed on every tick");
                var result=InstantTerrainService.enable(f.level,f.settlement);
                helper.assertTrue(result!=null && ((String)modeValue(f,"error")).isEmpty()
                        && InstantTerrainService.rounds(f.level,f.settlement)==rounds+1,"Explicit retry failed to recover");
                helper.assertTrue(f.level.getBlockState(at).is(Blocks.GRASS_BLOCK),"Successful retry did not complete the real surface");
                passed(helper,f,"instant_exception_retry");
            }));
        });
    }

    private static long oldSurfaceStamp(ServerLevel level,SettlementRecord settlement){
        long hash=1;var w=settlement.terrain().publicGround;var columns=new LinkedHashSet<>(w.mask);columns.addAll(w.goals.keySet());
        for(long key:columns){
            var p=BlockPos.of(key);if(InstantTerrainService.reserved(settlement,p))continue;
            if(!level.hasChunkAt(p)){hash=31*hash+key;continue;}
            p=p.atY(w.goals.getOrDefault(key,level.getHeight(Heightmap.Types.WORLD_SURFACE,p.getX(),p.getZ())-1));
            hash=31*hash+level.getHeight(Heightmap.Types.WORLD_SURFACE,p.getX(),p.getZ());
            for(int y=-1;y<=4;y++){
                var state=level.getBlockState(p.above(y));if(state.is(Blocks.GRASS_BLOCK))state=Blocks.DIRT.defaultBlockState();
                hash=31*hash+Block.getId(state);
            }
        }
        return hash;
    }

    private static long currentSurfaceStamp(Scene f){
        return (long)invoke(InstantTerrainService.class,"surfaceStamp",new Class<?>[]{ServerLevel.class,SettlementRecord.class},f.level,f.settlement);
    }

    private static String idleDiagnostic(Scene f,BlockPos at){
        var w=f.settlement.terrain().publicGround;var columns=new LinkedHashSet<>(w.mask);columns.addAll(w.goals.keySet());
        long loaded=columns.stream().filter(k->f.level.hasChunkAt(BlockPos.of(k))).count();
        return "tick="+f.level.getGameTime()+" rounds="+InstantTerrainService.rounds(f.level,f.settlement)
                +" dirty="+w.dirtyColumns.size()+" released="+w.releasedConstraintReview
                +" columns="+columns.size()+" loaded="+loaded+" heldChunks="+f.forcedChunks.size()
                +" sample="+at.toShortString()+" sampleLoaded="+f.level.hasChunkAt(at);
    }

    @GameTest(templateNamespace="exiledsettlement_performance",template="empty",timeoutTicks=120)
    public static void surfaceStampMatchesLegacyOrderBlocksAndUnloadedColumns(GameTestHelper helper){
        var f=scene(helper);check(f,()->{
            var w=f.settlement.terrain().publicGround;
            for(int x=-10;x<=10;x++)for(int z=-10;z<=10;z++){
                var p=f.origin.offset(x,-1,z);long key=p.atY(0).asLong();
                if(Math.floorMod(x+z,3)!=0)w.mask.add(key);
                if(Math.floorMod(x-z,4)!=0)w.goals.put(key,p.getY()+Math.floorMod(x,2));
                if(Math.floorMod(x*7+z,9)==0)f.level.setBlock(p.above(),Blocks.COBBLESTONE_STAIRS.defaultBlockState(),2);
                if(Math.floorMod(x*3+z,7)==0)f.level.setBlock(p,Blocks.GRASS_BLOCK.defaultBlockState(),2);
            }
            var unknown=f.origin.offset(64000,0,64000);
            helper.assertTrue(!f.level.hasChunkAt(unknown),"Unknown-column fixture was already loaded");
            w.mask.add(unknown.asLong());w.goals.put(unknown.east().asLong(),80);
            f.settlement.addBuilding(BuildingType.WAGON,f.origin.offset(5,0,5));
            helper.assertTrue(currentSurfaceStamp(f)==oldSurfaceStamp(f.level,f.settlement),"Surface hash changed for mask/goal union order or vertical cells");
            for(int x=-4;x<=4;x++)f.level.setBlock(f.origin.offset(x,-1,-4),Blocks.DIRT.defaultBlockState(),2);
            helper.assertTrue(currentSurfaceStamp(f)==oldSurfaceStamp(f.level,f.settlement),"Surface hash changed after block edits");
            helper.assertTrue(!f.level.hasChunkAt(unknown) && !f.level.hasChunkAt(unknown.east()),"Probe loaded an unknown column");
            passed(helper,f,"instant_surface_stamp_equivalence");
        });
    }
    private InstantTerrainPerformanceGameTests(){}
}
