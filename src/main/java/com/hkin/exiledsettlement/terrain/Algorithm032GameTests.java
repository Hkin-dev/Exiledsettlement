package com.hkin.exiledsettlement.terrain;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.*;
import net.minecraft.gametest.framework.*;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.*;
import java.util.*;
import java.lang.reflect.Modifier;
import java.lang.management.ManagementFactory;

@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_algorithm032") @PrefixGameTestTemplate(false)
public final class Algorithm032GameTests {
 @net.neoforged.bus.api.SubscribeEvent public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent e){if("algorithm032".equals(System.getProperty("exiledsettlement.testSuite")))e.register(Algorithm032GameTests.class);}
 private static TerrainProject project(){return new TerrainProject(UUID.randomUUID(),"metadata",new BlockPos(-30,70,41),List.of(new TerrainProject.Step(new BlockPos(-31,69,41),Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState())));}
 private static void pass(GameTestHelper h){System.out.println("ALGORITHM032_PASS");h.succeed();}
 private static void same(GameTestHelper h,TerrainProject p){h.assertTrue(Metadata031Oracle.save(p).equals(p.saveMetadata()),"Saved metadata differs from frozen test31 encoder");}
 private static void mutation(GameTestHelper h,TerrainProject p,Runnable change,String label){
  var before=Metadata031Oracle.save(p);var snapshot=new TerrainMetadata.Snapshot(p);h.assertTrue(snapshot.matches(p),"Fresh snapshot mismatch: "+label);
  change.run();same(h,p);boolean expected=before.equals(Metadata031Oracle.save(p));h.assertTrue(snapshot.matches(p)==expected,"Cache equivalence differs from old NBT: "+label);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void allScalarAndOptionalFieldsAgainstFrozenEncoder(GameTestHelper h){
  try{var visited=new HashSet<String>();for(var field:TerrainProject.class.getFields()){
   if(Modifier.isFinal(field.getModifiers())||Modifier.isStatic(field.getModifiers()))continue;
   var type=field.getType();if(type!=int.class&&type!=boolean.class&&type!=String.class&&type!=UUID.class&&type!=BlockPos.class)continue;
   var p=project();var old=field.get(p);Object replacement=type==int.class?137:type==boolean.class?!((Boolean)old):type==String.class?"changed":type==UUID.class?UUID.randomUUID():new BlockPos(-300,-49,200);
   mutation(h,p,()->{try{field.set(p,replacement);}catch(Exception ex){throw new RuntimeException(ex);}},field.getName()+" set");
   mutation(h,p,()->{try{field.set(p,old);}catch(Exception ex){throw new RuntimeException(ex);}},field.getName()+" restore");visited.add(field.getName());
  }h.assertTrue(visited.equals(Set.of("cursor","workCursor","layoutVersion","stairLayoutVersion","connectionWarning","escapeFor","escapingCitizen","cancelled","completed","explicit","road","regionOwner","roadReclaim","publicGround","entranceAccess","bridge","areaClearance","pitFill","bridgeReviewCursor","publicGroundVersion","heightSuperseded")),"Scalar coverage changed: "+visited);}catch(Exception ex){throw new RuntimeException(ex);}pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void orderedPositionsAndMutableAliases(GameTestHelper h){
  for(String name:List.of("bridgeBeams","bridgeAnchors","bridgeDeck","bridgeRails","bridgeOpenFaces","accessSurfaces"))try{
   var p=project();@SuppressWarnings("unchecked") var set=(Set<BlockPos>)TerrainProject.class.getField(name).get(p);
   var a=new BlockPos.MutableBlockPos(-3,77,8);var b=new BlockPos(6,45,-9);
   mutation(h,p,()->{set.add(a);set.add(b);},name+" add");
   mutation(h,p,()->a.set(-3,78,8),name+" alias");
   mutation(h,p,()->{set.clear();set.add(b);set.add(a);},name+" order");
   mutation(h,p,set::clear,name+" clear");
  }catch(Exception ex){throw new RuntimeException(ex);}pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void paymentBitsAndDependencyOrder(GameTestHelper h){
  var p=project();for(var bits:List.of(p.finished,p.abandoned,p.retiredPaid)){
   mutation(h,p,()->bits.set(4097),"high bit");mutation(h,p,()->bits.set(1),"low bit");mutation(h,p,()->bits.clear(4097),"clear high");mutation(h,p,bits::clear,"clear all");
  }
  var a=UUID.randomUUID();var b=UUID.randomUUID();mutation(h,p,()->{p.dependencies.add(a);p.dependencies.add(b);},"dependencies add");
  mutation(h,p,()->{p.dependencies.remove(a);p.dependencies.add(a);},"dependencies reorder");mutation(h,p,p.dependencies::clear,"dependencies clear");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void bridgeNestedStateIsDefensivelyCaptured(GameTestHelper h){
  var p=project();mutation(h,p,()->p.playerBridge=new com.hkin.exiledsettlement.road.PlayerBridgePlan(new BlockPos(0,70,0),new BlockPos(12,70,4),true,71),"bridge add");
  mutation(h,p,()->p.playerBridge.frontier=3,"bridge frontier");mutation(h,p,()->p.playerBridge.paused=true,"bridge pause");mutation(h,p,()->p.playerBridge=null,"bridge removed");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void pageCacheMatchesFullEncodingAcrossMutations(GameTestHelper h){
  var p=project();var list=List.of(p);var cache=new TerrainProjectPages.Cache();var saved=new CompoundTag();cache.save(saved,list);
  var oldPage=saved.copy();var oldCount=cache.encodedPages;cache.save(saved,list);h.assertTrue(cache.encodedPages==oldCount&&oldPage.equals(saved),"Unchanged page re-encoded");
  for(Runnable change:List.<Runnable>of(()->p.retiredPaid.set(0),()->p.dependencies.add(UUID.randomUUID()),()->p.groundSurfaces.add(new BlockPos(-2,72,4)),()->p.steps=List.of(new TerrainProject.Step(new BlockPos(-31,69,41),Blocks.COBBLESTONE.defaultBlockState(),Blocks.DIRT.defaultBlockState())),()->p.connectionWarning="kept")){
   change.run();cache.save(saved,list);var full=new CompoundTag();TerrainProjectPages.save(full,list);SaveCache032GameTests.equivalent(h,saved,full);same(h,p);
  }pass(h);
 }
 private static volatile int sink;
 @GameTest(template="empty",timeoutTicks=100) public static void navigationBoundsAndMineExpansionRefreshPerSearch(GameTestHelper h)throws Exception{
  var actor=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(h.getLevel());var type=com.hkin.exiledsettlement.citizen.CitizenGroundNavigation.class;var nav=new com.hkin.exiledsettlement.citizen.CitizenGroundNavigation(actor,h.getLevel());
  var buildings=new ArrayList<com.hkin.exiledsettlement.building.BuildingRecord>();for(int i=0;i<20;i++){var min=new BlockPos(-60+i*7,50,-33+i%4*9);buildings.add(com.hkin.exiledsettlement.building.BuildingRecord.create(com.hkin.exiledsettlement.building.BuildingType.HOUSE,min,net.minecraft.core.Direction.NORTH,min,min.offset(19,7,18),0));}
  var f=type.getDeclaredField("excludedInteriors");f.setAccessible(true);f.set(nav,buildings);
  var prepare=type.getDeclaredMethod("snapshotSearchInteriors");prepare.setAccessible(true);prepare.invoke(nav);
  var blocked=type.getDeclaredMethod("interiorBlocked",int.class,int.class,int.class);blocked.setAccessible(true);
  for(int x=-62;x<100;x+=3)for(int z=-35;z<20;z+=3)for(int y:new int[]{49,50,54,57,58}){
   boolean expected=false;for(var b:buildings)if(x>b.minCorner().getX()&&x<b.maxCorner().getX()&&z>b.minCorner().getZ()&&z<b.maxCorner().getZ()&&y>=b.minCorner().getY()&&y<=b.maxCorner().getY())expected=true;
   h.assertTrue((boolean)blocked.invoke(nav,x,y,z)==expected,"Snapshot boundary/chunk test differs from original geometry");
  }
  var at=new BlockPos(0,70,0);var mine=com.hkin.exiledsettlement.building.BuildingRecord.create(com.hkin.exiledsettlement.building.BuildingType.MINE,at,net.minecraft.core.Direction.NORTH,at.offset(-5,-7,-5),at.offset(5,8,5),0);
  var mines=type.getDeclaredField("mineInteriors");mines.setAccessible(true);mines.set(nav,List.of(mine));var contains=type.getDeclaredMethod("mineInteriorContains",int.class,int.class,int.class);contains.setAccessible(true);
  for(int cursor:new int[]{0,400,2000}){mine.mineExpansion().cursor=cursor;prepare.invoke(nav);for(int y=-64;y<90;y++)h.assertTrue((boolean)contains.invoke(nav,0,y,0)==(y>=mine.minCorner().getY()&&y<=mine.maxCorner().getY()+1),"Mine frontier reused an older search's bounds");}
  actor.moveTo(0,70,0,0,0);nav.createPath(new BlockPos(3,70,0),0);var searching=type.getDeclaredField("searching");searching.setAccessible(true);h.assertTrue(!(boolean)searching.get(nav),"Native path left a frozen geometry snapshot active");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void roadColumnIndexPreservesNegativeCoordinatesAndRefresh(GameTestHelper h)throws Exception{
  var actor=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(h.getLevel());var type=com.hkin.exiledsettlement.citizen.CitizenGroundNavigation.class;var nav=new com.hkin.exiledsettlement.citizen.CitizenGroundNavigation(actor,h.getLevel());
  var field=type.getDeclaredField("roadTransit");field.setAccessible(true);var index=type.getDeclaredMethod("indexRoadColumns");index.setAccessible(true);var query=type.getDeclaredMethod("roadColumn",int.class,int.class);query.setAccessible(true);
  for(var positions:List.of(Set.of(new BlockPos(-16,70,-1),new BlockPos(-16,71,-1),new BlockPos(16,-50,1),new BlockPos(0,0,0)),Set.<BlockPos>of())){
   field.set(nav,positions);index.invoke(nav);for(int x=-20;x<20;x++)for(int z=-5;z<5;z++){boolean expected=false;for(var p:positions)if(p.getX()==x&&p.getZ()==z)expected=true;h.assertTrue((boolean)query.invoke(nav,x,z)==expected,"Road column membership differs from ordered corridor");}
  }pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void recoveryIndexTracksEveryTransitionAndStableOrder(GameTestHelper h){
  var state=new com.hkin.exiledsettlement.building.MobRecoveryState();
  var e=new com.hkin.exiledsettlement.building.MobRecoveryState.Incident(UUID.randomUUID(),UUID.randomUUID(),"creeper",10);state.incidents.put(e.id,e);
  for(int i=0;i<40;i++)state.add(e,new com.hkin.exiledsettlement.building.MobRecoveryState.Cell(new BlockPos(i,i%3,0),Blocks.DIRT.defaultBlockState()));
  var statuses=com.hkin.exiledsettlement.building.MobRecoveryState.Status.values();
  for(var from:statuses)for(var to:statuses)for(var c:e.cells.values()){
   c.status(from);verifyPending(h,e);c.status(to);verifyPending(h,e);
  }
  for(var c:e.cells.values())c.status(com.hkin.exiledsettlement.building.MobRecoveryState.Status.PENDING);
  var first=e.cells.values().iterator().next();first.status(com.hkin.exiledsettlement.building.MobRecoveryState.Status.CONFLICT);first.status(com.hkin.exiledsettlement.building.MobRecoveryState.Status.PENDING);verifyPending(h,e);
  var encoded=state.save();var restored=new com.hkin.exiledsettlement.building.MobRecoveryState();restored.load(encoded);
  h.assertTrue(encoded.equals(restored.save()),"Recovery evidence changed on reload");verifyPending(h,restored.incidents.get(e.id));
  var replacement=new com.hkin.exiledsettlement.building.MobRecoveryState.Cell(first.pos,Blocks.STONE.defaultBlockState());state.add(e,replacement);first.status(com.hkin.exiledsettlement.building.MobRecoveryState.Status.DONE);verifyPending(h,e);
  replacement.status(com.hkin.exiledsettlement.building.MobRecoveryState.Status.PENDING);verifyPending(h,e);state.add(e,replacement);verifyPending(h,e);
  boolean protectedMap=false;try{e.cells.clear();}catch(UnsupportedOperationException expected){protectedMap=true;}h.assertTrue(protectedMap,"Cells can bypass membership accounting");pass(h);
 }
 private static void verifyPending(GameTestHelper h,com.hkin.exiledsettlement.building.MobRecoveryState.Incident e){
  var expected=e.cells.values().stream().filter(c->c.status()==com.hkin.exiledsettlement.building.MobRecoveryState.Status.PENDING).sorted(Comparator.comparingInt(c->c.pos.getY())).toList();
  h.assertTrue(expected.equals(e.pendingCells()),"Pending membership or equal-height insertion order differs from full scan");
 }
 @GameTest(template="empty",timeoutTicks=100) public static void completedRecoveryHistoryDoesNotRebuildPendingLists(GameTestHelper h){
  var state=new com.hkin.exiledsettlement.building.MobRecoveryState();var e=new com.hkin.exiledsettlement.building.MobRecoveryState.Incident(UUID.randomUUID(),UUID.randomUUID(),"creeper",10);state.incidents.put(e.id,e);
  for(int i=0;i<10000;i++){var c=new com.hkin.exiledsettlement.building.MobRecoveryState.Cell(new BlockPos(i,70,0),Blocks.DIRT.defaultBlockState());c.status(com.hkin.exiledsettlement.building.MobRecoveryState.Status.DONE);state.add(e,c);}
  var before=state.save();long time=System.nanoTime();for(int i=0;i<256;i++)if(e.cells.values().stream().anyMatch(c->c.status()==com.hkin.exiledsettlement.building.MobRecoveryState.Status.PENDING))sink++;
  long oldNs=System.nanoTime()-time;time=System.nanoTime();for(int i=0;i<256;i++)if(!e.pendingCells().isEmpty())sink++;
  long newNs=System.nanoTime()-time;System.out.println("ALGORITHM032_RECOVERY_BENCH records=10000 queries=256 oldNs="+oldNs+" newNs="+newNs);
  h.assertTrue(e.cells.size()==10000&&e.pendingCells().isEmpty()&&before.equals(state.save()),"History changed during queries");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=200) public static void equivalentValidationAllocationBenchmark(GameTestHelper h){
  var p=project();p.finished.set(0);p.cursor=1;p.completed=true;p.retiredPaid.set(0);p.dependencies.add(UUID.randomUUID());
  var old=Metadata031Oracle.save(p);var snapshot=new TerrainMetadata.Snapshot(p);
  for(int i=0;i<10000;i++){if(old.equals(Metadata031Oracle.save(p)))sink++;if(snapshot.matches(p))sink++;}
  var bean=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();h.assertTrue(bean.isThreadAllocatedMemorySupported(),"Allocation counter unavailable");bean.setThreadAllocatedMemoryEnabled(true);long tid=Thread.currentThread().threadId();
  int n=30000;long alloc=bean.getThreadAllocatedBytes(tid),time=System.nanoTime();for(int i=0;i<n;i++)if(old.equals(Metadata031Oracle.save(p)))sink++;
  long oldNs=System.nanoTime()-time,oldBytes=bean.getThreadAllocatedBytes(tid)-alloc;
  alloc=bean.getThreadAllocatedBytes(tid);time=System.nanoTime();for(int i=0;i<n;i++)if(snapshot.matches(p))sink++;
  long newNs=System.nanoTime()-time,newBytes=bean.getThreadAllocatedBytes(tid)-alloc;
  System.out.println("ALGORITHM032_METADATA_BENCH samples="+n+" oldBytes="+oldBytes+" newBytes="+newBytes+" oldNs="+oldNs+" newNs="+newNs);
  h.assertTrue(newBytes<oldBytes/2,"Validation still allocates over half of the old NBT trees");pass(h);
 }
}
