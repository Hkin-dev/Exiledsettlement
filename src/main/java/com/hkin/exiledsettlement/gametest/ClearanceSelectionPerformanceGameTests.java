package com.hkin.exiledsettlement.gametest;

import com.hkin.exiledsettlement.ExiledSettlementMod;
import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.building.MobRecoveryService;
import com.hkin.exiledsettlement.building.MobRecoveryState;
import com.hkin.exiledsettlement.citizen.TreeSurvey;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.*;

/** Compare public queries with the original full-list algorithm, including its world-state side effects. */
@net.neoforged.fml.common.EventBusSubscriber(modid = ExiledSettlementMod.MOD_ID,
        bus = net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_performance")
@PrefixGameTestTemplate(false)
public final class ClearanceSelectionPerformanceGameTests {
    private ClearanceSelectionPerformanceGameTests() { }
    private record Phase(boolean active,List<BlueprintService.PendingPlacement> work) { }

    @net.neoforged.bus.api.SubscribeEvent
    public static void register(RegisterGameTestsEvent event) {
        if ("performance0181".equals(System.getProperty("exiledsettlement.testSuite")))
            event.register(ClearanceSelectionPerformanceGameTests.class);
    }

    @GameTest(templateNamespace = "exiledsettlement_performance", template = "empty")
    public static void clearanceSelectionKeepsHeightTiesClaimsDuplicatesAndRecoveryRules(GameTestHelper h) throws Exception {
        var level=h.getLevel();var origin=new BlockPos(-2_120_032,86,-2_120_032);
        var low=origin;var high=origin.offset(2,4,0);var tie=origin.offset(4,4,0);
        var footing=origin.offset(3,7,0);var optional=origin.offset(5,8,0);var external=origin.offset(8,4,0);
        var placements=List.of(goal(low),goal(high),goal(tie),goal(high),goal(footing),
                new BlueprintPlacement(optional,Blocks.STONE.defaultBlockState(),Items.STONE,BlueprintPlacementMode.OPTIONAL_SUPPORT));
        var site=site(origin,placements,Map.of(external,Blocks.DIRT.defaultBlockState()));
        var template=BlueprintTemplates.create(site);clear(level,template);
        for(var at:List.of(low,high,tie,footing,optional,external))put(level,at,Blocks.DIRT.defaultBlockState());
        site.addTemporaryFooting(footing,Items.DIRT);
        var settlement=SettlementSavedData.get(level).createOrRecover(origin.west(12),UUID.randomUUID(),"Clearance selection").value();
        settlement.terrain().enabled=false;settlement.autoRoads().enabled=false;settlement.decorations().enabled=false;
        var incident=new MobRecoveryState.Incident(UUID.randomUUID(),UUID.randomUUID(),"test",level.getGameTime());
        var cell=new MobRecoveryState.Cell(high,Blocks.OAK_PLANKS.defaultBlockState());cell.status(MobRecoveryState.Status.PENDING);
        settlement.mobRecovery().incidents.put(incident.id,incident);settlement.mobRecovery().add(incident,cell);
        try {
            h.assertTrue(MobRecoveryService.owns(level,high),"Recovery ownership fixture did not cover the test cell");
            var legacy=legacy(level,site,template);
            h.assertTrue(legacy.work().size()==4 && legacy.work().getFirst().placement().position().equals(high),
                    "Fixture must contain a duplicate, descending height and an original-order tie");
            h.assertTrue(legacy.work().get(1).placement().position().equals(tie)
                    && legacy.work().get(2).placement().position().equals(external),"Template/external tie fixture order changed");
            for(var claims:List.of(Set.<BlockPos>of(),Set.of(high),Set.of(high,tie),Set.of(low,high,tie,external))) {
                assertQueries(h,site,template,claims,List.of(low,high,tie,external,footing,optional,origin.north()));
            }
            h.assertTrue(TimedConstructionService.first(level,site,Set.of()).placement().position().equals(high),
                    "Clearance unexpectedly acquired the ordinary-construction recovery exclusion");
            // Once clearance is gone, the existing ordinary-construction ownership check must still apply.
            for(var p:placements)put(level,p.position(),p.state());
            put(level,external,Blocks.AIR.defaultBlockState());site.removeTemporaryFooting(footing);
            put(level,high,Blocks.AIR.defaultBlockState());
            h.assertTrue(!TimedConstructionService.clearancePending(level,site),"Air became a clearance obstacle");
            h.assertTrue(TimedConstructionService.at(level,site,high)==null,"Ordinary construction ignored recovery ownership");
            h.assertTrue(TimedConstructionService.first(level,site,Set.of())==null,"First ordinary work ignored recovery ownership");
            System.out.println("PERF0181_PASS clearance_selection_equivalence height_ties=true claims=true duplicates=true recovery=true");
            h.succeed();
        } finally {settlement.deactivate();}
    }

    @GameTest(templateNamespace = "exiledsettlement_performance", template = "empty")
    public static void clearanceSelectionKeepsUnloadedAndBuildHeightGatesLive(GameTestHelper h) throws Exception {
        var level=h.getLevel();var origin=new BlockPos(-2_121_024,86,-2_121_024);
        var unknown=new BlockPos(-2_700_016,86,-2_700_016);
        var outside=origin.atY(level.getMaxBuildHeight());
        var targets=new LinkedHashMap<BlockPos,BlockState>();
        targets.put(unknown,Blocks.DIRT.defaultBlockState());targets.put(outside,Blocks.DIRT.defaultBlockState());
        var site=site(origin,List.of(goal(origin)),targets);var template=BlueprintTemplates.create(site);clear(level,template);
        h.assertTrue(!level.hasChunkAt(unknown),"Unloaded fixture chunk is already loaded");
        assertQueries(h,site,template,Set.of(),List.of(origin,unknown,outside));
        h.assertTrue(TimedConstructionService.clearancePending(level,site)
                && TimedConstructionService.pending(level,site,Set.of()).isEmpty(),"Unavailable cells lost their phase gate");
        h.assertTrue(!level.hasChunkAt(unknown),"Clearance query loaded an unknown chunk");
        site.removeClearanceTarget(unknown);
        h.assertTrue(TimedConstructionService.clearancePending(level,site),"Out-of-height cell lost its phase gate");
        site.removeClearanceTarget(outside);
        h.assertTrue(!TimedConstructionService.clearancePending(level,site),"Same-tick query retained a removed gate");
        put(level,origin,Blocks.DIRT.defaultBlockState());
        assertQueries(h,site,template,Set.of(),List.of(origin));
        put(level,origin,Blocks.AIR.defaultBlockState());
        h.assertTrue(!TimedConstructionService.clearancePending(level,site),"Same-tick obstacle removal was cached");
        System.out.println("PERF0181_PASS clearance_selection_live_gates unloaded=true build_height=true same_tick=true");
        h.succeed();
    }

    @GameTest(templateNamespace = "exiledsettlement_performance", template = "empty")
    public static void everyClearanceQueryStillRepairsLaterDoubleChestsAndPreservesCargo(GameTestHelper h) throws Exception {
        var level=h.getLevel();var origin=new BlockPos(-2_122_016,86,-2_122_016);
        var first=origin.offset(0,3,0);var chest=origin.offset(3,1,0);
        var left=Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING,Direction.NORTH).setValue(ChestBlock.TYPE,ChestType.LEFT);
        var other=chest.relative(ChestBlock.getConnectedDirection(left));
        var right=left.setValue(ChestBlock.TYPE,ChestType.RIGHT);
        var site=site(origin,List.of(goal(first),new BlueprintPlacement(chest,left,Items.CHEST),
                new BlueprintPlacement(other,right,Items.CHEST)),Map.of());
        var template=BlueprintTemplates.create(site);clear(level,template);put(level,first,Blocks.DIRT.defaultBlockState());
        for(int query=0;query<4;query++) {
            resetChests(level,chest,other,left);
            var old=legacy(level,site,template);
            var expectedAt=old.work().stream().filter(p->p.placement().position().equals(first)).findFirst().orElse(null);
            var expectedFirst=old.work().getFirst();
            var oldLeft=level.getBlockState(chest);var oldRight=level.getBlockState(other);
            h.assertTrue(oldLeft.equals(left) && oldRight.equals(right),"Legacy fixture did not exercise chest repair");
            resetChests(level,chest,other,left);
            switch(query) {
                case 0 -> h.assertTrue(Objects.equals(expectedAt,TimedConstructionService.at(level,site,first)),"Single-cell result differs");
                case 1 -> h.assertTrue(Objects.equals(expectedFirst,TimedConstructionService.first(level,site,Set.of())),"First result differs");
                case 2 -> h.assertTrue(old.active()==TimedConstructionService.clearancePending(level,site),"Boolean result differs");
                default -> h.assertTrue(old.work().equals(TimedConstructionService.pending(level,site,Set.of())),"Full-list result differs");
            }
            h.assertTrue(level.getBlockState(chest).equals(oldLeft) && level.getBlockState(other).equals(oldRight),
                    "Query stopped before later chest repair: "+query);
            var a=(ChestBlockEntity)level.getBlockEntity(chest);var b=(ChestBlockEntity)level.getBlockEntity(other);
            h.assertTrue(a.getItem(0).is(Items.DIAMOND) && a.getItem(0).getCount()==7
                    && b.getItem(0).is(Items.IRON_INGOT) && b.getItem(0).getCount()==11,"Chest repair changed cargo");
        }
        System.out.println("PERF0181_PASS clearance_selection_chest_side_effects queries=4 cargo_preserved=true");
        h.succeed();
    }

    private static void assertQueries(GameTestHelper h,BlueprintRecord site,BuildingBlueprintTemplate template,
                                      Set<BlockPos> claims,List<BlockPos> positions) {
        var level=h.getLevel();var old=legacy(level,site,template);
        h.assertTrue(old.active(),"Equivalence fixture must hold the clearance phase");
        var expanded=TreeSurvey.claimed(level,claims);
        var expected=old.work().stream().filter(p->!expanded.contains(p.placement().position())).toList();
        h.assertTrue(Objects.equals(expected.isEmpty()?null:expected.getFirst(),TimedConstructionService.first(level,site,claims)),
                "First clearance differs for claims "+claims);
        h.assertTrue(expected.equals(TimedConstructionService.pending(level,site,claims)),"Pending clearance order/index differs");
        h.assertTrue(old.active()==TimedConstructionService.clearancePending(level,site),"Clearance gate differs");
        for(var at:positions) {
            var expectedAt=old.work().stream().filter(p->p.placement().position().equals(at)).findFirst().orElse(null);
            h.assertTrue(Objects.equals(expectedAt,TimedConstructionService.at(level,site,at)),"Cell clearance differs at "+at);
        }
    }

    private static BlueprintPlacement goal(BlockPos at) {return new BlueprintPlacement(at,Blocks.OAK_PLANKS.defaultBlockState(),Items.OAK_PLANKS);}
    private static BlueprintRecord site(BlockPos origin,List<BlueprintPlacement> placements,Map<BlockPos,BlockState> targets) throws Exception {
        // Preserve an exact ordered legacy template, including duplicate actions forbidden by new imports.
        var base=new BuildingBlueprintTemplate(BuildingType.HOUSE,origin,Direction.NORTH,7,3,9,origin,origin.offset(6,8,2),0,placements);
        var constructor=CustomTemplateSnapshot.class.getDeclaredConstructor(CompoundTag.class,BuildingBlueprintTemplate.class);
        constructor.setAccessible(true);
        return BlueprintRecord.create(BuildingType.HOUSE,origin,origin,Direction.NORTH,UUID.randomUUID(),false,targets)
                .withCustomTemplate(constructor.newInstance(new CompoundTag(),base));
    }
    private static void clear(ServerLevel level,BuildingBlueprintTemplate template) {
        for(var p:template.placements())put(level,p.position(),Blocks.AIR.defaultBlockState());
    }
    private static void put(ServerLevel level,BlockPos at,BlockState state) {
        level.getChunkAt(at);level.setBlock(at,state,Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE);
    }
    private static void resetChests(ServerLevel level,BlockPos a,BlockPos b,BlockState expected) {
        var single=expected.setValue(ChestBlock.TYPE,ChestType.SINGLE);
        put(level,a,single);put(level,b,single);
        ((ChestBlockEntity)level.getBlockEntity(a)).setItem(0,new ItemStack(Items.DIAMOND,7));
        ((ChestBlockEntity)level.getBlockEntity(b)).setItem(0,new ItemStack(Items.IRON_INGOT,11));
    }

    /** Independent pre-optimization implementation: retain this reference's complete map/list/sort. */
    private static Phase legacy(ServerLevel level,BlueprintRecord site,BuildingBlueprintTemplate template) {
        if(site.region()!=null || site.terrainProject()!=null)return new Phase(false,List.of());
        var work=new LinkedHashMap<BlockPos,BlueprintService.PendingPlacement>();boolean unloaded=false;
        for(int i=0;i<template.placements().size();i++) {
            var p=template.placements().get(i);var at=p.position();
            if(p.mode()==BlueprintPlacementMode.OPTIONAL_SUPPORT || site.hasTemporaryFooting(at)
                    || p.mode()==BlueprintPlacementMode.CLEARANCE && !BuildingPlacementRules.requiresClearance(template,at))continue;
            if(!level.hasChunkAt(at) || level.isOutsideBuildHeight(at)){unloaded=true;continue;}
            if(level.getBlockState(at).isAir() || BlueprintService.placementSatisfied(level,template,p))continue;
            var cell=BuildingPlacementRules.checkCell(level,template,FarmConstructionSequence.stage(level,template,p));
            if(cell.valid() && !cell.clearable())continue;
            work.putIfAbsent(at,new BlueprintService.PendingPlacement(i,new BlueprintPlacement(at,Blocks.AIR.defaultBlockState(),null,BlueprintPlacementMode.CLEARANCE)));
        }
        for(var at:site.clearanceTargets().keySet())if(template.placementAt(at)==null) {
            if(!level.hasChunkAt(at) || level.isOutsideBuildHeight(at)){unloaded=true;continue;}
            if(!level.getBlockState(at).isAir())work.putIfAbsent(at,new BlueprintService.PendingPlacement(-1,
                    new BlueprintPlacement(at,Blocks.AIR.defaultBlockState(),null,BlueprintPlacementMode.CLEARANCE)));
        }
        var ordered=new ArrayList<>(work.values());
        ordered.sort(Comparator.comparingInt((BlueprintService.PendingPlacement p)->p.placement().position().getY()).reversed());
        return new Phase(unloaded || !ordered.isEmpty(),ordered);
    }
}
