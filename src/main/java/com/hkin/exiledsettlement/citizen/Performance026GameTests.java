package com.hkin.exiledsettlement.citizen;
import com.hkin.exiledsettlement.settlement.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.terrain.*;
import net.minecraft.core.*;
import net.minecraft.gametest.framework.*;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.*;
import java.util.*;
import java.lang.reflect.*;
import java.util.function.Predicate;
import static com.hkin.exiledsettlement.building.MobRecoveryState.Status.*;

@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_perf026") @PrefixGameTestTemplate(false)
public final class Performance026GameTests{
 @net.neoforged.bus.api.SubscribeEvent public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent e){if("perf026".equals(System.getProperty("exiledsettlement.testSuite")))e.register(Performance026GameTests.class);}
 private static void pass(GameTestHelper h){System.out.println("PERF026_PASS");h.succeed();}
 private static SettlementRecord fixture(){var s=new SettlementRecord(UUID.randomUUID(),"Pure query",new BlockPos(1200000,90,1200000),UUID.randomUUID());s.deactivate();return s;}
 private static final Method TOOL=method(CitizenEquipmentService.class,"bestTool",CitizenRecord.class,Predicate.class);
 private static Method method(Class<?> c,String n,Class<?>...args){try{var m=c.getDeclaredMethod(n,args);m.setAccessible(true);return m;}catch(Exception e){throw new IllegalStateException(e);}}
 private static int newTool(CitizenRecord c,Predicate<ItemStack> match){try{return (int)TOOL.invoke(null,c,match);}catch(Exception e){throw new IllegalStateException(e);}}
 private static int oldTool(CitizenRecord c,Predicate<ItemStack> match){int best=-1;double speed=0;for(int i=0;i<c.inventory().size();i++){var stack=c.inventoryItem(i);if(!stack.isEmpty()&&match.test(stack)&&CitizenToolSpeed.multiplier(stack)>speed){best=i;speed=CitizenToolSpeed.multiplier(stack);}}return best;}
 private static void kit(CitizenRecord c){for(var item:List.of(Items.WOODEN_AXE,Items.STONE_AXE,Items.IRON_AXE,Items.GOLDEN_AXE,Items.DIAMOND_AXE,Items.NETHERITE_AXE,Items.NETHERITE_AXE,Items.IRON_PICKAXE,Items.GOLDEN_PICKAXE,Items.WOODEN_HOE,Items.SHEARS,Items.FISHING_ROD,Items.BOW,Items.ARROW,Items.BREAD,Items.DIRT)){var stack=new ItemStack(item);if(stack.isDamageableItem())stack.setDamageValue(Math.min(3,stack.getMaxDamage()-1));c.insertIntoInventory(stack);}}
 @GameTest(template="empty",timeoutTicks=100)
 public static void toolSelectionMatchesOriginalAndKeepsDefensiveInventoryAndTies(GameTestHelper h){
  var c=fixture().citizens().iterator().next();kit(c);var before=c.save(h.getLevel().registryAccess());
  List<Predicate<ItemStack>> matches=List.of(s->s.getItem() instanceof AxeItem,s->s.getItem() instanceof PickaxeItem,s->s.getItem() instanceof HoeItem,s->s.is(Items.SHEARS),s->s.is(Items.ARROW),s->s.is(Items.DIAMOND));
  for(var match:matches)h.assertTrue(newTool(c,match)==oldTool(c,match),"Tool/slot/tie result changed");
  h.assertTrue(before.equals(c.save(h.getLevel().registryAccess())),"Tool query mutated saved backpack or task");
  var copy=c.inventory();copy.stream().filter(s->!s.isEmpty()).findFirst().orElseThrow().setCount(0);h.assertTrue(before.equals(c.save(h.getLevel().registryAccess())),"Backpack copy escaped live state");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=160)
 public static void toolQueryAllocationComparisonUsesSameAnswers(GameTestHelper h){
  var c=fixture().citizens().iterator().next();kit(c);Predicate<ItemStack> match=s->s.getItem() instanceof AxeItem;var memory=(com.sun.management.ThreadMXBean)java.lang.management.ManagementFactory.getThreadMXBean();h.assertTrue(memory.isThreadAllocatedMemorySupported(),"Allocation observation unavailable");memory.setThreadAllocatedMemoryEnabled(true);long thread=Thread.currentThread().threadId();
  for(int i=0;i<128;i++){oldTool(c,match);newTool(c,match);}long[] times=new long[2],bytes=new long[2];int[] answers=new int[2];
  for(int mode=0;mode<2;mode++){long startBytes=memory.getThreadAllocatedBytes(thread),start=System.nanoTime();for(int i=0;i<256;i++)answers[mode]+=mode==0?oldTool(c,match):newTool(c,match);times[mode]=System.nanoTime()-start;bytes[mode]=memory.getThreadAllocatedBytes(thread)-startBytes;}
  h.assertTrue(answers[0]==answers[1],"Allocation fixture selected a different tool");System.out.println("PERF026_TOOLS queries=256 oldNanos="+times[0]+" newNanos="+times[1]+" oldBytes="+bytes[0]+" newBytes="+bytes[1]);pass(h);
 }
 @GameTest(template="empty",timeoutTicks=160)
 public static void completedEscapeAdvisoriesKeepOrderOwnershipReplacementAndSave(GameTestHelper h){
  var s=fixture();var owner=s.citizens().iterator().next();var ids=new ArrayList<TerrainProject>();
  for(int i=0;i<1200;i++){var at=s.corePosition().east(i+1);var p=new TerrainProject(UUID.randomUUID(),"Retained history",at,List.of(new TerrainProject.Step(at,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState())));p.completed=true;p.mark(0);if(i==10||i==900){p.escapeFor=at;p.escapingCitizen=owner.id();ids.add(p);}s.terrain().index(p);}
  UUID dependency=UUID.randomUUID();ids.get(1).dependencies.add(dependency);ids.get(0).dependencies.add(dependency);
  h.assertTrue(s.terrain().orderedDependents(dependency).equals(ids),"Late dependency insertion reordered manual worker preparation");
  var old=s.terrain().projects.values().stream().filter(p->p.escapingCitizen!=null).toList();h.assertTrue(s.terrain().advisoryEscapes().equals(old)&&old.equals(ids),"Advisory history lost completed cuts or order");
  ids.getFirst().cancelled=true;h.assertTrue(s.terrain().advisoryEscapes().size()==2,"Index hid a live cancellation change from caller filtering");
  var replaced=new TerrainProject(ids.getFirst().id,"No escape",ids.getFirst().anchor,ids.getFirst().steps);s.terrain().index(replaced);h.assertTrue(s.terrain().advisoryEscapes().equals(List.of(ids.get(1))),"Replaced purpose remained indexed");
  var saved=s.terrain().save();var loaded=new TerrainState();loaded.load(saved);h.assertTrue(loaded.projects.size()==1200&&loaded.advisoryEscapes().size()==1&&loaded.save().equals(saved),"Purpose index changed persistent history");pass(h);
 }
 private static MobRecoveryState.Incident incident(SettlementRecord s,int i,MobRecoveryState.Status status){var e=new MobRecoveryState.Incident(UUID.randomUUID(),UUID.randomUUID(),"creeper",0);var c=new MobRecoveryState.Cell(s.corePosition().east(12+i),Blocks.DIRT.defaultBlockState());c.status(status);c.damaged=Blocks.AIR.defaultBlockState();c.scopeChecked=true;s.mobRecovery().add(e,c);s.mobRecovery().incidents.put(e.id,e);s.mobRecovery().index(e,c);return e;}
 @GameTest(template="empty",timeoutTicks=100)
 public static void surfaceColumnIndexPreservesMutationOrderAndSavedPayment(GameTestHelper h){
  var at=new BlockPos(-1200000,74,1200000);var p=new TerrainProject(UUID.randomUUID(),"Large paid carrier",at,List.of(new TerrainProject.Step(at,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState()),new TerrainProject.Step(at.east(),Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState())));p.publicGround=true;p.mark(0);p.mark(1);
  var old=new LinkedHashSet<BlockPos>();for(int i=0;i<1600;i++)old.add(at.offset(i%40,i%3,i/40));p.groundSurfaces.addAll(old);
  Runnable compare=()->{h.assertTrue(new ArrayList<>(p.groundSurfaces).equals(new ArrayList<>(old)),"Surface iteration order or membership changed");for(int i=0;i<60;i++){var q=at.offset(i%40,i%4,i/40);boolean expected=old.stream().anyMatch(v->v.getX()==q.getX()&&v.getZ()==q.getZ()&&v.getY()!=q.getY());h.assertTrue(p.hasGroundSurfaceAtDifferentHeight(q)==expected,"Indexed surface height predicate differs from original scan");}};
  compare.run();p.groundSurfaces.add(at.above(8));old.add(at.above(8));compare.run();p.groundSurfaces.remove(at.above(8));old.remove(at.above(8));p.groundSurfaces.add(at.above(9));old.add(at.above(9));compare.run();
  var a=p.groundSurfaces.iterator();var b=old.iterator();a.next();b.next();a.remove();b.remove();compare.run();
  p.groundSurfaces.removeIf(q->q.getX()%7==0);old.removeIf(q->q.getX()%7==0);compare.run();
  var keep=new LinkedHashSet<>(old.stream().limit(90).toList());p.groundSurfaces.retainAll(keep);old.retainAll(keep);compare.run();
  var remove=old.stream().limit(35).toList();p.groundSurfaces.removeAll(remove);old.removeAll(remove);compare.run();
  var saved=p.save();var loaded=TerrainProject.load(saved);h.assertTrue(loaded!=null&&loaded.save().equals(saved),"Derived column index altered saved order, steps or payment");
  for(var q:old)h.assertTrue(loaded.hasGroundSurfaceAtDifferentHeight(q)==p.hasGroundSurfaceAtDifferentHeight(q),"Loaded surface index differs");
  p.groundSurfaces.clear();old.clear();compare.run();p.groundSurfaces.addAll(List.of(at,at.east()));old.addAll(List.of(at,at.east()));compare.run();
  p.retireColumn(at);old.remove(at);compare.run();h.assertTrue(p.retiredPaid.get(0)&&!p.retiredPaid.get(1)&&!p.abandoned.get(1),"Column retirement lost paid evidence or abandoned a neighbouring column");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100)
 public static void archivedRecoveryRecordsRemainButOfferNoWork(GameTestHelper h){
  var s=fixture();for(int i=0;i<177;i++)incident(s,i,StatusCycle(i));var c=s.citizens().iterator().next();var before=s.mobRecovery().save();var bag=c.save(h.getLevel().registryAccess());
  h.assertTrue(MobRecoveryService.candidate(h.getLevel(),s,c,Set.of())==null&&s.mobRecovery().save().equals(before)&&c.save(h.getLevel().registryAccess()).equals(bag),"Archived query invented work, consumed stock or deleted history");pass(h);
 }
 private static MobRecoveryState.Status StatusCycle(int i){return switch(i%4){case 0->DONE;case 1->UNCHANGED;case 2->CONFLICT;default->SKIPPED;};}
 @GameTest(template="empty",timeoutTicks=100)
 public static void recoveryTwoSeatsAndExistingWorkerExceptionStayLiveWithinTick(GameTestHelper h){
  var s=fixture();incident(s,1,DONE);var e=incident(s,2,PENDING);var people=new ArrayList<>(s.citizens());var at=e.cells.keySet().iterator().next();
  for(int i=0;i<2;i++)h.assertTrue(people.get(i).startRepair(e.id,at),"Repair fixture did not acquire its job");
  var cell=e.cells.get(at);h.assertTrue(!h.getLevel().hasChunkAt(at),"Expected unloaded pure fixture");
  MobRecoveryService.candidate(h.getLevel(),s,people.get(2),Set.of());h.assertTrue(cell.reason.isEmpty(),"Third worker bypassed two seats");
  MobRecoveryService.candidate(h.getLevel(),s,people.get(0),Set.of());h.assertTrue(cell.reason.equals("RECOVERY_UNLOADED"),"Existing assigned worker was rejected by seat limit");
  cell.reason="";people.get(1).clearWork();MobRecoveryService.candidate(h.getLevel(),s,people.get(2),Set.of());h.assertTrue(cell.reason.equals("RECOVERY_UNLOADED"),"Same-tick released seat used a stale count");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=160)
 public static void archivedRecoveryComparisonKeepsExactNullResult(GameTestHelper h){
  var s=fixture();while(s.citizens().size()<256)s.addMigrant();for(int i=0;i<177;i++)incident(s,i,DONE);var c=s.citizens().iterator().next();long[] times=new long[2];
  for(int mode=0;mode<2;mode++){long start=System.nanoTime();for(int loop=0;loop<16;loop++){if(mode==0){for(var e:s.mobRecovery().incidents.values()){if(WorkTaskService.assigned(s,e.id)>=2&&MobRecoveryService.task(s,c)!=e)continue;h.assertTrue(e.cells.values().stream().noneMatch(v->v.status()==PENDING),"Oracle incident gained work");}}else h.assertTrue(MobRecoveryService.candidate(h.getLevel(),s,c,Set.of())==null,"New query offered archived work");}times[mode]=System.nanoTime()-start;}
  h.assertTrue(s.mobRecovery().incidents.size()==177,"History lost");System.out.println("PERF026_RECOVERY population=256 archived=177 queries=16 oldNanos="+times[0]+" newNanos="+times[1]);pass(h);
 }

 @GameTest(template="empty",timeoutTicks=120)
 public static void singleTargetMatchesCompiledTemplateAfterLiveEdits(GameTestHelper h){
  var at=new BlockPos(0,80,0);var steps=new ArrayList<TerrainProject.Step>();for(int i=0;i<900;i++)steps.add(new TerrainProject.Step(at.east(i),Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState()));
  steps.add(new TerrainProject.Step(at,Blocks.AIR.defaultBlockState(),Blocks.DIRT.defaultBlockState()));steps.add(new TerrainProject.Step(at,Blocks.STONE.defaultBlockState(),Blocks.AIR.defaultBlockState()));
  var p=new TerrainProject(UUID.randomUUID(),"Single target oracle",at,steps);
  Runnable compare=()->{var all=p.template();for(var pos:List.of(at,at.east(899),at.east(950),at.below()))h.assertTrue(Objects.equals(p.placementAt(pos),all.placementAt(pos)),"Final target differs from full compiler at "+pos);};
  compare.run();p.abandon(901);compare.run();p.recordFill(900,Blocks.COBBLESTONE.defaultBlockState());compare.run();p.abandon(900);compare.run();
  p.appendFoundationSupport(List.of(new TerrainProject.Step(at.east(950),Blocks.COBBLESTONE.defaultBlockState(),Blocks.AIR.defaultBlockState())));compare.run();
  p.restorePlanningProgress(0,new BitSet(),new BitSet());compare.run();var before=p.save();p.placementAt(at);h.assertTrue(p.save().equals(before),"Single target query altered payment/progress");
  var collisions=List.of(new BlockPos(31,0,0),new BlockPos(0,1,0),new BlockPos(-31,2,0),new BlockPos(-29999999,-64,29999999),new BlockPos(29999999,255,-29999999));
  p.appendFoundationSupport(collisions.stream().map(pos->new TerrainProject.Step(pos,Blocks.STONE.defaultBlockState(),Blocks.AIR.defaultBlockState())).toList());
  for(var pos:collisions)h.assertTrue(p.indices(pos).equals(java.util.stream.IntStream.range(0,p.steps.size()).filter(i->p.steps.get(i).position().equals(pos)).boxed().toList()),"Position index merged distinct/colliding coordinates");
  var cells=new ArrayList<>(collisions);cells.add(collisions.getFirst());var route=new com.hkin.exiledsettlement.road.AutoRoadState.Route(UUID.randomUUID(),at,List.copyOf(cells));
  for(var pos:collisions)h.assertTrue(route.cellIndex(pos)==cells.indexOf(pos),"Road index changed first duplicate or colliding coordinate");h.assertTrue(route.cellIndex(null)==-1&&!route.containsCell(at.below()),"Road index changed absent/null result");
  route.cells=List.of(at);h.assertTrue(route.cellIndex(at)==0&&route.cellIndex(collisions.getFirst())==-1,"Road geometry replacement retained stale index");pass(h);
 }
 @GameTest(template="empty",batch="school026",timeoutTicks=2000)
 public static void distantTeacherWalksToCoveredSchoolBeforeAnyExperience(GameTestHelper h){
  var l=h.getLevel();var origin=new BlockPos(1210000,0,1210000);var chunks=new ArrayList<net.minecraft.world.level.ChunkPos>();
  for(int x=-1;x<=5;x++)for(int z=-1;z<=1;z++){var cp=new net.minecraft.world.level.ChunkPos(origin.offset(x*16,0,z*16));if(!l.getForcedChunks().contains(cp.toLong())){l.setChunkForced(cp.x,cp.z,true);chunks.add(cp);}l.getChunk(cp.x,cp.z);}
  for(var p:BlockPos.betweenClosed(origin.offset(-2,-1,-2),origin.offset(78,4,6)))l.setBlock(p,p.getY()<0?Blocks.STONE.defaultBlockState():Blocks.AIR.defaultBlockState(),2);
  var s=fixture();var teacher=s.citizens().iterator().next();var station=origin.east(70);var school=s.addBuilding(BuildingType.SCHOOL,station,Direction.WEST,station.offset(-1,-1,-1),station.offset(4,4,4),0,2);
  for(var p:BlockPos.betweenClosed(station.offset(-1,3,-1),station.offset(4,3,4)))l.setBlock(p,Blocks.OAK_PLANKS.defaultBlockState(),2);
  school.updateFunction(true,BuildingStatus.OPERATIONAL,1,List.of(station));school.setWorkerTarget(1,school.configurationRevision());teacher.assignProfession(CitizenProfession.TEACHER,school.id());h.assertTrue(school.workerTarget()>0,"Teacher fixture has no seat");
  var actor=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(l);actor.moveTo(origin.getX()+.5,0,origin.getZ()+.5,0,0);actor.setInvulnerable(true);actor.setOnGround(true);l.addFreshEntity(actor);
  boolean[] finished={false};long[] arrived={-1};double[] walked={0};var last=new net.minecraft.world.phys.Vec3[]{actor.position()};
  Runnable cleanup=()->{if(finished[0])return;finished[0]=true;actor.discard();for(var cp:chunks)l.setChunkForced(cp.x,cp.z,false);};h.runAtTickTime(1999,cleanup);
  h.onEachTick(()->{if(finished[0])return;l.setDayTime(6000);double distance=actor.position().distanceTo(last[0]);walked[0]+=distance;last[0]=actor.position();h.assertTrue(distance<2,"Teacher teleported during route");if(h.getTick()%8!=0)return;
   TeachingService.work(l,new SettlementSavedData(),s,teacher,actor);
   boolean atSchool=TeachingService.isTeaching(l,s,teacher,actor);if(atSchool&&arrived[0]<0)arrived[0]=l.getGameTime();
   if(arrived[0]<0)h.assertTrue(teacher.professionExperience().teachingTicks()==0&&teacher.professionExperience().pointsToday()==0,"Remote teaching credited travel time");
   if(teacher.professionExperience().pointsToday()>0){h.assertTrue(arrived[0]>=0&&atSchool&&walked[0]>65&&!actor.isNoAi(),"Teacher did not walk and teach at school");h.assertTrue(s.citizens().stream().mapToInt(c->c.professionExperience().experience(c.profession())).sum()>0,"No actual education output");System.out.println("PERF026_SCHOOL walked="+walked[0]+" teachingTicks="+(l.getGameTime()-arrived[0]));cleanup.run();pass(h);}
  });
 }

 private static List<BlockPos> grove(GameTestHelper h,int offset){
  var l=h.getLevel();var at=new BlockPos(1220000+offset,0,1220000);for(int x=-1;x<=1;x++)for(int z=-1;z<=1;z++){var cp=new net.minecraft.world.level.ChunkPos(at.offset(x*16,0,z*16));l.getChunk(cp.x,cp.z);}
  for(var p:BlockPos.betweenClosed(at.offset(-3,-1,-3),at.offset(9,8,3)))l.setBlock(p,p.getY()<0?Blocks.DIRT.defaultBlockState():Blocks.AIR.defaultBlockState(),2);
  for(int x:List.of(0,5)){for(int y=0;y<5;y++)l.setBlock(at.offset(x,y,0),Blocks.OAK_LOG.defaultBlockState(),2);for(var p:BlockPos.betweenClosed(at.offset(x-2,3,-2),at.offset(x+2,6,2)))if(!l.getBlockState(p).is(Blocks.OAK_LOG))l.setBlock(p,Blocks.OAK_LEAVES.defaultBlockState(),2);}
  return BlockPos.betweenClosedStream(at.offset(-2,0,-2),at.offset(7,6,2)).map(BlockPos::immutable).toList();
 }
 private static void equalTree(GameTestHelper h,net.minecraft.server.level.ServerLevel l,BlockPos p){
  var a=TreeSurvey.inspect(l,p);var b=TreeSurvey026Oracle.inspect(l,p);
  h.assertTrue(a.kind().name().equals(b.kind().name())&&Objects.equals(a.root(),b.root())&&a.parts().equals(b.parts())&&a.reason().equals(b.reason()),"Cached tree identity/parts differ from old algorithm at "+p);
 }
 @GameTest(template="empty",batch="trees026",timeoutTicks=160)
 public static void treeAliasReuseKeepsOriginalIdentityThroughEditsAndNextTick(GameTestHelper h){
  var l=h.getLevel();var positions=grove(h,0);TreeSurvey.invalidate(l);TreeSurvey026Oracle.invalidate(l);
  var input=new LinkedHashSet<>(positions);for(int round=0;round<3;round++){for(var p:positions)equalTree(h,l,p);h.assertTrue(TreeSurvey.claimed(l,input).equals(TreeSurvey026Oracle.claimed(l,input)),"Claimed tree union differs");}
  var log=positions.stream().filter(p->l.getBlockState(p).is(Blocks.OAK_LOG)).findFirst().orElseThrow();l.removeBlock(log,false);equalTree(h,l,log);
  var leaf=positions.stream().filter(p->l.getBlockState(p).is(Blocks.OAK_LEAVES)).findFirst().orElseThrow();l.setBlock(leaf,Blocks.OAK_LEAVES.defaultBlockState().setValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT,true),2);equalTree(h,l,leaf);
  h.runAfterDelay(1,()->{for(var p:positions)equalTree(h,l,p);h.assertTrue(TreeSurvey.claimed(l,input).equals(TreeSurvey026Oracle.claimed(l,input)),"Next-tick changed tree retained stale aliases");pass(h);});
 }
 @GameTest(template="empty",batch="trees026",timeoutTicks=160)
 public static void repeatedTreeClaimsKeepWorldAndOriginalAnswers(GameTestHelper h){
  var l=h.getLevel();var positions=grove(h,80);TreeSurvey.invalidate(l);TreeSurvey026Oracle.invalidate(l);var input=new LinkedHashSet<>(positions);var world=new HashMap<BlockPos,net.minecraft.world.level.block.state.BlockState>();positions.forEach(p->world.put(p,l.getBlockState(p)));
  var a=TreeSurvey.claimed(l,input);var b=TreeSurvey026Oracle.claimed(l,input);h.assertTrue(a.equals(b),"Tree claims changed before timing");long[] times=new long[2];
  for(int mode=0;mode<2;mode++){long start=System.nanoTime();for(int i=0;i<24;i++)h.assertTrue((mode==0?TreeSurvey026Oracle.claimed(l,input):TreeSurvey.claimed(l,input)).equals(a),"Repeated claim changed answer");times[mode]=System.nanoTime()-start;}
  h.assertTrue(world.entrySet().stream().allMatch(e->l.getBlockState(e.getKey()).equals(e.getValue())),"Claim query changed tree/world");System.out.println("PERF026_TREES inputs="+input.size()+" expanded="+a.size()+" queries=24 oldNanos="+times[0]+" newNanos="+times[1]);pass(h);
 }

 @GameTest(template="empty",batch="trees026",timeoutTicks=160)
 public static void planningClaimViewKeepsRawClaimsAndRefreshesAfterMutationAndNextTick(GameTestHelper h){
  var l=h.getLevel();var positions=grove(h,160);TreeSurvey.invalidate(l);TreeSurvey026Oracle.invalidate(l);
  var logs=positions.stream().filter(p->l.getBlockState(p).is(Blocks.OAK_LOG)&&l.getBlockState(p.below()).is(Blocks.DIRT)).toList();h.assertTrue(logs.size()==2,"Expected two real separate rooted trees");
  var input=new LinkedHashSet<BlockPos>();input.add(logs.getFirst());var view=TreeSurvey.claimsForPlanningPass(l,input);
  var a=TreeSurvey.claimed(l,view);h.assertTrue(a.equals(TreeSurvey026Oracle.claimed(l,input))&&a.size()>input.size()&&view.equals(input)&&!view.contains(logs.getFirst().above()),"Prepared view changed raw claims or failed whole-tree expansion");
  for(int i=0;i<24;i++)h.assertTrue(TreeSurvey.claimed(l,view).equals(TreeSurvey026Oracle.claimed(l,input)),"Read-only candidate traversal changed claimed tree set");
  input.add(logs.getLast());h.assertTrue(view.contains(logs.getLast())&&TreeSurvey.claimed(l,view).equals(TreeSurvey026Oracle.claimed(l,input)),"Changed live claims reused stale snapshot");
  l.removeBlock(logs.getFirst().above(2),false);TreeSurvey.invalidate(l);TreeSurvey026Oracle.invalidate(l);
  h.assertTrue(TreeSurvey.claimed(l,view).equals(TreeSurvey026Oracle.claimed(l,input)),"Explicit world/tree invalidation retained stale snapshot");
  var tracked=TreeSurvey.mutableClaims();tracked.addAll(input);var trackedView=TreeSurvey.claimsForPlanningPass(l,tracked);h.assertTrue(TreeSurvey.claimed(l,trackedView).equals(TreeSurvey026Oracle.claimed(l,tracked)),"Tracked claims changed expansion");
  tracked.remove(logs.getFirst());tracked.add(logs.getFirst().above());h.assertTrue(TreeSurvey.claimed(l,trackedView).equals(TreeSurvey026Oracle.claimed(l,tracked)),"Same-size mutation retained stale dispatch occupancy");
  var it=tracked.iterator();var removed=it.next();it.remove();h.assertTrue(!trackedView.contains(removed)&&TreeSurvey.claimed(l,trackedView).equals(TreeSurvey026Oracle.claimed(l,tracked)),"Iterator removal lost mutation stamp");
  tracked.clear();h.assertTrue(trackedView.isEmpty()&&TreeSurvey.claimed(l,trackedView).isEmpty(),"Cleared dispatch occupancy stayed claimed");
  var leaf=positions.stream().filter(p->l.getBlockState(p).is(Blocks.OAK_LEAVES)).findFirst().orElseThrow();l.setBlock(leaf,Blocks.OAK_LEAVES.defaultBlockState().setValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT,true),2);
  h.runAfterDelay(1,()->{h.assertTrue(TreeSurvey.claimed(l,view).equals(TreeSurvey026Oracle.claimed(l,input)),"Planning view crossed tick with stale tree geometry");pass(h);});
 }

 @GameTest(template="empty",batch="dispatch026",timeoutTicks=100)
 public static void idleDispatchBudgetKeepsWorkAndCargoAndGivesQueuedWorkersTurns(GameTestHelper h){
  var l=h.getLevel();var s=fixture();var people=new ArrayList<>(s.citizens());var a=people.get(0);var b=people.get(1);var c=people.get(2);for(var worker:List.of(a,b,c))worker.assignProfession(CitizenProfession.WORKER,null);
  var active=people.get(3);active.startTask(CitizenWorkState.TO_ROAD,s.corePosition().east(),null,null);active.insertIntoInventory(new ItemStack(Items.COBBLESTONE,7));var saved=active.save(l.registryAccess());
  h.assertTrue(WorkerDispatchBudget.begin(l,active)==null&&active.save(l.registryAccess()).equals(saved),"Admission touched active task/cargo");
  try(var turn=WorkerDispatchBudget.begin(l,a)){h.assertTrue(turn!=null,"First idle worker had no turn");}
  WorkerDispatchBudget.charge(l,WorkerDispatchBudget.NANOS_PER_TICK);
  h.assertTrue(WorkerDispatchBudget.begin(l,b)==null&&WorkerDispatchBudget.begin(l,c)==null,"Spent ordinary dispatch slice was bypassed");
  h.runAfterDelay(1,()->{
   h.assertTrue(WorkerDispatchBudget.begin(l,a)==null,"Previously served worker overtook queued workers");
   try(var turn=WorkerDispatchBudget.begin(l,b)){h.assertTrue(turn!=null,"Queued worker did not receive next real tick");}
   WorkerDispatchBudget.charge(l,WorkerDispatchBudget.NANOS_PER_TICK);h.assertTrue(WorkerDispatchBudget.begin(l,c)==null,"Second spent slice was bypassed");
   h.runAfterDelay(1,()->{try(var turn=WorkerDispatchBudget.begin(l,c)){h.assertTrue(turn!=null,"Last queued worker starved");}h.assertTrue(active.save(l.registryAccess()).equals(saved)&&a.workState()==CitizenWorkState.IDLE&&b.workState()==CitizenWorkState.IDLE&&c.workState()==CitizenWorkState.IDLE,"Admission invented completion, changed jobs or consumed stock");pass(h);});
  });
 }
}
