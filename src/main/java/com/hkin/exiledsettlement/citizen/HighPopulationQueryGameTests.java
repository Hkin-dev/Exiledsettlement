package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.road.AutoRoadState;
import com.hkin.exiledsettlement.settlement.*;
import com.hkin.exiledsettlement.terrain.*;
import net.minecraft.core.*;
import net.minecraft.gametest.framework.*;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.*;
import java.util.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;

@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_highpop")
@PrefixGameTestTemplate(false)
public final class HighPopulationQueryGameTests {
 private static int serial;
 @net.neoforged.bus.api.SubscribeEvent public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent e){if("highpop024".equals(System.getProperty("exiledsettlement.testSuite")))e.register(HighPopulationQueryGameTests.class);}
 private static SettlementRecord fixture(GameTestHelper h){var p=new BlockPos(838000+serial++*256,100,838000);var s=SettlementSavedData.get(h.getLevel()).createOrRecover(p,UUID.randomUUID(),"Query equivalence").value();s.deactivate();s.terrain().enabled=false;s.autoRoads().enabled=false;return s;}
 private static void pass(GameTestHelper h){System.out.println("HIGHPOP024_PASS");h.succeed();}
 private static TerrainProject project(SettlementRecord s,String name){var at=s.corePosition().east(s.terrain().projects.size()+1);return new TerrainProject(UUID.randomUUID(),name,at,List.of(new TerrainProject.Step(at,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState())));}
 private static AutoRoadState.Route road(SettlementRecord s,int offset){var p=s.corePosition().offset(offset,0,2);return new AutoRoadState.Route(UUID.randomUUID(),p,List.of(p));}
 private static void task(CitizenRecord c,CitizenWorkState state,BlockPos at,UUID road){c.clearWork();if(!c.startTask(state,at,null,null))throw new IllegalStateException("Fixture task not started");c.setRoadTaskId(road);}
 private static UUID fallback(CitizenRecord c){return UUID.nameUUIDFromBytes((c.id()+":"+c.profession()).getBytes(StandardCharsets.UTF_8));}

 @GameTest(template="empty",timeoutTicks=100)
 public static void roadCountsObserveLiveSuppressionReplacementLegacyOrderAndDeath(GameTestHelper h){
  var s=fixture(h);var people=new ArrayList<>(s.citizens());var a=road(s,1);var b=road(s,1);s.autoRoads().routes.put("a",a);s.autoRoads().routes.put("b",b);
  task(people.get(0),CitizenWorkState.TO_ROAD,a.cells.getFirst(),a.id);
  task(people.get(1),CitizenWorkState.TO_ROAD,a.cells.getFirst(),null);
  task(people.get(2),CitizenWorkState.TO_ROAD_TOOL,b.cells.getFirst(),b.id);
  task(people.get(3),CitizenWorkState.TO_WAREHOUSE,s.corePosition(),null);
  h.assertTrue(WorkTaskService.assigned(s,a.id)==2&&WorkTaskService.assigned(s,b.id)==1,"Initial exact/legacy attribution changed");
  a.suppressed=true;
  h.assertTrue(WorkTaskService.assigned(s,a.id)==0&&WorkTaskService.assigned(s,b.id)==2,"Suppression did not affect this same-tick query");
  h.assertTrue(WorkTaskService.counts(s).getOrDefault(fallback(people.get(0)),0)==1,"Missing road fallback changed");
  a.suppressed=false;var replacement=road(s,3);s.autoRoads().routes.put("a",replacement);
  h.assertTrue(WorkTaskService.assigned(s,a.id)==0&&WorkTaskService.assigned(s,b.id)==2,"Same-size replacement reused an old road identity");
  people.get(2).markDead(s.corePosition());h.assertTrue(WorkTaskService.assigned(s,b.id)==1,"Dead resident still counted");
  task(people.get(0),CitizenWorkState.TO_ROAD,replacement.cells.getFirst(),replacement.id);
  h.assertTrue(WorkTaskService.assigned(s,replacement.id)==1,"New assignment was not visible immediately");pass(h);
 }

 @GameTest(template="empty",timeoutTicks=100)
 public static void personalIdentityMatchesOriginalAcrossProfessionChangesAndSaveLoad(GameTestHelper h){
  var s=fixture(h);var c=s.citizens().iterator().next();var original=c.save(h.getLevel().registryAccess());
  var first=c.personalWorkId();h.assertTrue(first.equals(fallback(c))&&first==c.personalWorkId(),"Cached identity changed formula");
  h.assertTrue(original.equals(c.save(h.getLevel().registryAccess())),"Pure query changed saved fields");
  c.assignProfession(CitizenProfession.MINER,null);h.assertTrue(c.personalWorkId().equals(fallback(c)),"Profession change retained old identity");
  c.assignProfession(CitizenProfession.WORKER,null);h.assertTrue(c.personalWorkId().equals(fallback(c)),"Switch back changed identity");
  var loaded=CitizenRecord.load(c.save(h.getLevel().registryAccess()),h.getLevel().registryAccess());h.assertTrue(loaded.personalWorkId().equals(c.personalWorkId()),"Identity changed across NBT load");pass(h);
 }

 @GameTest(template="empty",timeoutTicks=100)
 public static void escapeQueriesKeepFirstOrderAndReadLiveCompletionCancellationAndOwnership(GameTestHelper h){
  var s=fixture(h);var c=s.citizens().iterator().next();var other=s.addMigrant();var a=project(s,"escape A");a.escapingCitizen=c.id();s.terrain().index(a);
  s.resumeTerrain(a);
  var b=project(s,"escape B");b.escapingCitizen=c.id();s.terrain().index(b);s.resumeTerrain(b);
  h.assertTrue(ResidentEgressService.resume(s,c)&&a.id.equals(c.targetBlueprintId()),"First matching project changed");
  a.mark(0);c.clearWork();h.assertTrue(ResidentEgressService.resume(s,c)&&b.id.equals(c.targetBlueprintId()),"Finished first project masked later work");
  a.reopen(0);c.clearWork();h.assertTrue(ResidentEgressService.resume(s,c)&&a.id.equals(c.targetBlueprintId()),"Reopened project lost original order");
  a.cancelled=true;b.completed=true;c.clearWork();h.assertTrue(!ResidentEgressService.resume(s,c),"Live cancel/completion ignored");
  a.cancelled=false;a.escapingCitizen=other.id();s.terrain().indexQueryPurpose(a);
  h.assertTrue(!ResidentEgressService.resume(s,c)&&ResidentEgressService.resume(s,other)&&a.id.equals(other.targetBlueprintId()),"Post-publication ownership notification stale");pass(h);
 }

 @GameTest(template="empty",timeoutTicks=100)
 public static void bridgePurposeSnapshotsPreserveInsertionOrderAndReplacement(GameTestHelper h){
  var s=fixture(h);var a=project(s,"bridge A");a.bridge=true;s.terrain().index(a);var soil=project(s,"soil");s.terrain().index(soil);
  var b=project(s,"bridge B");b.bridge=true;s.terrain().index(b);s.terrain().index(a);
  h.assertTrue(s.terrain().bridgeProjects().equals(List.of(a,b)),"Reindex reordered bridge processing");
  var replacement=new TerrainProject(a.id,"replaced by soil",a.anchor,a.steps);s.terrain().index(replacement);
  h.assertTrue(s.terrain().bridgeProjects().equals(List.of(b)),"Same-ID replacement left bridge membership");
  replacement.bridge=true;s.terrain().indexQueryPurpose(replacement);
  h.assertTrue(s.terrain().bridgeProjects().equals(List.of(replacement,b)),"Purpose change lost original map order");pass(h);
 }

 @GameTest(template="empty",timeoutTicks=100)
 public static void migrationKeepsSixteenRecordSliceAndLiveBuildingDependencyGate(GameTestHelper h)throws Exception{
  var s=fixture(h);var at=s.corePosition();var building=s.addBlueprint(BuildingType.HOUSE,at,at,Direction.NORTH,s.ownerId(),false);
  var held=project(s,"old foundation");held.layoutVersion=TerrainService.LAYOUT_VERSION-1;held.dependencies.add(building.id());s.terrain().index(held);
  var olds=new ArrayList<TerrainProject>();for(int i=0;i<20;i++){var p=project(s,"old public");p.publicGround=true;p.publicGroundVersion=PublicGroundService.HEIGHT_VERSION-1;p.mark(0);p.completed=true;s.terrain().index(p);olds.add(p);}
  var current=project(s,"current");current.publicGround=true;s.terrain().index(current);
  var m=PublicGroundService.class.getDeclaredMethod("migrate",SettlementRecord.class,PublicGroundService.State.class);m.setAccessible(true);
  h.assertTrue((boolean)m.invoke(null,s,s.terrain().publicGround),"Missing old targets");
  h.assertTrue(olds.subList(0,16).stream().allMatch(p->p.cancelled)&&olds.subList(16,20).stream().noneMatch(p->p.cancelled),"Migration slice/order changed");
  h.assertTrue(!held.cancelled&&!current.cancelled,"Dependency/current target wrongly retired");
  h.assertTrue((boolean)m.invoke(null,s,s.terrain().publicGround)&&!(boolean)m.invoke(null,s,s.terrain().publicGround),"Remaining migration did not drain");
  building.queueCancellation();h.assertTrue((boolean)m.invoke(null,s,s.terrain().publicGround)&&held.cancelled,"Same-tick parent cancellation did not release old target");
  h.assertTrue(s.terrain().projects.size()==22&&olds.stream().allMatch(p->p.finished.get(0)),"History/payment flags were discarded");pass(h);
 }

 @GameTest(template="empty",timeoutTicks=100)
 public static void purposeIndexesRebuildOnNbtLoadWithoutDroppingHistory(GameTestHelper h){
  var s=fixture(h);for(int i=0;i<800;i++){var p=project(s,"paid history");p.publicGround=true;p.mark(0);p.completed=true;s.terrain().index(p);}
  var c=s.citizens().iterator().next();var exit=project(s,"active exit");exit.escapingCitizen=c.id();exit.bridge=true;s.terrain().index(exit);
  var saved=s.terrain().save();var loaded=new TerrainState();loaded.load(saved);
  h.assertTrue(loaded.projects.size()==801&&loaded.escapeProjects(c.id()).size()==1&&loaded.bridgeProjects().size()==1,"Purpose membership did not restore");
  h.assertTrue(loaded.migrationCandidates().isEmpty(),"Current paid history entered old-version migration");
  h.assertTrue(loaded.save().equals(saved),"Derived index changed saved world data");pass(h);
 }

 @GameTest(template="empty",timeoutTicks=160)
 public static void fixedAssignmentQueriesMatchUncachedOracleAtResidentScale(GameTestHelper h){
  var s=fixture(h);while(s.citizens().size()<256)s.addMigrant();var roads=new ArrayList<AutoRoadState.Route>();
  for(int i=0;i<28;i++){var r=road(s,i);roads.add(r);s.autoRoads().routes.put("r"+i,r);}
  int index=0;for(var c:s.citizens()){var r=roads.get(index%roads.size());task(c,CitizenWorkState.TO_ROAD,r.cells.getFirst(),index++%2==0?r.id:UUID.randomUUID());}
  for(var r:roads){long expected=s.citizens().stream().filter(c->c.alive()&&r.id.equals(c.roadTaskId())).count();h.assertTrue(WorkTaskService.assigned(s,r.id)==expected,"Road count differs from fixed independent oracle");}
  var expected=new HashMap<UUID,Integer>();for(var c:s.citizens())expected.merge(roads.stream().anyMatch(r->r.id.equals(c.roadTaskId()))?c.roadTaskId():fallback(c),1,Integer::sum);
  h.assertTrue(WorkTaskService.counts(s).equals(expected),"Missing road/personal counts changed");
  for(int warm=0;warm<8;warm++)for(var r:roads)WorkTaskService.assigned(s,r.id);
  long[] times=new long[7];long check=0;
  for(int sample=0;sample<7;sample++){long start=System.nanoTime();for(int loop=0;loop<4;loop++)for(var r:roads)check+=WorkTaskService.assigned(s,r.id);times[sample]=System.nanoTime()-start;}
  h.assertTrue(check==128L*4*7,"Benchmark answers changed");Arrays.sort(times);System.out.println("HIGHPOP024_ASSIGNMENT population=256 roads=28 queries=112 medianNanos="+times[3]+" samples=7");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100)
 public static void roadSortOccupancyMatchesOriginalWithOverlappingRoutes(GameTestHelper h)throws Exception{
  var s=fixture(h);var a=road(s,1);var b=road(s,1);s.autoRoads().routes.put("a",a);s.autoRoads().routes.put("b",b);
  var people=new ArrayList<>(s.citizens());task(people.get(0),CitizenWorkState.TO_ROAD,a.cells.getFirst(),UUID.randomUUID());
  task(people.get(1),CitizenWorkState.TO_ROAD_TOOL,a.cells.getFirst(),a.id);
  var m=com.hkin.exiledsettlement.road.AutoRoadService.class.getDeclaredMethod("assignmentLoads",SettlementRecord.class);m.setAccessible(true);
  @SuppressWarnings("unchecked") var loads=(Map<AutoRoadState.Route,Double>)m.invoke(null,s);
  for(var r:s.autoRoads().routes.values()){
   double old=s.citizens().stream().filter(c->c.workState()==CitizenWorkState.TO_ROAD&&r.containsCell(c.targetPosition())).count()/Math.max(1D,Math.ceil((r.cells.size()-r.completed.cardinality())/32D));
   h.assertTrue(loads.get(r).equals(old),"Sort occupancy changed for overlap/tool/unknown route");
  }
  task(people.get(1),CitizenWorkState.TO_ROAD,b.cells.getFirst(),b.id);
  @SuppressWarnings("unchecked") var fresh=(Map<AutoRoadState.Route,Double>)m.invoke(null,s);
  h.assertTrue(fresh.get(a)==2D&&fresh.get(b)==2D,"Same-tick sort query retained stale occupancy");pass(h);
 }

 @GameTest(template="empty",batch="ordinary_budget",timeoutTicks=840)
 public static void ordinaryTimeAdmissionKeepsCargoFairnessMovementAndRecoversNextTick(GameTestHelper h){
  var level=h.getLevel();var origin=new BlockPos(912000,0,912000);var chunks=new ArrayList<net.minecraft.world.level.ChunkPos>();
  for(int x=-1;x<=2;x++)for(int z=-1;z<=1;z++){var c=new net.minecraft.world.level.ChunkPos(origin.offset(x*16,0,z*16));if(!level.getForcedChunks().contains(c.toLong())){level.setChunkForced(c.x,c.z,true);chunks.add(c);}level.getChunk(c.x,c.z);}
  for(var p:BlockPos.betweenClosed(origin.offset(-2,-1,-2),origin.offset(27,4,10)))level.setBlock(p,p.getY()<0?Blocks.STONE.defaultBlockState():Blocks.AIR.defaultBlockState(),2);
  var actors=new ArrayList<SettlementCitizenEntity>();
  for(int i=0;i<3;i++){var e=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(level);e.moveTo(origin.getX()+.5,0,origin.getZ()+1.5+2*i,0,0);e.setInvulnerable(true);level.addFreshEntity(e);actors.add(e);}
  var a=actors.getFirst();var b=actors.get(1);var c=actors.get(2);var target=origin.offset(22,0,1);var cargo=new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COBBLESTONE,7);a.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND,cargo);
  long[] deniedAt={-1};double[] start={0};boolean[] cleaned={false};
  com.hkin.exiledsettlement.building.BuildingRecord[] waitingWarehouse={null};
  Runnable cleanup=()->{if(cleaned[0])return;cleaned[0]=true;for(var e:actors)e.discard();for(var cp:chunks)level.setChunkForced(cp.x,cp.z,false);};h.runAtTickTime(839,cleanup);
  h.startSequence().thenWaitUntil(()->h.assertTrue(actors.stream().allMatch(e->e.tickCount>=2&&e.onGround()),"Residents have not naturally grounded"))
   .thenExecute(()->{
    NavigationSearchBudget.charge(level,NavigationSearchBudget.NANOS_PER_TICK);
    deniedAt[0]=level.getGameTime();h.assertTrue(a.navigateTo(target,.7).isEmpty()&&a.navigationSearchCount()==0,"Spent admission became path failure or ran another search");
    h.assertTrue(!NavigationSearchBudget.acquire(b)&&!NavigationSearchBudget.acquire(c),"Spent level did not queue later residents");
    h.assertTrue(a.getMainHandItem().getCount()==7,"Waiting consumed held material");
   }).thenExecuteAfter(1,()->{
    h.assertTrue(level.getGameTime()==deniedAt[0]+1,"Did not use next real server tick");
    h.assertTrue(NavigationSearchBudget.acquire(c),"Staggered queue head blocked a later resident");
    h.assertTrue(!NavigationSearchBudget.acquire(c),"Earlier resident overtook waiters repeatedly");
    h.assertTrue(a.navigateTo(target,.7).isEmpty()&&a.navigationSearchCount()==1,"Pending real path did not resume");
    var path=a.getNavigation().getPath();h.assertTrue(path!=null&&path.canReach()&&target.equals(path.getTarget()),"Resume did not create real reachable path");
    start[0]=a.getX();NavigationSearchBudget.charge(level,NavigationSearchBudget.NANOS_PER_TICK);
    h.assertTrue(a.navigateTo(target,.7).isEmpty()&&a.getNavigation().getPath()==path&&!a.getNavigation().isDone(),"Spent admission interrupted active movement");
   }).thenExecuteAfter(12,()->{
    h.assertTrue(a.getX()>start[0]+.5&&a.getMainHandItem().getCount()==7&&!a.isNoAi(),"Resident did not physically move with cargo after yield");
    a.stopSettlementNavigation();start[0]=a.navigationSearchCount();
   }).thenExecuteFor(650,()->{
    NavigationSearchBudget.charge(level,NavigationSearchBudget.NANOS_PER_TICK);
    h.assertTrue(a.navigateTo(origin.offset(20,0,8),.7).isEmpty()&&a.navigationSearchCount()==(long)start[0]&&a.navigationRetryStage()==0,"Long CPU queue was mistaken for STUCK/NO_PATH or executed a search");
   }).thenExecuteAfter(1,()->{
    h.assertTrue(a.navigateTo(origin.offset(20,0,8),.7).isEmpty()&&!a.getNavigation().isDone()&&a.navigationSearchCount()==(long)start[0]+1&&a.getMainHandItem().getCount()==7,"Long CPU wait did not resume real work with retained cargo");
    var ws=com.hkin.exiledsettlement.building.BuildingRecord.create(BuildingType.TOOL_WORKSHOP,origin.offset(10,0,4));waitingWarehouse[0]=ws;
    var template=BlueprintTemplates.createForBuilding(ws);
    for(var placement:template.placements())if(placement.state().getBlock() instanceof net.minecraft.world.level.block.DoorBlock)level.setBlock(placement.position(),placement.state(),2);
    List<BlueprintEntrance> waitingEntrances;
    try{var method=com.hkin.exiledsettlement.building.WarehouseInventoryService.class.getDeclaredMethod("entrancesForApproach",net.minecraft.server.level.ServerLevel.class,com.hkin.exiledsettlement.building.BuildingRecord.class);method.setAccessible(true);
     @SuppressWarnings("unchecked") var found=(List<BlueprintEntrance>)method.invoke(null,level,ws);waitingEntrances=found;
    }catch(ReflectiveOperationException failure){throw new IllegalStateException(failure);}
    h.assertTrue(!waitingEntrances.isEmpty(),"Waiting fixture lacks a real entrance");
    for(var entrance:waitingEntrances)for(int d=2;d<=6;d++)for(int side=-2;side<=2;side++){
     var at=entrance.position().relative(entrance.outward(),d).relative(entrance.outward().getClockWise(),side);
     level.setBlock(at.below(),Blocks.STONE.defaultBlockState(),2);level.setBlock(at,Blocks.AIR.defaultBlockState(),2);level.setBlock(at.above(),Blocks.AIR.defaultBlockState(),2);
    }
    try(var scope=ConstructionPlanningBudget.begin(a,ws.id())){
     var f=scope.getClass().getDeclaredField("budget");f.setAccessible(true);var budget=f.get(scope);var n=budget.getClass().getDeclaredField("nanos");n.setAccessible(true);n.setLong(budget,2_000_000L);
    }catch(ReflectiveOperationException failure){throw new IllegalStateException(failure);}
    var path=a.getNavigation().getPath();long beforeQueries=ConstructionPlanningBudget.snapshot(level,a.getUUID()).totalPaths();
    h.assertTrue(com.hkin.exiledsettlement.building.WarehouseInventoryService.waitingPosition(level,ws,a)==null,"Waiting planner did not yield spent CPU slice");
    h.assertTrue(com.hkin.exiledsettlement.building.WarehouseInventoryService.reserveInteractionPosition(level,ws,a)==null,"Workstation planner did not yield spent CPU slice");
    h.assertTrue(ConstructionPlanningBudget.snapshot(level,a.getUUID()).totalPaths()==beforeQueries&&a.getNavigation().getPath()==path&&a.getMainHandItem().getCount()==7,"Waiting yield ran extra path, interrupted movement or changed cargo");
   }).thenExecuteAfter(1,()->{
    try{
     var selected=com.hkin.exiledsettlement.building.WarehouseInventoryService.waitingPosition(level,waitingWarehouse[0],a);
     h.assertTrue(selected!=null&&a.canStandAtPosition(selected)&&ConstructionPlanningBudget.snapshot(level,a.getUUID()).residentPaths()>0&&a.getMainHandItem().getCount()==7,"Waiting station did not resume real bounded path query next tick");pass(h);
    }finally{cleanup.run();}
   });
 }

 @GameTest(template="empty",timeoutTicks=100)
 public static void budgetWaitingDoesNotEraseJourneyFailuresOrPhysicalStuckTime(GameTestHelper h){
  var j=new NavigationJourney();var origin=BlockPos.ZERO;var target=origin.east(20);j.begin(target,origin,20,100);j.fail(110,null);
  long progress=j.progressAt();int stage=j.failures();j.excludeBudgetWait(800,910);j.begin(target,origin,20,910);
  h.assertTrue(j.failures()==stage&&j.progressAt()==Math.min(910,progress+800)&&!j.waiting(910),"CPU wait erased failures or extended failed-route backoff");
  long resumed=j.progressAt();j.begin(target,origin,20,1510);h.assertTrue(j.progressAt()==resumed&&1510-j.progressAt()>=600,"Physical stalled time was hidden after CPU resumed");pass(h);
 }

 @GameTest(template="empty",timeoutTicks=100)
 public static void navigationInteriorChunkSnapshotMatchesBoundsAndRefreshes(GameTestHelper h)throws Exception{
  var s=fixture(h);var origin=s.corePosition().offset(-200,0,-200);var target=origin.east(150);var buildings=new ArrayList<com.hkin.exiledsettlement.building.BuildingRecord>();
  for(int i=0;i<24;i++){
   var min=new BlockPos(-65+i*7,-12,-33+i%4*8);var max=min.offset(19,7,18);
   var b=s.addBuilding(BuildingType.HOUSE,min,Direction.NORTH,min,max,0,1);b.updateFunction(true,com.hkin.exiledsettlement.building.BuildingStatus.OPERATIONAL,2,List.of());buildings.add(b);
  }
  var actor=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(h.getLevel());
  var nav=new CitizenGroundNavigation(actor,h.getLevel());nav.destination(s,origin,target);
  var m=CitizenGroundNavigation.class.getDeclaredMethod("interiorBlocked",int.class,int.class,int.class);m.setAccessible(true);
  for(int x=-68;x<118;x+=3)for(int z=-36;z<18;z+=3)for(int y:new int[]{-13,-12,-8,-5,-4}){
   final int px=x,pz=z,py=y;boolean expected=buildings.stream().filter(b->b.active()&&b.operational()).anyMatch(b->px>b.minCorner().getX()&&px<b.maxCorner().getX()&&pz>b.minCorner().getZ()&&pz<b.maxCorner().getZ()&&py>=b.minCorner().getY()&&py<=b.maxCorner().getY());
   h.assertTrue((boolean)m.invoke(nav,x,y,z)==expected,"Interior bounds changed at "+x+","+y+","+z);
  }
  var first=buildings.getFirst();var inside=first.minCorner().offset(2,2,2);nav.destination(s,origin,inside);
  boolean other=buildings.stream().filter(b->b!=first&&b.active()&&b.operational()&&!b.contains(inside)).anyMatch(b->inside.getX()>b.minCorner().getX()&&inside.getX()<b.maxCorner().getX()&&inside.getZ()>b.minCorner().getZ()&&inside.getZ()<b.maxCorner().getZ()&&inside.getY()>=b.minCorner().getY()&&inside.getY()<=b.maxCorner().getY());
  h.assertTrue((boolean)m.invoke(nav,inside.getX(),inside.getY(),inside.getZ())==other,"Target change reused excluded destination building");pass(h);
 }

}
