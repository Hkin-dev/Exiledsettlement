package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.terrain.TerrainSurface;
import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.BuildingType;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.*;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.*;

/**
 * Read-only check of the proposed camp plus its surroundings. Check a return
 * trip on the terrain that would actually remain after the camp is placed.
 * No block sets, tickets, path requests, inventory mutation or reservations.
 */
final class PioneerSite {
    record Field(BlockPos first,BlockPos last,Direction facing,int distance,int cuts,int fills) {}
    record Result(String problem,Field plot,List<BlockPos> starts) {
        static Result reject(String reason){return new Result(reason,null,List.of());}
    }
    private final ServerLevel level;
    private final BuildingBlueprintTemplate camp;
    private final BlockPos core,store;
    private final ChunkPos center;
    private final Map<BlockPos,BlockState> future=new HashMap<>();
    private final Map<Long,Boolean> allowed=new HashMap<>();
    private final List<BlockPos> beds=new ArrayList<>();
    private final Map<Item,Integer> budget=new IdentityHashMap<>();
    private final List<Field> plots=new ArrayList<>();

    PioneerSite(ServerLevel level,BuildingBlueprintTemplate camp,FoundingCampPlacementRules.Plan plan,
                BlockPos core,BlockPos store,List<ItemStack> supplies) {
        this.level=level;this.camp=camp;this.core=core;this.store=store;center=new ChunkPos(core);
        for(var p:plan.placements()){
            future.put(p.position(),p.state());
            if(p.state().getBlock() instanceof BedBlock && p.state().getValue(BedBlock.PART)==BedPart.FOOT)
                beds.add(p.position());
        }
        for(var stack:supplies)budget.merge(stack.getItem(),stack.getCount(),Integer::sum);
    }

