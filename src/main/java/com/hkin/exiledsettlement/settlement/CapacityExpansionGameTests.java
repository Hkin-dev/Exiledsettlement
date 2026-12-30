package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.building.*;
import net.minecraft.core.*;
import net.minecraft.nbt.*;
import net.minecraft.gametest.framework.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ClientInformation;
import com.mojang.authlib.GameProfile;
import net.neoforged.neoforge.gametest.*;
import java.util.*;

@net.neoforged.fml.common.EventBusSubscriber(modid="exiledsettlement",bus=net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_capacity")
@PrefixGameTestTemplate(false)
public final class CapacityExpansionGameTests {
 @net.neoforged.bus.api.SubscribeEvent public static void register(net.neoforged.neoforge.event.RegisterGameTestsEvent e){if("capacity025".equals(System.getProperty("exiledsettlement.testSuite")))e.register(CapacityExpansionGameTests.class);}
 private static SettlementRecord city(int x,int z){var s=new SettlementRecord(UUID.randomUUID(),"Capacity",new BlockPos(x*16,80,z*16),UUID.randomUUID());for(int i=0;i<4;i++)s.upgradeLevel();return s;}
 private static CompoundTag legacy(GameTestHelper h,SettlementRecord s,int radius){var t=s.save(h.getLevel().registryAccess());t.putInt("BoundaryRadiusChunks",radius);return t;}
 private static CompoundTag root(CompoundTag... records){var t=new CompoundTag();t.putInt("SchemaVersion",36);var list=new ListTag();for(var r:records)list.add(r.copy());t.put("Settlements",list);return t;}
 private static SettlementSavedData load(GameTestHelper h,CompoundTag... records){return SettlementSavedData.load(root(records),h.getLevel().registryAccess());}
 private static ServerPlayer owner(GameTestHelper h,SettlementRecord s){return new ServerPlayer(h.getLevel().getServer(),h.getLevel(),new GameProfile(s.ownerId(),"CapacityOwner"),ClientInformation.createDefault());}
 private static void house(SettlementRecord s,int capacity){s.addBuilding(BuildingType.HOUSE,s.corePosition()).updateFunction(true,BuildingStatus.OPERATIONAL,capacity,List.of());}
 private static void pass(GameTestHelper h){System.out.println("CAPACITY025_PASS");h.succeed();}

 @GameTest(template="empty",timeoutTicks=100)
 public static void tierCapsIncreaseWithoutChangingStartCostsOrChunkLoading(GameTestHelper h){
  int[] caps={12,24,64,128,256},radii={2,4,6,9,12},loads={9,16,25,36,49},food={32,40,48,56,64};int i=0;
  for(var l:SettlementLevel.values()){h.assertTrue(l.populationCap()==caps[i]&&l.boundaryRadiusChunks()==radii[i]&&l.chunkLoadingLimit()==loads[i]&&l.migrantFoodCost()==food[i],"Tier table/cost/loading mismatch "+l);i++;}
  var fresh=new SettlementRecord(UUID.randomUUID(),"Fresh",BlockPos.ZERO,UUID.randomUUID());h.assertTrue(fresh.aliveCitizenCount()==6&&fresh.boundaryRadiusChunks()==2,"New cap granted free population/territory at start");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100)
 public static void cityBorderIncludesNegativeCoordinateCornersAndExcludesNextChunk(GameTestHelper h){
  var s=city(-33,-17);h.assertTrue(s.level()==SettlementLevel.CITY&&s.boundaryRadiusChunks()==12&&!s.upgradeLevel(),"City progression maximum wrong");
  for(int dx:new int[]{-12,12})for(int dz:new int[]{-12,12})h.assertTrue(s.ownsChunk(-33+dx,-17+dz),"Missing corner");
  h.assertTrue(!s.ownsChunk(-20,-17)&&!s.ownsChunk(-33,-4),"Outside thirteenth chunk accepted");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100)
 public static void isolatedOldCityExpandsOnlyInDataOwnerAndPersistsAllResidents(GameTestHelper h){
  var s=city(10000,10000);while(s.aliveCitizenCount()<80)s.addMigrant();var old=legacy(h,s,6);
  var standalone=SettlementRecord.load(old,h.getLevel().registryAccess());h.assertTrue(standalone.boundaryRadiusChunks()==6,"Record expanded before neighbors loaded");
  var data=load(h,old);var loaded=data.findById(s.id()).orElseThrow();h.assertTrue(loaded.boundaryRadiusChunks()==12&&loaded.aliveCitizenCount()==80&&loaded.level().populationCap()==256&&data.isDirty(),"Isolated old save not safely expanded");
  var again=SettlementSavedData.load(data.save(new CompoundTag(),h.getLevel().registryAccess()),h.getLevel().registryAccess());var copy=again.findById(s.id()).orElseThrow();h.assertTrue(copy.boundaryRadiusChunks()==12&&copy.citizens().stream().map(c->c.id()).toList().equals(s.citizens().stream().map(c->c.id()).toList()),"Expansion lost identities on second load");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100)
 public static void competingCityExpansionsKeepBothOldBordersRegardlessOfLoadOrder(GameTestHelper h){
  var a=city(20000,20000);var b=city(20020,20000);var at=legacy(h,a,6);var bt=legacy(h,b,6);
  for(var tags:List.of(List.of(at,bt),List.of(bt,at))){var data=load(h,tags.toArray(CompoundTag[]::new));for(var s:data.settlements())h.assertTrue(s.boundaryRadiusChunks()==6&&s.level().populationCap()==256&&s.community().events.size()==1,"Competing expansion stole territory or lost cap/event");
   var again=SettlementSavedData.load(data.save(new CompoundTag(),h.getLevel().registryAccess()),h.getLevel().registryAccess());h.assertTrue(again.settlements().stream().allMatch(s->s.community().events.size()==1),"Reload repeated the warning event");}
  at.remove("BoundaryRadiusChunks");bt.remove("BoundaryRadiusChunks");
  h.assertTrue(load(h,at,bt).settlements().stream().allMatch(s->s.boundaryRadiusChunks()==6),"Missing legacy radius bypassed neighbor check");
  pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100)
 public static void distantForeignClaimBlocksExpansionWhileOwnClaimAndLargerRadiusSurvive(GameTestHelper h){
  var a=city(30000,30000);var b=new SettlementRecord(UUID.randomUUID(),"Far owner",new BlockPos(30100*16,80,30000*16),UUID.randomUUID());var bt=b.save(h.getLevel().registryAccess());bt.putLongArray("ClaimedChunks",new long[]{net.minecraft.world.level.ChunkPos.asLong(30012,30000)});
  var data=load(h,legacy(h,a,6),bt);h.assertTrue(data.findById(a.id()).orElseThrow().boundaryRadiusChunks()==6,"Foreign outpost swallowed by expansion");
  var large=legacy(h,a,20);large.putLongArray("ClaimedChunks",new long[]{net.minecraft.world.level.ChunkPos.asLong(30030,30000)});var kept=load(h,large).findById(a.id()).orElseThrow();h.assertTrue(kept.boundaryRadiusChunks()==20&&kept.ownsChunk(30030,30000),"Larger existing territory or paid claim shrank");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100)
 public static void upgradeRejectsNewBorderCollisionWithoutChangingLevel(GameTestHelper h){
  var data=new SettlementSavedData();var a=data.createOrRecover(new BlockPos(40000*16,80,40000*16),UUID.randomUUID(),"A").value();data.createOrRecover(new BlockPos(40006*16,80,40000*16),UUID.randomUUID(),"B");
  for(int i=0;i<3;i++)a.addBuilding(BuildingType.HOUSE,a.corePosition().east(i)).updateFunction(true,BuildingStatus.OPERATIONAL,2,List.of());
  var result=SettlementProgressionService.upgrade(data,a,owner(h,a));h.assertTrue(!result.success()&&result.reason().equals("TERRITORY_EXPANSION_BLOCKED")&&a.level()==SettlementLevel.CAMP&&a.boundaryRadiusChunks()==2,"Upgrade overlapped or partially committed");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100)
 public static void inactiveRecoveryChecksNewBorderBeforeReactivating(GameTestHelper h){
  var a=city(50000,50000);a.deactivate();var data=load(h,legacy(h,a,6));var kept=data.findById(a.id()).orElseThrow();h.assertTrue(kept.boundaryRadiusChunks()==6&&!kept.active(),"Inactive territory expanded");
  h.assertTrue(data.createOrRecover(a.corePosition(),a.ownerId(),a.name()).success()&&kept.boundaryRadiusChunks()==12&&kept.active(),"Safe recovery did not expand");
  a.deactivate();var b=new SettlementRecord(UUID.randomUUID(),"Neighbor",a.corePosition().east(14*16),UUID.randomUUID());var blocked=load(h,legacy(h,a,6),b.save(h.getLevel().registryAccess()));
  h.assertTrue(!blocked.createOrRecover(a.corePosition(),a.ownerId(),a.name()).success()&&!blocked.findById(a.id()).orElseThrow().active(),"Recovery swallowed neighbor");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=140)
 public static void normalRecruitAcceptsLastCitySeatAndRejectsTwoHundredFiftySeventh(GameTestHelper h){
  var s=city(60000,60000);house(s,300);while(s.aliveCitizenCount()<255)s.addMigrant();s.setCreativeCoreInstalled(true);var player=owner(h,s);var data=new SettlementSavedData();
  var accepted=SettlementProgressionService.recruit(h.getLevel(),data,s,player);h.assertTrue(accepted.success()&&s.aliveCitizenCount()==256&&accepted.value().arrivalPositionPending(),"New last seat or random arrival request not available");
  var rejected=SettlementProgressionService.recruit(h.getLevel(),data,s,player);h.assertTrue(!rejected.success()&&rejected.reason().equals("POPULATION_CAP_REACHED")&&s.aliveCitizenCount()==256,"Normal recruitment exceeded 256");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100)
 public static void largerCapStillRequiresHousingFoodAndMembership(GameTestHelper h){
  var s=city(70000,70000);var player=owner(h,s);var data=new SettlementSavedData();
  h.assertTrue(SettlementProgressionService.recruit(h.getLevel(),data,s,player).reason().equals("NO_HOUSING_CAPACITY"),"Housing gate bypassed");house(s,300);
  h.assertTrue(SettlementProgressionService.recruit(h.getLevel(),data,s,player).reason().equals("NOT_ENOUGH_FOOD"),"Food gate bypassed");
  var outsider=new ServerPlayer(h.getLevel().getServer(),h.getLevel(),new GameProfile(UUID.randomUUID(),"CapacityOther"),ClientInformation.createDefault());
  h.assertTrue(SettlementProgressionService.recruit(h.getLevel(),data,s,outsider).reason().equals("NO_PERMISSION"),"Membership gate bypassed");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=140)
 public static void familyOfferCannotOverflowNewCityCapAndIsRetained(GameTestHelper h){
  var s=city(80000,80000);house(s,300);while(s.aliveCitizenCount()<254)s.addMigrant();var state=s.community();state.migrantAdults=2;state.migrantChildren=1;state.offerExpires=CommunityLifeService.day(h.getLevel())+1;
  h.assertTrue(CommunityManagement.accept(h.getLevel(),s).contains("人口额度不足")&&s.aliveCitizenCount()==254&&state.migrantAdults==2&&state.migrantChildren==1,"Family cap rejection consumed offer");
  state.migrantChildren=0;h.assertTrue(CommunityManagement.accept(h.getLevel(),s).startsWith("食物不足"),"Exactly fitting batch still hit old 64 cap or bypassed food");pass(h);
 }
 @GameTest(template="empty",timeoutTicks=100)
 public static void expansionLoadsNoFringeChunksAndDoesNotEnableChunkLoading(GameTestHelper h){
  var s=city(90000,90000);var fringe=s.corePosition().east(12*16);boolean before=h.getLevel().hasChunkAt(fringe);var forced=Set.copyOf(h.getLevel().getForcedChunks());
  var loaded=load(h,legacy(h,s,6)).findById(s.id()).orElseThrow();h.assertTrue(!loaded.chunkLoadingEnabled()&&loaded.forcedChunkKeys().isEmpty()&&h.getLevel().getForcedChunks().equals(forced)&&h.getLevel().hasChunkAt(fringe)==before,"Expansion loaded or forced world chunks");pass(h);
 }
}
