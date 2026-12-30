package com.hkin.exiledsettlement.terrain;
import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.debug.*;
import com.hkin.exiledsettlement.citizen.ConstructionPlanningBudget;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.gametest.framework.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.*;
import java.util.*;
@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_batch031") @PrefixGameTestTemplate(false)
public final class Batch031GameTests {
 @net.neoforged.bus.api.SubscribeEvent public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent e){if("batch031".equals(System.getProperty("exiledsettlement.testSuite")))e.register(Batch031GameTests.class);}
 private static int serial;
 private record F(ServerLevel l,SettlementRecord s,BlockPos core){}
 private static F fixture(GameTestHelper h){
  var l=h.getLevel();var core=new BlockPos(5100000+serial++*256,80,5100000);
  for(int x=-2;x<=3;x++)for(int z=-2;z<=2;z++)l.setChunkForced((core.getX()>>4)+x,(core.getZ()>>4)+z,true);
  for(var p:BlockPos.betweenClosed(core.offset(-15,-3,-15),core.offset(40,-1,15)))l.setBlock(p,Blocks.DIRT.defaultBlockState(),2);
  var s=new SettlementRecord(UUID.randomUUID(),"Batch031",core,UUID.randomUUID());s.activate();s.terrain().enabled=true;s.autoRoads().enabled=false;s.decorations().enabled=false;
  return new F(l,s,core);
 }
 private static void pass(GameTestHelper h,F f){if(f!=null){InstantTerrainService.disable(f.l,f.s);f.s.deactivate();}System.out.println("BATCH031_PASS");h.succeed();}
 @GameTest(template="empty",timeoutTicks=100) public static void workfaceBudgetIncludesNonPathWorkAndRotatesWaitingResidents(GameTestHelper h){
  var f=fixture(h);var actors=new ArrayList<com.hkin.exiledsettlement.citizen.SettlementCitizenEntity>();for(int i=0;i<3;i++){var e=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(f.l);e.moveTo(f.core.getX()+i+.5,80,f.core.getZ()+.5,0,0);actors.add(e);}var task=UUID.randomUUID();
  try(var scope=ConstructionPlanningBudget.beginWorkface(actors.getFirst(),task)){long end=System.nanoTime()+5_000_000L;while(System.nanoTime()<end)Thread.onSpinWait();}
  for(int i=1;i<3;i++){boolean yielded=false;try(var scope=ConstructionPlanningBudget.beginWorkface(actors.get(i),task)){}catch(ConstructionPlanningBudget.Deferred waiting){yielded=true;}h.assertTrue(yielded,"Uncounted non-path work exceeded the shared workface budget");}
  boolean[] changedJob={false};var otherTask=UUID.randomUUID();h.onEachTick(()->{if(changedJob[0])try(var scope=ConstructionPlanningBudget.begin(actors.get(1),otherTask)){};});
  h.runAfterDelay(1,()->{boolean yielded=false;try(var scope=ConstructionPlanningBudget.beginWorkface(actors.getFirst(),task)){}catch(ConstructionPlanningBudget.Deferred waiting){yielded=true;}h.assertTrue(yielded,"Already-served resident overtook queued workers");
   try(var scope=ConstructionPlanningBudget.beginWorkface(actors.get(2),task)){}try(var scope=ConstructionPlanningBudget.beginWorkface(actors.get(1),task)){}try(var scope=ConstructionPlanningBudget.beginWorkface(actors.getFirst(),task)){}
   for(int i=0;i<3;i++)h.assertTrue(actors.get(i).getX()==f.core.getX()+i+.5&&actors.get(i).getNavigation().isDone(),"CPU queue moved a resident or replaced navigation");
   try(var scope=ConstructionPlanningBudget.beginWorkface(actors.getFirst(),task)){long end=System.nanoTime()+5_000_000L;while(System.nanoTime()<end)Thread.onSpinWait();}
   boolean queued=false;try(var scope=ConstructionPlanningBudget.beginWorkface(actors.get(1),task)){}catch(ConstructionPlanningBudget.Deferred waiting){queued=true;}h.assertTrue(queued,"Second resident did not queue");changedJob[0]=true;
   h.runAfterDelay(42,()->{try(var scope=ConstructionPlanningBudget.beginWorkface(actors.getFirst(),task)){}pass(h,f);});});
 }
 @GameTest(template="empty",timeoutTicks=100) public static void relatedDemandAndPriorityMatchFullHistoricalScan(GameTestHelper h){
  var f=fixture(h);var parent=f.s.addBlueprint(BuildingType.HOUSE,f.core.east(10),f.core.east(10).above(20),Direction.NORTH,f.s.ownerId(),false);
  var own=new TerrainProject(UUID.randomUUID(),"Own demand",f.core,List.of(new TerrainProject.Step(f.core,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState())));own.dependencies.add(parent.id());f.s.terrain().index(own);
  for(int i=0;i<700;i++){var at=f.core.east(i+1);var p=new TerrainProject(UUID.randomUUID(),"History",at,List.of(new TerrainProject.Step(at,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState())));if(i<17)p.dependencies.add(parent.id());p.completed=i%3==0;p.cancelled=i%7==0;f.s.terrain().index(p);}
  Runnable compare=()->{int count=0;var positions=new HashSet<BlockPos>();for(var p:f.s.terrain().projects.values())if(!p.cancelled&&!p.completed&&(p==own||!Collections.disjoint(p.dependencies,own.dependencies)))for(int i=p.cursor;i<p.steps.size();i++)if(!p.finished.get(i)&&!p.abandoned.get(i)&&p.steps.get(i).fill()&&p.steps.get(i).target().is(Blocks.DIRT)&&positions.add(p.steps.get(i).position()))count++;
   h.assertTrue(ConstructionPlanService.relatedTerrainSupplyNeed(f.s,own,net.minecraft.world.item.Items.DIRT)==Math.max(1,Math.min(64,count)),"Indexed delivery demand differs from full history");};
  compare.run();var related=f.s.terrain().dependingOn(parent.id()).getLast();related.dependencies.clear();compare.run();related.dependencies.add(parent.id());related.completed=false;related.cancelled=false;compare.run();own.dependencies.clear();compare.run();own.dependencies.add(parent.id());
  var site=f.s.addBlueprint(BuildingType.HOUSE,f.core,f.core.above(30),Direction.NORTH,f.s.ownerId(),false);site.withTerrainProject(own);
  for(int mode=0;mode<6;mode++){own.road=mode==1;own.bridge=mode==2;own.areaClearance=mode==3;own.roadReclaim=mode==4;if(mode==5)own.dependencies.clear();int expected=2;for(int i=own.cursor;i<own.steps.size();i++)if(!own.finished.get(i)&&com.hkin.exiledsettlement.citizen.WorkTaskService.priorityAt(f.s,site,own.steps.get(i).position())==0){expected=0;break;}h.assertTrue(com.hkin.exiledsettlement.citizen.WorkTaskService.priority(f.s,site)==expected,"Fast priority differs from cell oracle");}
  own.road=false;own.bridge=false;own.areaClearance=false;own.roadReclaim=false;own.dependencies.add(parent.id());
  var base=FoundationFootprint.columns(parent,BlueprintTemplates.create(parent)).values().iterator().next().top().below();own.steps=List.of(new TerrainProject.Step(base,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState()));
  h.assertTrue(com.hkin.exiledsettlement.citizen.WorkTaskService.priority(f.s,site)==0,"Real necessary foundation lost priority");parent.queueCancellation();h.assertTrue(com.hkin.exiledsettlement.citizen.WorkTaskService.priority(f.s,site)==2,"Cancelled parent kept foundation priority");
  own.bridge=true;own.playerBridge=new com.hkin.exiledsettlement.road.PlayerBridgePlan(base,base.east(8),true,base.getY(),true);site.queueCancellation();
  h.assertTrue(com.hkin.exiledsettlement.citizen.WorkTaskService.priority(f.s,site)==com.hkin.exiledsettlement.citizen.WorkTaskService.priorityAt(f.s,site,base),"Building-model bridge cell behavior changed");
  pass(h,f);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void smallTerrainScansEventuallyFindUnclaimedLaterCell(GameTestHelper h) throws Exception {
  var f=fixture(h);var data=SettlementSavedData.get(f.l);var field=SettlementSavedData.class.getDeclaredField("settlements");field.setAccessible(true);
  @SuppressWarnings("unchecked") var records=(Map<UUID,SettlementRecord>)field.get(data);records.put(f.s.id(),f.s);
  var site=f.s.addBlueprint(BuildingType.HOUSE,f.core,f.core.above(30),Direction.NORTH,f.s.ownerId(),false);var steps=new ArrayList<TerrainProject.Step>();var claimed=new HashSet<BlockPos>();
  for(int i=0;i<257;i++){var at=f.core.offset(4+i%27,0,-4+i/27);f.l.setBlock(at,Blocks.DIRT.defaultBlockState(),2);steps.add(new TerrainProject.Step(at,Blocks.AIR.defaultBlockState(),Blocks.DIRT.defaultBlockState()));claimed.add(at);}
  var p=new TerrainProject(site.id(),"Rotating work frontier",f.core,steps);p.explicit=true;site.withTerrainProject(p);f.s.terrain().index(p);var target=steps.getLast().position();claimed.remove(target);
  int[] calls={0};h.onEachTick(()->{calls[0]++;var pending=TerrainService.pendingRaw(f.l,site,claimed);h.assertTrue(pending.stream().allMatch(work->work.placement().position().equals(target)),"Claimed cell offered to another worker");if(!pending.isEmpty()){h.assertTrue(calls[0]>1&&p.cursor==0&&p.finished.isEmpty()&&f.l.getBlockState(target).is(Blocks.DIRT),"Scanning fabricated work or failed to yield");records.remove(f.s.id());pass(h,f);}});
 }
 @GameTest(template="empty",timeoutTicks=100) public static void cachedHistoryPagesObserveMutationsOrderingAndDefensiveCopies(GameTestHelper h){
  var projects=new ArrayList<TerrainProject>();for(int i=0;i<130;i++){
   var at=new BlockPos(i,70,-i);var p=new TerrainProject(UUID.randomUUID(),"Cache "+i,at,List.of(new TerrainProject.Step(at,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState())));
   for(int n=0;n<128;n++)p.groundSurfaces.add(at.east(n));projects.add(p);
  }
  var cache=new TerrainProjectPages.Cache();
  Runnable compare=()->{var cached=new net.minecraft.nbt.CompoundTag();var reference=new net.minecraft.nbt.CompoundTag();cache.save(cached,projects);TerrainProjectPages.save(reference,projects);SaveCache032GameTests.equivalent(h,cached,reference);};
  compare.run();long built=cache.encodedPages;compare.run();h.assertTrue(cache.encodedPages==built,"Unchanged pages were re-encoded");
  var p=projects.getFirst();p.cursor=1;p.finished.set(0);p.retiredPaid.set(0);p.cancelled=true;p.dependencies.add(UUID.randomUUID());compare.run();
  p.groundSurfaces.remove(p.anchor);p.groundSurfaces.add(p.anchor.above());p.connectionWarning="changed";p.accessSurfaces.add(p.anchor.above(2));compare.run();
  var metadataPosition=new BlockPos.MutableBlockPos(12,80,14);p.bridgeBeams.add(metadataPosition);p.bridgeDeck.add(p.anchor);p.bridgeRails.add(p.anchor.above());p.bridgeOpenFaces.add(p.anchor.west());p.bridgeAnchors.add(p.anchor.below());compare.run();
  metadataPosition.set(15,81,17);p.finished.set(77);p.abandoned.set(99);p.retiredPaid.set(101);p.connectionWarning="相同字段，改变值 / \u03bb";compare.run();
  var mutable=new BlockPos.MutableBlockPos(1,2,3);p.steps=new ArrayList<>(List.of(new TerrainProject.Step(mutable,Blocks.STONE.defaultBlockState(),Blocks.DIRT.defaultBlockState())));compare.run();
  mutable.set(4,5,6);p.steps.set(0,new TerrainProject.Step(mutable,Blocks.GRAVEL.defaultBlockState(),Blocks.STONE.defaultBlockState()));compare.run();
  var output=new net.minecraft.nbt.CompoundTag();cache.save(output,projects);output.getList("ProjectPages",10).getCompound(0).getByteArray("Data")[0]=0;compare.run();
  p.workCursor=8;var live=new LinkedHashMap<UUID,TerrainProject>();projects.forEach(v->live.put(v.id,v));built=cache.encodedPages;
  h.assertTrue(cache.prepare(live,true)&&cache.encodedPages==built+1,"Incremental preparation missed a changed page");compare.run();
  Collections.swap(projects,0,129);projects.removeLast();compare.run();
  var saved=new net.minecraft.nbt.CompoundTag();cache.save(saved,projects);var loaded=new ArrayList<TerrainProject>();var restored=new TerrainProjectPages.Cache();restored.load(saved,loaded::add);
  var again=new net.minecraft.nbt.CompoundTag();restored.save(again,loaded);h.assertTrue(saved.equals(again),"Loaded page cache changed saved records");
  saved.getList("ProjectPages",10).getCompound(0).getByteArray("Data")[0]=0;var independent=new net.minecraft.nbt.CompoundTag();restored.save(independent,loaded);h.assertTrue(independent.equals(again),"Input NBT mutation corrupted retained pages");pass(h,null);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void escapeBudgetChargesRealCompletedSearchAndResumesWithoutLosingProof(GameTestHelper h){
  var f=fixture(h);var e=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(f.l);e.moveTo(f.core.getX()+.5,80,f.core.getZ()+.5,0,0);
  var task=UUID.randomUUID();var key=UUID.randomUUID();var next=UUID.randomUUID();var proof=List.of(f.core,f.core.east());int[] calls={0};boolean[] deferred={false};
  try(var scope=ConstructionPlanningBudget.begin(e,task)){
   var result=ConstructionPlanningBudget.egressGeometry(e,key,f.core,f.core,f.core.east(),()->{calls[0]++;long until=System.nanoTime()+3_000_000L;while(System.nanoTime()<until)Thread.onSpinWait();return proof;});
   h.assertTrue(result.equals(proof),"Budget interrupted a safety proof already in progress");
   try{ConstructionPlanningBudget.egressGeometry(e,next,f.core,f.core,f.core,()->proof);}catch(ConstructionPlanningBudget.Deferred waiting){deferred[0]=true;}
  }
  h.assertTrue(deferred[0]&&calls[0]==1,"Real escape work was not charged to the time budget");
  h.runAfterDelay(1,()->{
   try(var scope=ConstructionPlanningBudget.begin(e,task)){
    var cached=ConstructionPlanningBudget.egressGeometry(e,key,f.core,f.core,f.core.east(),()->{calls[0]++;return List.<BlockPos>of();});
    var resumed=ConstructionPlanningBudget.egressGeometry(e,next,f.core,f.core,f.core,()->proof);
    h.assertTrue(cached.equals(proof)&&resumed.equals(proof)&&calls[0]==1,"Yield discarded a completed proof or did not resume next tick");
   }
   ConstructionPlanningBudget.forget(f.l,e.getUUID());pass(h,f);
  });
 }
 @GameTest(template="empty",timeoutTicks=100) public static void registeredBuildingOverridesOnlyItsOwnSuppressedCell(GameTestHelper h){
  var f=fixture(h);var a=f.core.east(20);var site=f.s.addBlueprint(BuildingType.WAREHOUSE,a,a.north(2),Direction.NORTH,f.s.ownerId(),false);
  var cell=BlueprintTemplates.create(site).placements().stream().filter(p->p.state().is(Blocks.CHEST)).findFirst().orElseThrow();
  var at=cell.position();f.l.setBlock(at,Blocks.AIR.defaultBlockState(),2);f.s.terrain().suppressed.add(at.asLong());InstantTerrainService.enable(f.l,f.s);
  h.assertTrue(!ConstructionForceWork.put(f.l,f.s,at,cell.state()),"Generic public work bypassed suppression");
  h.assertTrue(ConstructionForceWork.putTerrain(f.l,f.s,site,at,cell.state())&&BlueprintService.matchesPlacedState(f.l.getBlockState(at),cell.state()),"Registered chest still blocked");
  h.assertTrue(f.s.terrain().suppressed.contains(at.asLong()),"Historical suppression was deleted");
  var outside=f.core.offset(-10,0,-10);f.s.terrain().suppressed.add(outside.asLong());
  h.assertTrue(!ConstructionForceWork.putTerrain(f.l,f.s,site,outside,Blocks.CHEST.defaultBlockState()),"Building exception escaped its blueprint");pass(h,f);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void entranceClearanceMayClearOwnPorchButNotStructureOrAnotherBuilding(GameTestHelper h){
  var f=fixture(h);var a=f.core.east(20);var t=MineBlueprint.create(a,Direction.EAST);
  var b=f.s.addBuilding(BuildingType.MINE,a,Direction.EAST,t.minCorner(),t.maxCorner(),0,2);
  var e=t.entrances().stream().filter(v->b.containsColumn(v.position().relative(v.outward()))).findFirst().orElseThrow();var at=e.position().relative(e.outward());
  var p=new TerrainProject(UUID.randomUUID(),"Entrance",e.position(),List.of(new TerrainProject.Step(at,Blocks.AIR.defaultBlockState(),Blocks.SNOW.defaultBlockState())));
  p.road=true;p.entranceAccess=true;p.dependencies.add(b.id());
  h.assertTrue(!TerrainService.protectedPublicColumn(f.s,p,at),"Registered entrance corridor blocked by its mother building");
  p.entranceAccess=false;h.assertTrue(TerrainService.protectedPublicColumn(f.s,p,at),"Ordinary road bypassed building columns");p.entranceAccess=true;
  var solid=t.placements().stream().filter(v->v.mode().isFinalStructure()&&!v.state().isAir()).findFirst().orElseThrow().position();
  h.assertTrue(TerrainService.protectedPublicColumn(f.s,p,solid),"Entrance job bypassed structure protection");
  f.s.addBuilding(BuildingType.HOUSE,at,Direction.NORTH,at,at.above(3),0,1);
  h.assertTrue(TerrainService.protectedPublicColumn(f.s,p,at),"Entrance job bypassed another building");pass(h,f);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void enableAndRepeatedEnableNeverMutateOrRunWork(GameTestHelper h){
  var f=fixture(h);var p=f.core.offset(3,-1,0);f.l.setBlock(p,Blocks.GOLD_BLOCK.defaultBlockState(),2);var before=f.s.terrain().save();
  for(int i=0;i<50;i++)InstantTerrainService.enable(f.l,f.s);
  h.assertTrue(before.equals(f.s.terrain().save())&&f.l.getBlockState(p).is(Blocks.GOLD_BLOCK)&&InstantTerrainService.rounds(f.l,f.s)==0,"ON executed world work or rewrote state");
  InstantTerrainService.disable(f.l,f.s);for(int i=0;i<20;i++)InstantTerrainService.tick(f.l,f.s);
  h.assertTrue(f.l.getBlockState(p).is(Blocks.GOLD_BLOCK),"OFF left queued world work");
  var rail=f.core.offset(5,2,0);f.l.setBlock(rail.east(),Blocks.COBBLESTONE.defaultBlockState(),2);f.l.setBlock(rail.west(),Blocks.COBBLESTONE.defaultBlockState(),2);
  f.l.setBlock(rail,InstantTerrainService.railTarget(f.l,rail),2);var connected=f.l.getBlockState(rail);
  h.assertTrue(!connected.equals(Blocks.COBBLESTONE_WALL.defaultBlockState())&&InstantTerrainService.railTarget(f.l,rail).equals(connected),"Repeated repair reset an already connected rail");pass(h,f);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void compactHistoricalSurfacesPreserveNbtOrderAndAllMutationPaths(GameTestHelper h) throws Exception {
  var p=new TerrainProject(UUID.randomUUID(),"History",BlockPos.ZERO,List.of());p.publicGround=true;p.completed=true;
  for(int i=0;i<4096;i++)p.groundSurfaces.add(new BlockPos(i%64,70+i%3,i/64));
  var q=TerrainProject.load(p.save());h.assertTrue(p.save().equals(q.save()),"Compact loading changed saved history");
  var paged=new net.minecraft.nbt.CompoundTag();TerrainProjectPages.save(paged,List.of(q));
  var raw=new net.minecraft.nbt.CompoundTag();var records=new net.minecraft.nbt.ListTag();records.add(q.save());raw.put("Projects",records);
  var bytes=new java.io.ByteArrayOutputStream();
  try(var zip=new java.util.zip.GZIPOutputStream(bytes){{def.setLevel(java.util.zip.Deflater.BEST_SPEED);}};
      var output=new java.io.DataOutputStream(new java.io.BufferedOutputStream(zip))){net.minecraft.nbt.NbtIo.write(raw,output);}
  h.assertTrue(Arrays.equals(bytes.toByteArray(),paged.getList("ProjectPages",10).getCompound(0).getByteArray("Data")),"Private page buffer changed the original compressed bytes");
  for(int x=-2;x<66;x++)for(int z=-2;z<66;z++)for(int y:new int[]{-64,70,71,72,300}){
   var at=new BlockPos(x,y,z);boolean expectedHeight=p.groundSurfaces.stream().anyMatch(v->v.getX()==at.getX()&&v.getZ()==at.getZ()&&v.getY()!=at.getY());
   h.assertTrue(q.hasGroundSurfaceAtDifferentHeight(at)==expectedHeight,"Frozen column search differs from ordered scan at "+at);
  }
  var negative=new TerrainProject(UUID.randomUUID(),"Negative history",BlockPos.ZERO,List.of());
  for(int x=-100;x<0;x++)negative.groundSurfaces.add(new BlockPos(x,-64,x));
  negative.groundSurfaces.add(new BlockPos(-5,100,-5));var negativeLoaded=TerrainProject.load(negative.save());
  h.assertTrue(!negativeLoaded.hasGroundSurfaceAtDifferentHeight(new BlockPos(-6,-64,-6))&&negativeLoaded.hasGroundSurfaceAtDifferentHeight(new BlockPos(-5,-64,-5))&&!negativeLoaded.hasGroundSurfaceAtDifferentHeight(BlockPos.ZERO),"Negative or multiple-height frozen columns differ");
  var expected=new LinkedHashSet<>(p.groundSurfaces);var it=q.groundSurfaces.iterator();it.next();it.remove();expected.remove(expected.iterator().next());
  var newPoint=new BlockPos(8,100,8);q.groundSurfaces.add(newPoint);expected.add(newPoint);
  q.groundSurfaces.removeIf(at->at.getX()==13);expected.removeIf(at->at.getX()==13);
  h.assertTrue(q.groundSurfaces.stream().toList().equals(expected.stream().toList()),"Iterator removal/add/removeIf changed order or membership");
  for(int i=0;i<256;i++){
   int n=i*37%4096;var at=new BlockPos(n%64,70+n%3,n/64);
   if(i%3==0){q.groundSurfaces.remove(at);expected.remove(at);q.groundSurfaces.add(at);expected.add(at);}
   else if(i%3==1){q.groundSurfaces.add(at.above(5));expected.add(at.above(5));}
   else{q.retireColumn(at);expected.removeIf(v->v.getX()==at.getX()&&v.getZ()==at.getZ());}
   h.assertTrue(q.groundSurfaces.size()==expected.size()&&q.groundSurfaces.stream().toList().equals(expected.stream().toList()),"Sparse history edits changed insertion order or membership");
   h.assertTrue(Arrays.equals(q.save().getLongArray("GroundSurfaces"),expected.stream().mapToLong(BlockPos::asLong).toArray()),"Span-copy save lost sparse deletion or re-add order");
   h.assertTrue(q.hasGroundSurfaceAtDifferentHeight(at)==expected.stream().anyMatch(v->v.getX()==at.getX()&&v.getZ()==at.getZ()&&v.getY()!=at.getY()),"Sparse history column query differs");
  }
  var frozen=q.groundSurfaces.getClass().getDeclaredField("frozen");frozen.setAccessible(true);h.assertTrue(frozen.get(q.groundSurfaces)!=null&&((long[])frozen.get(q.groundSurfaces)).length==4096,"Local edits copied the whole historical surface into mutable storage");
  h.assertTrue(expected.stream().anyMatch(at->at.getY()==75),"Appended-removal fixture has no matching entry");q.groundSurfaces.removeIf(at->at.getY()==75);expected.removeIf(at->at.getY()==75);h.assertTrue(q.groundSurfaces.stream().toList().equals(expected.stream().toList()),"Appended iterator removal lost base values");
  var r=TerrainProject.load(q.save());h.assertTrue(r.save().equals(q.save())&&r.hasGroundSurfaceAtDifferentHeight(new BlockPos(8,70,8)),"Save/reload or multi-height index lost evidence");pass(h,null);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void historicalSupportQueriesDoNotCompileEntireBlueprint(GameTestHelper h) throws Exception {
  var f=fixture(h);var at=f.core.offset(10,-1,0);var steps=new ArrayList<TerrainProject.Step>();
  for(int i=0;i<512;i++)steps.add(new TerrainProject.Step(at.east(i),Blocks.COBBLESTONE.defaultBlockState(),Blocks.AIR.defaultBlockState()));
  steps.add(new TerrainProject.Step(at.above(),Blocks.COBBLESTONE.defaultBlockState(),Blocks.AIR.defaultBlockState()));
  var p=new TerrainProject(UUID.randomUUID(),"Paid historical support",at,steps);p.completed=true;p.cursor=steps.size();f.s.terrain().index(p);
  f.l.setBlock(at,Blocks.COBBLESTONE.defaultBlockState(),2);
  h.assertTrue(com.hkin.exiledsettlement.citizen.WorkerAccessService.requiredFill(f.l,f.s,at),"Historical upper support lost protection");
  h.assertTrue(com.hkin.exiledsettlement.citizen.WorkerAccessService.requiredFill(f.l,f.s,at.east()),"Historical point target lost protection");
  var field=TerrainProject.class.getDeclaredField("template");field.setAccessible(true);
  h.assertTrue(field.get(p)==null,"Single-cell support query compiled the whole historical blueprint");
  var compiled=p.template();for(var cell:List.of(at,at.above(),at.east(),at.west()))h.assertTrue(Objects.equals(p.placementAt(cell),compiled.placementAt(cell)),"Point query differs from full historical template");
  var state=new TerrainState();var points=List.of(BlockPos.ZERO,new BlockPos(31,-1,0),new BlockPos(-30000000,-64,30000000),new BlockPos(30000000,319,-30000000));
  h.assertTrue(points.get(0).hashCode()==points.get(1).hashCode(),"Collision fixture no longer exercises old hash collision");
  for(var point:points){var record=new TerrainProject(UUID.randomUUID(),"Position index",point,List.of(new TerrainProject.Step(point,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState())));state.index(record);}
  for(var point:points)h.assertTrue(state.projectsAt(point).size()==1&&state.projectsAt(point).getFirst().anchor.equals(point),"Global position index conflated collision or world boundary");
  var oracle=new HashMap<BlockPos,UUID>();oracle.putAll(state.cells);h.assertTrue(oracle.equals(state.cells)&&state.cells.equals(oracle),"Ownership map equality changed");
  for(var point:points)h.assertTrue(Objects.equals(state.cells.get(point),oracle.get(point)),"Ownership collision conflated positions");
  var zero=state.cells.get(BlockPos.ZERO);h.assertTrue(!state.cells.remove(BlockPos.ZERO,UUID.randomUUID())&&state.cells.remove(BlockPos.ZERO,zero),"Conditional ownership removal changed");
  state.cells.putIfAbsent(BlockPos.ZERO,zero);state.cells.entrySet().removeIf(e->e.getKey().equals(points.get(1)));oracle.remove(points.get(1));h.assertTrue(oracle.equals(state.cells),"Ownership iterator removal changed");
  var first=state.projectsAt(BlockPos.ZERO).getFirst();first.appendFoundationSupport(List.of(new TerrainProject.Step(BlockPos.ZERO.above(),Blocks.STONE.defaultBlockState(),Blocks.AIR.defaultBlockState())));
  h.assertTrue(state.projectsInColumn(BlockPos.ZERO).equals(List.of(first))&&state.projectsAt(BlockPos.ZERO.above()).equals(List.of(first))&&state.projectsAt(null).isEmpty(),"Global column/append/null semantics changed");
  var restored=new TerrainState();restored.load(state.save());for(var point:points)h.assertTrue(restored.projectsAt(point).getFirst().save().equals(state.projectsAt(point).getFirst().save()),"Global indices differ after reload");
  var overlap=new TerrainProject(UUID.randomUUID(),"Later overlap",BlockPos.ZERO,List.of(new TerrainProject.Step(BlockPos.ZERO,Blocks.STONE.defaultBlockState(),Blocks.AIR.defaultBlockState())));state.index(overlap);
  int[] visited={0};var lazy=state.projectsAtStream(BlockPos.ZERO).peek(v->visited[0]++).findFirst().orElseThrow();h.assertTrue(lazy==state.projectsAt(BlockPos.ZERO).getFirst()&&visited[0]==1&&state.projectsAtStream(BlockPos.ZERO).toList().equals(state.projectsAt(BlockPos.ZERO)),"Lazy overlap query changed order or visited later history");
  pass(h,f);
 }
 @GameTest(template="empty",timeoutTicks=1600) public static void batchCompletesRealTerrainAndRepairsOneEndpoint(GameTestHelper h){
  var f=fixture(h);var hole=f.core.offset(3,-1,0);f.l.setBlock(hole,Blocks.AIR.defaultBlockState(),2);InstantTerrainService.enable(f.l,f.s);
  long[] first={-1};int[] ticks={0};BlockPos[] target={null};
  h.onEachTick(()->{
   if(ticks[0]%10==0)PublicGroundService.requestReview(f.s);
   InstantTerrainService.tick(f.l,f.s);ticks[0]++;
   if(first[0]<0&&InstantTerrainService.rounds(f.l,f.s)>0){
    h.assertTrue(ticks[0]>1,"Whole evolution ran in one tick");
    target[0]=f.s.terrain().publicGround.goals.entrySet().stream().map(e->BlockPos.of(e.getKey()).atY(e.getValue())).filter(p->!InstantTerrainService.reserved(f.s,p)).findFirst().orElseThrow();
    h.assertTrue(f.l.getBlockState(target[0]).is(Blocks.GRASS_BLOCK),"Initial physical endpoint missing");first[0]=InstantTerrainService.rounds(f.l,f.s);f.l.setBlock(target[0],Blocks.AIR.defaultBlockState(),2);
   }else if(first[0]>=0&&InstantTerrainService.rounds(f.l,f.s)>first[0]){
    h.assertTrue(f.l.getBlockState(target[0]).is(Blocks.GRASS_BLOCK),"Repair changed or missed the committed endpoint");
    h.assertTrue(f.s.terrain().projects.values().stream().anyMatch(p->p.steps.stream().anyMatch(step->step.position().equals(target[0]))),"Physical update has no history");pass(h,f);
   }
  });
 }
 @GameTest(template="empty",timeoutTicks=900) public static void offStopsPartialWorldWritesAndPreservesTheirEvidence(GameTestHelper h){
  var f=fixture(h);for(var p:BlockPos.betweenClosed(f.core.offset(-7,0,-7),f.core.offset(7,3,7)))f.l.setBlock(p,Blocks.DIRT.defaultBlockState(),2);
  InstantTerrainService.enable(f.l,f.s);boolean[] stopped={false};net.minecraft.nbt.CompoundTag[] saved={null};int[] remaining={0};
  h.onEachTick(()->{
   InstantTerrainService.tick(f.l,f.s);
   if(!stopped[0]&&f.s.terrain().projects.values().stream().anyMatch(p->!p.steps.isEmpty())){
    h.assertTrue(InstantTerrainService.rounds(f.l,f.s)==0,"Fixture finished before cancellation");InstantTerrainService.disable(f.l,f.s);saved[0]=f.s.terrain().save();stopped[0]=true;remaining[0]=10;
   }else if(stopped[0]&&--remaining[0]==0){h.assertTrue(saved[0].equals(f.s.terrain().save()),"OFF continued writing history");pass(h,f);}
  });
 }
 @GameTest(template="empty",timeoutTicks=100) public static void mineCanCrossDirtButNotPlayerEditsOrWood(GameTestHelper h){
  var f=fixture(h);var at=f.core.offset(24,0,0);var t=MineBlueprint.create(at,Direction.EAST);
  for(var p:BlockPos.betweenClosed(at.offset(-8,-16,-8),at.offset(16,-1,12)))f.l.setBlock(p,Blocks.DIRT.defaultBlockState(),2);
  for(var p:t.placements())f.l.setBlock(p.position(),p.state(),2);
  var mine=f.s.addBuilding(BuildingType.MINE,at,Direction.EAST,t.minCorner(),t.maxCorner(),0,2);mine.mineExpansion().cursor=4;
  var step=MineExpansionService.next(mine);var target=MineExpansionService.world(mine,step.local());
  f.l.setBlock(target,Blocks.DIRT.defaultBlockState(),2);f.l.setBlock(MineExpansionService.world(mine,step.floor()),Blocks.STONE.defaultBlockState(),2);f.l.setBlock(target.above(3),Blocks.STONE.defaultBlockState(),2);
  h.assertTrue(MineExpansionService.guard(f.l,f.s,mine,step).isEmpty(),"Natural dirt incorrectly blocks the mine: "+MineExpansionService.guard(f.l,f.s,mine,step));
  mine.mineExpansion().playerEdits.add(target.asLong());h.assertTrue(!MineExpansionService.guard(f.l,f.s,mine,step).isEmpty(),"Player edit protection bypassed");mine.mineExpansion().playerEdits.clear();
  f.l.setBlock(target,Blocks.OAK_PLANKS.defaultBlockState(),2);h.assertTrue(!MineExpansionService.guard(f.l,f.s,mine,step).isEmpty(),"Artificial structure was excavated");
  f.l.setBlock(target,Blocks.DIRT.defaultBlockState(),2);InstantTerrainService.enable(f.l,f.s);
  h.assertTrue(MineExpansionService.debugAdvance(f.l,f.s,mine)&&mine.mineExpansion().cursor==5&&f.l.getBlockState(target).getBlock()==Blocks.COBBLESTONE_STAIRS,"Debug excavation failed to advance actual dirt step");pass(h,f);
 }
}
