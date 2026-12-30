package com.hkin.exiledsettlement.terrain;
import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.gametest.framework.*;
import net.minecraft.world.level.block.*;
import net.neoforged.neoforge.gametest.*;
import java.util.*;
@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_transfer029") @PrefixGameTestTemplate(false)
public final class TerrainTransfer029GameTests {
 @net.neoforged.bus.api.SubscribeEvent public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent e){if("transfer029".equals(System.getProperty("exiledsettlement.testSuite")))e.register(TerrainTransfer029GameTests.class);}
 private static final BlockPos A=new BlockPos(-17,80,-9),B=A.east(),C=B.east();
 private static TerrainProject project(){var p=new TerrainProject(UUID.randomUUID(),"Ordered multi-column carrier",A,List.of(
  new TerrainProject.Step(A,Blocks.DIRT.defaultBlockState(),Blocks.STONE.defaultBlockState()),new TerrainProject.Step(A,Blocks.AIR.defaultBlockState(),Blocks.DIRT.defaultBlockState()),new TerrainProject.Step(A,Blocks.COBBLESTONE.defaultBlockState(),Blocks.AIR.defaultBlockState()),
  new TerrainProject.Step(B,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState()),new TerrainProject.Step(B.above(),Blocks.COBBLESTONE_WALL.defaultBlockState(),Blocks.AIR.defaultBlockState()),new TerrainProject.Step(C,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState())));
  p.publicGround=true;p.finished.set(0);p.finished.set(3);p.groundSurfaces.addAll(List.of(A,B,C));return p;}
 private static TerrainProject clone(TerrainProject p){return TerrainProject.load(p.save());}
 private static void oldRetire(TerrainProject p,BlockPos at){for(int i=0;i<p.steps.size();i++)if(p.steps.get(i).position().getX()==at.getX()&&p.steps.get(i).position().getZ()==at.getZ()){if(p.steps.get(i).fill()&&p.finished.get(i)&&!p.abandoned.get(i))p.retiredPaid.set(i);p.abandon(i);}p.groundSurfaces.removeIf(q->q.getX()==at.getX()&&q.getZ()==at.getZ());p.heightSuperseded=p.groundSurfaces.isEmpty();}
 private static void oldTransfer(TerrainState s,TerrainProject p,BlockPos at){oldRetire(p,at);s.index(p);for(var step:p.steps)if(step.position().getX()==at.getX()&&step.position().getZ()==at.getZ())s.cells.remove(step.position(),p.id);}
 private static void pass(GameTestHelper h){System.out.println("TRANSFER029_PASS");h.succeed();}
 private static Object compiled(TerrainProject p){try{var f=TerrainProject.class.getDeclaredField("template");f.setAccessible(true);return f.get(p);}catch(ReflectiveOperationException e){throw new IllegalStateException(e);}}
 @GameTest(template="empty",timeoutTicks=200) public static void columnTransferMatchesLegacyStateAndPaidEvidence(GameTestHelper h){
  var p=project();var q=clone(p);var fast=new TerrainState();var old=new TerrainState();fast.index(p);old.index(q);
  for(var at:List.of(A,B,C)){fast.retireColumn(p,at);oldTransfer(old,q,at);h.assertTrue(p.save().equals(q.save()),"Retirement changes frozen steps, cursor or paid bits");h.assertTrue(fast.save().equals(old.save()),"Column transfer changes persisted history");h.assertTrue(fast.cells.equals(old.cells),"Cell ownership differs from old transfer");}
  h.assertTrue(p.steps.size()==6&&p.retiredPaid.get(0)&&!p.retiredPaid.get(2)&&p.retiredPaid.get(3),"Unpaid future replacement was paid or history discarded");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=200) public static void otherColumnKeepsNewerHeightAndDependencyOrder(GameTestHelper h){
  var s=new TerrainState();var p=project();var q=new TerrainProject(UUID.randomUUID(),"Later public goal",B.above(),List.of(new TerrainProject.Step(B.above(),Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState())));q.publicGround=true;q.groundSurfaces.add(B.above());var mother=UUID.randomUUID();p.dependencies.add(mother);q.dependencies.add(mother);s.index(p);s.index(q);
  var order=s.orderedDependents(mother).stream().map(v->v.id).toList();var owner=s.cells.get(B.above());s.retireColumn(p,A);
  h.assertTrue(s.publicPlane(B).equals(B.above())&&Objects.equals(owner,s.cells.get(B.above())),"Retiring A stole B's newer public goal/owner");h.assertTrue(s.orderedDependents(mother).stream().map(v->v.id).toList().equals(order),"Dependency publication order changed");h.assertTrue(s.projectsInColumn(A).stream().anyMatch(v->v==p),"Retired historical membership erased");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=200) public static void indexedColumnsKeepDuplicateTargetsSurfaceOrderAndAppends(GameTestHelper h){
  var p=project();var steps=new ArrayList<>(p.steps);for(int i=0;i<80;i++){var at=C.east(i+1);steps.add(new TerrainProject.Step(at,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState()));p.groundSurfaces.add(at);}p.steps=List.copyOf(steps);p.groundSurfaces.add(A.above(3));p.groundSurfaces.add(A.below(2));
  var expected=p.groundSurfaces.stream().filter(v->v.getX()!=A.getX()||v.getZ()!=A.getZ()).toList();h.assertTrue(p.indicesInColumn(A).equals(List.of(0,1,2)),"Duplicate ordered indices changed");h.assertTrue(p.columnPlacements(A).equals(p.template().placements().stream().filter(v->v.position().getX()==A.getX()&&v.position().getZ()==A.getZ()).toList()),"Column targets differ from full template");p.retireColumn(A);h.assertTrue(p.groundSurfaces.stream().toList().equals(expected),"Multi-height removal changed other surface iteration order");
  var extra=A.above(9);p.appendFoundationSupport(List.of(new TerrainProject.Step(extra,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState())));h.assertTrue(p.indicesInColumn(A).equals(List.of(0,1,2,p.steps.size()-1)),"Appended geometry did not refresh column bounds/index");p.recordFill(p.steps.size()-1,Blocks.COBBLESTONE.defaultBlockState());h.assertTrue(p.placementAt(extra).state().is(Blocks.COBBLESTONE),"Recorded actual material missing from point target");pass(h);
 }
 private static final class Reads extends AbstractList<TerrainProject.Step> implements RandomAccess {final List<TerrainProject.Step> values;long gets;Reads(List<TerrainProject.Step> v){values=v;}public int size(){return values.size();}public TerrainProject.Step get(int i){gets++;return values.get(i);}}
 @GameTest(template="empty",timeoutTicks=400) public static void largeRetirementDoesNotRescanCarrierOrCompileTemplates(GameTestHelper h){
  var steps=new ArrayList<TerrainProject.Step>();var p=new TerrainProject(UUID.randomUUID(),"Large old public carrier",A,List.of());p.publicGround=true;
  for(int n=0;n<4096;n++){var at=new BlockPos(n,80,12);steps.add(new TerrainProject.Step(at,Blocks.DIRT.defaultBlockState(),Blocks.STONE.defaultBlockState()));steps.add(new TerrainProject.Step(at.above(),Blocks.AIR.defaultBlockState(),Blocks.DIRT.defaultBlockState()));steps.add(new TerrainProject.Step(at.above(),Blocks.COBBLESTONE.defaultBlockState(),Blocks.AIR.defaultBlockState()));p.groundSurfaces.add(at);p.finished.set(n*3);}
  var reads=new Reads(List.copyOf(steps));p.steps=reads;var s=new TerrainState();s.index(p);p.indicesInColumn(new BlockPos(0,80,12));p.hasGroundSurfaceAtDifferentHeight(new BlockPos(0,81,12));reads.gets=0;
  for(int n=0;n<1000;n++)s.retireColumn(p,new BlockPos(n,80,12));
  h.assertTrue(reads.gets<100000,"Column transfer rescans the entire carrier: reads="+reads.gets);h.assertTrue(compiled(p)==null,"Transfer compiled a full template");h.assertTrue(p.steps.size()==12288&&p.retiredPaid.cardinality()==1000&&p.groundSurfaces.size()==3096,"Batch transfer lost history, surfaces or paid count");h.assertTrue(s.publicPlane(new BlockPos(4095,80,12)).equals(new BlockPos(4095,80,12)),"Untouched column lost public authority");System.out.println("TRANSFER029_BOUNDED reads="+reads.gets+" columns=1000 steps=12288");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=200) public static void derivedIndicesRebuildAfterSaveAndContinueTransfer(GameTestHelper h){
  var s=new TerrainState();var p=project();s.index(p);s.retireColumn(p,A);var loaded=new TerrainState();loaded.load(s.save());var q=loaded.projects.get(p.id);h.assertTrue(q!=null&&q.save().equals(p.save()),"Project NBT changed on reload");h.assertTrue(loaded.save().equals(s.save()),"Terrain history or public targets changed on reload");s.retireColumn(p,B);loaded.retireColumn(q,B);h.assertTrue(loaded.save().equals(s.save()),"Reloaded derived indices do not continue equivalent retirement");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=200) public static void externalGeometryAndSurfaceChangesUseCompleteSynchronization(GameTestHelper h){
  var s=new TerrainState();var p=project();s.index(p);var extra=C.east(3).above(7);p.appendFoundationSupport(List.of(new TerrainProject.Step(extra,Blocks.COBBLESTONE.defaultBlockState(),Blocks.AIR.defaultBlockState())));p.groundSurfaces.add(extra);var old=new TerrainState();var q=clone(p);old.index(q);s.retireColumn(p,A);oldTransfer(old,q,A);h.assertTrue(s.save().equals(old.save())&&s.cells.equals(old.cells),"External append/surface edits bypassed complete synchronization");h.assertTrue(extra.equals(s.publicPlane(extra)),"New unrelated surface was never indexed");
  var state=new TerrainState();var direct=project();direct.groundSurfaces.remove(A);state.index(direct);var baseline=new TerrainState();var reference=clone(direct);baseline.index(reference);direct.retireColumn(A);oldRetire(reference,A);state.retireColumn(direct,B);oldTransfer(baseline,reference,B);h.assertTrue(state.save().equals(baseline.save()),"Direct retirement without a surface bypassed later paid-evidence synchronization");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=200) public static void singleRailCheckDoesNotCompileWholeCarrier(GameTestHelper h)throws Exception{
  var l=h.getLevel();var core=h.absolutePos(new BlockPos(2,2,2));l.setBlock(core,com.hkin.exiledsettlement.registry.ModBlocks.SETTLEMENT_CORE.get().defaultBlockState(),2);var s=SettlementSavedData.get(l).createOrRecover(core,UUID.randomUUID(),"Rail handoff fixture").value();s.deactivate();var p=project();p.finished.set(4);s.terrain().index(p);
  var m=PublicGroundService.class.getDeclaredMethod("retireChangedRail",net.minecraft.server.level.ServerLevel.class,SettlementRecord.class,BlockPos.class,List.class);m.setAccessible(true);m.invoke(null,l,s,B,List.of(new TerrainProject.Step(B.above(),Blocks.AIR.defaultBlockState(),Blocks.COBBLESTONE_WALL.defaultBlockState())));
  h.assertTrue(p.abandoned.get(3)&&p.abandoned.get(4)&&p.retiredPaid.get(4),"Rail target/paid evidence not retired");h.assertTrue(compiled(p)==null,"Single rail check compiled unrelated columns");pass(h);
 }
}
