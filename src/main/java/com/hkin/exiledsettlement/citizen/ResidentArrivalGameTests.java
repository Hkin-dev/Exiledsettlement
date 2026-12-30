package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.registry.ModEntities;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.gametest.framework.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.*;
import java.lang.reflect.*;
import java.util.*;

@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_arrivals")
@PrefixGameTestTemplate(false)
public final class ResidentArrivalGameTests {
    private static int serial;
    private static final Method ENSURE;
    static {
        try {
            ENSURE=CitizenProjectionService.class.getDeclaredMethod("ensureCitizen",ServerLevel.class,
                    SettlementSavedData.class,SettlementRecord.class,CitizenRecord.class);
            ENSURE.setAccessible(true);
        } catch (ReflectiveOperationException e) { throw new ExceptionInInitializerError(e); }
    }
    @net.neoforged.bus.api.SubscribeEvent
    public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent event) {
        if("arrivals023".equals(System.getProperty("exiledsettlement.testSuite")))event.register(ResidentArrivalGameTests.class);
    }
    private record F(GameTestHelper h,ServerLevel level,BlockPos at,SettlementSavedData data,SettlementRecord s) {
        void ground(net.minecraft.world.level.block.Block block) {
            for(var p:BlockPos.betweenClosed(at,at.offset(15,0,15)))level.setBlock(p,block.defaultBlockState(),2);
        }
        void ensure(CitizenRecord c) {
            try { ENSURE.invoke(null,level,data,s,c); }
            catch(ReflectiveOperationException e) { throw new RuntimeException(e.getCause()==null?e:e.getCause()); }
        }
        void pass() {
            s.deactivate();
            var remove=new ArrayList<net.minecraft.world.entity.Entity>();
            for(var entity:level.getAllEntities())if(entity instanceof SettlementCitizenEntity
                    &&s.id().equals(CitizenProjectionService.settlementId(entity)))remove.add(entity);
            remove.forEach(net.minecraft.world.entity.Entity::discard);
            System.out.println("ARRIVALS023_PASS");h.succeed();
        }
    }
    private static F fixture(GameTestHelper h) {
        var l=h.getLevel();var at=new BlockPos(728000+serial++*256,99,728000);
        l.setChunkForced(at.getX()>>4,at.getZ()>>4,true);
        var data=SettlementSavedData.get(l);var s=data.createOrRecover(at.above(),UUID.randomUUID(),"Arrivals test").value();
        s.terrain().enabled=false;s.autoRoads().enabled=false;s.decorations().enabled=false;s.deactivate();
        return new F(h,l,at,data,s);
    }
    private static SettlementCitizenEntity body(F f,CitizenRecord c,BlockPos at,UUID settlement) {
        var e=ModEntities.SETTLEMENT_CITIZEN.get().create(f.level);
        e.setNoAi(true);e.setPersistenceRequired();
        e.getPersistentData().putString(CitizenProjectionService.CITIZEN_ID_TAG,c.id().toString());
        e.getPersistentData().putString(CitizenProjectionService.SETTLEMENT_ID_TAG,settlement.toString());
        e.moveTo(at.getX()+.5,at.getY(),at.getZ()+.5,0,0);
        f.h.assertTrue(f.level.addFreshEntity(e),"Test entity was rejected");return e;
    }
    private static void ready(F f) { f.h.assertTrue(f.level.areEntitiesLoaded(net.minecraft.world.level.ChunkPos.asLong(f.at)),"Entity IO not ready"); }

    @GameTest(template="empty",timeoutTicks=160)
    public static void migrantsAndChildArriveAcrossRandomEmptyGround(GameTestHelper h) {
        var f=fixture(h);f.ground(Blocks.GRASS_BLOCK);
        var newcomers=new ArrayList<CitizenRecord>();for(int i=0;i<12;i++)newcomers.add(f.s.addMigrant());
        newcomers.add(f.s.addChild(newcomers.get(0),newcomers.get(1)));
        h.startSequence().thenWaitUntil(()->{ready(f);
            for(var c:newcomers)f.ensure(c);
            h.assertTrue(newcomers.stream().allMatch(c->CitizenProjectionService.findProjection(f.level,c)!=null),"New arrivals still pending");
        }).thenExecute(()->{
            var positions=new HashSet<BlockPos>();
            for(var c:newcomers){var p=CitizenProjectionService.findProjection(f.level,c).blockPosition();positions.add(p);
                h.assertTrue(f.s.contains(p)&&p.getY()==100&&f.level.getBlockState(p.below()).is(Blocks.GRASS_BLOCK),"Unsafe or outside arrival: "+p);}
            h.assertTrue(positions.size()>=10,"New arrivals still share the six fixed core positions: "+positions);
            int min=positions.stream().mapToInt(BlockPos::getX).min().orElseThrow(),max=positions.stream().mapToInt(BlockPos::getX).max().orElseThrow();
            h.assertTrue(max-min>=7,"Random placement did not spread across available ground");f.pass();
        });
    }

    @GameTest(template="empty",timeoutTicks=160)
    public static void unsafeLandWaitsThenRetriesAfterGroundAppears(GameTestHelper h) {
        var f=fixture(h);f.ground(Blocks.WATER);var c=f.s.addMigrant();
        h.startSequence().thenWaitUntil(()->ready(f)).thenExecute(()->{
            f.ensure(c);h.assertTrue(CitizenProjectionService.findProjection(f.level,c)==null,"Resident spawned despite having only water or void floor");
            h.assertTrue(c.alive()&&f.s.citizens().contains(c),"Waiting arrival was lost");f.ground(Blocks.GRASS_BLOCK);
        }).thenExecuteAfter(1,()->{}).thenWaitUntil(()->{
            f.ensure(c);h.assertTrue(CitizenProjectionService.findProjection(f.level,c)!=null,"Arrival did not resume on new safe land");
        }).thenExecute(f::pass);
    }

    @GameTest(template="empty",timeoutTicks=180)
    public static void arrivalsAvoidRoofsWaterHazardsAndOccupiedSpace(GameTestHelper h) {
        var f=fixture(h);f.ground(Blocks.GRASS_BLOCK);
        f.s.addBuilding(BuildingType.HOUSE,f.at.offset(1,1,1),Direction.NORTH,f.at,f.at.offset(7,4,15),0,1);
        for(var p:BlockPos.betweenClosed(f.at.offset(0,4,0),f.at.offset(7,4,15)))f.level.setBlock(p,Blocks.STONE.defaultBlockState(),2);
        for(var p:BlockPos.betweenClosed(f.at.offset(8,0,0),f.at.offset(11,0,15)))f.level.setBlock(p,Blocks.WATER.defaultBlockState(),2);
        for(var p:BlockPos.betweenClosed(f.at.offset(12,0,0),f.at.offset(15,0,5)))f.level.setBlock(p,Blocks.MAGMA_BLOCK.defaultBlockState(),2);
        var newcomers=new ArrayList<CitizenRecord>();for(int i=0;i<6;i++)newcomers.add(f.s.addMigrant());
        h.startSequence().thenWaitUntil(()->{ready(f);for(var c:newcomers)f.ensure(c);
            h.assertTrue(newcomers.stream().allMatch(c->CitizenProjectionService.findProjection(f.level,c)!=null),"Waiting for the safe portion");
        }).thenExecute(()->{
            for(var c:newcomers){var e=CitizenProjectionService.findProjection(f.level,c);var p=e.blockPosition();
                h.assertTrue(p.getX()>=f.at.getX()+12&&p.getZ()>=f.at.getZ()+7&&p.getY()==100,"Landed on excluded or hazardous terrain: "+p);
                h.assertTrue(f.level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,e.getBoundingBox(),other->other!=e&&other.isAlive()).isEmpty(),"Arrivals overlap");}
            f.pass();
        });
    }

    @GameTest(template="empty",timeoutTicks=180)
    public static void claimedOutpostIsEligibleWithoutLoadingUnknownChunks(GameTestHelper h) {
        var f=fixture(h);int cx=f.at.getX()>>4,cz=f.at.getZ()>>4;
        int edge=f.s.boundaryRadiusChunks()+1;h.assertTrue(f.s.claimChunk(cx+edge,cz),"Cannot create adjacent claimed outpost");
        var out=f.at.offset(edge*16,0,0);f.level.setChunkForced(out.getX()>>4,out.getZ()>>4,true);
        for(var p:BlockPos.betweenClosed(out,out.offset(15,0,15)))f.level.setBlock(p,Blocks.GRASS_BLOCK.defaultBlockState(),2);
        int unknownX=cx-edge-10;h.assertTrue(!f.level.hasChunk(unknownX,cz),"Unknown control chunk was already loaded");
        var c=f.s.addMigrant();
        h.startSequence().thenWaitUntil(()->{ready(f);h.assertTrue(f.level.areEntitiesLoaded(net.minecraft.world.level.ChunkPos.asLong(out)),"Outpost IO");
            f.ensure(c);h.assertTrue(CitizenProjectionService.findProjection(f.level,c)!=null,"No outpost arrival yet");
        }).thenExecute(()->{
            h.assertTrue(new net.minecraft.world.level.ChunkPos(c.lastPosition()).equals(new net.minecraft.world.level.ChunkPos(out)),"Arrival ignored claimed territory");
            h.assertTrue(!f.level.hasChunk(unknownX,cz),"Arrival loaded unknown chunk");f.pass();
        });
    }

    @GameTest(template="empty",timeoutTicks=160)
    public static void existingIndoorResidentKeepsSavedFeetPosition(GameTestHelper h) {
        var f=fixture(h);var c=f.s.citizens().iterator().next();var target=f.at.offset(5,-15,5);
        f.level.setBlock(target.below(),Blocks.STONE.defaultBlockState(),2);f.level.setBlock(target.above(2),Blocks.STONE.defaultBlockState(),2);
        c.updateProjection(null,target);
        h.startSequence().thenWaitUntil(()->{ready(f);f.ensure(c);h.assertTrue(CitizenProjectionService.findProjection(f.level,c)!=null,"Missing body");
        }).thenExecute(()->{h.assertTrue(c.lastPosition().equals(target),"Existing underground resident was moved to a random surface");f.pass();});
    }

    @GameTest(template="empty",timeoutTicks=160)
    public static void identityIndexKeepsNearestFallbackDirectBindingAndForeignDuplicates(GameTestHelper h) {
        var f=fixture(h);f.ground(Blocks.STONE);var c=f.s.citizens().iterator().next();var at=f.at.above().offset(3,0,3);
        var bodies=new ArrayList<SettlementCitizenEntity>();
        h.startSequence().thenWaitUntil(()->ready(f)).thenExecute(()->{
            bodies.add(body(f,c,at,f.s.id()));bodies.add(body(f,c,at.east(8),f.s.id()));
            bodies.add(body(f,c,at.south(8),UUID.randomUUID()));
        }).thenExecuteAfter(1,()->{
            var near=bodies.get(0);var far=bodies.get(1);var foreign=bodies.get(2);
            h.assertTrue(bodies.stream().allMatch(e->f.level.getEntity(e.getUUID())==e),"Duplicate fixture not visible in live entity lookup");
            // Real entity ticking can rebind this deliberately duplicated identity before the assertion.
            c.updateProjection(UUID.randomUUID(),at);
            var found=CitizenProjectionService.findProjection(f.level,c);
            System.out.println("ARRIVALS023_IDENTITY tick="+f.level.getServer().getTickCount()+" pos="+c.lastPosition()
                    +" found="+(found==null?null:found.getUUID())+" near="+near.getUUID()+" live="+near.isAlive()
                    +" registered="+(f.level.getEntity(near.getUUID())==near)+" nearPos="+near.blockPosition()
                    +" farPos="+far.blockPosition()+" foreignPos="+foreign.blockPosition());
            h.assertTrue(CitizenProjectionService.findProjection(f.level,c)==near,"Nearest fallback changed");
            c.updateProjection(far.getUUID(),at);h.assertTrue(CitizenProjectionService.findProjection(f.level,c)==far,"Direct UUID lost precedence");
            f.ensure(c);h.assertTrue(!near.isAlive()&&far.isAlive()&&foreign.isAlive(),"Duplicate removal crossed settlement identity or removed retained body");
            foreign.discard();f.pass();
        });
    }

    @GameTest(template="empty",timeoutTicks=100)
    public static void pendingArrivalRoundTripsAndOldSaveWithoutFlagStaysExisting(GameTestHelper h) {
        var f=fixture(h);var c=f.s.addMigrant();var saved=c.save(f.level.registryAccess());
        var loaded=CitizenRecord.load(saved,f.level.registryAccess());h.assertTrue(loaded.arrivalPositionPending(),"Pending arrival lost on save/load");
        saved.remove("ArrivalPositionPending");var old=CitizenRecord.load(saved,f.level.registryAccess());
        h.assertTrue(!old.arrivalPositionPending(),"Old null-UUID record was mistaken for a new migrant");
        var id=UUID.randomUUID();h.assertTrue(loaded.updateProjection(id,loaded.lastPosition())&&!loaded.arrivalPositionPending(),"Successful binding did not acknowledge arrival");
        h.assertTrue(!CitizenRecord.load(loaded.save(f.level.registryAccess()),f.level.registryAccess()).arrivalPositionPending(),"Acknowledged arrival returned after reload");f.pass();
    }

    @GameTest(template="empty",batch="arrivals_budget",timeoutTicks=160)
    public static void failedSearchSharesBoundedBudgetAndRecoversOnNextRealTick(GameTestHelper h) throws Exception {
        var f=fixture(h);f.ground(Blocks.WATER);var e=ModEntities.SETTLEMENT_CITIZEN.get().create(f.level);
        var field=CitizenArrivalService.class.getDeclaredField("FRAMES");field.setAccessible(true);long[] tick={-1};
        Object[] previous={null};boolean[] found={false};
        h.startSequence().thenWaitUntil(()->ready(f)).thenExecute(()->{
            for(int i=0;i<100;i++)h.assertTrue(CitizenArrivalService.choose(f.level,f.s,e)==null,"Unsafe arrival");
            try {var frame=((Map<?,?>)field.get(null)).get(f.level);var attempts=frame.getClass().getDeclaredField("attempts");attempts.setAccessible(true);
                h.assertTrue(attempts.getInt(frame)==256,"Search attempts exceeded shared bound or did not consume it");previous[0]=frame;}
            catch(ReflectiveOperationException failure){throw new RuntimeException(failure);}
            tick[0]=f.level.getGameTime();f.ground(Blocks.GRASS_BLOCK);
            h.assertTrue(CitizenArrivalService.choose(f.level,f.s,e)==null,"Exhausted search did not yield");
        }).thenExecuteAfter(1,()->{
            h.assertTrue(f.level.getGameTime()==tick[0]+1,"Not the next real tick");
            found[0]=CitizenArrivalService.choose(f.level,f.s,e)!=null;
            try {var frame=((Map<?,?>)field.get(null)).get(f.level);var attempts=frame.getClass().getDeclaredField("attempts");attempts.setAccessible(true);
                h.assertTrue(frame!=previous[0]&&attempts.getInt(frame)>0&&attempts.getInt(frame)<=48,"Next tick did not admit a new bounded search");}
            catch(ReflectiveOperationException failure){throw new RuntimeException(failure);}
        }).thenWaitUntil(()->{
            if(!found[0])found[0]=CitizenArrivalService.choose(f.level,f.s,e)!=null;
            h.assertTrue(found[0],"Safe arrival has not been sampled yet");
        }).thenExecute(f::pass);
    }

    @GameTest(template="empty",timeoutTicks=180)
    public static void fixedPopulationDuplicateLookupBenchmark(GameTestHelper h) throws Exception {
        var f=fixture(h);f.ground(Blocks.STONE);var residents=new ArrayList<CitizenRecord>();var bodies=new ArrayList<SettlementCitizenEntity>();
        Method check=CitizenProjectionService.class.getDeclaredMethod("discardDuplicateProjections",ServerLevel.class,
                SettlementRecord.class,CitizenRecord.class,SettlementCitizenEntity.class);check.setAccessible(true);
        h.startSequence().thenWaitUntil(()->ready(f)).thenExecute(()->{
            for(int i=0;i<256;i++){
                var c=new CitizenRecord(UUID.randomUUID(),"Identity "+i,f.at.above());
                residents.add(c);bodies.add(body(f,c,f.at.above().offset(i%16,0,i/16),f.s.id()));
            }
        }).thenExecuteAfter(1,()->{
            try {
                h.assertTrue(bodies.stream().allMatch(e->f.level.getEntity(e.getUUID())==e),"Benchmark population not visible in live entity lookup");
                for(int pass=0;pass<50;pass++)for(int i=0;i<residents.size();i++)check.invoke(null,f.level,f.s,residents.get(i),bodies.get(i));
                long[] nanos=new long[7],bytes=new long[7];
                var memory=(com.sun.management.ThreadMXBean)java.lang.management.ManagementFactory.getThreadMXBean();
                h.assertTrue(memory.isThreadAllocatedMemorySupported(),"Allocation measurement unavailable");memory.setThreadAllocatedMemoryEnabled(true);
                long thread=Thread.currentThread().threadId();
                for(int sample=0;sample<nanos.length;sample++){
                    long beforeBytes=memory.getThreadAllocatedBytes(thread),start=System.nanoTime();
                    for(int pass=0;pass<20;pass++)for(int i=0;i<residents.size();i++)check.invoke(null,f.level,f.s,residents.get(i),bodies.get(i));
                    nanos[sample]=System.nanoTime()-start;bytes[sample]=memory.getThreadAllocatedBytes(thread)-beforeBytes;
                }
                h.assertTrue(bodies.stream().allMatch(SettlementCitizenEntity::isAlive),"Unique identities were removed by lookup");
                Arrays.sort(nanos);Arrays.sort(bytes);
                System.out.println("ARRIVALS023_LOOKUP population=256 passes=20 medianNanos="+nanos[3]+" medianAllocatedBytes="+bytes[3]+" samples=7 warmup=50");
                f.pass();
            } catch(ReflectiveOperationException failure){throw new RuntimeException(failure);}
        });
    }

    @GameTest(template="empty",timeoutTicks=160)
    public static void acceptedUnbuiltConstructionFootprintIsNotArrivalSpace(GameTestHelper h) {
        var f=fixture(h);f.ground(Blocks.GRASS_BLOCK);var a=f.at.above();
        var placements=List.of(new BlueprintPlacement(a,Blocks.STONE.defaultBlockState(),net.minecraft.world.item.Items.STONE),
                new BlueprintPlacement(a.offset(10,0,15),Blocks.STONE.defaultBlockState(),net.minecraft.world.item.Items.STONE));
        var snapshot=CustomTemplateSnapshot.create("Unbuilt arrival exclusion",BuildingType.HOUSE,a,Direction.NORTH,
                placements,List.of(new BlueprintEntrance(a,Direction.NORTH)));
        var site=f.s.addBlueprint(BuildingType.HOUSE,a,a,Direction.NORTH,f.s.ownerId(),false).withCustomTemplate(snapshot);
        var c=f.s.addMigrant();
        h.startSequence().thenWaitUntil(()->{ready(f);f.ensure(c);h.assertTrue(CitizenProjectionService.findProjection(f.level,c)!=null,"No open-ground arrival yet");
        }).thenExecute(()->{
            h.assertTrue(!site.containsColumn(c.lastPosition())&&c.lastPosition().getX()>=f.at.getX()+11,"Arrival occupied an unbuilt reserved site");
            h.assertTrue(site.progressIndex()==0&&f.level.getBlockState(a).isAir(),"Arrival built or cleared construction to make room");f.pass();
        });
    }

    @GameTest(template="empty",timeoutTicks=160)
    public static void wallCourtyardRemainsEligibleWhileRealWallColumnsAreExcluded(GameTestHelper h) {
        var f=fixture(h);f.ground(Blocks.GRASS_BLOCK);var a=f.at.above();var placements=new ArrayList<BlueprintPlacement>();
        for(int x=0;x<16;x++)for(int z=0;z<16;z++)if(x==0||z==0||x==15||z==15){
            var at=a.offset(x,0,z);placements.add(new BlueprintPlacement(at,Blocks.STONE.defaultBlockState(),net.minecraft.world.item.Items.STONE));
            f.level.setBlock(at,Blocks.STONE.defaultBlockState(),2);
        }
        var snapshot=CustomTemplateSnapshot.create("Arrival courtyard",BuildingType.CITY_WALL,a,Direction.NORTH,
                placements,List.of(new BlueprintEntrance(a,Direction.NORTH)));
        var wall=f.s.addBuilding(BuildingType.CITY_WALL,a,Direction.NORTH,a,a.offset(15,0,15),0,1).withCustomTemplate(snapshot);
        var c=f.s.addMigrant();
        h.startSequence().thenWaitUntil(()->{ready(f);f.ensure(c);h.assertTrue(CitizenProjectionService.findProjection(f.level,c)!=null,"Wall bounding rectangle incorrectly excludes courtyard");
        }).thenExecute(()->{h.assertTrue(!wall.containsColumn(c.lastPosition())&&c.lastPosition().getY()==100,"Arrival stood on wall");f.pass();});
    }

    @GameTest(template="empty",batch="arrivals_materials",timeoutTicks=160)
    public static void historicalMaterialClassificationMatchesOriginalAndReusesConstantPalette(GameTestHelper h) throws Exception {
        var f=fixture(h);var type=com.hkin.exiledsettlement.terrain.BuriedFillMaterials.class;
        var check=type.getDeclaredMethod("stoneTarget",net.minecraft.world.level.block.state.BlockState.class);check.setAccessible(true);
        var historic=Set.of(Blocks.GRANITE,Blocks.DIORITE,Blocks.COBBLED_DEEPSLATE,Blocks.DEEPSLATE,Blocks.TUFF,Blocks.CALCITE,
                Blocks.BLACKSTONE,Blocks.BASALT,Blocks.SMOOTH_BASALT,Blocks.SANDSTONE,Blocks.RED_SANDSTONE,
                Blocks.DEEPSLATE_BRICKS,Blocks.DEEPSLATE_TILES,Blocks.POLISHED_BLACKSTONE_BRICKS,Blocks.BRICKS);
        int verified=0;
        for(var block:net.minecraft.core.registries.BuiltInRegistries.BLOCK){var state=block.defaultBlockState();
            boolean original=state.is(com.hkin.exiledsettlement.terrain.BuriedFillMaterials.WALL)
                    ||state.is(com.hkin.exiledsettlement.terrain.BuriedFillMaterials.FOUNDATION)&&!FarmEarthworkPlan.soil(state)||historic.contains(block);
            h.assertTrue((boolean)check.invoke(null,state)==original,"Material classification changed: "+block);verified++;
        }
        var inputs=List.of(Blocks.DIRT,Blocks.OAK_PLANKS,Blocks.CHEST,Blocks.STONE,Blocks.CALCITE,Blocks.COBBLESTONE).stream().map(block->block.defaultBlockState()).toList();
        int expected=0;for(var state:inputs)if((boolean)check.invoke(null,state))expected++;
        for(int warm=0;warm<40000;warm++)for(var state:inputs)check.invoke(null,state);
        var memory=(com.sun.management.ThreadMXBean)java.lang.management.ManagementFactory.getThreadMXBean();
        h.assertTrue(memory.isThreadAllocatedMemorySupported(),"Allocation measurement unavailable");memory.setThreadAllocatedMemoryEnabled(true);
        long thread=Thread.currentThread().threadId();long[] nanos=new long[7],bytes=new long[7];
        for(int sample=0;sample<7;sample++){
            int matches=0;long before=memory.getThreadAllocatedBytes(thread),start=System.nanoTime();
            for(int round=0;round<20000;round++)for(var state:inputs)if((boolean)check.invoke(null,state))matches++;
            nanos[sample]=System.nanoTime()-start;bytes[sample]=memory.getThreadAllocatedBytes(thread)-before;
            h.assertTrue(matches==expected*20000,"Palette benchmark changed answers");
        }
        Arrays.sort(nanos);Arrays.sort(bytes);
        System.out.println("ARRIVALS023_PALETTE verifiedBlocks="+verified+" checks=120000 medianNanos="+nanos[3]+" medianAllocatedBytes="+bytes[3]+" samples=7 warmupChecks=240000");f.pass();
    }
}
