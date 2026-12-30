package com.hkin.exiledsettlement.terrain;
import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.citizen.*;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import java.util.*;
/** Supply rules for foundation volume, retaining stonework and ordinary walking surfaces. */
public final class BuriedFillMaterials {
 public static final net.minecraft.tags.TagKey<Block> FOUNDATION=net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.BLOCK,com.hkin.exiledsettlement.ExiledSettlementMod.id("foundation_fill"));
 public static final net.minecraft.tags.TagKey<Block> WALL=net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.BLOCK,com.hkin.exiledsettlement.ExiledSettlementMod.id("retaining_wall_fill"));
 private static final Set<Block> HISTORICAL_STONE=Set.of(Blocks.GRANITE,Blocks.DIORITE,Blocks.COBBLED_DEEPSLATE,
   Blocks.DEEPSLATE,Blocks.TUFF,Blocks.CALCITE,Blocks.BLACKSTONE,Blocks.BASALT,Blocks.SMOOTH_BASALT,
   Blocks.SANDSTONE,Blocks.RED_SANDSTONE,Blocks.DEEPSLATE_BRICKS,Blocks.DEEPSLATE_TILES,
   Blocks.POLISHED_BLACKSTONE_BRICKS,Blocks.BRICKS);
 public static boolean ordinary(ServerLevel l,BlockPos p,BlockState state){
  return state.is(FOUNDATION) && stable(l,p,state);
 }
 public static boolean wall(ServerLevel l,BlockPos p,BlockState state){return state.is(WALL) && stable(l,p,state);}
 private static boolean stoneTarget(BlockState state){return state.is(WALL) || state.is(FOUNDATION) && !FarmEarthworkPlan.soil(state)
   || HISTORICAL_STONE.contains(state.getBlock());}
 /** Compatibility for saved targets and already-paid support, never the supply palette. */
 public static boolean historicalFoundation(ServerLevel l,BlockPos at,BlockState state){
  return stable(l,at,state) && (stoneTarget(state) || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.ROOTED_DIRT));
 }
 /** Completed paid stone is retained; a palette update is not an order to demolish an existing wall. */
 public static boolean existingWall(ServerLevel l,SettlementRecord s,BlockPos at,BlockState state){
  return wall(l,at,state) || stoneTarget(state) && stable(l,at,state)
   && (s.terrain().registeredPublicPaid(at,state) || s.terrain().supersededPaid(at,state));
 }
 private static boolean stable(ServerLevel l,BlockPos p,BlockState state){
  return !state.hasBlockEntity() && state.getFluidState().isEmpty() && state.getDestroySpeed(l,p)>=0
   && !(state.getBlock() instanceof FallingBlock) && state.getBlock().asItem()!=Items.AIR
   && Block.isShapeFullBlock(state.getCollisionShape(l,p)) && state.isFaceSturdy(l,p,Direction.UP);
 }
 private static boolean eligible(TerrainProject p,TerrainProject.Step step){return !p.bridge && !p.areaClearance && !p.roadReclaim && p.escapeFor==null && step.fill()
         && !(p.wetPit!=null && step.target().is(Blocks.GRAVEL));}
 /** Exposed faces use stone; a public soil surface remains soil even above a retaining face. */
 public static boolean wallStep(TerrainProject p,TerrainProject.Step step){
  if(!eligible(p,step))return false;
  if(stoneTarget(step.target()))return !(p.road && p.groundSurfaces.contains(step.position()));
  return false;
 }
 public static boolean flexible(ServerLevel l,SettlementRecord s,TerrainProject p,TerrainProject.Step step){
  return embankment(p,step) || wallStep(p,step) || hidden(l,s,p,step) || TerrainService.canPaveSurface(s,p,step);
 }
 /** Describe the real admissible input. A buried 'dirt' template can require
  * legacy foundation stone. A stair on a new road consumes stone units. */
 public static String materialLabel(ServerLevel l,SettlementRecord town,TerrainProject project,
                                    TerrainProject.Step step,Item charge){
  boolean surface=TerrainService.canPaveSurface(town,project,step);
  boolean soil=surface || embankment(project,step);
  var tag=soil?FOUNDATION:palette(l,town,project,step);
  if(tag!=null && eligible(project,step)){
   var allowed=approved(l,step.position(),tag);
   if(surface)allowed.removeIf(state->!FoundationFootprint.usableSurface(l,step.position(),state));
   if(allowed.isEmpty())return soil?"泥土":"可用的填料（检查方块标签）";
   if(project.categoryPrice() && allowed.stream().anyMatch(b->CivilMaterials.stone(b.getBlock().asItem())))
    return soil?"泥土或圆石类":"圆石类";
   String options=allowed.stream().map(st->label(st.getBlock().asItem())).distinct().sorted()
       .limit(5).collect(java.util.stream.Collectors.joining("、"));
   return (project.categoryPrice()?"":"旧工单")+(tag==WALL?"挡墙石材":"地基填料")
      +"（"+(soil?"泥土、":"")+options+(allowed.size()>5?"等":"")+"任选）";
  }
  if(project.categoryPrice()){
   if(charge==Items.COBBLESTONE)return "圆石类";
   if(charge==Items.OAK_LOG || charge==Items.OAK_PLANKS)return "任意原木";
  }
  return label(charge);
 }
 private static String label(Item item){
  if(item==Items.GRAVEL)return "砂砾";
  if(item==Items.DIRT)return "泥土";
  if(item==Items.COBBLESTONE)return "圆石";
  if(item==Items.STONE)return "石头";
  if(item==Items.ANDESITE)return "安山岩";
  if(item==Items.POLISHED_ANDESITE)return "磨制安山岩";
  if(item==Items.STONE_BRICKS)return "石砖";
  if(item==Items.COBBLESTONE_STAIRS)return "圆石楼梯";
  if(item==Items.COBBLESTONE_WALL)return "圆石墙";
  return item.getDescription().getString();
 }
 /** Road supports have a bearing requirement even on an exposed slope.
  * Exclude growing soil, surveyed surface caps and temporary drainage steps. */
 private static boolean embankment(TerrainProject p,TerrainProject.Step step) {
  if(!p.categoryPrice() || !eligible(p,step) || !p.road || !p.publicGround || p.explicit
    || !step.target().is(Blocks.DIRT))return false;
  var at=step.position();
  return p.groundSurfaces.stream().anyMatch(top->top.getX()==at.getX() && top.getZ()==at.getZ()
    && top.getY()>at.getY());
 }
 private static net.minecraft.tags.TagKey<Block> palette(ServerLevel l,SettlementRecord s,TerrainProject p,TerrainProject.Step step){
  if(embankment(p,step))return FOUNDATION;
  boolean retaining=wallStep(p,step);
  // A retaining step uses one of the two palettes even when buried. Caller
  // sorts the approved blocks, so equal live membership gives the same choice.
  if(retaining && samePalettes())return WALL;
  return hidden(l,s,p,step)?FOUNDATION:retaining?WALL:null;
 }
 private static boolean samePalettes(){
  var foundation=BuiltInRegistries.BLOCK.getTag(FOUNDATION);
  var wall=BuiltInRegistries.BLOCK.getTag(WALL);
  if(foundation.isEmpty() || wall.isEmpty())return false;
  var members=foundation.get();
  if(members.size()!=wall.get().size())return false;
  for(var block:members)if(!block.is(WALL))return false;
  return true;
 }
 private static List<BlockState> approved(ServerLevel l,BlockPos at,net.minecraft.tags.TagKey<Block> tag){
  var result=new ArrayList<BlockState>();BuiltInRegistries.BLOCK.getTag(tag).ifPresent(values->values.forEach(value->{var state=value.value().defaultBlockState();if(stable(l,at,state))result.add(state);}));
  result.sort(Comparator.comparing(state->BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString()));return result;
 }
 public static boolean configured(ServerLevel l,SettlementRecord s,TerrainProject p,TerrainProject.Step step){
  if(!eligible(p,step))return true;
  // One stable member of both live tags proves either possible palette usable.
  var common=Blocks.COBBLESTONE.defaultBlockState();
  var at=step.position();
  if(common.is(FOUNDATION) && common.is(WALL) && stable(l,at,common))return true;
  var tag=palette(l,s,p,step);
  return tag==null || BuiltInRegistries.BLOCK.getTag(tag).stream().flatMap(members->members.stream())
    .anyMatch(block->stable(l,at,block.value().defaultBlockState()));
 }
 private static boolean plannedSolid(ServerLevel l,SettlementRecord s,TerrainProject own,BlockPos p){
  var local=own.placementAt(p);if(local!=null)return !local.state().isAir() && Block.isShapeFullBlock(local.state().getCollisionShape(l,p));
  var planned=s.terrain().firstPlannedPlacementAt(p,own);
  if(planned!=null)return !planned.state().isAir() && Block.isShapeFullBlock(planned.state().getCollisionShape(l,p));
  var plane=PublicGroundService.targetAt(s,p);if(plane!=null && p.getY()<plane)return true;
  for(var b:s.formalBlueprints())if(!b.cancellationQueued()){var goal=BlueprintTemplates.create(b).placementAt(p);if(goal!=null && !goal.state().isAir())return Block.isShapeFullBlock(goal.state().getCollisionShape(l,p));}
  for(var b:s.buildings())if(b.active() && b.type()!=BuildingType.WAGON && b.contains(p)){var goal=BlueprintTemplates.createForBuilding(b).placementAt(p);if(goal!=null && !goal.state().isAir())return Block.isShapeFullBlock(goal.state().getCollisionShape(l,p));}
  return l.hasChunkAt(p) && Block.isShapeFullBlock(l.getBlockState(p).getCollisionShape(l,p));
 }
 public static boolean hidden(ServerLevel l,SettlementRecord s,TerrainProject project,TerrainProject.Step step){
  if(!eligible(project,step) || !(step.target().is(Blocks.DIRT)||stoneTarget(step.target())))return false;
  var p=step.position();if(project.groundSurfaces.contains(p) || project.accessSurfaces.contains(p))return false;
  // Enclosure in final real geometry, including sides, distinguishes buried volume from retaining faces.
  for(var side:Direction.values())if(side!=Direction.DOWN && !plannedSolid(l,s,project,p.relative(side)))return false;
  return true;
 }
 /** The resident argument is retained for callers that also preview a work face.
  * All material decisions use the order and shared stores. */
 public static BlockState choose(ServerLevel l,SettlementRecord town,TerrainProject project,TerrainProject.Step step,CitizenRecord worker){
  if(!eligible(project,step))return step.target();
  var supply=FillSupply.publicStock(l,town);
  return select(l,town,project,step,supply,supply.site(project));
 }

 /** Preview one cell against an explicit project balance without spending it. */
 public static BlockState quote(ServerLevel l,SettlementRecord town,TerrainProject project,TerrainProject.Step step,
                                CitizenRecord worker,Map<Item,Integer> paid){
  return select(l,town,project,step,FillSupply.publicStock(l,town),paid);
 }

 /** Geometry decides what may be placed. Supply decides which actual units are still available. */
 static BlockState select(ServerLevel l,SettlementRecord town,TerrainProject project,TerrainProject.Step step,
                          FillSupply supply,Map<Item,Integer> paid){
  boolean surface=TerrainService.canPaveSurface(town,project,step);
  boolean soilAllowed=surface || embankment(project,step);
  var tag=soilAllowed?FOUNDATION:palette(l,town,project,step);
  if(tag==null)return step.target();
  if(soilAllowed && paid.getOrDefault(Items.DIRT,0)>0)return step.target();
  if(soilAllowed && paid.isEmpty() && supply.available(project,Items.DIRT))return step.target();
  var allowed=approved(l,step.position(),tag);
  if(surface)allowed.removeIf(state->!FoundationFootprint.usableSurface(l,step.position(),state));
  // A paid item belongs to its own child only. Check the live palette after a data pack reload.
  if(!paid.isEmpty()){
   var held=rank(l,project,step,allowed,item->paid.getOrDefault(project.categoryPrice()
            && CivilMaterials.stone(item)?Items.COBBLESTONE:item,0)>0);
   if(held!=null)return held;
  }
  if(soilAllowed && supply.available(project,Items.DIRT))return step.target();
  var stored=rank(l,project,step,allowed,item->supply.available(project,item));
  if(stored!=null)return stored;
  if(surface || allowed.isEmpty() || allowed.contains(step.target()))return step.target();
  return allowed.getFirst();
 }
 /** Rank by world, order and position so an unchanged supply always yields the same material. */
 private static BlockState rank(ServerLevel l,TerrainProject project,TerrainProject.Step step,List<BlockState> allowed,
                                java.util.function.Predicate<Item> available){
  long seed=mix(l.getSeed() ^ project.id.getMostSignificantBits() ^ Long.rotateLeft(project.id.getLeastSignificantBits(),23)
   ^ mix(step.position().asLong()));
  BlockState selected=null;long best=0;
  for(var state:allowed)if(available.test(state.getBlock().asItem())){
   long score=mix(seed ^ BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString().hashCode());
   if(selected==null || Long.compareUnsigned(score,best)<0){selected=state;best=score;}
  }
  return selected;
 }
 private static long mix(long value){
  value=(value^(value>>>30))*0xbf58476d1ce4e5b9L;
  value=(value^(value>>>27))*0x94d049bb133111ebL;
  return value^(value>>>31);
 }
 /** Completed terrain may outlive its pending bit until the next site scan. */
 public static boolean outstanding(ServerLevel level,SettlementRecord town,TerrainProject project,int index){
  if(index<project.cursor || project.finished.get(index) || project.abandoned.get(index)
          || project.wetPit!=null && project.wetPit.issued(index))return false;
  var step=project.steps.get(index);
  return step.fill() && !TerrainService.reusableSurface(level,project,step);
 }
}
