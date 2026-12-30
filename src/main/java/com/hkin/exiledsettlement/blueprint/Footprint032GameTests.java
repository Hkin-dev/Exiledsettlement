package com.hkin.exiledsettlement.blueprint;

import com.hkin.exiledsettlement.building.BuildingType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;

@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_footprint032")
@PrefixGameTestTemplate(false)
public final class Footprint032GameTests {
    @net.neoforged.bus.api.SubscribeEvent
    public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent event) {
        if("footprint032".equals(System.getProperty("exiledsettlement.testSuite")))event.register(Footprint032GameTests.class);
    }
    private static final List<Direction> FACINGS=List.of(Direction.NORTH,Direction.EAST,Direction.SOUTH,Direction.WEST);
    private static long oraclePlacementVisits;
    private static volatile int sink;
    private static void pass(GameTestHelper h){System.out.println("FOOTPRINT032_PASS");h.succeed();}

    // Frozen test31 algorithm. Do not call the optimized footprint helpers here.
    private static int oldFloor(BuildingBlueprintTemplate t) {
        return t.entrances().stream().mapToInt(e->e.position().getY()-1).min().orElse(t.anchor().getY()-1);
    }
    private static boolean oldOpening(BuildingBlueprintTemplate t,BlockPos at) {
        if(t.type()!=BuildingType.MINE || t.width()!=9 || t.depth()!=9)return false;
        for(int x=-3;x<=-2;x++)for(int z=-1;z<=1;z++) {
            var opening=MineBlueprint.position(t.anchor(),t.facing(),x,-1,z);
            if(at.getX()==opening.getX() && at.getZ()==opening.getZ())return true;
        }
        return false;
    }
    private static boolean oldClearance(BuildingBlueprintTemplate t,BlockPos at) {
        if(t.terrainWork() || at.getY()>oldFloor(t) || oldOpening(t,at))return false;
        if(at.getX()<t.minCorner().getX() || at.getX()>t.maxCorner().getX()
                || at.getZ()<t.minCorner().getZ() || at.getZ()>t.maxCorner().getZ())return false;
        for(var p:t.placements()) {
            oraclePlacementVisits++;
            if(p.position().getX()==at.getX() && p.position().getZ()==at.getZ()
                    && !p.state().isAir() && p.mode().isFinalStructure() && p.position().getY()<oldFloor(t))return false;
        }
        var atFloor=t.placementAt(at.atY(oldFloor(t)));
        return atFloor==null || atFloor.state().isAir();
    }
    private static void same(GameTestHelper h,BuildingBlueprintTemplate t,BlockPos at,String label) {
        boolean expected=oldClearance(t,at),actual=FoundationFootprint.groundClearance(t,at);
        h.assertTrue(actual==expected,"Ground clearance differs from frozen test31: "+label+" at "+at+" expected="+expected);
    }
    private static long grid(GameTestHelper h,BuildingBlueprintTemplate t,String label) {
        long checked=0;int floor=oldFloor(t);
        for(int x=t.minCorner().getX()-1;x<=t.maxCorner().getX()+1;x++)
            for(int z=t.minCorner().getZ()-1;z<=t.maxCorner().getZ()+1;z++)
                for(int y:new int[]{floor-2,floor,floor+1}) {same(h,t,new BlockPos(x,y,z),label);checked++;}
        // Include actual structure/air cells above and below the reference plane.
        int stride=Math.max(1,t.placements().size()/32);
        for(int i=0;i<t.placements().size();i+=stride){same(h,t,t.placements().get(i).position(),label+" placement");checked++;}
        return checked;
    }
    private static BlueprintPlacement p(BlockPos at,BlockState state,BlueprintPlacementMode mode) {
        return new BlueprintPlacement(at,state,null,mode);
    }
    private static BuildingBlueprintTemplate custom(List<BlueprintPlacement> placements) {
        return new BuildingBlueprintTemplate(BuildingType.HOUSE,new BlockPos(-10,71,-10),Direction.NORTH,
                9,9,12,new BlockPos(-14,64,-14),new BlockPos(-6,75,-6),0,placements);
    }
    private static void rejects(GameTestHelper h,Runnable action,String label) {
        boolean rejected=false;try{action.run();}catch(UnsupportedOperationException expected){rejected=true;}
        h.assertTrue(rejected,"Mutable template geometry exposed: "+label);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void all79BundledSnapshotsMatchFrozenOracle(GameTestHelper h)throws Exception {
        var resources=h.getLevel().getServer().getResourceManager().listResources("building_templates",
                id->id.getNamespace().equals("exiledsettlement")&&id.getPath().endsWith(".json"));
        var ids=resources.keySet().stream().sorted().toList();
        h.assertTrue(ids.size()==79,"Expected all 79 bundled snapshots, found "+ids.size());
        var load=PlayerDesignedTemplates.class.getDeclaredMethod("load",String.class);load.setAccessible(true);
        int number=0;long checked=0;
        for(var id:ids) {
            String name=id.getPath().substring("building_templates/".length(),id.getPath().length()-5);
            var snapshot=load.invoke(null,name);
            var instantiate=snapshot.getClass().getDeclaredMethod("instantiate",BlockPos.class,Direction.class);instantiate.setAccessible(true);
            var template=(BuildingBlueprintTemplate)instantiate.invoke(snapshot,new BlockPos(-701,71,-503),FACINGS.get(number++%4));
            h.assertTrue(template.groundClearanceGeometry()!=null,"Bundled immutable geometry not trusted: "+name);
            checked+=grid(h,template,name);
        }
        System.out.println("FOOTPRINT032_BUNDLED templates="+number+" comparisons="+checked);pass(h);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void runtimeAndConstructionWorkTemplatesMatchFrozenOracle(GameTestHelper h) {
        int count=0;long checked=0;
        for(var type:BuildingType.values())if(BlueprintTemplates.supports(type)) {
            var template=type.isDynamicArea()
                    ?BlueprintTemplates.createArea(type,new BlockPos(-71,70,-83),new BlockPos(-59,70,-71),Direction.WEST)
                    :BlueprintTemplates.create(type,new BlockPos(-71,70,-83),Direction.WEST);
            checked+=grid(h,template,type.name());
            var work=ConstructionWorkArea.template(template);
            h.assertTrue(work.groundClearanceGeometry()!=null,"Construction work template geometry not trusted: "+type);
            checked+=grid(h,work,type.name()+" work");count++;
        }
        h.assertTrue(count==BuildingType.values().length-3,"A supported runtime type was omitted");
        System.out.println("FOOTPRINT032_RUNTIME templates="+count+" comparisons="+checked);pass(h);
    }

    @GameTest(template="empty",timeoutTicks=100)
    public static void irregularBasementsAndModeThresholdsKeepExactColumns(GameTestHelper h) {
        var cells=new ArrayList<BlueprintPlacement>();
        cells.add(p(new BlockPos(-14,75,-14),Blocks.STONE.defaultBlockState(),BlueprintPlacementMode.STRUCTURE));
        cells.add(p(new BlockPos(-12,67,-12),Blocks.STONE.defaultBlockState(),BlueprintPlacementMode.STRUCTURE));
        cells.add(p(new BlockPos(-11,69,-12),Blocks.WATER.defaultBlockState(),BlueprintPlacementMode.FARM_WATER));
        cells.add(p(new BlockPos(-10,69,-12),Blocks.DIRT.defaultBlockState(),BlueprintPlacementMode.FARM_TILL));
        cells.add(p(new BlockPos(-9,69,-12),Blocks.STONE.defaultBlockState(),BlueprintPlacementMode.OPTIONAL_SUPPORT));
        cells.add(p(new BlockPos(-8,69,-12),Blocks.STONE.defaultBlockState(),BlueprintPlacementMode.CLEARANCE));
        cells.add(p(new BlockPos(-7,69,-12),Blocks.AIR.defaultBlockState(),BlueprintPlacementMode.STRUCTURE));
        var t=custom(cells);grid(h,t,"irregular basement");
        for(int x=-12;x<=-10;x++)h.assertTrue(!FoundationFootprint.groundClearance(t,new BlockPos(x,68,-12)),"Basement or lower final farm target lost");
        for(int x=-9;x<=-7;x++)h.assertTrue(FoundationFootprint.groundClearance(t,new BlockPos(x,68,-12)),"Non-final/air lower cell became a permanent basement");
        h.assertTrue(FoundationFootprint.groundClearance(t,new BlockPos(-13,68,-13)),"Irregular empty interior was filled into structural column set");
        pass(h);
    }

    @GameTest(template="empty",timeoutTicks=100)
    public static void sixMineOpeningsRemainDimensionAndDirectionSpecific(GameTestHelper h) {
        var anchor=new BlockPos(-50,71,-90);
        for(var facing:FACINGS)for(int width:new int[]{9,10}) {
            var t=new BuildingBlueprintTemplate(BuildingType.MINE,anchor,facing,width,9,8,
                    anchor.offset(-4,-4,-4),anchor.offset(4,3,4),0,List.of());
            grid(h,t,"mine opening "+facing+" width="+width);
            int excluded=0;
            for(int x=-4;x<=4;x++)for(int z=-4;z<=4;z++)if(!FoundationFootprint.groundClearance(t,anchor.offset(x,-1,z)))excluded++;
            h.assertTrue(excluded==(width==9?6:0),"Mine six-column opening changed for "+facing+" width="+width);
            for(int x=-3;x<=-2;x++)for(int z=-1;z<=1;z++) {
                var opening=MineBlueprint.position(anchor,facing,x,-1,z);
                same(h,t,opening.below(20),"deep mine opening");
            }
        }
        pass(h);
    }

    @GameTest(template="empty",timeoutTicks=100)
    public static void warehouseHistoricalVersionsKeepTheirFloorGoals(GameTestHelper h) {
        for(int version:new int[]{1,2,3,4,5,6,7})for(var facing:FACINGS) {
            var t=BlueprintTemplates.create(BuildingType.WAREHOUSE,new BlockPos(-117,71,-239),facing,version);
            grid(h,t,"warehouse v"+version+" "+facing);
        }
        pass(h);
    }

    @GameTest(template="empty",timeoutTicks=100)
    public static void repeatedPreparationAndFinalTargetsUseExistingSelection(GameTestHelper h) {
        var at=new BlockPos(-10,70,-10);
        var air=p(at,Blocks.AIR.defaultBlockState(),BlueprintPlacementMode.CLEARANCE);
        var solid=p(at,Blocks.STONE.defaultBlockState(),BlueprintPlacementMode.STRUCTURE);
        var optional=p(at,Blocks.STONE.defaultBlockState(),BlueprintPlacementMode.OPTIONAL_SUPPORT);
        var finalAir=p(at,Blocks.AIR.defaultBlockState(),BlueprintPlacementMode.STRUCTURE);
        for(var cells:List.of(List.of(air,solid),List.of(solid,air),List.of(air,optional),
                List.of(optional,air),List.of(finalAir,solid),List.of(solid,finalAir),List.of(air,solid,air))) {
            var t=custom(cells);grid(h,t,"repeated floor actions");
            h.assertTrue(FoundationFootprint.groundClearance(t,at.below())==t.placementAt(at).state().isAir(),"Replaced existing floor target selection with any-solid membership");
        }
        pass(h);
    }

    private static final class DerivedPosition extends BlockPos {DerivedPosition(int x,int y,int z){super(x,y,z);}}
    @GameTest(template="empty",timeoutTicks=100)
    public static void mutablePositionAliasesAndUnknownSubclassesUseLiveFallback(GameTestHelper h) {
        var alias=new BlockPos.MutableBlockPos(-10,69,-10);
        var t=custom(List.of(p(alias,Blocks.STONE.defaultBlockState(),BlueprintPlacementMode.STRUCTURE)));
        h.assertTrue(t.groundClearanceGeometry()==null&&t.placements().getFirst().position()==alias,"Mutable placement was frozen or trusted");
        grid(h,t,"mutable initial");h.assertTrue(!FoundationFootprint.groundClearance(t,new BlockPos(-10,68,-10)),"Initial lower alias missing");
        alias.set(-9,69,-10);grid(h,t,"mutable moved column");
        h.assertTrue(FoundationFootprint.groundClearance(t,new BlockPos(-10,68,-10))&&!FoundationFootprint.groundClearance(t,new BlockPos(-9,68,-10)),"Alias move reused stale lower-column set");
        alias.set(-9,72,-10);grid(h,t,"mutable moved above floor");
        h.assertTrue(FoundationFootprint.groundClearance(t,new BlockPos(-9,68,-10)),"Alias height reused stale basement membership");
        var derived=new DerivedPosition(-10,69,-10);
        h.assertTrue(custom(List.of(p(derived,Blocks.STONE.defaultBlockState(),BlueprintPlacementMode.STRUCTURE))).groundClearanceGeometry()==null,"Unknown position subclass trusted");
        var derivedAnchor=new BuildingBlueprintTemplate(BuildingType.HOUSE,new DerivedPosition(-10,71,-10),Direction.NORTH,9,9,8,
                new BlockPos(-14,64,-14),new BlockPos(-6,75,-6),0,List.of());
        h.assertTrue(derivedAnchor.groundClearanceGeometry()==null,"Unknown anchor subclass trusted");grid(h,derivedAnchor,"derived anchor");
        var derivedBounds=new BuildingBlueprintTemplate(BuildingType.HOUSE,new BlockPos(-10,71,-10),Direction.NORTH,9,9,8,
                new DerivedPosition(-14,64,-14),new BlockPos(-6,75,-6),0,List.of());
        h.assertTrue(derivedBounds.groundClearanceGeometry()==null,"Unknown bound subclass trusted");
        var derivedEntrance=new BuildingBlueprintTemplate(BuildingType.HOUSE,new BlockPos(-10,71,-10),Direction.NORTH,9,9,8,
                new BlockPos(-14,64,-14),new BlockPos(-6,75,-6),0,List.of(),List.of(new BlueprintEntrance(new DerivedPosition(-10,69,-10),Direction.NORTH)));
        h.assertTrue(derivedEntrance.groundClearanceGeometry()==null,"Unknown entrance subclass trusted");grid(h,derivedEntrance,"derived entrance");pass(h);
    }

    @GameTest(template="empty",timeoutTicks=100)
    public static void templateContainersAreOwnedAndTerrainWorkRemainsLive(GameTestHelper h)throws Exception {
        var input=new ArrayList<>(List.of(p(new BlockPos(-10,69,-10),Blocks.STONE.defaultBlockState(),BlueprintPlacementMode.STRUCTURE)));
        var entryAlias=new BlockPos.MutableBlockPos(-8,70,-10);
        var entrances=new ArrayList<>(List.of(new BlueprintEntrance(new BlockPos(-10,73,-10),Direction.NORTH),new BlueprintEntrance(entryAlias,Direction.EAST)));
        var t=new BuildingBlueprintTemplate(BuildingType.HOUSE,new BlockPos(-10,71,-10),Direction.NORTH,9,9,12,
                new BlockPos(-14,64,-14),new BlockPos(-6,75,-6),0,input,entrances);
        var indexField=BuildingBlueprintTemplate.class.getDeclaredField("clearanceGeometry");indexField.setAccessible(true);
        h.assertTrue(!FoundationFootprint.groundClearance(t,new BlockPos(-10,70,-10))
                &&!FoundationFootprint.groundClearance(t,new BlockPos(-20,68,-10))
                &&indexField.get(t)==null,"Fast height/bounds rejection built the full column index");
        var geometry=t.groundClearanceGeometry();h.assertTrue(geometry!=null&&geometry.floor()==69,"Minimum entrance floor changed");
        int size=t.placements().size();input.clear();entrances.clear();entryAlias.set(-6,20,-6);
        h.assertTrue(t.placements().size()==size&&t.entrances().size()==2,"Input containers escaped constructor ownership");
        h.assertTrue(t.entrances().get(1).position().getClass()==BlockPos.class&&oldFloor(t)==69
                &&t.groundClearanceGeometry().floor()==69,"Entrance constructor retained its mutable input position");
        rejects(h,t.placements()::clear,"placements clear");rejects(h,()->t.placements().subList(0,1).clear(),"placement sublist clear");
        rejects(h,()->{var it=t.placements().listIterator();it.next();it.set(p(new BlockPos(0,0,0),Blocks.AIR.defaultBlockState(),BlueprintPlacementMode.CLEARANCE));},"placement iterator set");
        rejects(h,t.entrances()::clear,"entrances clear");rejects(h,()->geometry.lowerStructureColumns().add(123L),"lower-column set add");
        var at=new BlockPos(-13,68,-13);h.assertTrue(FoundationFootprint.groundClearance(t,at),"Expected ordinary ground-cap clearance");
        t.asTerrainWork();h.assertTrue(!FoundationFootprint.groundClearance(t,at),"Cached geometry hid later terrainWork flag");
        same(h,t,at,"terrain-work transition");h.assertTrue(t.groundClearanceGeometry()==geometry,"Terrain flag unnecessarily rebuilt immutable geometry");pass(h);
    }

    @GameTest(template="empty",timeoutTicks=100)
    public static void fullWidthColumnCoordinatesDoNotAliasPackedBlockPositions(GameTestHelper h) {
        int x=-100,z=-200,farX=x+(1<<26),farZ=z+(1<<26);
        var t=new BuildingBlueprintTemplate(BuildingType.HOUSE,new BlockPos(x,71,z),Direction.NORTH,1,1,8,
                new BlockPos(x,60,z),new BlockPos(farX,75,farZ),0,
                List.of(p(new BlockPos(x,69,z),Blocks.STONE.defaultBlockState(),BlueprintPlacementMode.STRUCTURE)));
        for(var at:List.of(new BlockPos(x,68,z),new BlockPos(farX,68,z),new BlockPos(x,68,farZ),new BlockPos(farX,68,farZ)))same(h,t,at,"full-width coordinate");
        h.assertTrue(!FoundationFootprint.groundClearance(t,new BlockPos(x,68,z))&&FoundationFootprint.groundClearance(t,new BlockPos(farX,68,z))
                &&FoundationFootprint.groundClearance(t,new BlockPos(x,68,farZ)),"Lower column key truncated coordinate bits");pass(h);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void repeatedClearanceUsesOneGeometryIndexAndReportsLocalCost(GameTestHelper h) {
        var cells=new ArrayList<BlueprintPlacement>();var queries=new ArrayList<BlockPos>();
        for(int x=-32;x<0;x++)for(int z=-32;z<0;z++) {
            queries.add(new BlockPos(x,69,z));
            for(int y=71;y<79;y++)cells.add(p(new BlockPos(x,y,z),Blocks.AIR.defaultBlockState(),BlueprintPlacementMode.CLEARANCE));
        }
        var t=new BuildingBlueprintTemplate(BuildingType.HOUSE,new BlockPos(-32,71,-32),Direction.NORTH,32,32,10,
                new BlockPos(-32,69,-32),new BlockPos(-1,78,-1),0,cells);
        long start=System.nanoTime();var geometry=t.groundClearanceGeometry();long buildNanos=System.nanoTime()-start;
        h.assertTrue(geometry!=null&&geometry.lowerStructureColumns().isEmpty(),"Unexpected benchmark basement columns");
        // Local timing is diagnostic, never a hardware-sensitive pass threshold.
        var management=ManagementFactory.getThreadMXBean();
        var allocation=management instanceof com.sun.management.ThreadMXBean bean&&bean.isThreadAllocatedMemorySupported()?bean:null;
        if(allocation!=null&&!allocation.isThreadAllocatedMemoryEnabled())allocation.setThreadAllocatedMemoryEnabled(true);
        long tid=Thread.currentThread().threadId(),before=allocation==null?-1:allocation.getThreadAllocatedBytes(tid);
        oraclePlacementVisits=0;start=System.nanoTime();int expected=0;
        for(var at:queries)if(oldClearance(t,at))expected++;
        long oldNanos=System.nanoTime()-start,oldAllocated=allocation==null?-1:allocation.getThreadAllocatedBytes(tid)-before;
        h.assertTrue(oraclePlacementVisits==(long)cells.size()*queries.size(),"Frozen worst-case fixture did not scan every placement");
        before=allocation==null?-1:allocation.getThreadAllocatedBytes(tid);start=System.nanoTime();int actual=0;
        int rounds=64;for(int r=0;r<rounds;r++)for(var at:queries)if(FoundationFootprint.groundClearance(t,at))actual++;
        long newNanos=System.nanoTime()-start,newAllocated=allocation==null?-1:allocation.getThreadAllocatedBytes(tid)-before;
        h.assertTrue(actual==expected*rounds&&t.groundClearanceGeometry()==geometry,"Repeated queries changed results or rebuilt template geometry");sink=actual;
        System.out.println("FOOTPRINT032_COST placements="+cells.size()+" queries="+queries.size()+" oldPlacementVisits="+oraclePlacementVisits
                +" indexBuildNanos="+buildNanos+" oldNanos="+oldNanos+" oldAllocated="+oldAllocated+" newRounds="+rounds+" newNanos="+newNanos+" newAllocated="+newAllocated);
        pass(h);
    }
}
