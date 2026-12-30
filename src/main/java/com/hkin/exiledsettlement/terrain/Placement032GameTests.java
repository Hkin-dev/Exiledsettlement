package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.*;
import net.minecraft.gametest.framework.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.neoforged.neoforge.gametest.*;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.lang.reflect.*;
import java.util.*;

@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_placement032") @PrefixGameTestTemplate(false)
public final class Placement032GameTests {
 @net.neoforged.bus.api.SubscribeEvent public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent e){if("placement032".equals(System.getProperty("exiledsettlement.testSuite")))e.register(Placement032GameTests.class);}
 private static final Method PLANNED;
 private static final Field POSITION_INDEX;
 static {try{
  PLANNED=BuriedFillMaterials.class.getDeclaredMethod("plannedSolid",ServerLevel.class,SettlementRecord.class,TerrainProject.class,BlockPos.class);PLANNED.setAccessible(true);
  POSITION_INDEX=TerrainProject.class.getDeclaredField("positionIndices");POSITION_INDEX.setAccessible(true);
 }catch(ReflectiveOperationException failure){throw new ExceptionInInitializerError(failure);}}
 private static SettlementRecord fixture(BlockPos at){return new SettlementRecord(UUID.randomUUID(),"Placement differential",at,UUID.randomUUID());}
 private static TerrainProject.Step step(BlockPos at,Block block){return new TerrainProject.Step(at,block.defaultBlockState(),Blocks.AIR.defaultBlockState());}
 private static TerrainProject project(BlockPos at,Block... blocks){var steps=new ArrayList<TerrainProject.Step>();for(var block:blocks)steps.add(step(at,block));return new TerrainProject(UUID.randomUUID(),"Placement",at,steps);}
 private static void pass(GameTestHelper h){System.out.println("PLACEMENT032_PASS");h.succeed();}
 private static boolean query(ServerLevel level,SettlementRecord s,TerrainProject own,BlockPos at){try{return (boolean)PLANNED.invoke(null,level,s,own,at);}catch(ReflectiveOperationException failure){throw new RuntimeException(failure);}}
 /** Frozen pre-change complete query, including own-first and authoritative air goals. */
 private static boolean oldQuery(ServerLevel l,SettlementRecord s,TerrainProject own,BlockPos p){
  var local=own.placementAt(p);if(local!=null)return !local.state().isAir() && Block.isShapeFullBlock(local.state().getCollisionShape(l,p));
  var candidates=s.terrain().projectsAtStream(p).iterator();
  while(candidates.hasNext()){var project=candidates.next();if(!project.cancelled){var goal=project.placementAt(p);if(goal!=null)return !goal.state().isAir() && Block.isShapeFullBlock(goal.state().getCollisionShape(l,p));}}
  var plane=PublicGroundService.targetAt(s,p);if(plane!=null && p.getY()<plane)return true;
  for(var b:s.formalBlueprints())if(!b.cancellationQueued()){var goal=BlueprintTemplates.create(b).placementAt(p);if(goal!=null && !goal.state().isAir())return Block.isShapeFullBlock(goal.state().getCollisionShape(l,p));}
  for(var b:s.buildings())if(b.active() && b.type()!=BuildingType.WAGON && b.contains(p)){var goal=BlueprintTemplates.createForBuilding(b).placementAt(p);if(goal!=null && !goal.state().isAir())return Block.isShapeFullBlock(goal.state().getCollisionShape(l,p));}
  return l.hasChunkAt(p) && Block.isShapeFullBlock(l.getBlockState(p).getCollisionShape(l,p));
 }
 private static boolean compare(GameTestHelper h,SettlementRecord s,TerrainProject own,BlockPos at){boolean before=oldQuery(h.getLevel(),s,own,at),after=query(h.getLevel(),s,own,at);h.assertTrue(before==after,"Indexed placement differs from old ordered query at "+at);return after;}
 @GameTest(template="empty",timeoutTicks=100) public static void ownRemainsFirstEvenUnregisteredCancelledOrCompleted(GameTestHelper h){
  var at=h.absolutePos(new BlockPos(1,2,1));var s=fixture(at);var other=project(at,Blocks.STONE);s.terrain().index(other);
  var own=project(at,Blocks.AIR);h.assertTrue(!compare(h,s,own,at),"Unregistered own air did not override registered stone");
  own.cancelled=true;own.completed=true;h.assertTrue(!compare(h,s,own,at),"Own cancellation/completion changed original precedence");
  s.terrain().index(own);h.assertTrue(!compare(h,s,own,at),"Registered own lost first priority");own.abandoned.set(0);
  h.assertTrue(compare(h,s,own,at),"Abandoned own target hid the next live project");
  own.abandoned.clear();own.recordFill(0,Blocks.OAK_SLAB.defaultBlockState());h.assertTrue(!compare(h,s,own,at),"Non-full own shape incorrectly fell through to solid history");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void overlappingHistoryKeepsOrderAirAndLastUnabandonedAction(GameTestHelper h){
  var at=h.absolutePos(new BlockPos(1,2,1));var s=fixture(at);var own=project(at);var first=project(at,Blocks.STONE,Blocks.AIR);var second=project(at,Blocks.OAK_SLAB);var third=project(at,Blocks.STONE);
  for(var p:List.of(first,second,third))s.terrain().index(p);
  h.assertTrue(!compare(h,s,own,at),"First project's final air was skipped");first.abandoned.set(1);h.assertTrue(compare(h,s,own,at),"Last un-abandoned action was ignored");
  first.finished.set(0);first.retiredPaid.set(0);first.cursor=2;first.completed=true;h.assertTrue(compare(h,s,own,at),"Completed/paid history was incorrectly excluded");
  first.abandoned.set(0);h.assertTrue(!compare(h,s,own,at),"Non-full earlier target lost precedence");second.cancelled=true;h.assertTrue(compare(h,s,own,at),"Cancelled target masked live later target");
  second.cancelled=false;h.assertTrue(!compare(h,s,own,at),"Cancellation change was not immediately observed");
  h.assertTrue(s.terrain().projectsAt(at).equals(List.of(first,second,third)),"Public positional API stopped retaining abandoned/completed history");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void staleMembershipRemovalAndSameIdReplacementRemainLive(GameTestHelper h){
  var at=h.absolutePos(new BlockPos(1,2,1));var s=fixture(at);var own=project(at);var first=project(at,Blocks.AIR);var second=project(at,Blocks.STONE);s.terrain().index(first);s.terrain().index(second);
  s.terrain().projects.remove(first.id);h.assertTrue(compare(h,s,own,at),"Removed project survived stale membership");
  var elsewhere=new TerrainProject(first.id,"Replacement elsewhere",at,List.of(step(at.east(),Blocks.AIR)));s.terrain().projects.put(first.id,elsewhere);
  h.assertTrue(compare(h,s,own,at)&&s.terrain().projectsAt(at).equals(List.of(second)),"Same-ID replacement without this cell survived exact membership check");
  var replacement=new TerrainProject(first.id,"Replacement at cell",at,List.of(step(at,Blocks.AIR)));s.terrain().projects.put(first.id,replacement);
  h.assertTrue(!compare(h,s,own,at)&&s.terrain().projectsAt(at).equals(List.of(replacement,second)),"Same-ID object replacement lost index order");
  var detachedOwn=new TerrainProject(first.id,"Detached own",at,List.of(step(at.east(),Blocks.STONE)));h.assertTrue(!compare(h,s,detachedOwn,at),"Same UUID incorrectly excluded a different own object");
  replacement.cancelled=true;h.assertTrue(compare(h,s,detachedOwn,at)&&s.terrain().projectsAt(at).getFirst()==replacement,"Public API cancellation semantics changed");
  h.assertTrue(s.terrain().projectsAt(null).isEmpty()&&s.terrain().projectsAtStream(null).findAny().isEmpty()&&s.terrain().firstPlannedPlacementAt(null,own)==null,"Null positional query changed");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void fillAppendAndReloadDoNotRetainQueryResults(GameTestHelper h){
  var at=h.absolutePos(new BlockPos(1,2,1));var s=fixture(at);var own=project(at);var p=project(at,Blocks.AIR);s.terrain().index(p);
  h.assertTrue(!compare(h,s,own,at),"Initial air fixture failed");p.recordFill(0,Blocks.STONE.defaultBlockState());h.assertTrue(compare(h,s,own,at),"Fill replacement was cached");
  p.appendFoundationSupport(List.of(step(at,Blocks.AIR)));h.assertTrue(!compare(h,s,own,at),"New final action was ignored");p.abandoned.set(1);h.assertTrue(compare(h,s,own,at),"Abandoned action was cached");
  p.bridge=true;p.appendBridgeRepair(List.of(step(at,Blocks.OAK_SLAB)));h.assertTrue(!compare(h,s,own,at),"Bridge repair did not change the final target");
  p.mark(0);p.retiredPaid.set(0);p.dependencies.add(UUID.randomUUID());var before=p.save();for(int i=0;i<20;i++)compare(h,s,own,at);h.assertTrue(before.equals(p.save()),"Read query changed payment/history");
  var saved=s.terrain().save();var restored=fixture(at);restored.terrain().load(saved);var loaded=restored.terrain().projects.get(p.id);
  h.assertTrue(before.equals(loaded.save())&&!compare(h,restored,own,at),"Reload lost ordered actions or payment evidence");loaded.abandoned.set(2);h.assertTrue(compare(h,restored,own,at),"Reloaded abandoned state was not live");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void publicPlaneBlueprintBuildingAndWorldFallbacksKeepPrecedence(GameTestHelper h){
  var at=h.absolutePos(new BlockPos(1,2,1));var s=fixture(at);var own=project(at);compare(h,s,own,at);
  long column=BlockPos.asLong(at.getX(),0,at.getZ());s.terrain().publicGround.goals.put(column,at.getY()+1);h.assertTrue(compare(h,s,own,at),"Public plane fallback was lost");
  var air=project(at,Blocks.AIR);s.terrain().index(air);h.assertTrue(!compare(h,s,own,at),"Authoritative air fell through to public plane");air.cancelled=true;h.assertTrue(compare(h,s,own,at),"Cancelled air blocked plane fallback");s.terrain().publicGround.goals.clear();
  var site=s.addBlueprint(BuildingType.HOUSE,at,at,Direction.NORTH,UUID.randomUUID(),false);var template=BlueprintTemplates.create(site);
  var solid=template.placements().stream().filter(p->!p.state().isAir()&&Block.isShapeFullBlock(p.state().getCollisionShape(h.getLevel(),p.position()))).findFirst().orElseThrow();var target=solid.position();
  h.assertTrue(compare(h,s,own,target),"Formal blueprint fallback was lost");site.queueCancellation();compare(h,s,own,target);
  s.addBuilding(BuildingType.HOUSE,at,Direction.NORTH,template.minCorner(),template.maxCorner(),template.transitionMargin(),site.templateVersion());h.assertTrue(compare(h,s,own,target),"Completed building fallback was lost");
  var cut=project(target,Blocks.AIR);s.terrain().index(cut);h.assertTrue(!compare(h,s,own,target),"History air fell through to completed building");pass(h);
 }
 /** Counts actual production getOrDefault calls after the real index has been built. */
 private static final class CountingIndex extends Long2ObjectOpenHashMap<List<Integer>> {
  long reads;CountingIndex(Long2ObjectOpenHashMap<List<Integer>> source){super(source);}
  @Override public List<Integer> getOrDefault(long key,List<Integer> fallback){reads++;return super.getOrDefault(key,fallback);}
 }
 private static CountingIndex instrument(TerrainProject p,BlockPos at)throws IllegalAccessException{
  p.indices(at);@SuppressWarnings("unchecked") var original=(Long2ObjectOpenHashMap<List<Integer>>)POSITION_INDEX.get(p);var counter=new CountingIndex(original);POSITION_INDEX.set(p,counter);return counter;
 }
 private static long reads(List<CountingIndex> counters){return counters.stream().mapToLong(c->c.reads).sum();}
 private static void reset(List<CountingIndex> counters){for(var c:counters)c.reads=0;}
 private static volatile int sink;
 @GameTest(template="empty",timeoutTicks=200) public static void localHistoryUsesOneLookupPerEligibleCandidate(GameTestHelper h)throws Exception{
  var at=h.absolutePos(new BlockPos(1,2,1));var s=fixture(at);var own=project(at,Blocks.AIR);own.abandoned.set(0);s.terrain().index(own);
  for(int i=0;i<1000;i++){var p=project(at,Blocks.STONE);p.cancelled=true;s.terrain().index(p);}
  for(int i=0;i<100;i++){var p=project(at,Blocks.STONE);p.abandoned.set(0);s.terrain().index(p);}s.terrain().index(project(at,Blocks.STONE));
  var counters=new ArrayList<CountingIndex>();for(var p:s.terrain().projects.values())counters.add(instrument(p,at));
  h.assertTrue(oldQuery(h.getLevel(),s,own,at),"Legacy overlap fixture failed");long oldReads=reads(counters);reset(counters);
  h.assertTrue(query(h.getLevel(),s,own,at),"Optimized overlap fixture failed");long newReads=reads(counters);
  h.assertTrue(oldReads==1205&&newReads==102,"Unexpected actual index reads: old="+oldReads+" new="+newReads);
  int n=128;reset(counters);long start=System.nanoTime();for(int i=0;i<n;i++)if(oldQuery(h.getLevel(),s,own,at))sink++;long oldNs=System.nanoTime()-start,oldTotal=reads(counters);
  reset(counters);start=System.nanoTime();for(int i=0;i<n;i++)if(query(h.getLevel(),s,own,at))sink++;long newNs=System.nanoTime()-start,newTotal=reads(counters);
  h.assertTrue(oldTotal==n*oldReads&&newTotal==n*newReads&&s.terrain().projects.size()==1102,"Query lost exact reads/history count");
  System.out.println("PLACEMENT032_BENCH projects=1102 queries="+n+" oldReads="+oldTotal+" newReads="+newTotal+" oldNs="+oldNs+" newNs="+newNs);pass(h);
 }
}
