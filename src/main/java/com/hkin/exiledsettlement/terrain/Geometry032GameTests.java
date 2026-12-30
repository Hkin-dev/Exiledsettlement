package com.hkin.exiledsettlement.terrain;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.*;
import net.minecraft.nbt.*;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.*;
import java.io.*;
import java.util.*;

@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_geometry032") @PrefixGameTestTemplate(false)
public final class Geometry032GameTests {
 @net.neoforged.bus.api.SubscribeEvent public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent e){if("geometry032".equals(System.getProperty("exiledsettlement.testSuite")))e.register(Geometry032GameTests.class);}
 private static TerrainProject.Step step(BlockPos at){return new TerrainProject.Step(at,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState());}
 private static TerrainProject project(List<TerrainProject.Step> steps){return new TerrainProject(UUID.randomUUID(),"geometry",new BlockPos(-30,70,41),steps);}
 private static TerrainProject project(){return project(List.of(step(new BlockPos(-31,69,41)),step(new BlockPos(-30,69,41))));}
 private static void pass(GameTestHelper h){System.out.println("GEOMETRY032_PASS");h.succeed();}
 private static void rejects(GameTestHelper h,Runnable operation,String label){boolean rejected=false;try{operation.run();}catch(UnsupportedOperationException expected){rejected=true;}h.assertTrue(rejected,"Owned geometry accepted mutation: "+label);}
 /** Read the actual cached record through the unchanged compressed-NBT wire format. */
 private static CompoundTag cached(GameTestHelper h,TerrainProjectPages.Cache cache,TerrainProject p){
  var envelope=new CompoundTag();cache.save(envelope,List.of(p));var pages=envelope.getList("ProjectPages",Tag.TAG_COMPOUND);
  h.assertTrue(envelope.getInt("ProjectCount")==1&&pages.size()==1&&pages.getCompound(0).getInt("Count")==1,"Incomplete cached geometry fixture");
  try(var input=new ByteArrayInputStream(pages.getCompound(0).getByteArray("Data"))){
   var result=NbtIo.readCompressed(input,NbtAccounter.create(128L*1024*1024)).getList("Projects",Tag.TAG_COMPOUND).getCompound(0);
   h.assertTrue(result.equals(p.save()),"Cached geometry differs from full live encoding");return result;
  }catch(IOException failure){throw new UncheckedIOException(failure);}
 }
 @GameTest(template="empty",timeoutTicks=100) public static void ownedListsRejectAllMutationRoutes(GameTestHelper h){
  var input=new ArrayList<>(List.of(step(new BlockPos(1,70,2)),step(new BlockPos(2,70,2))));var p=project(input);var list=p.steps;var before=p.save();
  h.assertTrue(p.hasImmutableGeometry(),"Exact immutable positions were not trusted");input.clear();h.assertTrue(list.size()==2,"Constructor retained a mutable input list");
  var replacement=step(new BlockPos(9,90,9));
  rejects(h,()->list.set(0,replacement),"set");rejects(h,()->list.add(replacement),"add");rejects(h,()->list.add(0,replacement),"indexed add");
  rejects(h,()->list.addAll(List.of(replacement)),"addAll");rejects(h,()->list.addAll(0,List.of(replacement)),"indexed addAll");
  rejects(h,()->list.remove(0),"indexed remove");rejects(h,()->list.remove(list.getFirst()),"remove");rejects(h,list::clear,"clear");
  rejects(h,()->list.removeAll(List.of(list.getFirst())),"removeAll");rejects(h,()->list.retainAll(List.of()),"retainAll");
  rejects(h,()->list.removeIf(value->true),"removeIf");rejects(h,()->list.replaceAll(value->replacement),"replaceAll");rejects(h,()->list.sort(Comparator.comparingInt(value->-value.position().getX())),"sort");
  rejects(h,()->{var it=list.iterator();it.next();it.remove();},"iterator remove");
  rejects(h,()->{var it=list.listIterator();it.next();it.set(replacement);},"listIterator set");rejects(h,()->list.listIterator().add(replacement),"listIterator add");
  rejects(h,()->list.subList(0,1).clear(),"subList clear");rejects(h,()->list.subList(0,1).set(0,replacement),"subList set");
  rejects(h,()->list.reversed().set(0,replacement),"reversed set");rejects(h,list::removeFirst,"removeFirst");rejects(h,list::removeLast,"removeLast");
  rejects(h,()->list.addFirst(replacement),"addFirst");rejects(h,()->list.addLast(replacement),"addLast");
  Object[] exported=list.toArray();exported[0]=replacement;var typed=list.toArray(TerrainProject.Step[]::new);typed[0]=replacement;
  h.assertTrue(before.equals(p.save())&&p.steps==list&&p.hasImmutableGeometry(),"List view or array export changed trusted geometry");
  var empty=project(List.of());rejects(h,empty.steps::clear,"empty clear");rejects(h,()->empty.steps.addAll(List.of()),"empty addAll");
  pass(h);
 }
 private static final class DerivedPosition extends BlockPos {DerivedPosition(int x,int y,int z){super(x,y,z);}}
 @GameTest(template="empty",timeoutTicks=100) public static void mutablePositionsAndSubclassesKeepOriginalAliases(GameTestHelper h){
  var alias=new BlockPos.MutableBlockPos(-8,72,13);var original=step(alias);var p=project(List.of(original));var list=p.steps;var cache=new TerrainProjectPages.Cache();var before=cached(h,cache,p);
  h.assertTrue(!p.hasImmutableGeometry()&&p.steps.getFirst()==original&&p.steps.getFirst().position()==alias,"Mutable position was frozen or trusted");
  alias.set(-7,73,15);var after=cached(h,cache,p);h.assertTrue(p.steps==list&&!before.equals(after)&&after.getLongArray("StepPositions")[0]==alias.asLong(),"Mutable alias did not reach the saved geometry");
  p.recordFill(0,Blocks.COBBLESTONE.defaultBlockState());h.assertTrue(!p.hasImmutableGeometry()&&p.steps.getFirst().position()==alias,"recordFill lost mutable alias semantics");
  p.appendFoundationSupport(List.of(step(new BlockPos(0,70,0))));h.assertTrue(!p.hasImmutableGeometry(),"Appending an immutable position trusted an older mutable alias");
  alias.set(20,40,-19);cached(h,cache,p);
  h.assertTrue(!project(List.of(step(new DerivedPosition(1,2,3)))).hasImmutableGeometry(),"Unknown BlockPos subclass was trusted");
  h.assertTrue(!project(List.of(step(null))).hasImmutableGeometry(),"Null position was trusted");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void publicReplacementAndSameListMutationRemainExact(GameTestHelper h){
  var p=project();var cache=new TerrainProjectPages.Cache();cached(h,cache,p);long count=cache.encodedRecords;
  p.steps=new ArrayList<>(p.steps);h.assertTrue(!p.hasImmutableGeometry(),"External ArrayList was trusted");cached(h,cache,p);h.assertTrue(cache.encodedRecords==++count,"Public replacement reused the old trusted identity");
  var list=p.steps;var old=list.getFirst();list.set(0,new TerrainProject.Step(old.position(),Blocks.STONE.defaultBlockState(),old.original()));
  cached(h,cache,p);h.assertTrue(cache.encodedRecords==++count&&p.steps==list,"Same-list element replacement bypassed exact comparison");
  list.set(0,new TerrainProject.Step(old.position(),Blocks.STONE.defaultBlockState(),Blocks.COBBLESTONE.defaultBlockState()));cached(h,cache,p);h.assertTrue(cache.encodedRecords==++count,"Original block state change was ignored");
  var mutable=new BlockPos.MutableBlockPos(7,80,9);list.set(0,step(mutable));cached(h,cache,p);count=cache.encodedRecords;mutable.set(-99,81,10);
  cached(h,cache,p);h.assertTrue(cache.encodedRecords==count+1,"External mutable position escaped value validation");
  for(var unknown:List.of(List.copyOf(list),Collections.unmodifiableList(list),Arrays.asList(list.toArray(TerrainProject.Step[]::new)))){
   p.steps=unknown;h.assertTrue(!p.hasImmutableGeometry(),"Unknown list implementation was trusted");cached(h,cache,p);
  }pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void recordFillAndAppendingReplaceGeometryIdentity(GameTestHelper h){
  var p=project();var initial=p.steps;var changes=new int[1];p.geometryChanged=()->changes[0]++;
  p.recordFill(0,Blocks.DIRT.defaultBlockState());h.assertTrue(p.steps==initial&&changes[0]==0,"No-op fill unnecessarily changed identity");
  p.recordFill(0,Blocks.COBBLESTONE.defaultBlockState());var filled=p.steps;
  h.assertTrue(filled!=initial&&p.hasImmutableGeometry()&&initial.getFirst().target()==Blocks.DIRT.defaultBlockState()&&changes[0]==1,"Fill mutated an old snapshot or failed publication");
  p.appendFoundationSupport(List.of());h.assertTrue(p.steps==filled&&changes[0]==1,"Empty support changed original no-op behavior");
  var extra=new ArrayList<>(List.of(step(new BlockPos(7,69,8))));p.completed=true;p.appendFoundationSupport(extra);var supported=p.steps;extra.clear();
  h.assertTrue(supported!=filled&&supported.size()==3&&filled.size()==2&&p.hasImmutableGeometry()&&!p.completed&&changes[0]==2,"Support append mutated a previous snapshot or retained its input list");
  p.bridge=true;p.appendFoundationSupport(List.of(step(new BlockPos(8,69,8))));h.assertTrue(p.steps==supported&&changes[0]==2,"Bridge accepted ordinary support");
  p.completed=true;p.appendBridgeRepair(List.of(step(new BlockPos(9,69,8))));var repaired=p.steps;
  h.assertTrue(repaired!=supported&&supported.size()==3&&repaired.size()==4&&p.hasImmutableGeometry()&&!p.completed&&changes[0]==3,"Bridge repair did not publish independent immutable geometry");
  p.appendBridgeRepair(List.of());h.assertTrue(p.steps!=repaired&&changes[0]==4,"Empty bridge repair changed existing identity/publication semantics");
  var alias=new BlockPos.MutableBlockPos(10,69,8);p.appendBridgeRepair(List.of(step(alias)));h.assertTrue(!p.hasImmutableGeometry()&&p.steps.getLast().position()==alias,"Bridge repair froze or trusted a mutable extra position");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void identityReuseTracksMetadataAndAllGeometryChanges(GameTestHelper h){
  var p=project();var cache=new TerrainProjectPages.Cache();var original=cached(h,cache,p);long count=cache.encodedRecords;var identity=p.steps;
  cached(h,cache,p);h.assertTrue(cache.encodedRecords==count&&identity==p.steps&&p.hasImmutableGeometry(),"Unchanged trusted geometry re-encoded");
  p.mark(0);p.retiredPaid.set(0);var paid=cached(h,cache,p);h.assertTrue(cache.encodedRecords==++count&&p.steps==identity&&!paid.equals(original),"Trusted geometry hid metadata/payment changes");
  p.recordFill(1,Blocks.STONE.defaultBlockState());cached(h,cache,p);h.assertTrue(cache.encodedRecords==++count&&p.steps!=identity,"Fill reused old geometry cache");
  p.appendFoundationSupport(List.of(step(new BlockPos(4,66,3))));cached(h,cache,p);h.assertTrue(cache.encodedRecords==++count,"Appended support reused old geometry cache");
  p.bridge=true;p.appendBridgeRepair(List.of(step(new BlockPos(5,66,3))));cached(h,cache,p);h.assertTrue(cache.encodedRecords==++count,"Appended bridge repair reused old geometry cache");
  // The saved value comparison remains exact even if a formerly untrusted list becomes owned.
  p.steps=new ArrayList<>(p.steps);cached(h,cache,p);p.recordFill(1,Blocks.COBBLESTONE.defaultBlockState());cached(h,cache,p);h.assertTrue(p.hasImmutableGeometry(),"Copy-on-write did not restore owned immutable geometry");
  count=cache.encodedRecords;cached(h,cache,p);h.assertTrue(cache.encodedRecords==count,"Restored immutable geometry did not stabilize");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100) public static void savedGeometryRoundTripKeepsOrderDuplicatesAndPaidEvidence(GameTestHelper h){
  var alias=new BlockPos.MutableBlockPos(-20,-13,23);var p=project(List.of(step(alias),new TerrainProject.Step(alias,Blocks.AIR.defaultBlockState(),Blocks.DIRT.defaultBlockState()),step(new BlockPos(30,71,-43))));
  p.mark(0);p.retiredPaid.set(0);p.abandoned.set(2);p.dependencies.add(UUID.randomUUID());alias.set(-19,-12,24);var saved=p.save();var restored=TerrainProject.load(saved);
  h.assertTrue(saved.equals(restored.save())&&restored.hasImmutableGeometry(),"Save/load changed geometry, ordering or paid evidence");
  h.assertTrue(restored.steps.size()==3&&restored.steps.get(0).position().equals(restored.steps.get(1).position()),"Repeated dig/fill position collapsed on load");
  var cache=new TerrainProjectPages.Cache();cached(h,cache,restored);long count=cache.encodedRecords;alias.set(500,90,100);cached(h,cache,restored);
  h.assertTrue(saved.equals(restored.save())&&cache.encodedRecords==count,"Loaded geometry retained an old project's mutable alias");pass(h);
 }
}
