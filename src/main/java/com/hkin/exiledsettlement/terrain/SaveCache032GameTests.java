package com.hkin.exiledsettlement.terrain;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.*;
import net.minecraft.nbt.*;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.*;
import java.io.*;
import java.util.*;
import java.util.zip.*;

@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_savecache032") @PrefixGameTestTemplate(false)
public final class SaveCache032GameTests {
 @net.neoforged.bus.api.SubscribeEvent public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent e){if("savecache032".equals(System.getProperty("exiledsettlement.testSuite")))e.register(SaveCache032GameTests.class);}
 private static void pass(GameTestHelper h){System.out.println("SAVECACHE032_PASS");h.succeed();}
 private static TerrainProject project(int n,int size){
  var anchor=new BlockPos(-500+n*4,70,17);var steps=new ArrayList<TerrainProject.Step>();
  for(int i=0;i<size;i++)steps.add(new TerrainProject.Step(anchor.offset(i%16,i/16,0),i%2==0?Blocks.DIRT.defaultBlockState():Blocks.COBBLESTONE.defaultBlockState(),Blocks.AIR.defaultBlockState()));
  var p=new TerrainProject(UUID.randomUUID(),"Retained record "+n,anchor,steps);p.groundSurfaces.add(anchor);return p;
 }
 private static ArrayList<TerrainProject> projects(int n,int size){var list=new ArrayList<TerrainProject>();for(int i=0;i<n;i++)list.add(project(i,size));return list;}
 private static CompoundTag cached(TerrainProjectPages.Cache cache,List<TerrainProject> projects){var tag=new CompoundTag();cache.save(tag,projects);return tag;}
 private static CompoundTag full(List<TerrainProject> projects){var tag=new CompoundTag();TerrainProjectPages.save(tag,projects);return tag;}
 /** Independent frozen test31 final-r5 decode body. Deliberately does not call the new decoder. */
 static ListTag decode031(CompoundTag page){
  int count=page.getInt("Count");
  if(count<1 || count>128 || !page.contains("Data",Tag.TAG_BYTE_ARRAY))throw new IllegalArgumentException("Invalid terrain history batch");
  try(var input=new ByteArrayInputStream(page.getByteArray("Data"))){
   var root=NbtIo.readCompressed(input,NbtAccounter.create(128L*1024*1024));
   var records=root.getList("Projects",Tag.TAG_COMPOUND);
   if(records.size()!=count)throw new IllegalArgumentException("Terrain history batch count mismatch");
   return records;
  }catch(IOException failure){throw new UncheckedIOException("Could not read terrain history batch",failure);}
 }
 private static byte[] raw(CompoundTag page){try(var in=new GZIPInputStream(new ByteArrayInputStream(page.getByteArray("Data")))){return in.readAllBytes();}catch(IOException ex){throw new UncheckedIOException(ex);}}
 /** Preserve every uncompressed byte and validate both outputs with the old reader. */
 static void equivalent(GameTestHelper h,CompoundTag actual,CompoundTag expected){
  h.assertTrue(actual.getAllKeys().equals(expected.getAllKeys())&&actual.getInt("ProjectsEncoding")==expected.getInt("ProjectsEncoding")&&actual.getInt("ProjectCount")==expected.getInt("ProjectCount"),"History envelope differs from old encoder");
  var a=actual.getList("ProjectPages",Tag.TAG_COMPOUND);var b=expected.getList("ProjectPages",Tag.TAG_COMPOUND);h.assertTrue(a.size()==b.size(),"128-record page grouping changed");
  for(int i=0;i<a.size();i++){var x=a.getCompound(i);var y=b.getCompound(i);
   h.assertTrue(x.getAllKeys().equals(y.getAllKeys())&&x.getInt("Count")==y.getInt("Count"),"Page count/fields changed");
   h.assertTrue(Arrays.equals(raw(x),raw(y)),"Complete decompressed NBT bytes differ at page "+i);
   h.assertTrue(decode031(x).equals(decode031(y)),"Frozen test31 reader decoded different records at page "+i);
  }
 }
 @GameTest(template="empty",timeoutTicks=200) public static void legacy128PagesAndMembersHaveIdenticalNbtBytes(GameTestHelper h){
  var list=projects(130,3);var old=full(list);var cache=new TerrainProjectPages.Cache();var changed=cached(cache,list);equivalent(h,changed,old);
  h.assertTrue(cache.encodedRecords==130&&old.getList("ProjectPages",10).getCompound(0).getInt("Count")==128,"Incomplete full-page fixture");
  var before=cache.encodedRecords;h.assertTrue(changed.equals(cached(cache,list))&&cache.encodedRecords==before,"Unchanged output changed or re-encoded");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=200) public static void changedPaymentDependenciesAndMutableAliasesReencodeOneRecord(GameTestHelper h){
  var list=projects(130,3);var p=list.getFirst();var position=new BlockPos.MutableBlockPos(1,20,3);var alias=new BlockPos.MutableBlockPos(9,50,8);
  p.steps=new ArrayList<>(List.of(new TerrainProject.Step(position,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState())));p.accessSurfaces.add(alias);
  var cache=new TerrainProjectPages.Cache();cached(cache,list);
  var changes=List.<Runnable>of(()->p.retiredPaid.set(0),()->{p.finished.set(0);p.cursor=1;},()->p.abandoned.set(0),()->p.dependencies.add(UUID.randomUUID()),()->position.set(-7,33,8),()->alias.set(19,52,9),()->p.groundSurfaces.add(p.anchor.above()),()->p.playerBridge=new com.hkin.exiledsettlement.road.PlayerBridgePlan(BlockPos.ZERO,new BlockPos(10,0,4),true,1),()->p.playerBridge.frontier=2,()->p.playerBridge=null);
  for(var change:changes){long before=cache.encodedRecords;change.run();equivalent(h,cached(cache,list),full(list));h.assertTrue(cache.encodedRecords==before+1,"One changed record re-encoded unchanged neighbours");}
  var trusted=list.get(2);h.assertTrue(trusted.hasImmutableGeometry(),"Internal immutable geometry fixture was not trusted");long before=cache.encodedRecords;
  trusted.steps=new ArrayList<>(trusted.steps);equivalent(h,cached(cache,list),full(list));h.assertTrue(cache.encodedRecords==++before,"Public-list replacement reused a trusted identity snapshot");
  var step=trusted.steps.getFirst();trusted.steps.set(0,new TerrainProject.Step(step.position(),Blocks.STONE.defaultBlockState(),step.original()));
  equivalent(h,cached(cache,list),full(list));h.assertTrue(cache.encodedRecords==++before,"Untrusted list mutation escaped exact comparison");
  pass(h);
 }
 @GameTest(template="empty",timeoutTicks=200) public static void reorderingInsertionRemovalAndReplacementReuseUnchangedRecords(GameTestHelper h){
  var list=projects(260,2);var cache=new TerrainProjectPages.Cache();cached(cache,list);long before=cache.encodedRecords;
  Collections.swap(list,0,259);equivalent(h,cached(cache,list),full(list));h.assertTrue(cache.encodedRecords==before,"Cross-page reorder re-encoded records");
  list.add(3,project(999,2));equivalent(h,cached(cache,list),full(list));h.assertTrue(cache.encodedRecords==++before,"Insertion re-encoded shifted records");
  list.remove(1);equivalent(h,cached(cache,list),full(list));h.assertTrue(cache.encodedRecords==before,"Removal re-encoded shifted records");
  var original=list.get(8);var replacement=new TerrainProject(original.id,original.name,original.anchor,original.steps);list.set(8,replacement);
  equivalent(h,cached(cache,list),full(list));h.assertTrue(cache.encodedRecords==++before,"Same-ID new object reused a stale record or rebuilt neighbours");
  list.clear();equivalent(h,cached(cache,list),full(list));h.assertTrue(cache.encodedRecords==before,"Empty save encoded records");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=200) public static void loadingOldPagesBuildsMembersAndKeepsDefensiveCopies(GameTestHelper h){
  var initial=projects(130,3);initial.getFirst().mark(0);initial.getFirst().retiredPaid.set(0);var old=full(initial);
  var restored=new ArrayList<TerrainProject>();var cache=new TerrainProjectPages.Cache();cache.load(old,restored::add);long encoded=cache.encodedRecords;
  var saved=cached(cache,restored);equivalent(h,saved,old);h.assertTrue(encoded==130&&cache.encodedRecords==encoded,"Loaded pages needed record rebuilding on first save");
  old.getList("ProjectPages",10).getCompound(0).getByteArray("Data")[0]=0;var stable=cached(cache,restored);h.assertTrue(saved.equals(stable),"Input array mutation corrupted members");
  saved.getList("ProjectPages",10).getCompound(0).getByteArray("Data")[0]=0;h.assertTrue(stable.equals(cached(cache,restored)),"Output array mutation corrupted members");
  var reloaded=new ArrayList<TerrainProject>();var second=new TerrainProjectPages.Cache();second.load(stable,reloaded::add);h.assertTrue(stable.equals(cached(second,reloaded)),"Member reload changed deterministic output");pass(h);
 }
 private static List<int[]> memberRanges(byte[] bytes){
  var result=new ArrayList<int[]>();int start=0;
  while(start<bytes.length){
   if(bytes.length-start<18||bytes[start]!=(byte)0x1f||bytes[start+1]!=(byte)0x8b||bytes[start+2]!=8||bytes[start+3]!=0)throw new IllegalArgumentException("Unexpected member header");
   var inflater=new Inflater(true);try{inflater.setInput(bytes,start+10,bytes.length-start-10);var scratch=new byte[4096];
    while(!inflater.finished()){int read=inflater.inflate(scratch);if(read==0&&(inflater.needsDictionary()||inflater.needsInput()))throw new IllegalArgumentException("Incomplete deflate member");}
    int end=Math.addExact(start+18,Math.toIntExact(inflater.getBytesRead()));if(end>bytes.length)throw new IllegalArgumentException("Incomplete member trailer");result.add(new int[]{start,end});start=end;
   }catch(DataFormatException ex){throw new IllegalArgumentException(ex);}finally{inflater.end();}
  }return result;
 }
 private static byte[] without(byte[] source,int[] range){var result=new byte[source.length-range[1]+range[0]];System.arraycopy(source,0,result,0,range[0]);System.arraycopy(source,range[1],result,range[0],source.length-range[1]);return result;}
 private static void rejected(GameTestHelper h,CompoundTag original,byte[] bytes,boolean oldMustReject){
  var page=original.copy();page.putByteArray("Data",bytes);boolean failed=false;try{TerrainProjectPages.decode(page);}catch(RuntimeException expected){failed=true;}h.assertTrue(failed,"Damaged/incomplete members were accepted");
  if(oldMustReject){failed=false;try{decode031(page);}catch(RuntimeException expected){failed=true;}h.assertTrue(failed,"Frozen reader silently accepted a missing/corrupt record");}
 }
 @GameTest(template="empty",timeoutTicks=200) public static void missingRecordsAndCorruptMemberTrailersFailLoudly(GameTestHelper h){
  var tag=cached(new TerrainProjectPages.Cache(),projects(4,3));var page=tag.getList("ProjectPages",10).getCompound(0);var bytes=page.getByteArray("Data");var ranges=memberRanges(bytes);h.assertTrue(ranges.size()==6,"Fixture is not header + 4 records + end");
  rejected(h,page,without(bytes,ranges.get(2)),true);rejected(h,page,without(bytes,ranges.getLast()),true);
  var broken=bytes.clone();broken[ranges.get(2)[1]-8]^=1;rejected(h,page,broken,true);
  broken=bytes.clone();broken[ranges.getLast()[1]-8]^=1;rejected(h,page,broken,false);
  rejected(h,page,Arrays.copyOf(bytes,bytes.length-4),false);pass(h);
 }
 @GameTest(template="empty",timeoutTicks=200) public static void preparationUpdatesOneRecordAndRespectsEncodingGate(GameTestHelper h){
  var list=projects(128,3);var cache=new TerrainProjectPages.Cache();cached(cache,list);var live=new LinkedHashMap<UUID,TerrainProject>();list.forEach(p->live.put(p.id,p));
  list.get(40).workCursor=2;long records=cache.encodedRecords,pages=cache.encodedPages;
  h.assertTrue(!cache.prepare(live,false)&&cache.encodedRecords==records&&cache.encodedPages==pages,"Preparation bypassed its encoding gate");
  h.assertTrue(cache.prepare(live,true)&&cache.encodedRecords==records+1&&cache.encodedPages==pages+1,"Preparation re-encoded unrelated records");
  equivalent(h,cached(cache,list),full(list));h.assertTrue(cache.encodedRecords==records+1,"Save rebuilt the prepared record");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=200) public static void loadingNormalizesLegacyProgressBeforeCaching(GameTestHelper h){
  var list=projects(4,3);list.getFirst().finished.set(0);var old=full(list);var loaded=new ArrayList<TerrainProject>();var cache=new TerrainProjectPages.Cache();cache.load(old,loaded::add);
  h.assertTrue(loaded.getFirst().cursor==1,"Legacy load normalization fixture did not advance cursor");equivalent(h,cached(cache,loaded),full(loaded));pass(h);
 }
 @GameTest(template="empty",timeoutTicks=400) public static void sparseMutationLargeHistoryAllocationBenchmark(GameTestHelper h){
  var list=projects(128,512);for(var p:list)for(int i=0;i<1024;i++)p.groundSurfaces.add(p.anchor.offset(i%32,0,i/32));
  var cache=new TerrainProjectPages.Cache();cached(cache,list);var bean=(com.sun.management.ThreadMXBean)java.lang.management.ManagementFactory.getThreadMXBean();
  h.assertTrue(bean.isThreadAllocatedMemorySupported(),"Thread allocation metric unavailable");bean.setThreadAllocatedMemoryEnabled(true);long thread=Thread.currentThread().threadId();
  long oldBytes=0,newBytes=0,oldNs=0,newNs=0,encoded=cache.encodedRecords;
  for(int i=0;i<3;i++){list.getFirst().workCursor=10+i;long startBytes=bean.getThreadAllocatedBytes(thread),start=System.nanoTime();var reference=full(list);oldNs+=System.nanoTime()-start;oldBytes+=bean.getThreadAllocatedBytes(thread)-startBytes;
   startBytes=bean.getThreadAllocatedBytes(thread);start=System.nanoTime();var actual=cached(cache,list);newNs+=System.nanoTime()-start;newBytes+=bean.getThreadAllocatedBytes(thread)-startBytes;equivalent(h,actual,reference);
  }
  h.assertTrue(cache.encodedRecords==encoded+3,"Sparse mutation re-encoded historical neighbours");
  System.out.println("SAVECACHE032_BENCH records=128 steps=65536 ground=131072 mutations=3 oldNs="+oldNs+" newNs="+newNs+" oldBytes="+oldBytes+" newBytes="+newBytes);pass(h);
 }
}
