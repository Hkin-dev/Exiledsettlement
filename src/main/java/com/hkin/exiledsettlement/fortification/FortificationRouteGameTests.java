package com.hkin.exiledsettlement.fortification;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.citizen.*;
import com.hkin.exiledsettlement.decoration.*;
import com.hkin.exiledsettlement.network.PlanFortificationPayload;
import com.hkin.exiledsettlement.road.*;
import com.hkin.exiledsettlement.settlement.*;
import com.hkin.exiledsettlement.terrain.*;
import net.minecraft.core.*;
import net.minecraft.gametest.framework.*;
import net.minecraft.nbt.*;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.*;
import java.util.*;

/** Independent second-phase contract checks. Direct fixture construction is never counted as resident work. */
@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_wallroutes")
@PrefixGameTestTemplate(false)
public final class FortificationRouteGameTests {
    @net.neoforged.bus.api.SubscribeEvent
    public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent event) {
        if ("fortification_routes".equals(System.getProperty("exiledsettlement.testSuite"))) event.register(FortificationRouteGameTests.class);
    }

    private static int serial;
    private record Fixture(GameTestHelper h, BlockPos origin, SettlementSavedData data, SettlementRecord settlement,
                           List<SettlementCitizenEntity> actors) {
        ServerLevel level() { return h.getLevel(); }
        BlockPos at(int x,int z) { return origin.offset(x,-1,z); }
        void clean() { settlement.deactivate(); actors.forEach(SettlementCitizenEntity::discard); }
    }

    private static Fixture fixture(GameTestHelper h) {
        ServerLevel level=h.getLevel();
        BlockPos origin=new BlockPos(716000+(serial++)*256,100,716000);
        for(int x=-1;x<=4;x++) for(int z=-1;z<=3;z++) level.setChunkForced((origin.getX()>>4)+x,(origin.getZ()>>4)+z,true);
        for(BlockPos p:BlockPos.betweenClosed(origin.offset(-10,-5,-10),origin.offset(58,-1,46))) level.setBlock(p,Blocks.STONE.defaultBlockState(),2);
        SettlementSavedData data=SettlementSavedData.get(level);
        SettlementRecord settlement=data.createOrRecover(origin,UUID.randomUUID(),"Fortification route contract").value();
        settlement.terrain().enabled=false; settlement.autoRoads().enabled=false; settlement.decorations().enabled=false; settlement.deactivate();
        return new Fixture(h,origin,data,settlement,new ArrayList<>());
    }

    private static FortificationLayout layout(String mode,List<BlockPos> nodes,boolean insideRight,List<FortificationLayout.Gate> gates,List<BlockPos> stairs) {
        return new FortificationLayout(mode,nodes,insideRight,gates,stairs,0);
    }

    private static FortificationRoutePlan survey(Fixture f,FortificationLayout layout,boolean mustPass) {
        FortificationRoutePlan plan=new FortificationRoutePlan(layout);
        for(int i=0;i<4096 && plan.snapshot==null && plan.problem.isEmpty();i++) plan.survey(f.level(),f.settlement,32);
        if(mustPass) f.h.assertTrue(plan.snapshot!=null && plan.problem.isEmpty(),"Route survey failed: "+plan.problem);
        return plan;
    }

    private static FortificationRoutePlan straight(Fixture f,String mode,List<FortificationLayout.Gate> gates,List<BlockPos> stairs) {
        return survey(f,layout(mode,List.of(f.at(8,6),f.at(40,6)),true,gates,stairs),true);
    }

    private static FortificationLayout.Gate gate(BlockPos at) { return new FortificationLayout.Gate(at,Integer.MIN_VALUE); }

    private static BuildingRecord constructFixture(Fixture f,CustomTemplateSnapshot snapshot) {
        BuildingBlueprintTemplate template=snapshot.template();
        for(BlueprintPlacement p:template.placements()) if(p.mode().isFinalStructure()) f.level().setBlock(p.position(),p.state(),2);
        BuildingRecord building=f.settlement.addBuilding(template.type(),template.anchor(),template.facing(),template.minCorner(),template.maxCorner(),0,1).withCustomTemplate(snapshot);
        FortificationService.validate(f.level(),building);
        return building;
    }

    private static BuildingRecord constructFixture(Fixture f,FortificationRoutePlan plan) {
        // Test setup applies only the survey's declared removals, before placing its declared final structure.
        for(BlockPos clear:plan.clearances.keySet()) f.level().setBlock(clear,Blocks.AIR.defaultBlockState(),2);
        return constructFixture(f,plan.snapshot);
    }

    private static OperationResult<BlueprintRecord> publish(Fixture f,CustomTemplateSnapshot snapshot,UUID actor) {
        f.settlement.activate();
        try { return BlueprintService.placeCustom(f.level(),actor,snapshot,null); }
        finally { f.settlement.deactivate(); }
    }

    private static BlueprintRecord decorationFixture(Fixture f,String key,BlockPos anchor) {
        var entry=DecorationCatalog.ENTRIES.get("lamp_small"); f.settlement.activate();
        var result=BlueprintService.placeBlueprint(f.level(),f.settlement.ownerId(),entry.type(),anchor,Direction.SOUTH,entry.version(),false,null);
        f.settlement.deactivate(); f.h.assertTrue(result.success(),"Could not create real decoration blueprint fixture: "+result.reason());
        var feature=new DecorationState.Feature("lamp_small",entry.type(),entry.version(),anchor,Direction.SOUTH,result.value().id(),null,1);
        feature.siteReady=true; f.settlement.decorations().features.put(key,feature); return result.value();
    }

    private static boolean availableGroundColumn(Fixture f,BlockPos p) {
        try {
            var method=TerrainService.class.getDeclaredMethod("availableColumn",ServerLevel.class,SettlementRecord.class,BuildingBlueprintTemplate.class,UUID.class,BlockPos.class);
            method.setAccessible(true); return (boolean)method.invoke(null,f.level(),f.settlement,null,new UUID(0,0),p);
        } catch(ReflectiveOperationException error) { throw new IllegalStateException(error); }
    }

    @SuppressWarnings("unchecked")
    private static void singleResidentFixture(Fixture f) {
        // Initial fixture population only. The normal scheduler, inventory and resident movement remain real.
        UUID chosen=f.settlement.citizens().iterator().next().id();
        try {
            var field=SettlementRecord.class.getDeclaredField("citizens");field.setAccessible(true);
            ((Map<UUID,CitizenRecord>)field.get(f.settlement)).keySet().removeIf(id->!id.equals(chosen));
        } catch(ReflectiveOperationException error) { throw new IllegalStateException(error); }
        f.h.assertTrue(f.settlement.citizens().size()==1,"Single-resident fixture did not establish an isolated supply chain");
    }

    private static Map<BlockPos,BlockState> region(Fixture f) {
        Map<BlockPos,BlockState> states=new LinkedHashMap<>();
        for(BlockPos p:BlockPos.betweenClosed(f.origin.offset(1,-5,0),f.origin.offset(46,12,40))) states.put(p.immutable(),f.level().getBlockState(p));
        return states;
    }

    private static void unchanged(Fixture f,Map<BlockPos,BlockState> before,String context) {
        for(var entry:before.entrySet()) f.h.assertTrue(f.level().getBlockState(entry.getKey()).equals(entry.getValue()),context+" changed "+entry.getKey()+" expected="+entry.getValue()+" actual="+f.level().getBlockState(entry.getKey()));
    }

    private static Map<BlockPos,BlockState> structural(BuildingBlueprintTemplate template) {
        Map<BlockPos,BlockState> states=new LinkedHashMap<>();
        for(BlueprintPlacement p:template.placements()) if(p.mode().isFinalStructure()) {
            if(states.put(p.position(),p.state())!=null) throw new IllegalStateException("Duplicate structural position "+p.position());
        }
        return states;
    }

    private static List<BlockPos> roots(BuildingBlueprintTemplate template) {
        return template.placements().stream().filter(p->FortificationService.panel(p.state())
            && p.state().getValue(CityGateBlock.COLUMN)==0 && p.state().getValue(CityGateBlock.ROW)==0).map(BlueprintPlacement::position).toList();
    }

    private static BlockPos highestAt(BuildingBlueprintTemplate template,int x,int z) {
        return template.placements().stream().filter(p->p.mode().isFinalStructure() && !p.state().isAir()
            && p.position().getX()==x && p.position().getZ()==z).map(BlueprintPlacement::position)
            .max(Comparator.comparingInt(BlockPos::getY)).orElseThrow(()->new IllegalStateException("No wall column at "+x+","+z));
    }

    private static Set<BlockPos> flood(Set<BlockPos> cells,BlockPos start) {
        Set<BlockPos> reached=new HashSet<>(); ArrayDeque<BlockPos> queue=new ArrayDeque<>(); queue.add(start); reached.add(start);
        while(!queue.isEmpty()) { BlockPos current=queue.remove(); for(Direction d:Direction.Plane.HORIZONTAL) {
            BlockPos next=current.relative(d); if(cells.contains(next) && reached.add(next)) queue.add(next);
        }}
        return reached;
    }

    private static SettlementCitizenEntity actor(Fixture f,BlockPos standing) {
        SettlementCitizenEntity actor=com.hkin.exiledsettlement.registry.ModEntities.SETTLEMENT_CITIZEN.get().create(f.level());
        actor.moveTo(standing.getX()+.5,standing.getY(),standing.getZ()+.5,0,0); actor.setOnGround(true);
        f.level().addFreshEntity(actor); f.actors.add(actor); return actor;
    }

    private static void navigate(Fixture f,SettlementCitizenEntity actor,BlockPos standing) {
        ((CitizenGroundNavigation)actor.getNavigation()).destination(f.settlement,actor.blockPosition(),standing);
        actor.getNavigation().moveTo(standing.getX()+.5,standing.getY(),standing.getZ()+.5,1);
    }

    private static boolean arrived(SettlementCitizenEntity actor,BlockPos standing) {
        return Math.abs(actor.getY()-standing.getY())<.6 && actor.distanceToSqr(standing.getX()+.5,standing.getY(),standing.getZ()+.5)<1.6;
    }

    private static void pass(Fixture f) { f.clean(); System.out.println("FORTIFICATION_ROUTE_PASS"); f.h.succeed(); }

    private static RegistryFriendlyByteBuf buffer(GameTestHelper h) {
        return new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(),h.getLevel().registryAccess());
    }

    private static void rejectsOversizedIntent(GameTestHelper h,java.util.function.Consumer<RegistryFriendlyByteBuf> writer,String context) {
        RegistryFriendlyByteBuf b=buffer(h); boolean refused=false;
        try { writer.accept(b); PlanFortificationPayload.STREAM_CODEC.decode(b); }
        catch(IllegalArgumentException expected) { refused=true; }
        finally { b.release(); }
        h.assertTrue(refused,"Unbounded/truncated intent was not rejected by its declared count: "+context);
    }

    @GameTest(template="empty",timeoutTicks=100)
    public static void protocolRoundTripKeepsAllPlayerIntentWithoutWorldMutation(GameTestHelper h) {
        var input=new FortificationLayout("wall_stone",List.of(new BlockPos(8,99,6),new BlockPos(40,103,6),new BlockPos(40,105,32)),false,
            List.of(new FortificationLayout.Gate(new BlockPos(20,99,6),Integer.MIN_VALUE),new FortificationLayout.Gate(new BlockPos(40,103,20),103)),List.of(new BlockPos(12,99,6)),3);
        RegistryFriendlyByteBuf b=buffer(h);
        try {
            PlanFortificationPayload.STREAM_CODEC.encode(b,new PlanFortificationPayload(input));
            var output=PlanFortificationPayload.STREAM_CODEC.decode(b);
            h.assertTrue(output.layout().equals(input),"Codec changes nodes, inner side, independent gates, stairs or height offset");
            h.assertTrue(b.readableBytes()==0,"Codec leaves unconsumed bytes in a valid payload");
        } finally { b.release(); }
        System.out.println("FORTIFICATION_ROUTE_PASS"); h.succeed();
    }

    @GameTest(template="empty",timeoutTicks=100)
    public static void protocolRejectsOversizedCountsBeforeReadingTheirMissingBodies(GameTestHelper h) {
        for(int count:new int[]{-1,33,Integer.MAX_VALUE}) rejectsOversizedIntent(h,b->{b.writeUtf("wall_stone",24);b.writeVarInt(count);},"node count="+count);
        rejectsOversizedIntent(h,b->{b.writeUtf("wall_stone",24);b.writeVarInt(2);b.writeBlockPos(new BlockPos(8,99,6));b.writeBlockPos(new BlockPos(40,99,6));b.writeBoolean(true);b.writeVarInt(5);},"gate count=5");
        rejectsOversizedIntent(h,b->{b.writeUtf("wall_stone",24);b.writeVarInt(2);b.writeBlockPos(new BlockPos(8,99,6));b.writeBlockPos(new BlockPos(40,99,6));b.writeBoolean(true);b.writeVarInt(0);b.writeVarInt(9);},"stair count=9");
        System.out.println("FORTIFICATION_ROUTE_PASS"); h.succeed();
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void previewAndPermissionRetryNeverMutateWorld(GameTestHelper h) {
        Fixture f=fixture(h); Map<BlockPos,BlockState> before=region(f);
        var plan=straight(f,"wall_wood",List.of(),List.of());
        unchanged(f,before,"Preview");
        var denied=publish(f,plan.snapshot,UUID.randomUUID());
        h.assertTrue(!denied.success() && "NO_PERMISSION".equals(denied.reason()) && f.settlement.blueprints().isEmpty(),"Unauthorized caller published a route");
        var accepted=publish(f,plan.snapshot,f.settlement.ownerId());
        h.assertTrue(accepted.success() && f.settlement.blueprints().size()==1,"Owner could not retry same frozen route: "+accepted.reason());
        unchanged(f,before,"Confirmation"); pass(f);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void diagonalAndTurnProduceOneContinuousPaidBarrier(GameTestHelper h) {
        Fixture f=fixture(h); List<BlockPos> nodes=List.of(f.at(8,6),f.at(22,20),f.at(36,20));
        var plan=survey(f,layout("wall_wood",nodes,true,List.of(),List.of()),true);
        var template=plan.snapshot.template(); var states=structural(template); Set<BlockPos> barrier=new HashSet<>();
        states.forEach((p,state)->{if(p.getY()==f.origin.getY() && !state.getCollisionShape(f.level(),p).isEmpty()) barrier.add(p);});
        h.assertTrue(!barrier.isEmpty(),"No barrier at resident body height");
        h.assertTrue(flood(barrier,barrier.iterator().next()).size()==barrier.size(),"Diagonal leaves disconnected corner-only contact");
        for(BlockPos node:nodes) h.assertTrue(barrier.contains(node.above()),"Selected node was silently projected away: "+node);
        h.assertTrue(barrier.stream().anyMatch(p->p.getX()==f.at(14,0).getX() && p.getZ()>f.at(0,9).getZ()),"Second coordinate was ignored");
        int requirements=template.requirements().values().stream().mapToInt(Integer::intValue).sum();
        h.assertTrue(requirements==states.size(),"Corner overlap double-charges or loses a material target"); pass(f);
    }

    @GameTest(template="empty",timeoutTicks=700)
    public static void stoneDiagonalTurnHasTwoWideClearWalkwayAndRealRoundTrip(GameTestHelper h) {
        Fixture f=fixture(h); var nodes=List.of(f.at(8,6),f.at(22,20),f.at(40,20));
        var plan=survey(f,layout("wall_stone",nodes,true,List.of(),List.of()),true); constructFixture(f,plan);
        Set<BlockPos> floors=new HashSet<>();
        for(long packed:CustomTemplateSnapshot.fortificationData(plan.snapshot.template()).getLongArray("WalkFloors")) floors.add(BlockPos.of(packed));
        h.assertTrue(!floors.isEmpty() && flood(floors,floors.iterator().next()).size()==floors.size(),"Flat diagonal walkway has disconnected floor cells: "+floors);
        for(BlockPos floor:floors) {
            boolean wide=false;
            for(int x=-1;x<=0;x++) for(int z=-1;z<=0;z++) {
                BlockPos corner=floor.offset(x,0,z);
                wide|=floors.contains(corner) && floors.contains(corner.east()) && floors.contains(corner.south()) && floors.contains(corner.east().south());
            }
            h.assertTrue(wide,"Walkway narrows below a complete two-wide floor at "+floor);
            h.assertTrue(f.level().getBlockState(floor).isFaceSturdy(f.level(),floor,Direction.UP),"Walk floor has no real supporting top at "+floor);
            for(int y=1;y<=2;y++) h.assertTrue(f.level().getBlockState(floor.above(y)).getCollisionShape(f.level(),floor.above(y)).isEmpty(),"Parapet obstructs walkway headroom at "+floor.above(y));
        }
        BlockPos start=floors.stream().min(Comparator.comparingDouble(p->p.distSqr(nodes.getFirst()))).orElseThrow().above();
        BlockPos end=floors.stream().min(Comparator.comparingDouble(p->p.distSqr(nodes.getLast()))).orElseThrow().above();
        var actor=actor(f,start); BlockPos[] targets={end,start}; int[] stage={0}; double[] walked={0}; Vec3[] previous={actor.position()};
        h.onEachTick(()->{
            walked[0]+=actor.position().distanceTo(previous[0]); previous[0]=actor.position();
            h.assertTrue(actor.getY()>=start.getY()-.6,"Resident fell from diagonal/turn walkway at "+actor.position()+" stage="+stage[0]);
            if(stage[0]<targets.length && arrived(actor,targets[stage[0]])) stage[0]++;
            if(stage[0]<targets.length && f.level().getGameTime()%10==0) navigate(f,actor,targets[stage[0]]);
        });
        h.succeedWhen(()->{h.assertTrue(stage[0]==2 && walked[0]>45,"Resident has not completed real diagonal/turn roof round trip: stage="+stage[0]+" at="+actor.position()+" distance="+walked[0]);
            System.out.println("FORTIFICATION_ROUTE_DIAGONAL_WALK distance="+walked[0]+" floors="+floors.size());pass(f);});
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void flippingInsideKeepsExteriorLineAndMovesThickness(GameTestHelper h) {
        Fixture f=fixture(h); List<BlockPos> nodes=List.of(f.at(8,12),f.at(28,12));
        var right=survey(f,layout("wall_stone",nodes,true,List.of(),List.of()),true).snapshot.template();
        var left=survey(f,layout("wall_stone",nodes,false,List.of(),List.of()),true).snapshot.template();
        int baseline=f.at(0,12).getZ();
        Set<BlockPos> a=structural(right).keySet(),b=structural(left).keySet();
        h.assertTrue(a.stream().anyMatch(p->p.getZ()>=baseline+3) && a.stream().noneMatch(p->p.getZ()<baseline),"Right interior expands outside baseline");
        h.assertTrue(b.stream().anyMatch(p->p.getZ()<=baseline-3) && b.stream().noneMatch(p->p.getZ()>baseline),"Left interior expands outside baseline");
        h.assertTrue(a.stream().map(p->new BlockPos(p.getX(),p.getY(),2*baseline-p.getZ())).collect(java.util.stream.Collectors.toSet()).equals(b),"Interior flip changes route length or loses mirrored wall cells"); pass(f);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void actualHillIsSurveyedEvenWhenEndpointHeightsMatch(GameTestHelper h) {
        Fixture f=fixture(h);
        for(int x=10;x<=35;x++) {
            int height=x<14?1:x<18?2:x<28?3:x<32?2:1;
            for(int z=3;z<=13;z++) for(int y=1;y<=height;y++) f.level().setBlock(f.at(x,z).above(y),Blocks.STONE.defaultBlockState(),2);
        }
        var plan=straight(f,"wall_stone",List.of(),List.of()); var t=plan.snapshot.template();
        var feet=FortificationGroundContract.feet(t);int start=feet.get(BlockPos.asLong(f.at(8,6).getX(),0,f.at(8,6).getZ()));
        int previous=start,maximum=start,flat=1,longest=1,trend=0,reversals=0;
        for(int x=9;x<=40;x++){
            int current=feet.get(BlockPos.asLong(f.at(x,6).getX(),0,f.at(x,6).getZ())),rise=current-previous;
            h.assertTrue(Math.abs(rise)<=1,"Hill produces a discontinuous wall top");
            if(rise==0)flat++;else{if(trend!=0&&Integer.signum(rise)!=trend)reversals++;trend=Integer.signum(rise);flat=1;}
            longest=Math.max(longest,flat);maximum=Math.max(maximum,current);previous=current;
        }
        h.assertTrue(start==99&&maximum>=100&&maximum<=102,"Actual three-block hill ignored or replaced by a globally raised wall: start="+start+" max="+maximum);
        h.assertTrue(longest>=8&&reversals<=1,"Hill still makes short alternating wall-top waves: longest="+longest+" reversals="+reversals);
        System.out.println("FORTIFICATION_ROUTE_HILL fixedStart="+start+" crestFoot="+maximum+" finalFoot="+previous+" longestFlat="+longest+" reversals="+reversals);pass(f);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void isolatedSmallBumpAndPitDoNotCreateSawtoothWalkway(GameTestHelper h) {
        Fixture f=fixture(h);
        for(int z=6;z<=9;z++) { f.level().setBlock(f.at(18,z).above(),Blocks.STONE.defaultBlockState(),2); f.level().setBlock(f.at(26,z),Blocks.AIR.defaultBlockState(),2); }
        var t=straight(f,"wall_stone",List.of(),List.of()).snapshot.template();
        Set<Integer> heights=new HashSet<>();
        for(int x=12;x<=34;x++) heights.add(highestAt(t,f.at(x,0).getX(),f.at(0,7).getZ()).getY());
        h.assertTrue(heights.size()==1,"Single-column bump/pit introduced visible wall-top steps: "+heights);
        var pit=structural(t);
        h.assertTrue(pit.containsKey(f.at(26,7)),"Wall base leaves the small depression unfilled"); pass(f);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void noncentralGateHasHorizontalOpeningAndBothThreeDeepPlatforms(GameTestHelper h) {
        Fixture f=fixture(h); var plan=straight(f,"wall_stone",List.of(gate(f.at(18,6))),List.of());
        var template=plan.snapshot.template(); constructFixture(f,plan.snapshot);
        h.assertTrue(roots(template).size()==1,"Expected one independently placed gate");
        BlockPos root=roots(template).getFirst(); Direction outward=f.level().getBlockState(root).getValue(CityGateBlock.FACING),across=outward.getClockWise();
        BlockPos mouth=root.below().relative(outward); // Stone gate panels are inset one cell from the selected outer baseline.
        h.assertTrue(mouth.relative(across).getX()==f.at(18,6).getX() && mouth.relative(across).getZ()==f.at(18,6).getZ(),"Gate silently moved to route midpoint");
        for(int c=0;c<3;c++) for(int depth=-3;depth<=6;depth++) {
            BlockPos floor=mouth.relative(across,c).relative(outward,-depth);
            h.assertTrue(f.level().getBlockState(floor).isFaceSturdy(f.level(),floor,Direction.UP),"Missing level gate/platform floor: "+floor);
            for(int height=1;height<=4;height++) {
                BlockPos at=floor.above(height); h.assertTrue(f.level().getBlockState(at).getCollisionShape(f.level(),at).isEmpty(),"Gate or landing encroaches on four-high clearance: "+at);
            }
        }
        h.assertTrue(template.entrances().size()==2 && template.entrances().get(0).position().getY()==template.entrances().get(1).position().getY(),"Gate platforms have different standing heights"); pass(f);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void slopingGateApproachesBecomeLevelOnlyInsideDeclaredPlatforms(GameTestHelper h) {
        Fixture f=fixture(h);
        for(int x=14;x<=26;x++) for(int z=0;z<=16;z++) {
            if(z<=4) f.level().setBlock(f.at(x,z),Blocks.AIR.defaultBlockState(),2);
            if(z>=10) f.level().setBlock(f.at(x,z).above(),Blocks.STONE.defaultBlockState(),2);
        }
        BlockPos outside=f.at(24,1),inside=f.at(24,16).above();
        BlockState beforeOutside=f.level().getBlockState(outside),beforeInside=f.level().getBlockState(inside);
        var plan=straight(f,"wall_stone",List.of(new FortificationLayout.Gate(f.at(24,6),f.at(24,6).getY())),List.of());
        constructFixture(f,plan); BlockPos root=roots(plan.snapshot.template()).getFirst();
        Direction out=f.level().getBlockState(root).getValue(CityGateBlock.FACING),across=out.getClockWise();
        BlockPos mouth=root.below().relative(out);
        for(int c=0;c<3;c++) for(int depth=-3;depth<=6;depth++) {
            BlockPos floor=mouth.relative(across,c).relative(out,-depth);
            h.assertTrue(floor.getY()==f.at(24,6).getY() && f.level().getBlockState(floor).isFaceSturdy(f.level(),floor,Direction.UP),"Sloping gate platform is not fixed and supported");
            for(int y=1;y<=4;y++) h.assertTrue(f.level().getBlockState(floor.above(y)).getCollisionShape(f.level(),floor.above(y)).isEmpty(),"Old slope still blocks declared gate landing");
        }
        h.assertTrue(f.level().getBlockState(outside).equals(beforeOutside) && f.level().getBlockState(inside).equals(beforeInside),"Gate construction silently levels undeclared approach terrain");
        pass(f);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void gateOverpassRetainsFullLintelAndConnectsWithRealStairs(GameTestHelper h) {
        Fixture f=fixture(h); var plan=straight(f,"wall_stone",List.of(gate(f.at(24,6))),List.of()); constructFixture(f,plan.snapshot);
        BlockPos root=roots(plan.snapshot.template()).getFirst(); Direction out=f.level().getBlockState(root).getValue(CityGateBlock.FACING),across=out.getClockWise();
        for(int c=0;c<3;c++) for(int depth=0;depth<4;depth++) {
            BlockPos lintel=root.relative(out).relative(across,c).relative(out,-depth).above(4);
            h.assertTrue(f.level().getBlockState(lintel).isFaceSturdy(f.level(),lintel,Direction.UP),"Gate has no complete lintel over four-block opening");
        }
        long stairs=plan.snapshot.template().placements().stream().filter(p->p.state().getBlock() instanceof StairBlock).count();
        h.assertTrue(stairs>=4,"Gate raised walkway has no two-wide stair connection on both sides");
        BlockPos from=highestAt(plan.snapshot.template(),f.at(17,0).getX(),f.at(0,7).getZ()).above();
        BlockPos to=highestAt(plan.snapshot.template(),f.at(31,0).getX(),f.at(0,7).getZ()).above();
        SettlementCitizenEntity actor=actor(f,from);
        ((CitizenGroundNavigation)actor.getNavigation()).destination(f.settlement,from,to);
        var path=actor.getNavigation().createPath(to,0);
        h.assertTrue(path!=null && path.canReach(),"Wall top cannot navigate across raised gate lintel"); pass(f);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void perpendicularGatesRetainTheirOwnCorridorsWhenClosed(GameTestHelper h) {
        Fixture f=fixture(h); var nodes=List.of(f.at(8,6),f.at(36,6),f.at(36,36));
        var plan=survey(f,layout("wall_stone",nodes,true,List.of(gate(f.at(20,6)),gate(f.at(36,23))),List.of()),true);
        constructFixture(f,plan.snapshot); var template=plan.snapshot.template(); var roots=roots(template);
        h.assertTrue(roots.size()==2,"Multi-gate route lost a gate"); Set<Direction> orientations=new HashSet<>();
        for(BlockPos root:roots) {
            Direction out=f.level().getBlockState(root).getValue(CityGateBlock.FACING),across=out.getClockWise(); orientations.add(out);
            h.assertTrue(FortificationService.change(f.level(),root,2,false,null),"Gate closure rejected without obstruction");
            for(int c=0;c<3;c++) for(int depth=0;depth<4;depth++) {
                BlockPos floor=root.below().relative(out).relative(across,c).relative(out,-depth);
                h.assertTrue(FortificationService.passageFloors(template).contains(floor),"Gate corridor incorrectly uses the whole route's facing");
                h.assertTrue(RoadSpaceData.get(f.level()).contains(floor) && RoadEarthworkService.permitted(f.level(),f.settlement,floor),"Closing gate removes fixed road corridor");
                h.assertTrue(!RoadEarthworkService.permitted(f.level(),f.settlement,floor.above()),"Road permitted through wrong-height gate row");
            }
        }
        h.assertTrue(orientations.size()==2 && template.entrances().size()==4,"Different-facing gates merged their approach records");
        System.out.println("FORTIFICATION_ROUTE_RESTART_GATES settlement="+f.settlement.id()+" anchor="+template.anchor());
        for(var placement:template.placements()) if(FortificationService.panel(placement.state())) {
            BlockPos p=placement.position(); System.out.println("FORTIFICATION_ROUTE_RESTART_PANEL "+p.getX()+" "+p.getY()+" "+p.getZ()+" "+f.level().getBlockState(p));
        }
        f.data.touch();pass(f);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void existingRoadCannotBeBuriedWithoutAnExplicitGate(GameTestHelper h) {
        Fixture f=fixture(h); BlockPos crossing=f.at(18,6); RoadSpaceData.get(f.level()).addAll(List.of(crossing),RoadTier.LEVEL_1);
        var plan=survey(f,layout("wall_wood",List.of(f.at(8,6),f.at(30,6)),true,List.of(),List.of()),false);
        h.assertTrue(plan.snapshot==null && !plan.problem.isEmpty(),"Wall accepted over registered road without gate");
        var accepted=survey(f,layout("wall_wood",List.of(f.at(8,6),f.at(30,6)),true,List.of(gate(crossing)),List.of()),true);
        h.assertTrue(roots(accepted.snapshot.template()).size()==1,"Explicit gate retry lost road crossing"); pass(f);
    }

    @GameTest(template="empty",timeoutTicks=500)
    public static void dirtPathGatePreservesRoadAndResidentCrossesFractionalSurface(GameTestHelper h) {
        Fixture f=fixture(h); Map<BlockPos,BlockState> road=new LinkedHashMap<>();
        for(int x=17;x<=19;x++) for(int z=0;z<=16;z++) {
            BlockPos floor=f.at(x,z); f.level().setBlock(floor,Blocks.DIRT_PATH.defaultBlockState(),2); road.put(floor,f.level().getBlockState(floor));
        }
        RoadSpaceData.get(f.level()).addAll(road.keySet(),RoadTier.LEVEL_1);
        var plan=straight(f,"wall_stone",List.of(gate(f.at(18,6))),List.of()); unchanged(f,road,"Dirt path preview");
        constructFixture(f,plan); unchanged(f,road,"Gate construction over existing dirt path");
        var actor=actor(f,f.at(18,1).above()); BlockPos target=f.at(18,15).above(); boolean[] crossed={false}; double[] walked={0}; Vec3[] previous={actor.position()};
        h.onEachTick(()->{
            walked[0]+=actor.position().distanceTo(previous[0]); previous[0]=actor.position();
            if(Math.abs(actor.getX()-(f.at(18,0).getX()+.5))<1.5 && actor.getZ()>=f.at(0,7).getZ() && actor.getZ()<=f.at(0,9).getZ()+1 && Math.abs(actor.getY()-99.9375)<.2) crossed[0]=true;
            if(f.level().getGameTime()%10==0) navigate(f,actor,target);
        });
        h.succeedWhen(()->{h.assertTrue(crossed[0] && arrived(actor,target) && walked[0]>11,"Resident cannot cross preserved 15/16 dirt path gate: at="+actor.position()+" crossed="+crossed[0]+" distance="+walked[0]);
            unchanged(f,road,"Resident crossing");System.out.println("FORTIFICATION_ROUTE_DIRT_PATH_WALK distance="+walked[0]);pass(f);});
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void waterAndFormalStructureConflictRejectWithoutMutation(GameTestHelper h) {
        Fixture f=fixture(h);
        for(int x=20;x<=22;x++) for(int z=3;z<=12;z++) f.level().setBlock(f.at(x,z),Blocks.WATER.defaultBlockState(),2);
        var before=region(f); var water=survey(f,layout("wall_stone",List.of(f.at(8,6),f.at(36,6)),true,List.of(),List.of()),false);
        h.assertTrue(water.snapshot==null && !water.problem.isEmpty(),"Route fills across a water body"); unchanged(f,before,"Rejected water route");
        f.settlement.addBuilding(BuildingType.HOUSE,f.at(20,26),Direction.NORTH,f.at(18,23),f.at(24,29).above(6),0,1);
        var conflict=survey(f,layout("wall_wood",List.of(f.at(8,26),f.at(36,26)),true,List.of(),List.of()),false);
        h.assertTrue(conflict.snapshot==null && !conflict.problem.isEmpty() && f.settlement.blueprints().isEmpty(),"Route accepted over formal building"); unchanged(f,before,"Rejected building route"); pass(f);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void intersectingRouteIsRejectedWithoutCreatingAnEngineeringOrder(GameTestHelper h) {
        Fixture f=fixture(h); var before=region(f);
        var plan=survey(f,layout("wall_stone",List.of(f.at(8,6),f.at(32,30),f.at(8,30),f.at(32,6)),true,List.of(),List.of()),false);
        h.assertTrue(plan.snapshot==null && !plan.problem.isEmpty(),"Self-intersecting wall accepted");
        h.assertTrue(f.settlement.blueprints().isEmpty(),"Invalid sketch creates an order"); unchanged(f,before,"Invalid sketch"); pass(f);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void closedRouteRequiresExplicitExitAndAcceptsUsableGate(GameTestHelper h) {
        Fixture f=fixture(h); List<BlockPos> nodes=List.of(f.at(8,6),f.at(38,6),f.at(38,32),f.at(8,32),f.at(8,6));
        var blocked=survey(f,layout("wall_wood",nodes,true,List.of(),List.of()),false);
        h.assertTrue(blocked.snapshot==null && !blocked.problem.isEmpty(),"Closed perimeter silently removes every known exit");
        var accepted=survey(f,layout("wall_wood",nodes,true,List.of(gate(f.at(22,6))),List.of()),true);
        h.assertTrue(roots(accepted.snapshot.template()).size()==1 && accepted.snapshot.template().entrances().size()==2,"Adding an explicit gate does not repair the closed route");
        h.assertTrue(f.settlement.blueprints().isEmpty(),"Closed-route preview registered work before confirmation"); pass(f);
    }

    @GameTest(template="empty",timeoutTicks=250)
    public static void closedRaisedOnlyGateWithoutGroundedApproachesRejectsWithoutMutation(GameTestHelper h) {
        Fixture f=fixture(h);var before=region(f);var nodes=List.of(f.at(8,6),f.at(38,6),f.at(38,32),f.at(8,32),f.at(8,6));
        var raised=new FortificationLayout("wall_wood",nodes,true,List.of(new FortificationLayout.Gate(f.at(22,6),101)),List.of(),2);
        var rejected=survey(f,raised,false);
        h.assertTrue(rejected.snapshot==null && !rejected.problem.isEmpty(),"Closed perimeter accepted a sole raised gate with neither outside nor inside approach on reachable ground");
        h.assertTrue(f.settlement.blueprints().isEmpty(),"Rejected raised perimeter creates an engineering order");unchanged(f,before,"Rejected floating gate");pass(f);
    }

    @GameTest(template="empty",timeoutTicks=250)
    public static void closedWallReleasesOnlyIntersectingOptionalWorkInsideItsBounds(GameTestHelper h) {
        Fixture f=fixture(h); var nodes=List.of(f.at(8,6),f.at(38,6),f.at(38,32),f.at(8,32),f.at(8,6));
        var plan=survey(f,layout("wall_wood",nodes,true,List.of(gate(f.at(22,6))),List.of()),true);
        var inside=decorationFixture(f,"inside-lamp",f.at(26,18).above());
        var touching=decorationFixture(f,"touching-lamp",f.at(12,32).above());
        h.assertTrue(inside.progressIndex()==0 && touching.progressIndex()==0 && inside.temporaryFootings().isEmpty() && touching.temporaryFootings().isEmpty(),"Decoration fixture already contains paid work");
        BlockPos innerGround=f.at(21,23).above(),wallNeighbour=f.at(20,31).above();
        var carrier=f.settlement.addBlueprint(BuildingType.HOUSE,innerGround,f.at(3,38).above(),Direction.NORTH,f.settlement.ownerId(),false);
        var project=new TerrainProject(carrier.id(),"Optional public ground inside perimeter",innerGround,List.of(
            new TerrainProject.Step(innerGround,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState()),
            new TerrainProject.Step(wallNeighbour,Blocks.DIRT.defaultBlockState(),Blocks.AIR.defaultBlockState())));
        project.publicGround=true; project.groundSurfaces.addAll(List.of(innerGround,wallNeighbour)); carrier.withTerrainProject(project); f.settlement.terrain().index(project);
        var innerRoad=new AutoRoadState.Route(UUID.randomUUID(),innerGround,List.of(innerGround));
        var wallRoad=new AutoRoadState.Route(UUID.randomUUID(),wallNeighbour,List.of(wallNeighbour));
        f.settlement.autoRoads().routes.put("inside-route",innerRoad); f.settlement.autoRoads().routes.put("wall-route",wallRoad);
        BlockPos freeInside=f.at(21,23),wallColumn=f.at(28,32);
        h.assertTrue(availableGroundColumn(f,freeInside) && availableGroundColumn(f,wallColumn),"Ground eligibility fixture already reserved before wall");
        var before=region(f); var published=publish(f,plan.snapshot,f.settlement.ownerId()); h.assertTrue(published.success(),"Optional-work fixture prevents wall confirmation: "+published.reason());
        var innerFeature=f.settlement.decorations().owned(inside.id()); var touchingFeature=f.settlement.decorations().owned(touching.id());
        h.assertTrue(!inside.cancellationQueued() && !innerFeature.suppressed && innerFeature.siteReady,"Wall bounding box cancels unrelated interior decoration");
        h.assertTrue(touching.cancellationQueued() && touchingFeature.suppressed && !touchingFeature.siteReady,"Decoration actually touching wall was not released");
        h.assertTrue(!project.abandoned.get(0) && project.abandoned.get(1) && !project.cancelled,"Wall bounding box revokes unrelated interior public ground, or fails to retire wall neighbour: "+project.abandoned);
        h.assertTrue(!innerRoad.p0Invalidated && wallRoad.p0Invalidated,"Wall bounding box invalidates unrelated interior road, or fails to retire wall neighbour");
        h.assertTrue(availableGroundColumn(f,freeInside) && !availableGroundColumn(f,wallColumn),"Pending wall reserves empty city interior or fails to protect its actual columns");
        unchanged(f,before,"Confirming wall over optional plans");
        f.settlement.removeBlueprint(published.value().id());constructFixture(f,plan);
        h.assertTrue(availableGroundColumn(f,freeInside) && !availableGroundColumn(f,wallColumn),"Built wall reserves empty city interior or fails to protect its actual columns");pass(f);
    }

    @GameTest(template="empty",timeoutTicks=250)
    public static void closedWallWaitsForActualExitWhileAllowingItsMissingFloor(GameTestHelper h) {
        Fixture f=fixture(h);var nodes=List.of(f.at(8,6),f.at(38,6),f.at(38,32),f.at(8,32),f.at(8,6));
        var plan=survey(f,layout("wall_wood",nodes,true,List.of(gate(f.at(22,6))),List.of()),true);
        var result=publish(f,plan.snapshot,f.settlement.ownerId());h.assertTrue(result.success(),"Exit fixture cannot publish: "+result.reason());
        var site=result.value();var template=plan.snapshot.template();f.settlement.activate();
        for(BlockPos p:plan.clearances.keySet())f.level().setBlock(p,Blocks.AIR.defaultBlockState(),2);
        // Already-built foundation is fixture setup; this test checks real dispatch/closure gates, not construction cost.
        for(var p:template.placements())if(p.mode().isFinalStructure() && (p.position().getY()<=99 || FortificationService.panel(p.state())))f.level().setBlock(p.position(),p.state(),2);
        BlockPos missing=f.at(22,4),wall=f.at(8,20).above();f.level().setBlock(missing,Blocks.AIR.defaultBlockState(),2);
        var first=TimedConstructionService.first(f.level(),site,Set.of());var pending=TimedConstructionService.pending(f.level(),site,Set.of());
        h.assertTrue(first!=null && first.placement().position().equals(missing),"Missing exit floor cannot progress: first="+first+" reason="+FortificationConstruction.reason(f.level(),template));
        h.assertTrue(!pending.isEmpty() && pending.stream().allMatch(p->p.placement().position().equals(missing)),"Closed-wall dispatch exposes wall body before exit: "+pending);
        h.assertTrue(TimedConstructionService.at(f.level(),site,missing)!=null && TimedConstructionService.at(f.level(),site,wall)==null,"Targeted work bypasses exit guard");
        BlockPos root=roots(template).getFirst();h.assertTrue(!FortificationService.change(f.level(),root,2,false,null),"Construction gate can be closed while route remains pending");
        f.level().setBlock(missing,template.placementAt(missing).state(),2);
        h.assertTrue(TimedConstructionService.at(f.level(),site,wall)!=null && TimedConstructionService.pending(f.level(),site,Set.of()).stream().anyMatch(p->p.placement().position().equals(wall)),"Restored actual gate floor does not release wall work: "+FortificationConstruction.reason(f.level(),template));
        for(int x=21;x<=23;x++)for(int depth=0;depth<=2;depth++)f.level().setBlock(f.at(x,2).below(depth),Blocks.AIR.defaultBlockState(),2);
        h.assertTrue(TimedConstructionService.at(f.level(),site,wall)==null,"Gate landing with no reachable outside ground releases closed-wall body");
        for(int x=21;x<=23;x++)for(int depth=0;depth<=2;depth++)f.level().setBlock(f.at(x,2).below(depth),Blocks.STONE.defaultBlockState(),2);
        h.assertTrue(TimedConstructionService.at(f.level(),site,wall)!=null,"Reconnected outside approach cannot resume wall work");
        h.assertTrue(!FortificationService.change(f.level(),root,2,false,null),"Remaining route construction permits player closure after platform completion");pass(f);
    }

    @GameTest(template="empty",timeoutTicks=250)
    public static void longBentWallRequiresLocalArrivalAndFindsNearbyStandableApproach(GameTestHelper h) {
        Fixture f=fixture(h);var plan=survey(f,layout("wall_stone",List.of(f.at(8,6),f.at(38,6),f.at(38,32),f.at(8,32)),true,List.of(),List.of()),true);
        var result=publish(f,plan.snapshot,f.settlement.ownerId());h.assertTrue(result.success(),"Local-work fixture cannot publish: "+result.reason());
        var site=result.value();BlockPos target=f.at(8,6).above(4),center=f.at(23,20).above();
        h.assertTrue(!TimedConstructionService.arrivedAt(f.level(),site,center,target),"Empty city center counts as arrival at a distant U-wall work target");
        h.assertTrue(TimedConstructionService.arrivedAt(f.level(),site,target.offset(4,-4,4),target),"Ground-level worker within the local band cannot build higher wall cells");
        h.assertTrue(!TimedConstructionService.arrivedAt(f.level(),site,target.offset(5,-4,0),target),"Local wall work extends beyond the four-cell target band");
        var actor=actor(f,center);BlockPos approach=TimedConstructionService.approach(f.level(),site,actor,target);
        h.assertTrue(approach!=null && actor.canStandAtPosition(approach) && Math.abs(approach.getX()-target.getX())<=4 && Math.abs(approach.getZ()-target.getZ())<=4,"Approach is not a real nearby standing position: "+approach);
        h.assertTrue(TimedConstructionService.arrivedAt(f.level(),site,approach,target),"Approach cannot satisfy actual local arrival");
        var old=new FortificationPlan("wall_wood",f.at(8,40),f.at(38,40));for(int i=0;i<4096 && old.snapshot==null && old.problem.isEmpty();i++)old.survey(f.level(),f.settlement,32);
        h.assertTrue(old.snapshot!=null,"Legacy local-arrival control cannot survey: "+old.problem);
        var legacy=f.settlement.addBlueprint(BuildingType.CITY_WALL,old.snapshot.template().anchor(),f.at(2,42),Direction.NORTH,f.settlement.ownerId(),false).withCustomTemplate(old.snapshot);
        h.assertTrue(TimedConstructionService.arrivedAt(f.level(),legacy,f.at(35,40).above(),f.at(8,40).above()),"New local-band rule changes legacy wall work area");pass(f);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void routeAndPendingBlueprintKeepExactSnapshotThroughNbt(GameTestHelper h) {
        Fixture f=fixture(h); var plan=straight(f,"wall_stone",List.of(gate(f.at(24,6))),List.of(f.at(12,6)));
        var metadata=CustomTemplateSnapshot.fortificationData(plan.snapshot.template());
        h.assertTrue(!metadata.isEmpty() && metadata.getList("ResolvedGates",Tag.TAG_COMPOUND).size()==1 && metadata.getLongArray("WalkFloors").length>0,"Confirmed intent/walkway metadata not saved");
        CustomTemplateSnapshot loaded=CustomTemplateSnapshot.load(plan.snapshot.save());
        h.assertTrue(loaded.save().equals(plan.snapshot.save()) && loaded.template().placements().equals(plan.snapshot.template().placements()),"Frozen route geometry changes on snapshot NBT round-trip");
        h.assertTrue(CustomTemplateSnapshot.fortificationData(loaded.template()).equals(metadata),"Route metadata lost while rebuilding template");
        var result=publish(f,plan.snapshot,f.settlement.ownerId()); h.assertTrue(result.success(),"Unable to publish save fixture: "+result.reason());
        var restored=SettlementRecord.load(f.settlement.save(f.level().registryAccess()),f.level().registryAccess());
        var pending=restored.blueprint(result.value().id());
        h.assertTrue(pending!=null && pending.customTemplate().save().equals(plan.snapshot.save()),"Pending route loses saved geometry or identity");
        System.out.println("FORTIFICATION_ROUTE_RESTART_PENDING settlement="+f.settlement.id()+" blueprint="+result.value().id()+" anchor="+plan.snapshot.template().anchor()+" placements="+plan.snapshot.template().placements().size()+" metadata="+metadata);
        f.data.touch();pass(f);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void legacyWallSnapshotRemainsUnchangedBesideNewRoute(GameTestHelper h) {
        Fixture f=fixture(h); var old=new FortificationPlan("wall_wood",f.at(8,26),f.at(20,26));
        for(int i=0;i<4096 && old.snapshot==null && old.problem.isEmpty();i++) old.survey(f.level(),f.settlement,32);
        h.assertTrue(old.snapshot!=null,"Old wall fixture no longer surveys: "+old.problem);
        CompoundTag original=old.snapshot.save(); BuildingRecord oldBuilding=constructFixture(f,old.snapshot);
        var route=straight(f,"wall_stone",List.of(),List.of()); constructFixture(f,route.snapshot);
        var restored=SettlementRecord.load(f.settlement.save(f.level().registryAccess()),f.level().registryAccess());
        var loaded=restored.buildings().stream().filter(b->b.id().equals(oldBuilding.id())).findFirst().orElseThrow();
        h.assertTrue(loaded.customTemplate().save().equals(original),"New route silently migrates legacy wall snapshot");
        h.assertTrue(CustomTemplateSnapshot.fortificationData(loaded.customTemplate().template()).isEmpty(),"Legacy route gained new inferred layout");
        h.assertTrue(BlueprintTemplates.createForBuilding(loaded).placements().equals(old.snapshot.template().placements()),"Legacy repair/demolition geometry changes"); pass(f);
    }

    @GameTest(template="empty",timeoutTicks=500)
    public static void terrainFinishPreservesConfirmedRouteAndIndependentGateFloors(GameTestHelper h) {
        Fixture f=fixture(h); var plan=straight(f,"wall_stone",List.of(gate(f.at(24,6))),List.of(f.at(12,6))); constructFixture(f,plan.snapshot);
        f.level().setBlock(f.origin,com.hkin.exiledsettlement.registry.ModBlocks.SETTLEMENT_CORE.get().defaultBlockState(),2); f.settlement.activate();
        BlueprintBlockStateResolver.refreshCompleted(f.level(),plan.snapshot.template());
        Map<BlockPos,BlockState> before=new LinkedHashMap<>();
        for(BlockPos p:structural(plan.snapshot.template()).keySet()) before.put(p,f.level().getBlockState(p));
        try {
            InstantTerrainService.finish(f.level(),f.settlement);
            unchanged(f,before,"Terrain finish");
            for(BlockPos floor:FortificationService.passageFloors(plan.snapshot.template())) h.assertTrue(RoadSpaceData.get(f.level()).contains(floor),"Finish loses new gate platform corridor");
            pass(f);
        } finally { InstantTerrainService.disable(f.level(),f.settlement); f.clean(); }
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void cancellationRetainsOtherWallAndDoesNotSpendMaterials(GameTestHelper h) {
        Fixture f=fixture(h); var built=survey(f,layout("wall_wood",List.of(f.at(8,26),f.at(20,26)),true,List.of(),List.of()),true);
        var other=constructFixture(f,built.snapshot); var before=structural(built.snapshot.template());
        var pending=straight(f,"wall_wood",List.of(),List.of()); var result=publish(f,pending.snapshot,f.settlement.ownerId());
        h.assertTrue(result.success(),"Cancellation fixture cannot publish: "+result.reason());
        var citizen=f.settlement.citizens().iterator().next(); citizen.insertIntoInventory(new ItemStack(Items.SPRUCE_LOG,7));
        h.assertTrue(BlueprintService.cancelConstruction(f.settlement,result.value()),"Cancellation not registered");
        h.assertTrue(result.value().cancellationQueued(),"Cancellation state lost");
        h.assertTrue(f.settlement.buildings().stream().anyMatch(b->b.id().equals(other.id())),"Cancellation removes a different wall");
        h.assertTrue(citizen.inventory().stream().filter(s->s.is(Items.SPRUCE_LOG)).mapToInt(ItemStack::getCount).sum()==7,"Cancellation spends or discards carried materials");
        unchanged(f,before,"Cancellation"); pass(f);
    }

    @GameTest(template="empty",timeoutTicks=200)
    public static void protectedTimedPlacementKeepsMaterialThenRetriesNormally(GameTestHelper h) {
        Fixture f=fixture(h); var plan=survey(f,layout("wall_wood",List.of(f.at(8,6),f.at(10,6)),true,List.of(),List.of()),true);
        var result=publish(f,plan.snapshot,f.settlement.ownerId()); h.assertTrue(result.success(),"Protection fixture cannot publish: "+result.reason());
        BlueprintRecord blueprint=result.value(); f.settlement.activate();
        var work=TimedConstructionService.first(f.level(),blueprint,Set.of());
        var actor=actor(f,f.at(9,9).above()); actor.setNoAi(true);actor.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND,new ItemStack(Items.IRON_PICKAXE));
        int cleared=0;
        while(work!=null && work.placement().mode()==BlueprintPlacementMode.CLEARANCE && cleared<64) {
            BlockPos clearing=work.placement().position();h.assertTrue(f.level().getBlockState(clearing).is(Blocks.STONE),"Unexpected protection-fixture obstacle: "+clearing);
            h.assertTrue(TimedConstructionService.arrived(f.level(),blueprint,actor,clearing),"Clearance worker has not physically reached local work area");
            var removal=BlueprintService.placeTimedAt(f.level(),f.data,f.settlement,blueprint,clearing,ItemStack.EMPTY,actor);
            h.assertTrue(removal.success() && f.level().getBlockState(clearing).isAir(),"Real clearance failed before protected placement: "+removal.reason());
            cleared++;work=TimedConstructionService.first(f.level(),blueprint,Set.of());
        }
        int cobbleDrops=f.level().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,new net.minecraft.world.phys.AABB(f.origin).inflate(20)).stream().filter(e->e.getItem().is(Items.COBBLESTONE)).mapToInt(e->e.getItem().getCount()).sum();
        h.assertTrue(cleared==3 && cobbleDrops==cleared,"Real stone clearance drops were not conserved: cleared="+cleared+" cobble="+cobbleDrops);
        h.assertTrue(work!=null && work.placement().material()!=null,"No actual payable placement to protect: active="+f.settlement.active()+" clearances="+blueprint.clearanceTargets()+" first="+work);
        BlockPos target=work.placement().position(); ItemStack supplied=new ItemStack(work.placement().material(),2); BlockState before=f.level().getBlockState(target);
        java.util.function.Consumer<net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent> guard=event->{if(event.getPos().equals(target)) event.setCanceled(true);};
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(guard); f.settlement.activate();
        try {
            var denied=BlueprintService.placeTimedAt(f.level(),f.data,f.settlement,blueprint,target,supplied,actor);
            h.assertTrue(!denied.success() && supplied.getCount()==2 && f.level().getBlockState(target).equals(before),"Protection refusal consumes material or changes world");
        } finally { net.neoforged.neoforge.common.NeoForge.EVENT_BUS.unregister(guard); }
        try {
            var accepted=BlueprintService.placeTimedAt(f.level(),f.data,f.settlement,blueprint,target,supplied,actor);
            h.assertTrue(accepted.success() && supplied.getCount()==1 && BlueprintService.matchesPlacedState(f.level().getBlockState(target),work.placement().state()),"Unprotected retry does not execute the same real placement: "+accepted.reason());
            pass(f);
        } finally { f.clean(); }
    }

    @GameTest(template="empty",timeoutTicks=1000)
    public static void residentClimbsCrossesRaisedGateAndReturnsToGround(GameTestHelper h) {
        Fixture f=fixture(h); var plan=straight(f,"wall_stone",List.of(gate(f.at(24,6))),List.of(f.at(12,6))); constructFixture(f,plan.snapshot);
        BlockPos start=f.at(10,16).above(); var actor=actor(f,start);
        BlockPos before=highestAt(plan.snapshot.template(),f.at(17,0).getX(),f.at(0,7).getZ()).above();
        BlockPos after=highestAt(plan.snapshot.template(),f.at(32,0).getX(),f.at(0,7).getZ()).above();
        BlockPos[] targets={before,after,before,start}; int[] stage={0}; boolean[] crossedHigh={false,false}; double[] walked={0}; Vec3[] previous={actor.position()};
        h.onEachTick(()->{
            walked[0]+=actor.position().distanceTo(previous[0]); previous[0]=actor.position();
            if((stage[0]==1 || stage[0]==2) && Math.abs(actor.getX()-(f.at(24,0).getX()+.5))<=1.5 && actor.getY()>=f.at(0,0).getY()+4.9) crossedHigh[stage[0]-1]=true;
            if(stage[0]<targets.length && arrived(actor,targets[stage[0]])) stage[0]++;
            if(stage[0]<targets.length && f.level().getGameTime()%10==0) navigate(f,actor,targets[stage[0]]);
        });
        h.succeedWhen(()->{
            h.assertTrue(stage[0]==targets.length && crossedHigh[0] && crossedHigh[1] && actor.isAlive() && walked[0]>30,"Resident has not completed climb / gate-top crossing / return; stage="+stage[0]+" high="+Arrays.toString(crossedHigh)+" at="+actor.position());
            System.out.println("FORTIFICATION_ROUTE_WALL_WALK distance="+walked[0]+" gateTop="+Arrays.toString(crossedHigh)); pass(f);
        });
    }

    @GameTest(template="empty",timeoutTicks=500)
    public static void residentPhysicallyPassesNoncentralGateOnlyWhenOpen(GameTestHelper h) {
        Fixture f=fixture(h); var plan=straight(f,"wall_stone",List.of(gate(f.at(18,6))),List.of()); constructFixture(f,plan.snapshot);
        BlockPos root=roots(plan.snapshot.template()).getFirst(); Direction out=f.level().getBlockState(root).getValue(CityGateBlock.FACING),across=out.getClockWise();
        BlockPos center=root.relative(across);
        for(int distance=-12;distance<=12;distance++) for(int side:new int[]{-2,2}) for(int height=0;height<8;height++)
            f.level().setBlock(center.relative(out,distance).relative(across,side).above(height),Blocks.STONE.defaultBlockState(),2);
        for(int distance:new int[]{-12,12}) for(int side=-2;side<=2;side++) for(int height=0;height<8;height++)
            f.level().setBlock(center.relative(out,distance).relative(across,side).above(height),Blocks.STONE.defaultBlockState(),2);
        BlockPos start=center.relative(out,7),target=center.relative(out,-9); var actor=actor(f,start);
        FortificationService.change(f.level(),root,2,false,null); ((CitizenGroundNavigation)actor.getNavigation()).destination(f.settlement,start,target);
        var sealed=actor.getNavigation().createPath(target,0); h.assertTrue(sealed==null || !sealed.canReach(),"Sealed gate remains traversable");
        h.assertTrue(FortificationService.change(f.level(),root,0,true,null),"Open gate mode rejected");
        boolean[] crossed={false}; double[] walked={0}; Vec3[] previous={actor.position()};
        h.onEachTick(()->{
            walked[0]+=actor.position().distanceTo(previous[0]); previous[0]=actor.position();
            double along=(actor.getX()-(center.getX()+.5))*out.getStepX()+(actor.getZ()-(center.getZ()+.5))*out.getStepZ();
            double acrossGap=(actor.getX()-(center.getX()+.5))*across.getStepX()+(actor.getZ()-(center.getZ()+.5))*across.getStepZ();
            if(along<=0 && along>=-3 && Math.abs(acrossGap)<1.5 && Math.abs(actor.getY()-root.getY())<.6) crossed[0]=true;
            if(f.level().getGameTime()%10==0) navigate(f,actor,target);
        });
        h.succeedWhen(()->{h.assertTrue(crossed[0] && arrived(actor,target) && walked[0]>12,"Resident has not traversed actual gate opening");
            System.out.println("FORTIFICATION_ROUTE_GATE_WALK distance="+walked[0]); pass(f);});
    }

    @GameTest(template="empty",timeoutTicks=1600)
    public static void realWarehouseSupplyAndResidentWorkBuildBentWoodWall(GameTestHelper h) {
        Fixture f=fixture(h);singleResidentFixture(f);var plan=survey(f,layout("wall_wood",List.of(f.at(8,6),f.at(10,6),f.at(10,8)),true,List.of(),List.of()),true);
        var result=publish(f,plan.snapshot,f.settlement.ownerId()); h.assertTrue(result.success(),"Cannot publish bent-wall logistics fixture: "+result.reason());
        f.level().setBlock(f.origin,com.hkin.exiledsettlement.registry.ModBlocks.SETTLEMENT_CORE.get().defaultBlockState(),2);
        BlockPos store=f.origin.west(6); f.level().setBlock(store,Blocks.BARREL.defaultBlockState(),2);
        BuildingRecord warehouse=f.settlement.addBuilding(BuildingType.WAGON,store,Direction.NORTH,store,store,0,1);
        warehouse.updateFunction(true,BuildingStatus.OPERATIONAL,27,List.of(store));
        var barrel=(net.minecraft.world.level.block.entity.BarrelBlockEntity)f.level().getBlockEntity(store);
        Map<Item,Integer> initial=new LinkedHashMap<>(); int slot=0;
        for(var entry:plan.snapshot.template().requirements().entrySet()) {
            int count=entry.getValue()+16; initial.put(entry.getKey(),count);
            while(count>0) { int n=Math.min(64,count); barrel.setItem(slot++,new ItemStack(entry.getKey(),n)); count-=n; }
        }
        barrel.setItem(slot++,new ItemStack(Items.IRON_AXE)); barrel.setItem(slot++,new ItemStack(Items.IRON_PICKAXE));
        barrel.setItem(slot++,new ItemStack(Items.IRON_SHOVEL)); barrel.setItem(slot,new ItemStack(Items.BREAD,64));
        var citizen=f.settlement.citizens().iterator().next(); citizen.assignProfession(CitizenProfession.WORKER,null); f.settlement.setProfessionTarget(CitizenProfession.WORKER,1);
        citizen.insertIntoInventory(new ItemStack(Items.BREAD,16));
        var actor=actor(f,store.south(2)); actor.getPersistentData().putString(CitizenProjectionService.SETTLEMENT_ID_TAG,f.settlement.id().toString());
        actor.getPersistentData().putString(CitizenProjectionService.CITIZEN_ID_TAG,citizen.id().toString()); citizen.updateProjection(actor.getUUID(),actor.blockPosition());
        citizen.startTask(CitizenWorkState.TO_CONSTRUCTION_SUPPLY,store,warehouse.id(),result.value().id());
        for(var worker:f.settlement.citizens()) h.assertTrue(worker.inventory().stream().noneMatch(stack->initial.containsKey(stack.getItem()) && !stack.isEmpty()),"Worker starts with unaccounted construction stock");
        Map<UUID,Vec3> previous=new HashMap<>(),pickupAt=new HashMap<>(); Map<UUID,Double> walked=new HashMap<>(),carriedDistance=new HashMap<>();
        Map<UUID,Integer> peakCargo=new HashMap<>(),previousCargo=new HashMap<>();Map<UUID,Boolean> previousInteraction=new HashMap<>();
        Set<UUID> reachedSiteCarrying=new HashSet<>(),warehousePickup=new HashSet<>();List<String> receipts=new ArrayList<>();
        int[] previousStock={initial.values().stream().mapToInt(Integer::intValue).sum()};
        f.level().setDayTime(6000); f.settlement.activate();
        h.onEachTick(()->{
            int stored=initial.keySet().stream().mapToInt(item->WarehouseInventoryService.countItem(f.level(),warehouse,item)).sum();
            int stockDecrease=previousStock[0]-stored;previousStock[0]=stored;
            for(var worker:f.settlement.citizens()) {
                if(worker.entityId()==null || !(f.level().getEntity(worker.entityId()) instanceof SettlementCitizenEntity resident)) continue;
                if(!f.actors.contains(resident)) f.actors.add(resident);
                Vec3 now=resident.position(),last=previous.put(worker.id(),now); double moved=last==null?0:now.distanceTo(last);
                walked.merge(worker.id(),moved,Double::sum);
                int held=worker.inventory().stream().filter(stack->initial.containsKey(stack.getItem())).mapToInt(ItemStack::getCount).sum();
                int beforeHeld=previousCargo.getOrDefault(worker.id(),0);previousCargo.put(worker.id(),held);
                boolean canInteract=WarehouseInventoryService.canInteract(f.level(),warehouse,resident),couldInteract=previousInteraction.getOrDefault(worker.id(),false);
                previousInteraction.put(worker.id(),canInteract);
                if(held>beforeHeld) {
                    String receipt="tick="+f.level().getGameTime()+" citizen="+worker.id()+" beforePosition="+last+" afterPosition="+now+" held="+beforeHeld+"->"+held+" warehouseDecrease="+stockDecrease+" interact="+couldInteract+"->"+canInteract;
                    receipts.add(receipt);System.out.println("FORTIFICATION_ROUTE_SUPPLY_RECEIPT "+receipt);
                    h.assertTrue(stockDecrease>=held-beforeHeld && (couldInteract || canInteract),"Inventory gain has no real legally reachable warehouse source: "+receipt);
                    warehousePickup.add(worker.id());
                }
                peakCargo.merge(worker.id(),held,Math::max);
                if(held>0) {
                    pickupAt.putIfAbsent(worker.id(),now); carriedDistance.merge(worker.id(),moved,Double::sum);
                    if(result.value().id().equals(worker.targetBlueprintId()) && worker.targetPosition()!=null && TimedConstructionService.arrived(f.level(),result.value(),resident,worker.targetPosition())) reachedSiteCarrying.add(worker.id());
                }
            }
            if(f.level().getGameTime()%200==0) System.out.println("FORTIFICATION_ROUTE_LOGISTICS_PROGRESS pending="+(f.settlement.blueprint(result.value().id())!=null)+" cargoPeak="+peakCargo+" carryingDistance="+carriedDistance+" workers="+f.settlement.citizens().stream().map(c->c.id()+":"+c.workState()+":"+c.activity()+":"+c.workFailure()).toList());
        });
        h.succeedWhen(()->{
            String diagnostics=" pending="+(f.settlement.blueprint(result.value().id())!=null)+" cargoPeak="+peakCargo+" pickupAt="+pickupAt+" carryingDistance="+carriedDistance+" atSite="+reachedSiteCarrying+" receipts="+receipts+" workers="+f.settlement.citizens().stream().map(c->c.id()+":"+c.workState()+":"+c.workFailure()).toList();
            h.assertTrue(f.settlement.blueprint(result.value().id())==null && f.settlement.buildings().stream().anyMatch(b->b.type()==BuildingType.CITY_WALL),"Real workers did not complete bent wall:"+diagnostics);
            boolean physicalSupply=warehousePickup.stream().anyMatch(id->carriedDistance.getOrDefault(id,0d)>5 && reachedSiteCarrying.contains(id));
            h.assertTrue(physicalSupply,"No same-identity resident physically collected, carried and reached wall with construction supplies:"+diagnostics);
            for(var entry:initial.entrySet()) {
                int held=f.settlement.citizens().stream().flatMap(c->c.inventory().stream()).filter(stack->stack.is(entry.getKey())).mapToInt(ItemStack::getCount).sum();
                int stored=WarehouseInventoryService.countItem(f.level(),warehouse,entry.getKey());
                int expected=entry.getValue()-plan.snapshot.template().requirements().get(entry.getKey());
                h.assertTrue(held+stored==expected,"Real warehouse/all-resident-cargo/material conservation mismatch: "+entry.getKey()+" held="+held+" stored="+stored+" expected="+expected+diagnostics);
            }
            for(var entry:structural(plan.snapshot.template()).entrySet()) h.assertTrue(BlueprintService.matchesPlacedState(f.level().getBlockState(entry.getKey()),entry.getValue()),"Completed route lacks expected real block: "+entry.getKey());
            System.out.println("FORTIFICATION_ROUTE_LOGISTICS distance="+walked+diagnostics);
            pass(f);
        });
    }
}
