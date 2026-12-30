package com.hkin.exiledsettlement.fortification;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.settlement.*;
import com.hkin.exiledsettlement.terrain.*;
import net.minecraft.core.*;
import net.minecraft.gametest.framework.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.*;
import java.util.*;

@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_wallground")
@PrefixGameTestTemplate(false)
public final class FortificationGroundGameTests {
    @net.neoforged.bus.api.SubscribeEvent public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent e){if("wallground028".equals(System.getProperty("exiledsettlement.testSuite")))e.register(FortificationGroundGameTests.class);}
    private static int serial;
    private record F(GameTestHelper h,BlockPos origin,SettlementRecord s){ServerLevel l(){return h.getLevel();}BlockPos at(int x,int z){return origin.offset(x,-1,z);}void close(){InstantTerrainService.disable(l(),s);s.deactivate();}}
    private static F fixture(GameTestHelper h){
        var l=h.getLevel();var origin=new BlockPos(750000+serial++*256,100,750000);
        for(int x=-1;x<=4;x++)for(int z=-1;z<=3;z++)l.setChunkForced((origin.getX()>>4)+x,(origin.getZ()>>4)+z,true);
        for(var p:BlockPos.betweenClosed(origin.offset(-10,-6,-10),origin.offset(58,-1,46)))l.setBlock(p,Blocks.STONE.defaultBlockState(),2);
        l.setBlock(origin,com.hkin.exiledsettlement.registry.ModBlocks.SETTLEMENT_CORE.get().defaultBlockState(),2);
        var s=SettlementSavedData.get(l).createOrRecover(origin,UUID.randomUUID(),"Wall ground integration").value();
        s.terrain().enabled=false;s.autoRoads().enabled=false;s.decorations().enabled=false;s.deactivate();return new F(h,origin,s);
    }
    private static long key(BlockPos p){return BlockPos.asLong(p.getX(),0,p.getZ());}
    private static FortificationRoutePlan survey(F f,FortificationLayout layout){
        var p=new FortificationRoutePlan(layout);for(int i=0;i<20000&&p.snapshot==null&&p.problem.isEmpty();i++)p.survey(f.l(),f.s,128);
        f.h.assertTrue(p.snapshot!=null,"Survey: "+p.problem);return p;
    }
    private static FortificationRoutePlan wall(F f){return survey(f,new FortificationLayout("wall_stone",List.of(f.at(8,6),f.at(40,6)),true,List.of(),List.of(),0));}
    private static BuildingRecord build(F f,CustomTemplateSnapshot snapshot){
        var t=snapshot.template();for(var p:t.placements())if(p.mode().isFinalStructure())f.l().setBlock(p.position(),p.state(),2);
        var b=f.s.addBuilding(t.type(),t.anchor(),t.facing(),t.minCorner(),t.maxCorner(),0,1).withCustomTemplate(snapshot);FortificationService.validate(f.l(),b);return b;
    }
    private static void plateau(F f,BuildingBlueprintTemplate wall){
        var occupied=FortificationService.columns(wall);
        for(int x=4;x<=44;x++)for(int z=1;z<=16;z++)if(!occupied.contains(key(f.at(x,z))))
            for(int y=100;y<=107;y++)f.l().setBlock(new BlockPos(f.origin.getX()+x,y,f.origin.getZ()+z),y==107?Blocks.GRASS_BLOCK.defaultBlockState():Blocks.DIRT.defaultBlockState(),2);
        var anchor=f.at(24,23).above(9);
        var house=CustomTemplateSnapshot.create("High platform checkpoint",BuildingType.HOUSE,anchor,Direction.NORTH,
            List.of(new BlueprintPlacement(anchor,Blocks.STONE_BRICKS.defaultBlockState(),Blocks.STONE_BRICKS.asItem())),List.of(new BlueprintEntrance(anchor.above(),Direction.NORTH)));
        build(f,house);
    }
    private static void unchanged(F f,BuildingBlueprintTemplate t){for(var p:t.placements())if(p.mode().isFinalStructure())f.h.assertTrue(BlueprintService.matchesPlacedState(f.l().getBlockState(p.position()),p.state()),"Wall changed "+p.position());}
    private static void exposed(F f){for(int x=12;x<=36;x++)for(int z:new int[]{3,4,5,10,11,12}){
        var floor=f.at(x,z);var state=f.l().getBlockState(floor);var shape=state.getCollisionShape(f.l(),floor);
        f.h.assertTrue(state.getFluidState().isEmpty()&&!shape.isEmpty()&&shape.max(Direction.Axis.Y)>=.5,"Missing wall-foot ground "+floor+" state="+state);
        for(int dy=1;dy<=6;dy++)f.h.assertTrue(!FarmEarthworkPlan.soil(f.l().getBlockState(floor.above(dy))),"Wall buried by soil "+floor.above(dy)+" state="+f.l().getBlockState(floor.above(dy)));
    }}
    private static void pass(F f){f.close();System.out.println("WALLGROUND028_PASS");f.h.succeed();}

    @GameTest(template="empty",timeoutTicks=200) public static void profileUsesFrozenFeetInsteadOfParapets(GameTestHelper h){
        var f=fixture(h);var p=wall(f);build(f,p.snapshot);
        var feet=FortificationGroundContract.feet(p.snapshot.template());h.assertTrue(!feet.isEmpty()&&feet.values().stream().allMatch(y->y==99),"Wall foot profile follows wall top");
        var targets=FortificationGroundContract.around(f.s);h.assertTrue(targets.get(key(f.at(24,4)))==99&&targets.get(key(f.at(24,11)))==99,"Both sides lack wall-foot anchors");
        h.assertTrue(!targets.containsKey(key(f.at(24,7))),"Wall structure became a public terrain target");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=600) public static void finishRestoresBuriedWallBesideHighPlateau(GameTestHelper h){
        var f=fixture(h);var p=wall(f);build(f,p.snapshot);plateau(f,p.snapshot.template());
        h.assertTrue(f.l().getBlockState(f.at(24,4).above(8)).is(Blocks.GRASS_BLOCK),"Buried-wall precondition missing");
        f.s.activate();f.s.terrain().enabled=true;
        try{var result=InstantTerrainService.finish(f.l(),f.s);unchanged(f,p.snapshot.template());exposed(f);System.out.println("WALLGROUND028_BURIED changed="+result.changedBlocks());pass(f);}finally{f.close();}
    }
    @GameTest(template="empty",timeoutTicks=600) public static void repeatedFinishDoesNotFillWallBackIn(GameTestHelper h){
        var f=fixture(h);var p=wall(f);build(f,p.snapshot);plateau(f,p.snapshot.template());f.s.activate();f.s.terrain().enabled=true;
        try{InstantTerrainService.finish(f.l(),f.s);exposed(f);var expected=f.s.terrain().publicGround.save().getList("Goals",10).copy();
            for(int i=0;i<3;i++){InstantTerrainService.finish(f.l(),f.s);exposed(f);unchanged(f,p.snapshot.template());h.assertTrue(expected.equals(f.s.terrain().publicGround.save().getList("Goals",10)),"Repeated finish changes wall ground goals");}
            pass(f);
        }finally{f.close();}
    }
    @GameTest(template="empty",timeoutTicks=200) public static void oldHighFillIsRejectedBeforeReplacementPublication(GameTestHelper h){
        var f=fixture(h);var p=wall(f);build(f,p.snapshot);var at=f.at(24,4);
        var step=new TerrainProject.Step(at.above(),Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState());
        var project=new TerrainProject(UUID.randomUUID(),"Old high public target",at,List.of(step));project.publicGround=true;project.publicGroundVersion=PublicGroundService.HEIGHT_VERSION;project.groundSurfaces.add(at.above(8));
        f.s.terrain().projects.put(project.id,project);f.s.terrain().index(project);
        var old=f.s.terrain().publicGround.save();var goals=new net.minecraft.nbt.ListTag();var entry=new net.minecraft.nbt.CompoundTag();entry.putLong("Column",key(at));entry.putInt("Y",107);goals.add(entry);
        old.put("Goals",goals);old.putBoolean("RoadsIntegrated",true);old.putInt("Phase",0);f.s.terrain().publicGround.load(old);
        h.assertTrue(PublicGroundService.targetAt(f.s,at)==99,"Committed high target bypasses wall grade");
        var site=f.s.addBlueprint(BuildingType.CITY_WALL,at,at,Direction.NORTH,f.s.ownerId(),false,1,Map.of()).withTerrainProject(project);
        f.s.activate();String reason=TerrainService.guard(f.l(),f.s,site,step);h.assertTrue(!reason.isEmpty(),"Old high fill was authorized");
        h.assertTrue(f.l().getBlockState(at.above()).isAir(),"Read-only guard modified world");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200) public static void previousRouteAndFirstPhaseSnapshotsDeriveGroundWithoutWorldSampling(GameTestHelper h){
        var f=fixture(h);var p=wall(f);var t=p.snapshot.template();var metadata=CustomTemplateSnapshot.fortificationData(t);metadata.remove("GroundProfiles");metadata.remove("GroundProfileVersion");
        var legacy=CustomTemplateSnapshot.createFortification("Previous route",t.type(),t.anchor(),t.facing(),t.placements().stream().filter(x->x.mode().isFinalStructure()).toList(),t.entrances(),metadata);
        h.assertTrue(FortificationGroundContract.feet(legacy.template()).get(key(f.at(24,6)))==99,"Previous route inferred a parapet height");
        var first=new FortificationPlan("wall_stone",f.at(8,25),f.at(26,25));for(int i=0;i<4096&&first.snapshot==null&&first.problem.isEmpty();i++)first.survey(f.l(),f.s,32);
        h.assertTrue(first.snapshot!=null,"First-phase fixture rejected: "+first.problem);
        h.assertTrue(FortificationGroundContract.feet(first.snapshot.template()).get(key(f.at(16,25)))==99,"First-phase snapshot lacks correct frozen wall foot");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=300) public static void independentGatesKeepOwnDirectionAndSevenWideFootprint(GameTestHelper h){
        var f=fixture(h);
        for(var mode:List.of("gate_stone","gate_wood"))for(var direction:Direction.Plane.HORIZONTAL){
            var p=survey(f,FortificationLayout.gate(mode,f.at(24,16),direction,Integer.MIN_VALUE));var t=p.snapshot.template();
            long panels=t.placements().stream().filter(x->FortificationService.panel(x.state())).count();h.assertTrue(panels==12,"Independent gate panel count");
            h.assertTrue(t.placements().stream().filter(x->FortificationService.panel(x.state())).allMatch(x->x.state().getValue(CityGateBlock.FACING)==direction),"Independent rotation reversed");
            var across=direction.getClockWise();for(var x:t.placements())if(x.mode().isFinalStructure())h.assertTrue(Math.abs((x.position().getX()-f.at(24,16).getX())*across.getStepX()+(x.position().getZ()-f.at(24,16).getZ())*across.getStepZ())<=3,"Gate still contains a hidden wall line");
            h.assertTrue(FortificationService.passageFloors(t).size()==(mode.endsWith("stone")?30:21),"Independent gate platform geometry lost");
        }
        var saved=survey(f,FortificationLayout.gate("gate_stone",f.at(24,16),Direction.EAST,Integer.MIN_VALUE));var building=build(f,saved.snapshot);
        for(var cell:saved.snapshot.template().placements())if(FortificationService.panel(cell.state())){
            var closed=cell.state().setValue(CityGateBlock.OPEN,false).setValue(CityGateBlock.MODE,2);f.l().setBlock(cell.position(),closed,2);
            System.out.println("WALLGROUND028_RESTART_PANEL "+cell.position().getX()+" "+cell.position().getY()+" "+cell.position().getZ()+" "+closed);
        }
        System.out.println("WALLGROUND028_RESTART_GATE settlement="+f.s.id()+" building="+building.id()+" anchor="+saved.snapshot.template().anchor());SettlementSavedData.get(f.l()).touch();pass(f);
    }
    @GameTest(template="empty",timeoutTicks=300) public static void gateAndWallsAreSeparateSavedWorksitesWithoutSharedCells(GameTestHelper h){
        var f=fixture(h);var gate=survey(f,FortificationLayout.gate("gate_stone",f.at(24,6),Direction.NORTH,Integer.MIN_VALUE));
        var left=survey(f,new FortificationLayout("wall_stone",List.of(f.at(8,6),f.at(20,6)),true,List.of(),List.of(),0));
        var right=survey(f,new FortificationLayout("wall_stone",List.of(f.at(28,6),f.at(40,6)),true,List.of(),List.of(),0));
        var all=new HashSet<BlockPos>();for(var p:List.of(gate,left,right))for(var x:p.snapshot.template().placements())if(x.mode().isFinalStructure())h.assertTrue(all.add(x.position()),"Independent work double owns a connection cell");
        f.s.activate();var ids=new HashSet<UUID>();
        for(var p:List.of(gate,left,right)){var result=BlueprintService.placeCustom(f.l(),f.s.ownerId(),p.snapshot,null);h.assertTrue(result.success(),"Independent worksite publication: "+result.reason());ids.add(result.value().id());}
        h.assertTrue(ids.size()==3,"Wall and gate still share a worksite");var loaded=SettlementRecord.load(f.s.save(f.l().registryAccess()),f.l().registryAccess());h.assertTrue(loaded.blueprints().size()==3,"Independent worksite identity lost on reload");
        System.out.println("WALLGROUND028_RESTART_PENDING settlement="+f.s.id()+" anchor="+gate.snapshot.template().anchor());SettlementSavedData.get(f.l()).touch();pass(f);
    }
    @GameTest(template="empty",timeoutTicks=300) public static void shortTerrainWavesDoNotBecomeSawtoothWallTops(GameTestHelper h){
        var f=fixture(h);for(int x=10;x<=40;x++)for(int z=6;z<=9;z++)for(int dy=1;dy<=x%3;dy++)f.l().setBlock(f.at(x,z).above(dy),Blocks.STONE.defaultBlockState(),2);
        var p=wall(f);var feet=FortificationGroundContract.feet(p.snapshot.template());int changes=0,last=feet.get(key(f.at(8,6)));
        for(int x=9;x<=40;x++){int next=feet.get(key(f.at(x,6)));if(next!=last)changes++;last=next;}
        h.assertTrue(changes<=2,"Short terrain waves still cause frequent wall rises: "+changes);pass(f);
    }
    @GameTest(template="empty",timeoutTicks=300) public static void boundarySurvivesSnapshotAndSettlementReload(GameTestHelper h){
        var f=fixture(h);var p=wall(f);build(f,p.snapshot);var expected=FortificationGroundContract.around(f.s);var saved=f.s.save(f.l().registryAccess());
        var loaded=SettlementRecord.load(saved,f.l().registryAccess());h.assertTrue(expected.equals(FortificationGroundContract.around(loaded)),"Wall ground contract changes after NBT reload");
        h.assertTrue(loaded.buildings().iterator().next().customTemplate().save().equals(p.snapshot.save()),"Saved wall geometry changed");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=600) public static void highFormalBuildingRemainsProtectedDuringWallGroundRepair(GameTestHelper h){
        var f=fixture(h);var p=wall(f);build(f,p.snapshot);plateau(f,p.snapshot.template());var high=f.at(24,23).above(9);var before=f.l().getBlockState(high);
        f.s.activate();f.s.terrain().enabled=true;
        try{InstantTerrainService.finish(f.l(),f.s);h.assertTrue(f.l().getBlockState(high).equals(before),"Wall repair overwrote formal building");exposed(f);pass(f);}finally{f.close();}
    }
    @GameTest(template="empty",timeoutTicks=300) public static void separateGatePortsConnectTwoWideWallWalkWithoutDoubleOwnership(GameTestHelper h){
        var f=fixture(h);var gate=survey(f,FortificationLayout.gate("gate_stone",f.at(24,6),Direction.NORTH,Integer.MIN_VALUE));
        f.s.activate();var pending=BlueprintService.placeCustom(f.l(),f.s.ownerId(),gate.snapshot,null);h.assertTrue(pending.success(),"Gate publication: "+pending.reason());
        var left=survey(f,new FortificationLayout("wall_stone",List.of(f.at(8,6),f.at(20,6)),true,List.of(),List.of(),0));
        var right=survey(f,new FortificationLayout("wall_stone",List.of(f.at(28,6),f.at(40,6)),true,List.of(),List.of(),0));
        var owned=new HashSet<BlockPos>();
        for(var p:List.of(gate,left,right))for(var cell:p.snapshot.template().placements())if(cell.mode().isFinalStructure())h.assertTrue(owned.add(cell.position()),"Port double charged a cell");
        for(int x:new int[]{20,21,27,28})for(int z:new int[]{7,8}){
            var at=f.at(x,z).above(4);var t=x==20?left.snapshot.template():x==28?right.snapshot.template():gate.snapshot.template();
            h.assertTrue(t.placementAt(at)!=null,"Missing joining walk floor");
            for(int dy=1;dy<=2;dy++){var above=t.placementAt(at.above(dy));h.assertTrue(above==null||above.state().isAir(),"End parapet blocks gate-wall walk");}
        }pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200) public static void standaloneGateRejectsForgedLongHiddenWall(GameTestHelper h){
        var f=fixture(h);boolean rejected=false;
        try{new FortificationLayout("gate_stone",List.of(f.at(8,6),f.at(40,6)),true,List.of(new FortificationLayout.Gate(f.at(24,6),99)),List.of(),0);}catch(IllegalArgumentException e){rejected=true;}
        h.assertTrue(rejected,"Standalone gate accepts a concealed wall line");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200) public static void pendingWallConstrainsAlreadyPublishedGroundBeforeConstruction(GameTestHelper h){
        var f=fixture(h);var p=wall(f);f.s.activate();var site=BlueprintService.placeCustom(f.l(),f.s.ownerId(),p.snapshot,null);h.assertTrue(site.success(),"Wall publication failed");
        var at=f.at(24,4);h.assertTrue(PublicGroundService.targetAt(f.s,at)==99,"Unbuilt confirmed wall does not constrain terrain");
        h.assertTrue(f.l().getBlockState(f.at(24,7).above()).isAir(),"Planning built a free wall");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200) public static void surfaceLessLegacyFillCannotBypassWallFootGuard(GameTestHelper h){
        var f=fixture(h);var p=wall(f);build(f,p.snapshot);var at=f.at(24,4);
        var step=new TerrainProject.Step(at.above(),Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState());
        var project=new TerrainProject(UUID.randomUUID(),"Old carrier without surfaces",at,List.of(step));project.publicGround=true;project.publicGroundVersion=PublicGroundService.HEIGHT_VERSION;
        f.s.terrain().projects.put(project.id,project);f.s.terrain().index(project);var old=f.s.terrain().publicGround.save();old.putBoolean("RoadsIntegrated",true);old.putInt("Phase",0);f.s.terrain().publicGround.load(old);
        var site=f.s.addBlueprint(BuildingType.CITY_WALL,at,at,Direction.NORTH,f.s.ownerId(),false,1,Map.of()).withTerrainProject(project);
        f.s.activate();h.assertTrue(!TerrainService.guard(f.l(),f.s,site,step).isEmpty(),"Legacy fill without surface evidence can bury wall");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=2000) public static void ordinaryPlannerPublishesAndResidentPhysicallyClearsWallShoulder(GameTestHelper h){
        var f=fixture(h);var p=wall(f);build(f,p.snapshot);var at=f.at(24,4);f.l().setBlock(at.above(),Blocks.DIRT.defaultBlockState(),2);f.l().setBlock(at.above(2),Blocks.DIRT.defaultBlockState(),2);
        for(var c:f.s.citizens())c.setManualAssignment(com.hkin.exiledsettlement.citizen.CitizenProfession.HERDSMAN,null);
        var c=f.s.citizens().iterator().next();c.setManualAssignment(com.hkin.exiledsettlement.citizen.CitizenProfession.WORKER,null);c.assignProfession(com.hkin.exiledsettlement.citizen.CitizenProfession.WORKER,null);
        c.insertIntoInventory(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BREAD,16));c.insertIntoInventory(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIRT,16));
        c.receiveEquipment(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_SHOVEL));c.receiveEquipment(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_PICKAXE));
        int initialSoil=2+f.s.citizens().stream().flatMap(r->r.inventory().stream()).filter(x->x.is(net.minecraft.world.item.Items.DIRT)).mapToInt(net.minecraft.world.item.ItemStack::getCount).sum()
                +SettlementInventoryService.warehouses(f.s).stream().mapToInt(w->WarehouseInventoryService.countItem(f.l(),w,net.minecraft.world.item.Items.DIRT)).sum();
        var actor=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(f.l());h.assertTrue(actor!=null,"No worker");
        actor.moveTo(f.at(19,2).getX()+.5,100,f.at(19,2).getZ()+.5,0,0);
        actor.getPersistentData().putString(com.hkin.exiledsettlement.citizen.CitizenProjectionService.SETTLEMENT_ID_TAG,f.s.id().toString());actor.getPersistentData().putString(com.hkin.exiledsettlement.citizen.CitizenProjectionService.CITIZEN_ID_TAG,c.id().toString());c.updateProjection(actor.getUUID(),actor.blockPosition());f.l().addFreshEntity(actor);
        var data=SettlementSavedData.get(f.l());var start=actor.position();boolean[] published={false};double[] moved={0};var last=new net.minecraft.world.phys.Vec3[]{start};
        f.s.activate();f.s.terrain().enabled=true;f.l().setDayTime(6000);PublicGroundService.requestReview(f.s);
        h.onEachTick(()->{
            PublicGroundService.tick(f.l(),f.s);moved[0]+=actor.position().distanceTo(last[0]);last[0]=actor.position();
            var site=f.s.blueprints().stream().filter(b->b.terrainProject()!=null&&b.terrainProject().publicGround&&!b.terrainProject().cancelled&&b.terrainProject().steps.stream().anyMatch(x->x.position().equals(at.above(2)))).findFirst().orElse(null);
            if(site!=null){published[0]=true;if(f.l().getGameTime()%10==0){if(!site.id().equals(c.targetBlueprintId()))c.startTask(com.hkin.exiledsettlement.citizen.CitizenWorkState.TO_BLUEPRINT,at.above(2),null,site.id());com.hkin.exiledsettlement.citizen.CitizenWorkService.advanceSiteConstruction(f.l(),data,f.s,c,actor);}}
            if(!published[0]||!f.l().getBlockState(at.above()).isAir()||!f.l().getBlockState(at.above(2)).isAir())return;
            h.assertTrue(moved[0]>1,"Worker never approached wall shoulder");unchanged(f,p.snapshot.template());
            int carried=f.s.citizens().stream().flatMap(r->r.inventory().stream()).filter(x->x.is(net.minecraft.world.item.Items.DIRT)).mapToInt(net.minecraft.world.item.ItemStack::getCount).sum();
            int dropped=f.l().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,new net.minecraft.world.phys.AABB(at).inflate(12)).stream().filter(e->e.getItem().is(net.minecraft.world.item.Items.DIRT)).mapToInt(e->e.getItem().getCount()).sum();
            int stored=SettlementInventoryService.warehouses(f.s).stream().mapToInt(w->WarehouseInventoryService.countItem(f.l(),w,net.minecraft.world.item.Items.DIRT)).sum();
            int laid=0;for(var cell:BlockPos.betweenClosed(f.origin.offset(-10,-6,-10),f.origin.offset(58,8,46)))if(f.l().getBlockState(cell).is(Blocks.DIRT)||f.l().getBlockState(cell).is(Blocks.GRASS_BLOCK)||f.l().getBlockState(cell).is(Blocks.DIRT_PATH))laid++;
            h.assertTrue(carried+dropped+stored+laid==initialSoil,"Excavation dirt total: initial="+initialSoil+" carried="+carried+" dropped="+dropped+" stored="+stored+" laid="+laid);
            System.out.println("WALLGROUND028_RESIDENT moved="+moved[0]+" dirtConserved="+(carried+dropped+stored+laid)+" held="+carried+" dropped="+dropped+" stored="+stored+" laid="+laid);
            System.out.println("WALLGROUND028_RESTART_REPAIR settlement="+f.s.id()+" anchor="+p.snapshot.template().anchor());SettlementSavedData.get(f.l()).touch();actor.discard();pass(f);
            for(int dy=0;dy<=2;dy++){var cell=at.above(dy);System.out.println("WALLGROUND028_RESTART_BLOCK "+cell.getX()+" "+cell.getY()+" "+cell.getZ()+" "+f.l().getBlockState(cell));}
        });
    }
    @GameTest(template="empty",timeoutTicks=200) public static void conflictingHighFacilityAndManualRoadAreReported(GameTestHelper h){
        var f=fixture(h);var p=wall(f);var at=f.at(24,4).above(8);
        var house=CustomTemplateSnapshot.create("Protected high facility",BuildingType.HOUSE,at,Direction.NORTH,List.of(new BlueprintPlacement(at,Blocks.STONE_BRICKS.defaultBlockState(),Blocks.STONE_BRICKS.asItem())),List.of(new BlueprintEntrance(at.above(),Direction.NORTH)));build(f,house);
        var road=f.at(30,11).above(5);f.l().setBlock(road,Blocks.COBBLESTONE.defaultBlockState(),2);com.hkin.exiledsettlement.road.RoadSpaceData.get(f.l()).addAll(List.of(road),com.hkin.exiledsettlement.road.RoadTier.LEVEL_2);
        var conflicts=FortificationGroundContract.conflicts(f.l(),f.s,p.snapshot.template());
        h.assertTrue(conflicts.containsKey(at.atY(99))&&conflicts.containsKey(road.atY(99)),"New wall silently accepts protected high shoulders");
        h.assertTrue(f.l().getBlockState(at).is(Blocks.STONE_BRICKS)&&f.l().getBlockState(road).is(Blocks.COBBLESTONE),"Conflict check edited world");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=600) public static void diagonalAndCornerGroundUsesSameFrozenContract(GameTestHelper h){
        var f=fixture(h);var p=survey(f,new FortificationLayout("wall_stone",List.of(f.at(8,6),f.at(24,22),f.at(40,22)),true,List.of(),List.of(),0));build(f,p.snapshot);
        var band=FortificationGroundContract.around(f.s);int count=0;
        for(var entry:band.entrySet()){h.assertTrue(entry.getValue()==99,"Flat diagonal changed foot height");if(count++%7==0)f.l().setBlock(BlockPos.of(entry.getKey()).atY(100),Blocks.DIRT.defaultBlockState(),2);}
        f.s.activate();f.s.terrain().enabled=true;
        try{InstantTerrainService.finish(f.l(),f.s);unchanged(f,p.snapshot.template());for(var entry:band.entrySet())h.assertTrue(!FarmEarthworkPlan.soil(f.l().getBlockState(BlockPos.of(entry.getKey()).atY(100))),"Diagonal shoulder still buried");pass(f);}finally{f.close();}
    }
    @GameTest(template="empty",timeoutTicks=300) public static void independentGateRequiresGroundedApproachesBeforeConfirm(GameTestHelper h){
        var f=fixture(h);var p=new FortificationRoutePlan(FortificationLayout.gate("gate_stone",f.at(24,16),Direction.NORTH,107));
        for(int i=0;i<20000&&p.snapshot==null&&p.problem.isEmpty();i++)p.survey(f.l(),f.s,128);
        h.assertTrue(p.snapshot==null&&p.problem.contains("接到实地"),"Raised independent gate accepted an unplanned future exit: "+p.problem);pass(f);
    }
    @GameTest(template="empty",timeoutTicks=300) public static void independentGateWaitsForOwnPlatformsBeforeRaisingBody(GameTestHelper h){
        var f=fixture(h);var p=survey(f,FortificationLayout.gate("gate_stone",f.at(24,16),Direction.NORTH,100));var t=p.snapshot.template();
        var floors=FortificationService.passageFloors(t);var body=t.placements().stream().filter(x->x.mode().isFinalStructure()&&x.position().getY()>100).findFirst().orElseThrow().position();
        var assessment=FortificationConstruction.inspect(f.l(),t);
        h.assertTrue(!assessment.reason().isEmpty()&&floors.stream().allMatch(assessment.allowed())&&!assessment.allowed().test(body),"Gate body advances before its platforms exist");
        for(var floor:floors)f.l().setBlock(floor,t.placementAt(floor).state(),2);
        h.assertTrue(FortificationConstruction.reason(f.l(),t).isEmpty(),"Grounded open platforms never release gate construction");pass(f);
    }
}
