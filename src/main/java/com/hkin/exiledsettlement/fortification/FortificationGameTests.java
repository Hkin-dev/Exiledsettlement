package com.hkin.exiledsettlement.fortification;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.citizen.*;
import com.hkin.exiledsettlement.road.*;
import com.hkin.exiledsettlement.settlement.*;
import com.hkin.exiledsettlement.terrain.*;
import net.minecraft.core.*;
import net.minecraft.gametest.framework.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.neoforged.neoforge.gametest.*;
import java.util.*;

@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_fortifications")
@PrefixGameTestTemplate(false)
public final class FortificationGameTests {
    @net.neoforged.bus.api.SubscribeEvent
    public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent e){if("fortifications".equals(System.getProperty("exiledsettlement.testSuite")))e.register(FortificationGameTests.class);}
    private static int serial;
    private record F(GameTestHelper h,BlockPos at,SettlementSavedData data,SettlementRecord s){void clean(){s.deactivate();}}
    private static F fixture(GameTestHelper h){
        var l=h.getLevel();var at=new BlockPos(616000+serial++*256,100,616000);
        for(int x=-1;x<=3;x++)for(int z=-1;z<=2;z++)l.setChunkForced((at.getX()>>4)+x,(at.getZ()>>4)+z,true);
        for(var p:BlockPos.betweenClosed(at.offset(-10,-4,-10),at.offset(65,-1,35)))l.setBlock(p,Blocks.STONE.defaultBlockState(),2);
        var data=SettlementSavedData.get(l);var s=data.createOrRecover(at,UUID.randomUUID(),"Fortification test").value();
        s.terrain().enabled=false;s.autoRoads().enabled=false;s.decorations().enabled=false;s.deactivate();
        return new F(h,at,data,s);
    }
    private static FortificationPlan plan(F f,String mode){return plan(f,mode,f.at.offset(8,-1,6),f.at.offset(20,-1,6));}
    private static FortificationPlan plan(F f,String mode,BlockPos a,BlockPos b){
        var p=new FortificationPlan(mode,a,b);
        for(int i=0;i<100 && p.snapshot==null && p.problem.isEmpty();i++)p.survey(f.h.getLevel(),f.s,8);
        f.h.assertTrue(p.snapshot!=null,"Survey rejected: "+p.problem);return p;
    }
    private static BuildingRecord built(F f,FortificationPlan plan){
        var t=plan.snapshot.template();for(var p:t.placements())if(p.mode().isFinalStructure())f.h.getLevel().setBlock(p.position(),p.state(),2);
        var b=f.s.addBuilding(t.type(),t.anchor(),t.facing(),t.minCorner(),t.maxCorner(),0,1).withCustomTemplate(plan.snapshot);
        FortificationService.validate(f.h.getLevel(),b);return b;
    }
    private static BlockPos root(FortificationPlan p){return p.snapshot.template().placements().stream().filter(c->FortificationService.panel(c.state())&&c.state().getValue(CityGateBlock.COLUMN)==0&&c.state().getValue(CityGateBlock.ROW)==0).findFirst().orElseThrow().position();}
    private static void pass(F f){f.clean();System.out.println("FORTIFICATION_PASS");f.h.succeed();}
    private static OperationResult<BlueprintRecord> place(F f,FortificationPlan p){
        f.s.activate();
        try{return BlueprintService.placeCustom(f.h.getLevel(),f.s.ownerId(),p.snapshot,null);}
        finally{f.s.deactivate();}
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void surveyAndConfirmationNeverChangeWorldOrStock(GameTestHelper h){
        var f=fixture(h);var l=h.getLevel();var at=f.at.offset(8,-1,6);var before=l.getBlockState(at);
        var p=plan(f,"wall_wood");var result=place(f,p);
        h.assertTrue(result.success() && f.s.blueprints().size()==1,"Real blueprint not registered: "+result.reason());
        h.assertTrue(l.getBlockState(at).equals(before)&&l.getBlockState(at.above()).isAir(),"Read-only preview or confirmation built wall");
        h.assertTrue(!TerrainService.needsFoundation(f.s,result.value()),"Ordinary planar foundation takes over wall");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200)
    public static void stoneWallHasTwoWideWalkwayAndReachableStairGeometry(GameTestHelper h){
        var f=fixture(h);var p=plan(f,"wall_stone");built(f,p);var l=h.getLevel();
        for(int row=0;row<p.length;row++)for(int side=1;side<=2;side++){
            var floor=p.at(row,side,p.first.getY()+4);h.assertTrue(l.getBlockState(floor).isFaceSturdy(l,floor,Direction.UP),"Missing walkway");
            h.assertTrue(l.getBlockState(floor.above()).isAir()&&l.getBlockState(floor.above(2)).isAir(),"Walkway obstructed");
        }
        for(int row=-4;row<0;row++)for(int side=4;side<=5;side++)h.assertTrue(l.getBlockState(p.at(row,side,p.first.getY()+row+5)).getBlock() instanceof StairBlock,"Missing stair");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200)
    public static void gateHasThreeByFourOpeningAndBothRoadEntrances(GameTestHelper h){
        var f=fixture(h);var p=plan(f,"gate_stone");built(f,p);var l=h.getLevel();
        h.assertTrue(p.snapshot.template().entrances().size()==2,"Missing outward entrance");
        for(int row=p.length/2-1;row<=p.length/2+1;row++)for(int side=0;side<4;side++)for(int y=1;y<=4;y++){
            var at=p.at(row,side,p.first.getY()+y);h.assertTrue(l.getBlockState(at).getCollisionShape(l,at).isEmpty(),"Open gateway blocked "+at);
        }
        h.assertTrue(FortificationService.passageFloors(p.snapshot.template()).size()==12,"Gate floor is not exactly 3 by 4");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200)
    public static void gateClosedCollisionAndRuntimeModesSurviveBlockSave(GameTestHelper h){
        var f=fixture(h);var p=plan(f,"gate_wood");built(f,p);var l=h.getLevel();var root=root(p);
        h.assertTrue(FortificationService.change(l,root,2,false,null),"Cannot seal gate");
        for(int col=0;col<3;col++)for(int row=0;row<4;row++){
            var at=root.relative(p.normal().getClockWise(),col).above(row);var state=l.getBlockState(at);
            h.assertTrue(!state.getCollisionShape(l,at).isEmpty() && state.getValue(CityGateBlock.MODE)==2,"Partial closure");
            var restored=net.minecraft.nbt.NbtUtils.readBlockState(l.holderLookup(net.minecraft.core.registries.Registries.BLOCK),net.minecraft.nbt.NbtUtils.writeBlockState(state));
            h.assertTrue(restored.equals(state),"Gate mode lost on state NBT round trip");
        }System.out.println("FORTIFICATION_SAVED_GATE "+root.getX()+" "+root.getY()+" "+root.getZ());pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200)
    public static void closureWithLivingEntityIsAtomic(GameTestHelper h){
        var f=fixture(h);var p=plan(f,"gate_wood");built(f,p);var l=h.getLevel();var at=root(p);
        var pig=net.minecraft.world.entity.EntityType.PIG.create(l);pig.setNoAi(true);pig.moveTo(at.getX()+1.5,at.getY(),at.getZ()+.5,0,0);l.addFreshEntity(pig);
        h.assertTrue(!FortificationService.change(l,at,2,false,null),"Gate closed on animal");
        h.assertTrue(l.getBlockState(at).getValue(CityGateBlock.OPEN),"Failed closure partially changed group");pig.discard();pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200)
    public static void protectionRejectionRollsBackWholeGate(GameTestHelper h){
        var f=fixture(h);var p=plan(f,"gate_wood");built(f,p);var l=h.getLevel();var root=root(p);
        java.util.function.Consumer<net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent> guard=e->{if(e.getPos().equals(root.above(2)))e.setCanceled(true);};
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(guard);
        try{h.assertTrue(!FortificationService.change(l,root,2,false,null),"Protection did not reject gate change");
            for(var at:p.snapshot.template().placements())if(FortificationService.panel(at.state()))h.assertTrue(l.getBlockState(at.position()).getValue(CityGateBlock.OPEN),"Protected failure left partial closed gate");
        }finally{net.neoforged.neoforge.common.NeoForge.EVENT_BUS.unregister(guard);}pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200)
    public static void incompleteGateNeverFabricatesMissingPanel(GameTestHelper h){
        var f=fixture(h);var p=plan(f,"gate_wood");built(f,p);var l=h.getLevel();var at=root(p);l.setBlock(at.above(3),Blocks.AIR.defaultBlockState(),2);
        h.assertTrue(!FortificationService.change(l,at,2,false,null)&&l.getBlockState(at.above(3)).isAir(),"Gate operation repaired missing unpaid panel");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200)
    public static void gateRoadCorridorIsPreciseAndDoesNotRepaveStructure(GameTestHelper h){
        var f=fixture(h);var p=plan(f,"gate_stone");built(f,p);var l=h.getLevel();var at=root(p);FortificationService.change(l,at,2,false,null);
        for(var floor:FortificationService.passageFloors(p.snapshot.template())){
            h.assertTrue(RoadEarthworkService.permitted(l,f.s,floor)&&RoadEarthworkService.plannable(l,f.s,floor)&&AutoRoadService.safeCell(l,f.s,floor),"Closed gate breaks planning corridor");
            h.assertTrue(RoadEarthworkService.clearanceReady(l,f.s,floor)&&RoadSpaceData.get(l).contains(floor),"Actual corridor unregistered");
            h.assertTrue(!RoadEarthworkService.permitted(l,f.s,floor.above()),"Wrong-height road entered gate");
        }
        h.assertTrue(!RoadEarthworkService.permitted(l,f.s,p.first),"Road cuts wall pillar");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200)
    public static void roadBlocksOrdinaryWallButAllowsExplicitGate(GameTestHelper h){
        var f=fixture(h);var l=h.getLevel();var a=f.at.offset(8,-1,6);
        RoadSpaceData.get(l).addAll(List.of(a.east(6)),RoadTier.LEVEL_1);
        var p=new FortificationPlan("wall_wood",a,a.east(12));for(int i=0;i<30&&p.problem.isEmpty()&&p.snapshot==null;i++)p.survey(l,f.s,8);
        h.assertTrue(!p.problem.isEmpty()&&p.snapshot==null,"Wall buried road");plan(f,"gate_wood");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200)
    public static void pendingAndCompletedFortificationsKeepExactSavedGeometry(GameTestHelper h){
        var f=fixture(h);var p=plan(f,"gate_stone");var l=h.getLevel();var result=place(f,p);
        h.assertTrue(result.success(),"Cannot create save fixture");
        var restored=SettlementRecord.load(f.s.save(l.registryAccess()),l.registryAccess());var pending=restored.blueprint(result.value().id());
        h.assertTrue(pending!=null&&pending.type()==BuildingType.CITY_GATE&&pending.customTemplate().save().equals(p.snapshot.save()),"Pending wall snapshot changed");
        var saved=CustomTemplateSnapshot.load(p.snapshot.save());h.assertTrue(saved.template().placements().equals(p.snapshot.template().placements()),"Snapshot placements changed");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200)
    public static void unsupportedWaterAndBuildingConflictFailWithoutMutation(GameTestHelper h){
        var f=fixture(h);var l=h.getLevel();var a=f.at.offset(8,-1,6);l.setBlock(a.below(),Blocks.WATER.defaultBlockState(),2);
        var p=new FortificationPlan("wall_wood",a,a.east(12));p.survey(l,f.s,8);h.assertTrue(!p.problem.isEmpty()&&p.snapshot==null,"Wall filled river");
        l.setBlock(a.below(),Blocks.STONE.defaultBlockState(),2);f.s.addBuilding(BuildingType.HOUSE,a.east(3),Direction.NORTH,a.east(3),a.offset(6,6,2),0,1);
        p=new FortificationPlan("wall_wood",a,a.east(12));for(int i=0;i<30&&p.problem.isEmpty()&&p.snapshot==null;i++)p.survey(l,f.s,8);
        h.assertTrue(!p.problem.isEmpty()&&f.s.blueprints().isEmpty(),"Overlap registered or changed work");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200)
    public static void groundGapIsFilledDownToRealSupportAndSlopeIsSaved(GameTestHelper h){
        var f=fixture(h);var l=h.getLevel();var a=f.at.offset(8,-1,6);
        for(int x=0;x<=12;x++)for(int y=0;y<=2;y++)l.setBlock(a.east(x).below(y),Blocks.AIR.defaultBlockState(),2);
        var p=plan(f,"wall_wood",a,a.east(12).above(3));built(f,p);
        for(int x=0;x<=12;x++)for(int y=-2;y<=2;y++)h.assertTrue(!l.getBlockState(a.east(x).above(y)).isAir(),"Unsupported gap under wall");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=300)
    public static void normalPaidResidentActionsCompleteWallWithExactMaterials(GameTestHelper h){
        var f=fixture(h);var l=h.getLevel();var p=plan(f,"wall_wood",f.at.offset(8,-1,6),f.at.offset(11,-1,6));
        var r=place(f,p);h.assertTrue(r.success(),"Wall placement failed: "+r.reason());var site=r.value();
        var c=f.s.citizens().iterator().next();var actor=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(l);
        actor.setNoAi(true);actor.moveTo(p.first.getX()+.5,p.first.getY()+1,p.first.getZ()+2.5,0,0);l.addFreshEntity(actor);actor.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND,new ItemStack(Items.IRON_AXE));
        int[] used={0};
        h.onEachTick(()->{if(f.s.blueprint(site.id())==null)return;f.s.activate();try{var work=TimedConstructionService.first(l,site,Set.of());if(work==null){BlueprintService.finishTimedIfReady(l,f.data,f.s,site);return;}
            var item=work.placement().material();var supplied=item==null?ItemStack.EMPTY:new ItemStack(item,1);var result=BlueprintService.placeTimedAt(l,f.data,f.s,site,work.placement().position(),supplied,actor);
            h.assertTrue(result.success(),"Paid construction blocked: "+result.reason()+" at "+work.placement().position());if(item!=null)used[0]+=1-supplied.getCount();
            }finally{f.s.deactivate();}
        });
        h.runAfterDelay(100,()->{h.assertTrue(f.s.blueprint(site.id())==null&&f.s.buildings().stream().anyMatch(b->b.type()==BuildingType.CITY_WALL),"Wall never completed");
            h.assertTrue(used[0]==p.snapshot.template().requirements().values().stream().mapToInt(Integer::intValue).sum(),"Material use mismatch "+used[0]);actor.discard();pass(f);});
    }
    @GameTest(template="empty",timeoutTicks=500)
    public static void terrainFinishPreservesGateWallsStairAndRoadFloor(GameTestHelper h){
        var f=fixture(h);var p=plan(f,"gate_stone");built(f,p);var l=h.getLevel();
        l.setBlock(f.at,com.hkin.exiledsettlement.registry.ModBlocks.SETTLEMENT_CORE.get().defaultBlockState(),2);f.s.activate();
        var before=new LinkedHashMap<BlockPos,net.minecraft.world.level.block.state.BlockState>();
        for(var cell:p.snapshot.template().placements())if(cell.mode().isFinalStructure())before.put(cell.position(),l.getBlockState(cell.position()));
        try{var result=InstantTerrainService.finish(l,f.s);
            h.assertTrue(result.failedRoads()==0,"Gate inner/outer roads were not both connected: "+result);
            for(var e:before.entrySet())h.assertTrue(l.getBlockState(e.getKey()).equals(e.getValue()),"Terrain finish rewrote fortification at "+e.getKey());
            for(var floor:FortificationService.passageFloors(p.snapshot.template()))h.assertTrue(RoadSpaceData.get(l).contains(floor),"Terrain finish removed gate road registration");
            System.out.println("FORTIFICATION_TERRAIN_FINISH "+result);pass(f);
        }finally{InstantTerrainService.disable(l,f.s);f.clean();}
    }
    @GameTest(template="empty",timeoutTicks=200)
    public static void gateAlongZHasCorrectAssemblyAndRoadWidth(GameTestHelper h){
        var f=fixture(h);var a=f.at.offset(10,-1,5);var p=plan(f,"gate_stone",a,a.south(12));built(f,p);var l=h.getLevel();
        h.assertTrue(FortificationService.change(l,root(p),2,false,null),"Z gate cannot close");
        h.assertTrue(FortificationService.passageFloors(p.snapshot.template()).size()==12,"Z road width incorrect");
        h.assertTrue(FortificationService.change(l,root(p),0,true,null),"Z gate cannot open");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200)
    public static void automaticGateOpensForResidentAndClosesAfterDeparture(GameTestHelper h){
        var f=fixture(h);var p=plan(f,"gate_wood");built(f,p);var l=h.getLevel();var root=root(p);
        var actor=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(l);
        actor.setNoAi(true);actor.getPersistentData().putString(CitizenProjectionService.SETTLEMENT_ID_TAG,f.s.id().toString());
        actor.moveTo(root.getX()+1.5,root.getY(),root.getZ()-4.5,0,0);l.addFreshEntity(actor);f.s.activate();
        h.assertTrue(FortificationService.change(l,root,1,false,null),"Cannot enable auto gate");FortificationService.gateTick(l,root);
        h.assertTrue(l.getBlockState(root).getValue(CityGateBlock.OPEN),"Resident was not admitted");actor.discard();FortificationService.gateTick(l,root);
        h.assertTrue(!l.getBlockState(root).getValue(CityGateBlock.OPEN),"Auto gate remained open after departure");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=400)
    public static void residentPhysicallyCrossesOpenGateAndSealedGateHasNoPath(GameTestHelper h){
        var f=fixture(h);var p=plan(f,"gate_stone");built(f,p);var l=h.getLevel();var root=root(p);var center=root.east();
        // Block bypasses beyond the selected wall; this proof must pass through the real opening.
        for(int dz=-5;dz<=10;dz++)for(int dx:new int[]{-2,2})for(int y=0;y<=7;y++)l.setBlock(center.offset(dx,y,dz-1),Blocks.STONE.defaultBlockState(),2);
        var actor=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(l);
        actor.getPersistentData().putString(CitizenProjectionService.SETTLEMENT_ID_TAG,f.s.id().toString());
        actor.moveTo(center.getX()+.5,p.first.getY()+1,p.first.getZ()-3.5,0,0);l.addFreshEntity(actor);
        var destination=p.at(p.length/2,7,p.first.getY()+1);
        FortificationService.change(l,root,2,false,null);
        var sealed=actor.getNavigation().createPath(destination,0);
        h.assertTrue(sealed==null||!sealed.canReach(),"Sealed gate remains traversable");
        FortificationService.change(l,root,0,true,null);
        actor.getNavigation().stop();actor.setOnGround(true);
        ((CitizenGroundNavigation)actor.getNavigation()).destination(f.s,actor.blockPosition(),destination);
        var path=actor.getNavigation().createPath(destination,0);
        System.out.println("FORTIFICATION_PATH open="+path+" end="+(path==null?"null":path.getEndNode())+" start="+actor.position()+" target="+destination);
        h.assertTrue(path!=null&&path.canReach(),"Open gate has no actual resident path");
        double start=actor.getZ();boolean[] crossed={false};
        h.onEachTick(()->{
            if(actor.getZ()>=p.first.getZ() && actor.getZ()<p.first.getZ()+4){h.assertTrue(Math.abs(actor.getX()-(center.getX()+.5))<1.6,"Resident bypassed doorway");crossed[0]=true;}
            if(l.getGameTime()%20==0)actor.getNavigation().moveTo(destination.getX()+.5,destination.getY(),destination.getZ()+.5,1);
        });
        h.succeedWhen(()->{h.assertTrue(crossed[0]&&actor.getZ()>p.first.getZ()+5&&actor.getZ()-start>8,"Resident has not crossed real gate");actor.discard();pass(f);});
    }
    @GameTest(template="empty",timeoutTicks=400)
    public static void residentApproachesClosedAutomaticGateFromBeyondSensorRange(GameTestHelper h){
        var f=fixture(h);var p=plan(f,"gate_stone");built(f,p);var l=h.getLevel();var root=root(p);var center=root.east();
        l.setBlock(f.at,com.hkin.exiledsettlement.registry.ModBlocks.SETTLEMENT_CORE.get().defaultBlockState(),2);f.s.activate();
        for(int dz=-12;dz<=10;dz++)for(int dx:new int[]{-2,2})for(int y=0;y<=7;y++)l.setBlock(center.offset(dx,y,dz-1),Blocks.STONE.defaultBlockState(),2);
        var actor=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(l);
        actor.getPersistentData().putString(CitizenProjectionService.SETTLEMENT_ID_TAG,f.s.id().toString());
        actor.moveTo(center.getX()+.5,p.first.getY()+1,p.first.getZ()-8.5,0,0);actor.setOnGround(true);l.addFreshEntity(actor);
        h.assertTrue(FortificationService.change(l,root,1,false,null),"Cannot initialize closed automatic gate");
        var target=p.at(p.length/2,7,p.first.getY()+1);boolean[] opened={false};double start=actor.getZ();
        h.onEachTick(()->{opened[0]|=l.getBlockState(root).getValue(CityGateBlock.OPEN);
            if(l.getGameTime()%20==0){((CitizenGroundNavigation)actor.getNavigation()).destination(f.s,actor.blockPosition(),target);actor.getNavigation().moveTo(target.getX()+.5,target.getY(),target.getZ()+.5,1);}
        });
        h.succeedWhen(()->{h.assertTrue(opened[0]&&actor.getZ()>p.first.getZ()+5&&actor.getZ()-start>13,"Resident has not passed scheduled automatic gate");
            System.out.println("FORTIFICATION_AUTO_WALK distance="+(actor.getZ()-start));actor.discard();pass(f);});
    }
    @GameTest(template="empty",timeoutTicks=400)
    public static void residentClimbsTwoWideStoneWallStairs(GameTestHelper h){
        var f=fixture(h);var p=plan(f,"wall_stone");built(f,p);var l=h.getLevel();
        var actor=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(l);
        var start=p.at(-5,4,p.first.getY()+1);var target=p.at(3,1,p.first.getY()+5);
        actor.moveTo(start.getX()+.5,start.getY(),start.getZ()+.5,0,0);actor.setOnGround(true);l.addFreshEntity(actor);
        h.onEachTick(()->{if(l.getGameTime()%20==0)actor.getNavigation().moveTo(target.getX()+.5,target.getY(),target.getZ()+.5,1);});
        h.succeedWhen(()->{h.assertTrue(actor.getY()>=target.getY()-.1&&actor.distanceToSqr(target.getX()+.5,target.getY(),target.getZ()+.5)<2,"Resident has not climbed onto wall walkway");
            System.out.println("FORTIFICATION_STAIR_WALK start="+start+" end="+actor.position());actor.discard();pass(f);});
    }
    @GameTest(template="empty",timeoutTicks=200)
    public static void reversedGateKeepsInteriorOnDrawnRightAndAssemblesCorrectly(GameTestHelper h){
        var f=fixture(h);var a=f.at.offset(10,-1,6);var p=plan(f,"gate_stone",a.east(12),a);built(f,p);var l=h.getLevel();
        h.assertTrue(p.at(0,4,a.getY()).getZ()<a.getZ(),"Reversed line did not move stairs inside");
        h.assertTrue(FortificationService.change(l,root(p),2,false,null),"Reversed gate did not assemble");
        h.assertTrue(FortificationService.passageFloors(p.snapshot.template()).size()==12,"Reversed corridor wrong");
        var from=p.at(p.length/2,-3,a.getY()+1);var to=p.at(p.length/2,6,a.getY()+1);
        h.assertTrue(FortificationService.sealedBetween(l,f.s,from,to),"Closed gate failure is not diagnosed");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=1000)
    public static void realWarehouseSupplyAndResidentWorkFinishSmallWall(GameTestHelper h){
        var f=fixture(h);var l=h.getLevel();var p=plan(f,"wall_wood",f.at.offset(8,-1,6),f.at.offset(9,-1,6));
        var result=place(f,p);h.assertTrue(result.success(),"Cannot publish actual logistics fixture");var site=result.value();
        l.setBlock(f.at,com.hkin.exiledsettlement.registry.ModBlocks.SETTLEMENT_CORE.get().defaultBlockState(),2);
        var store=f.at.east(2);l.setBlock(store,Blocks.BARREL.defaultBlockState(),2);
        var warehouse=f.s.addBuilding(BuildingType.WAGON,store,Direction.NORTH,store,store,0,1);
        warehouse.updateFunction(true,BuildingStatus.OPERATIONAL,27,List.of(store));
        var barrel=(net.minecraft.world.level.block.entity.BarrelBlockEntity)l.getBlockEntity(store);
        barrel.setItem(0,new ItemStack(Items.SPRUCE_LOG,32));barrel.setItem(1,new ItemStack(Items.IRON_AXE));
        barrel.setItem(2,new ItemStack(Items.IRON_PICKAXE));barrel.setItem(3,new ItemStack(Items.IRON_SHOVEL));barrel.setItem(4,new ItemStack(Items.BREAD,64));
        var c=f.s.citizens().iterator().next();c.assignProfession(CitizenProfession.WORKER,null);f.s.setProfessionTarget(CitizenProfession.WORKER,1);
        c.insertIntoInventory(new ItemStack(Items.BREAD,16));
        var actor=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(l);
        actor.getPersistentData().putString(CitizenProjectionService.SETTLEMENT_ID_TAG,f.s.id().toString());actor.getPersistentData().putString(CitizenProjectionService.CITIZEN_ID_TAG,c.id().toString());
        actor.moveTo(store.getX()+.5,store.getY(),store.getZ()+2.5,0,0);actor.setOnGround(true);l.addFreshEntity(actor);c.updateProjection(actor.getUUID(),actor.blockPosition());
        c.startTask(CitizenWorkState.TO_CONSTRUCTION_SUPPLY,store,warehouse.id(),site.id());
        l.setDayTime(6000);f.s.activate();var start=actor.position();double[] walked={0};net.minecraft.world.phys.Vec3[] previous={start};
        h.onEachTick(()->{walked[0]+=actor.position().distanceTo(previous[0]);previous[0]=actor.position();});
        h.runAfterDelay(850,()->{
            Map<UUID,Integer> perCitizen=new LinkedHashMap<>();
            f.s.citizens().forEach(resident->perCitizen.put(resident.id(),resident.inventory().stream().filter(s->s.is(Items.SPRUCE_LOG)).mapToInt(ItemStack::getCount).sum()));
            int held=perCitizen.values().stream().mapToInt(Integer::intValue).sum();
            int stored=WarehouseInventoryService.countItem(l,warehouse,Items.SPRUCE_LOG);
            System.out.println("FORTIFICATION_LOGISTICS distance="+walked[0]+" stored="+stored+" held="+held+" perCitizen="+perCitizen+" firstActor="+c.id()+" state="+c.workState()+" failure="+c.workFailure()+" site="+(f.s.blueprint(site.id())!=null));
            h.assertTrue(f.s.blueprint(site.id())==null&&f.s.buildings().stream().anyMatch(b->b.type()==BuildingType.CITY_WALL),"Actual worker did not finish wall: "+c.workFailure());
            h.assertTrue(walked[0]>4&&stored+held==32-p.snapshot.template().requirements().get(Items.SPRUCE_LOG),"Warehouse/material/movement chain failed");
            actor.discard();pass(f);
        });
    }
}
