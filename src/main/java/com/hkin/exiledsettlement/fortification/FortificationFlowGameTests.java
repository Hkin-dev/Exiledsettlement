package com.hkin.exiledsettlement.fortification;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.network.*;
import com.hkin.exiledsettlement.settlement.*;
import com.hkin.exiledsettlement.terrain.*;
import net.minecraft.core.*;
import net.minecraft.gametest.framework.*;
import net.minecraft.server.level.*;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.*;
import java.util.*;

@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_wallflow030") @PrefixGameTestTemplate(false)
public final class FortificationFlowGameTests {
    @net.neoforged.bus.api.SubscribeEvent public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent e){if("wallflow030".equals(System.getProperty("exiledsettlement.testSuite")))e.register(FortificationFlowGameTests.class);}
    private static int serial;
    private record F(GameTestHelper h,BlockPos core,SettlementRecord s){ServerLevel l(){return h.getLevel();}BlockPos at(int x,int z){return core.offset(x,-1,z);}void close(){s.deactivate();InstantTerrainService.disable(l(),s);}}
    private static F fixture(GameTestHelper h,UUID owner,boolean wide){
        var l=h.getLevel();var core=new BlockPos(2100000+serial++*2048,100,2100000);
        int left=wide?-192:-12,right=wide?192:58;
        for(int x=(core.getX()+left)>>4;x<=(core.getX()+right)>>4;x++)for(int z=(core.getZ()-12)>>4;z<=(core.getZ()+44)>>4;z++)l.setChunkForced(x,z,true);
        for(var p:BlockPos.betweenClosed(core.offset(left,-3,-12),core.offset(right,-1,44)))l.setBlock(p,Blocks.STONE.defaultBlockState(),2);
        l.setBlock(core,com.hkin.exiledsettlement.registry.ModBlocks.SETTLEMENT_CORE.get().defaultBlockState(),2);
        var s=SettlementSavedData.get(l).createOrRecover(core,owner,"Wall flow").value();
        if(wide)while(s.level().next()!=null)s.upgradeLevel();
        s.terrain().enabled=false;s.autoRoads().enabled=false;s.decorations().enabled=false;s.deactivate();return new F(h,core,s);
    }
    private static FortificationLayout wall(F f,String mode,int a,int b){return new FortificationLayout(mode,List.of(f.at(a,6),f.at(b,6)),true,List.of(),List.of(),0);}
    private static FortificationRoutePlan survey(F f,FortificationLayout intent){
        var p=new FortificationRoutePlan(FortificationConnections.resolve(f.s,intent));
        for(int i=0;i<20000&&p.snapshot==null&&p.problem.isEmpty();i++)p.survey(f.l(),f.s,128);
        f.h.assertTrue(p.snapshot!=null,"Survey failed: "+p.problem);return p;
    }
    private static void built(F f,CustomTemplateSnapshot p){var t=p.template();for(var c:t.placements())f.l().setBlock(c.position(),c.state(),2);f.s.addBuilding(t.type(),t.anchor(),t.facing(),t.minCorner(),t.maxCorner(),0,1).withCustomTemplate(p);}
    private static void pending(F f,CustomTemplateSnapshot p){f.s.activate();var result=BlueprintService.placeCustom(f.l(),f.s.ownerId(),p,null);f.h.assertTrue(result.success(),"Publication failed: "+result.reason());}
    private static void disjoint(GameTestHelper h,CustomTemplateSnapshot a,CustomTemplateSnapshot b){var owned=new HashSet<BlockPos>();for(var c:a.template().placements())owned.add(c.position());for(var c:b.template().placements())h.assertTrue(!owned.contains(c.position()),"Joint charges/owns a shared block: "+c.position());}
    private static void pass(F f){f.close();System.out.println("WALLFLOW030_PASS");f.h.succeed();}
    private static void restart(F f,String role){System.out.println("WALLFLOW030_RESTART_"+role+" settlement="+f.s.id()+" anchor="+f.core());SettlementSavedData.get(f.l()).touch();}

    @GameTest(template="empty",timeoutTicks=100) public static void clientDraftAndProtocolAcceptWallPointsBeyond128(GameTestHelper h)throws Exception{
        var type=Class.forName("com.hkin.exiledsettlement.client.FortificationEditorState");var constructor=type.getDeclaredConstructor();constructor.setAccessible(true);var draft=constructor.newInstance();
        var reset=type.getDeclaredMethod("reset",String.class);reset.setAccessible(true);reset.invoke(draft,"wall_stone");var click=type.getDeclaredMethod("click",BlockPos.class);click.setAccessible(true);
        click.invoke(draft,new BlockPos(-200,99,-200));click.invoke(draft,new BlockPos(200,99,200));
        var get=type.getDeclaredMethod("layout");get.setAccessible(true);var intent=(FortificationLayout)get.invoke(draft);
        var buf=new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(),h.getLevel().registryAccess());
        try{PlanFortificationPayload.STREAM_CODEC.encode(buf,new PlanFortificationPayload(intent));h.assertTrue(PlanFortificationPayload.STREAM_CODEC.decode(buf).layout().equals(intent),"Long intent changed in transit");}finally{buf.release();}
        h.assertTrue(intent.nodes().size()==2,"Client discarded the distant wall point");System.out.println("WALLFLOW030_PASS");h.succeed();
    }
    @GameTest(template="empty",timeoutTicks=100) public static void longWallSnapshotReloadsButImportedBuildingsKeepTheirOwnBound(GameTestHelper h){
        var a=new BlockPos(-200,99,20);var b=new BlockPos(200,99,20);var placements=List.of(new BlueprintPlacement(a,Blocks.STONE_BRICKS.defaultBlockState(),Blocks.STONE_BRICKS.asItem()),new BlueprintPlacement(b,Blocks.STONE_BRICKS.defaultBlockState(),Blocks.STONE_BRICKS.asItem()));var entries=List.of(new BlueprintEntrance(a.above(),Direction.NORTH));
        var intent=new FortificationLayout("wall_stone",List.of(a,b),true,List.of(),List.of(),0);
        var wall=CustomTemplateSnapshot.createFortification("Long wall",BuildingType.CITY_WALL,a,Direction.NORTH,placements,entries,intent.save());
        h.assertTrue(CustomTemplateSnapshot.load(wall.save()).save().equals(wall.save()),"Long wall changes on NBT reload");boolean rejected=false;
        try{CustomTemplateSnapshot.create("Imported house",BuildingType.HOUSE,a,Direction.NORTH,placements,entries);}catch(IllegalArgumentException expected){rejected=true;}
        h.assertTrue(rejected,"Relaxing walls also relaxed imported buildings");System.out.println("WALLFLOW030_PASS");h.succeed();
    }
    @GameTest(template="empty",timeoutTicks=300) public static void actual360BlockWallSurveyKeepsFrozenHeightCostAndPersistence(GameTestHelper h){
        var f=fixture(h,UUID.randomUUID(),true);var p=survey(f,wall(f,"wall_stone",-180,180));var t=p.snapshot.template();
        h.assertTrue(t.width()>128&&t.placementAt(f.at(-180,6).above())!=null&&t.placementAt(f.at(180,6).above())!=null,"Long wall was clipped");
        int material=t.requirements().values().stream().mapToInt(Integer::intValue).sum();long structures=t.placements().stream().filter(c->c.mode().isFinalStructure()&&!c.state().isAir()).count();h.assertTrue(material==structures&&material>1000,"Long wall lost material costs");
        pending(f,p.snapshot);var loaded=SettlementRecord.load(f.s.save(f.l().registryAccess()),f.l().registryAccess());h.assertTrue(loaded.blueprints().iterator().next().customTemplate().save().equals(p.snapshot.save()),"Saved long wall was truncated");
        for(int x=-180;x<=180;x++)h.assertTrue(FortificationGroundContract.feet(t).get(BlockPos.asLong(f.at(x,6).getX(),0,f.at(x,6).getZ()))==99,"Long wall foot changed");
        System.out.println("WALLFLOW030_LONG width="+t.width()+" blocks="+t.placements().size()+" materials="+material);restart(f,"LONG");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200) public static void samePendingEndpointPublishesTwoIndependentNonoverlappingWalls(GameTestHelper h){
        var f=fixture(h,UUID.randomUUID(),false);var old=survey(f,wall(f,"wall_stone",8,24));pending(f,old.snapshot);var before=old.snapshot.save();
        var next=survey(f,wall(f,"wall_stone",24,44));h.assertTrue(next.layout.nodes().getFirst().getX()==f.at(25,6).getX(),"Shared endpoint did not continue at adjacent column");
        disjoint(h,old.snapshot,next.snapshot);pending(f,next.snapshot);h.assertTrue(f.s.blueprints().size()==2&&before.equals(old.snapshot.save()),"Continuing overwrote existing paid/pending geometry");restart(f,"JOINT");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200) public static void completedWallCanContinueFromEitherEndAndTurnWithoutTakingOldCells(GameTestHelper h){
        var f=fixture(h,UUID.randomUUID(),false);var old=survey(f,wall(f,"wall_stone",8,24));built(f,old.snapshot);
        var reverse=survey(f,wall(f,"wall_stone",8,-6));h.assertTrue(!reverse.layout.insideRight(),"Reverse continuation lost the old inner side");disjoint(h,old.snapshot,reverse.snapshot);
        var turn=survey(f,new FortificationLayout("wall_stone",List.of(f.at(24,6),f.at(24,32)),true,List.of(),List.of(),0));disjoint(h,old.snapshot,turn.snapshot);pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200) public static void gateEdgesAcceptTheSameClickedEndpointOnBothSides(GameTestHelper h){
        var f=fixture(h,UUID.randomUUID(),false);var gate=survey(f,FortificationLayout.gate("gate_stone",f.at(24,6),Direction.NORTH,Integer.MIN_VALUE));pending(f,gate.snapshot);
        var left=survey(f,wall(f,"wall_stone",8,21));var right=survey(f,wall(f,"wall_stone",27,44));disjoint(h,gate.snapshot,left.snapshot);disjoint(h,gate.snapshot,right.snapshot);pending(f,left.snapshot);pending(f,right.snapshot);
        h.assertTrue(f.s.blueprints().size()==3,"Gate and both wall sites did not coexist");restart(f,"GATE");pass(f);
    }
    @GameTest(template="empty",timeoutTicks=200) public static void wallMiddleAndGateOpeningRemainProtected(GameTestHelper h){
        var f=fixture(h,UUID.randomUUID(),false);var old=survey(f,wall(f,"wall_stone",8,24));pending(f,old.snapshot);boolean blocked=false;
        try{FortificationConnections.resolve(f.s,new FortificationLayout("wall_stone",List.of(f.at(16,6),f.at(16,30)),true,List.of(),List.of(),0));}catch(IllegalArgumentException expected){blocked=true;}
        h.assertTrue(blocked,"Body crossing was treated as a valid endpoint");var other=fixture(h,UUID.randomUUID(),false);var gate=survey(other,FortificationLayout.gate("gate_stone",other.at(24,6),Direction.NORTH,Integer.MIN_VALUE));pending(other,gate.snapshot);blocked=false;
        try{FortificationConnections.resolve(other.s,wall(other,"wall_stone",24,44));}catch(IllegalArgumentException expected){blocked=true;}
        h.assertTrue(blocked,"A wall could enter the actual gate opening");other.close();pass(f);
    }

    private record Live(F f,ServerPlayer player,Map<UUID,ServerPlayer> online){void close(){PlayerWorksService.cancel(player);online.remove(player.getUUID(),player);f.close();}}
    @SuppressWarnings("unchecked") private static Live live(GameTestHelper h)throws Exception{
        var p=h.makeMockServerPlayerInLevel();p.setUUID(UUID.randomUUID());var f=fixture(h,p.getUUID(),false);p.moveTo(f.core().getCenter());
        var ids=List.of(WorksSelectionPayload.TYPE.id(),WorksPreviewPayload.TYPE.id(),BridgePreviewPayload.TYPE.id(),ClearPlacementPayload.TYPE.id());
        var channels=new HashMap<net.minecraft.resources.ResourceLocation,net.neoforged.neoforge.network.registration.NetworkChannel>();
        for(var id:ids)channels.put(id,new net.neoforged.neoforge.network.registration.NetworkChannel(id,"33"));
        net.neoforged.neoforge.network.registration.ChannelAttributes.setPayloadSetup(p.connection.getConnection(),new net.neoforged.neoforge.network.registration.NetworkPayloadSetup(Map.of(net.minecraft.network.ConnectionProtocol.PLAY,channels)));
        var field=net.minecraft.server.players.PlayerList.class.getDeclaredField("playersByUUID");field.setAccessible(true);var online=(Map<UUID,ServerPlayer>)field.get(h.getLevel().getServer().getPlayerList());
        h.assertTrue(online.putIfAbsent(p.getUUID(),p)==null,"Mock UUID collides");f.s.activate();return new Live(f,p,online);
    }
    private static void auto(GameTestHelper h,boolean gate)throws Exception{
        var live=live(h);var f=live.f();String mode=gate?"gate_stone":"wall_stone";PlayerWorksService.begin(live.player(),f.s,mode);
        PlayerWorksService.selectFortification(live.player(),gate?FortificationLayout.gate(mode,f.at(24,6),Direction.NORTH,Integer.MIN_VALUE):wall(f,mode,8,40));
        h.startSequence().thenWaitUntil(()->h.assertTrue(!f.s.blueprints().isEmpty(),"No automatic worksite yet; no confirm packet is sent by this test"))
            .thenExecute(()->{h.assertTrue(f.s.blueprints().size()==1&&!PlayerWorksService.active(live.player()),"Auto submission duplicates or remains active");live.close();System.out.println("WALLFLOW030_PASS");}).thenSucceed();
    }
    @GameTest(template="empty",timeoutTicks=800) public static void finishingWallRegistersWithoutAnyConfirmationPacket(GameTestHelper h)throws Exception{auto(h,false);}
    @GameTest(template="empty",timeoutTicks=800) public static void placingGateRegistersWithoutAnyConfirmationPacket(GameTestHelper h)throws Exception{auto(h,true);}
    @GameTest(template="empty",timeoutTicks=300) public static void escapeDuringSurveyCancelsWithoutRegistration(GameTestHelper h)throws Exception{
        var live=live(h);PlayerWorksService.begin(live.player(),live.f().s,"wall_stone");PlayerWorksService.selectFortification(live.player(),wall(live.f(),"wall_stone",8,40));PlayerWorksService.cancel(live.player());
        h.runAtTickTime(120,()->{h.assertTrue(live.f().s.blueprints().isEmpty(),"Cancelled draft registered later");live.close();System.out.println("WALLFLOW030_PASS");h.succeed();});
    }
    @GameTest(template="empty",timeoutTicks=300) public static void inactiveSettlementCannotAutoRegisterAfterSurveyStarted(GameTestHelper h)throws Exception{
        var live=live(h);PlayerWorksService.begin(live.player(),live.f().s,"wall_stone");PlayerWorksService.selectFortification(live.player(),wall(live.f(),"wall_stone",8,40));live.f().s.deactivate();
        h.runAtTickTime(120,()->{h.assertTrue(live.f().s.blueprints().isEmpty(),"Lost authority still published a worksite");live.close();System.out.println("WALLFLOW030_PASS");h.succeed();});
    }
}
