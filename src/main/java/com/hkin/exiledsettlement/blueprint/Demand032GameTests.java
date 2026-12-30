package com.hkin.exiledsettlement.blueprint;

import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.terrain.TerrainProject;
import com.hkin.exiledsettlement.terrain.TerrainState;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.*;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.neoforged.neoforge.gametest.*;
import java.util.*;
import java.lang.management.ManagementFactory;

@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_demand032") @PrefixGameTestTemplate(false)
public final class Demand032GameTests {
 @net.neoforged.bus.api.SubscribeEvent public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent e){if("demand032".equals(System.getProperty("exiledsettlement.testSuite")))e.register(Demand032GameTests.class);}
 private static SettlementRecord fixture(){return new SettlementRecord(UUID.randomUUID(),"Demand differential",new BlockPos(9300000,80,9300000),UUID.randomUUID());}
 private static TerrainProject project(int x,Block block,int count,UUID... dependencies){
  var steps=new ArrayList<TerrainProject.Step>();for(int i=0;i<count;i++)steps.add(new TerrainProject.Step(new BlockPos(x+i,75,0),block.defaultBlockState(),Blocks.AIR.defaultBlockState()));
  var p=new TerrainProject(UUID.randomUUID(),"Demand",new BlockPos(x,75,0),steps);p.dependencies.addAll(Arrays.asList(dependencies));return p;
 }
 private static void pass(GameTestHelper h){System.out.println("DEMAND032_PASS");h.succeed();}
 /** Frozen pre-change eager union, including the registered-own identity gate. */
 private static int oldQuery(SettlementRecord s,TerrainProject own,Item material){
  if(own==null)return 1;int need=0,limit=material.getDefaultMaxStackSize();var positions=new HashSet<BlockPos>();var related=new LinkedHashSet<TerrainProject>();
  if(s.terrain().projects.get(own.id)==own)related.add(own);for(var dependency:own.dependencies)related.addAll(s.terrain().dependingOn(dependency));
  for(var p:related){if(p.cancelled||p.completed||p!=own&&Collections.disjoint(p.dependencies,own.dependencies))continue;
   for(int i=p.cursor;i<p.steps.size();i++){var step=p.steps.get(i);if(!p.finished.get(i)&&!p.abandoned.get(i)&&step.fill()&&step.target().getBlock().asItem()==material&&positions.add(step.position())&&++need>=limit)return limit;}
  }return Math.max(1,need);
 }
 /** Independent complete history scan; never reads the dependency index. */
 private static int fullQuery(SettlementRecord s,TerrainProject own,Item material){
  if(own==null)return 1;var positions=new HashSet<BlockPos>();
  for(var p:s.terrain().projects.values())if(!p.cancelled&&!p.completed&&(p==own||!Collections.disjoint(p.dependencies,own.dependencies)))
   for(int i=p.cursor;i<p.steps.size();i++){var step=p.steps.get(i);if(!p.finished.get(i)&&!p.abandoned.get(i)&&step.fill()&&step.target().getBlock().asItem()==material)positions.add(step.position());}
  return Math.max(1,Math.min(material.getDefaultMaxStackSize(),positions.size()));
 }
 private static void compare(GameTestHelper h,SettlementRecord s,TerrainProject own,Item material){
  int value=ConstructionPlanService.relatedTerrainSupplyNeed(s,own,material);
  h.assertTrue(value==oldQuery(s,own,material)&&value==fullQuery(s,own,material),"Lazy demand differs from eager or complete-history oracle: "+material+" actual="+value);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void overlappingDependenciesAndDuplicatePositionsKeepLiveDemand(GameTestHelper h){
  var s=fixture();var a=UUID.randomUUID();var b=UUID.randomUUID();var own=project(-10,Blocks.DIRT,8,a,b);s.terrain().index(own);
  var first=project(-5,Blocks.DIRT,12,a,b);var second=project(4,Blocks.DIRT,9,b);var other=project(100,Blocks.DIRT,20,UUID.randomUUID());var stone=project(150,Blocks.STONE,8,a);for(var p:List.of(first,second,other,stone))s.terrain().index(p);
  for(int mode=0;mode<8;mode++){
   if(mode==1)first.finished.set(3);if(mode==2)first.abandoned.set(4);if(mode==3)first.cursor=6;if(mode==4)second.completed=true;if(mode==5)first.cancelled=true;if(mode==6)first.cancelled=false;
   if(mode==7){first.dependencies.clear();first.dependencies.add(a);own.dependencies.remove(a);own.dependencies.add(a);}
   for(var item:List.of(Items.DIRT,Items.STONE,Items.OAK_SIGN,Items.WHITE_SHULKER_BOX))compare(h,s,own,item);
  }
  first.dependencies.clear();compare(h,s,own,Items.DIRT);first.dependencies.add(b);compare(h,s,own,Items.DIRT);own.dependencies.clear();compare(h,s,own,Items.DIRT);
  own.dependencies.add(a);first.reopen(3);own.recordFill(0,Blocks.STONE.defaultBlockState());compare(h,s,own,Items.STONE);compare(h,s,own,Items.DIRT);pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void unregisteredOwnAndSameIdReplacementKeepIdentityGate(GameTestHelper h){
  var s=fixture();var a=UUID.randomUUID();var own=project(0,Blocks.DIRT,64,a);compare(h,s,own,Items.DIRT);
  var sibling=project(200,Blocks.DIRT,3,a);s.terrain().index(sibling);compare(h,s,own,Items.DIRT);h.assertTrue(ConstructionPlanService.relatedTerrainSupplyNeed(s,own,Items.DIRT)==3,"Unregistered own contributed its 64 blocks");
  var replacement=new TerrainProject(own.id,"Same ID different record",own.anchor,List.of(new TerrainProject.Step(new BlockPos(300,75,0),Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState())));replacement.dependencies.add(a);s.terrain().index(replacement);compare(h,s,own,Items.DIRT);compare(h,s,replacement,Items.DIRT);
  replacement.dependencies.clear();compare(h,s,own,Items.DIRT);s.terrain().index(own);compare(h,s,own,Items.DIRT);compare(h,s,null,Items.DIRT);pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void materialSpecificStackLimitsArePreserved(GameTestHelper h){
  for(var block:List.of(Blocks.OAK_SIGN,Blocks.WHITE_SHULKER_BOX,Blocks.DIRT)){
   var s=fixture();var a=UUID.randomUUID();var own=project(0,block,100,a);s.terrain().index(own);var item=block.asItem();compare(h,s,own,item);
   h.assertTrue(ConstructionPlanService.relatedTerrainSupplyNeed(s,own,item)==item.getDefaultMaxStackSize(),"Non-64 stack maximum changed");
   own.completed=true;compare(h,s,own,item);own.completed=false;own.cancelled=true;compare(h,s,own,item);
  }h.assertTrue(Items.OAK_SIGN.getDefaultMaxStackSize()==16&&Items.WHITE_SHULKER_BOX.getDefaultMaxStackSize()==1,"Non-64 fixture no longer exercises 16 and 1");pass(h);
 }
 private static final class ReadList extends AbstractList<TerrainProject> implements RandomAccess {
  final List<TerrainProject> values;long reads;ReadList(List<TerrainProject> values){this.values=values;}
  @Override public int size(){return values.size();}@Override public TerrainProject get(int index){reads++;return values.get(index);}
 }
 @GameTest(template="empty",timeoutTicks=100) public static void fullOwnStackDoesNotTraverseSiblingHistory(GameTestHelper h)throws Exception{
  var s=fixture();var a=UUID.randomUUID();var b=UUID.randomUUID();var own=project(0,Blocks.DIRT,64,a,b);s.terrain().index(own);
  for(int i=0;i<300;i++)s.terrain().index(project(1000+i,Blocks.DIRT,1,a,b));
  var first=new ReadList(s.terrain().dependingOn(a));var second=new ReadList(s.terrain().dependingOn(b));
  var field=TerrainState.class.getDeclaredField("dependencySnapshots");field.setAccessible(true);@SuppressWarnings("unchecked") var cache=(Map<UUID,List<TerrainProject>>)field.get(s.terrain());cache.put(a,first);cache.put(b,second);
  h.assertTrue(oldQuery(s,own,Items.DIRT)==64&&first.reads>=300&&second.reads>=300,"Legacy oracle did not visit the full sibling lists");first.reads=0;second.reads=0;
  h.assertTrue(ConstructionPlanService.relatedTerrainSupplyNeed(s,own,Items.DIRT)==64&&first.reads==0&&second.reads==0,"Full own stack still traversed siblings");
  own.finished.set(0);h.assertTrue(ConstructionPlanService.relatedTerrainSupplyNeed(s,own,Items.DIRT)==64&&first.reads<=2&&second.reads==0,"One missing block traversed unused sibling history");pass(h);
 }
 private static volatile int sink;
 @GameTest(template="empty",timeoutTicks=200) public static void largeCompletedHistoryAllocationBenchmark(GameTestHelper h){
  var s=fixture();var a=UUID.randomUUID();var b=UUID.randomUUID();var own=project(0,Blocks.DIRT,64,a,b);s.terrain().index(own);
  for(int i=0;i<10000;i++){var p=project(i+1000,Blocks.DIRT,1,a,b);p.completed=true;s.terrain().index(p);}s.terrain().dependingOn(a);s.terrain().dependingOn(b);
  compare(h,s,own,Items.DIRT);for(int i=0;i<16;i++){sink+=oldQuery(s,own,Items.DIRT);sink+=ConstructionPlanService.relatedTerrainSupplyNeed(s,own,Items.DIRT);}
  var bean=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();h.assertTrue(bean.isThreadAllocatedMemorySupported(),"Allocation counter unavailable");bean.setThreadAllocatedMemoryEnabled(true);long tid=Thread.currentThread().threadId();int n=64;
  long bytes=bean.getThreadAllocatedBytes(tid),start=System.nanoTime();for(int i=0;i<n;i++)sink+=oldQuery(s,own,Items.DIRT);long oldNs=System.nanoTime()-start,oldBytes=bean.getThreadAllocatedBytes(tid)-bytes;
  bytes=bean.getThreadAllocatedBytes(tid);start=System.nanoTime();for(int i=0;i<n;i++)sink+=ConstructionPlanService.relatedTerrainSupplyNeed(s,own,Items.DIRT);long newNs=System.nanoTime()-start,newBytes=bean.getThreadAllocatedBytes(tid)-bytes;
  h.assertTrue(newBytes<oldBytes/8,"Lazy query still allocates the old complete sibling union");h.assertTrue(s.terrain().projects.size()==10001&&own.finished.isEmpty(),"Query changed history or completion");compare(h,s,own,Items.DIRT);
  System.out.println("DEMAND032_BENCH projects=10001 queries="+n+" oldBytes="+oldBytes+" newBytes="+newBytes+" oldNs="+oldNs+" newNs="+newNs);pass(h);
 }
}