    private boolean known(BlockPos p){
        int x=p.getX()>>4,z=p.getZ()>>4;
        if(Math.max(Math.abs(x-center.x),Math.abs(z-center.z))>SettlementRecord.DEFAULT_BOUNDARY_RADIUS_CHUNKS)return false;
        return allowed.computeIfAbsent(ChunkPos.asLong(x,z),k->NaturalSettlements.available(level,x,z));
    }
    private BlockState after(BlockPos p){var planned=future.get(p);return planned==null?level.getBlockState(p):planned;}
    private boolean clear(BlockPos p){
        var state=after(p);
        return state.getFluidState().isEmpty() && (state.isAir() || state.is(BlockTags.WOODEN_DOORS)
                || state.getBlock() instanceof FenceGateBlock || state.getCollisionShape(level,p).isEmpty());
    }
    private boolean stand(BlockPos p){
        if(!known(p) || Math.abs(p.getY()-core.getY())>5 || !clear(p) || !clear(p.above()))return false;
        var floor=after(p.below());
        return floor.getFluidState().isEmpty() && !floor.is(BlockTags.LEAVES)
                && !TerrainSurface.unstableSediment(level,p.below(),this::after)
                && (floor.isFaceSturdy(level,p.below(),Direction.UP) || floor.is(Blocks.DIRT_PATH)
                || floor.getBlock() instanceof StairBlock);
    }
    private static int gap(BlockPos a,BlockPos b){
        return Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ());
    }
    private static boolean doorstep(BlockPos feet,Field f){
        var a=f.first();var b=f.last();
        int dx=Math.max(0,Math.max(a.getX()-feet.getX(),feet.getX()-b.getX()));
        int dz=Math.max(0,Math.max(a.getZ()-feet.getZ(),feet.getZ()-b.getZ()));
        return dx+dz==1 && Math.abs(feet.getY()-a.getY())<=1;
    }
    private boolean inside(BlockPos pos){
        return pos.getX()>=camp.minCorner().getX() && pos.getX()<=camp.maxCorner().getX()
                && pos.getZ()>=camp.minCorner().getZ() && pos.getZ()<=camp.maxCorner().getZ();
    }
    private int units(Item key){return budget.getOrDefault(key,0);}
    private boolean canStart(int side){
        var base=BlueprintTemplates.createArea(BuildingType.FARM_FIELD,BlockPos.ZERO,
                new BlockPos(side-1,0,side-1),Direction.SOUTH);
        var price=PrimaryMaterials.apply(true,base).requirements();
        for(var e:price.entrySet()){
            int available=0;
            for(var item:budget.entrySet())if(PrimaryMaterials.matches(e.getKey(),item.getKey()))available+=item.getValue();
            if(available<e.getValue())return false;
        }
        int sow=(int)base.placements().stream().filter(p->p.state().is(Blocks.FARMLAND)).count();
        if(sow==0 || units(Items.CARROT)<sow+2 || units(Items.DIRT)<sow+side*side)return false;
        // A seed cannot also be promised as food. Use only real provisions;
        // random growth or future hunting are deliberately worth zero here.
        int span=Math.max(1,CommunityContent.seasonDays);
        int untilWinter=span*3-(int)Math.floorMod(CommunityLifeService.day(level),span*4L);
        int exposed=untilWinter>5 ? 0 : span+Math.min(0,untilWinter);
        int days=5+exposed;
        long nutrition=(long)units(Items.BREAD)*TownLedger.usableNutrition(new ItemStack(Items.BREAD))
                +(long)(units(Items.CARROT)-sow-2)*TownLedger.usableNutrition(new ItemStack(Items.CARROT));
        return nutrition>=(long)days*SettlementRecord.INITIAL_CITIZEN_COUNT*TownLedger.dailyNeed()
                && units(Items.CHARCOAL)+units(Items.COAL)>=4*exposed;
    }
    private void lots(int side){
        if(!canStart(side))return;
        for(var outward:Direction.Plane.HORIZONTAL)for(int gap:new int[]{4,8,13,18})
            for(int shift:new int[]{0,6,-6,12,-12}){
                int x=(camp.minCorner().getX()+camp.maxCorner().getX()-side+1)>>1;
                int z=(camp.minCorner().getZ()+camp.maxCorner().getZ()-side+1)>>1;
                if(outward.getAxis()==Direction.Axis.X){
                    z+=shift;
                    x=outward==Direction.EAST?camp.maxCorner().getX()+gap:camp.minCorner().getX()-gap-side+1;
                }else{
                    x+=shift;
                    z=outward==Direction.SOUTH?camp.maxCorner().getZ()+gap:camp.minCorner().getZ()-gap-side+1;
                }
                var at=new BlockPos(x,core.getY(),z);
                if(!known(at) || !known(at.offset(side-1,0,side-1)))continue;
                var proposal=grade(at,side,outward.getOpposite());
                if(proposal!=null)plots.add(proposal);
                if(plots.size()>=12)return;
            }
    }
    private Field grade(BlockPos start,int side,Direction facing){
        int low=Integer.MAX_VALUE,high=Integer.MIN_VALUE,sumLow=0,sumHigh=0;
        int[] heights=new int[side*side];
        for(int x=0;x<side;x++)for(int z=0;z<side;z++){
            var col=start.offset(x,0,z);
            if(!known(col) || !level.getWorldBorder().isWithinBounds(col))return null;
            var ground=level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,col).below();
            var state=level.getBlockState(ground);
            if(!(state.is(BlockTags.DIRT) || state.is(Blocks.STONE) || state.is(Blocks.SAND) || state.is(Blocks.GRAVEL)))return null;
            if(TerrainSurface.unstableSediment(level,ground,state))return null;
            int h=ground.getY();
            if(Math.abs(h-core.getY()+1)>4)return null;
            low=Math.min(h,low);high=Math.max(h,high);
            if(high-low>2)return null;
            heights[x*side+z]=h;
        }
        int y=Math.floorDiv(high+low,2);
        for(int h:heights){sumLow+=Math.max(0,y-h);sumHigh+=Math.max(0,h-y);}
        var first=start.atY(y+1);
        var last=first.offset(side-1,0,side-1);
        if(!AutonomySurvey.safeShoulders(level,first,last,y,true))return null;
        return new Field(first,last,facing,0,sumHigh,sumLow);
    }
    Result inspect(){
        int people=SettlementRecord.INITIAL_CITIZEN_COUNT;
        if(beds.size()<people)return Result.reject("START_BEDS");
        lots(AutonomyBudget.preferredSide(BuildingType.FARM_FIELD));
        if(plots.isEmpty())lots(BuildingType.FARM_FIELD.minimumAreaSize());
        if(plots.isEmpty())return Result.reject("START_FIELD");
        // Flood from actual warehouse service positions. Every edge is
        // reversible for a walking resident, including one-block ascents.
        var distance=new HashMap<BlockPos,Integer>();
        var queue=new ArrayDeque<BlockPos>();
        for(var p:BlockPos.betweenClosed(store.offset(-2,-1,-2),store.offset(2,1,2))){
            var first=p.immutable();
            if(gap(store,first)<=2 && stand(first) && distance.putIfAbsent(first,0)==null)queue.addLast(first);
        }
        if(queue.isEmpty())return Result.reject("START_STORE");
        var reachable=new HashSet<BlockPos>();
        var starts=new ArrayList<BlockPos>();
        Field best=null;int score=Integer.MAX_VALUE;
        while(!queue.isEmpty() && distance.size()<2400){
            var p=queue.removeFirst();
            int length=distance.get(p);
            if(inside(p)){
                if(starts.size()<people && p.getY()==camp.anchor().getY() && after(p).isAir() && after(p.above()).isAir())
                    starts.add(p);
                for(var bed:beds)if(gap(p,bed)<=1 && Math.abs(p.getY()-bed.getY())<=1)reachable.add(bed);
            }else for(var f:plots)if(doorstep(p,f)) {
                int value=length+f.cuts()+2*f.fills();
                if(value<score){
                    score=value;
                    best=new Field(f.first(),f.last(),f.facing(),length,f.cuts(),f.fills());
                }
            }
            if(starts.size()==people && reachable.size()>=people && best!=null && length>=score)break;
            if(length>=60)continue;
            for(var d:Direction.Plane.HORIZONTAL){
                var next=p.relative(d);
                for(int dy:new int[]{0,1,-1}){
                    var q=next.above(dy);
                    if(distance.containsKey(q))break;
                    if(!stand(q))continue;
                    if(dy>0 && !clear(p.above(2)) || dy<0 && !clear(q.above(2)))continue;
                    distance.put(q,length+1);
                    queue.addLast(q);
                    break;
                }
            }
        }
        if(starts.size()<people || reachable.size()<people)return Result.reject("START_BED_ACCESS");
        return best==null?Result.reject("START_RETURN"):new Result("",best,List.copyOf(starts));
    }
}
