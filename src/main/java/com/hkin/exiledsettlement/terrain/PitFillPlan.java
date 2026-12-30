package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.settlement.*;
import com.hkin.exiledsettlement.road.RoadSpaceData;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import java.util.*;

/** Bounded, read-only column survey. Publishing never places blocks or supplies materials. */
public final class PitFillPlan {
    public static final int MAX_AREA=1024, MAX_DEPTH=32;
    public final BlockPos first,min,max;
    public final List<TerrainProject.Step> steps=new ArrayList<>();
    public int cursor,excluded,water,gravel;
    public boolean ready;
    public String problem="";
    public PitFillPlan(BlockPos first,BlockPos second) {
        this.first=first.immutable();
        min=new BlockPos(Math.min(first.getX(),second.getX()),first.getY(),Math.min(first.getZ(),second.getZ()));
        max=new BlockPos(Math.max(first.getX(),second.getX()),first.getY(),Math.max(first.getZ(),second.getZ()));
        long width=(long)max.getX()-min.getX()+1,depth=(long)max.getZ()-min.getZ()+1;
        if(width*depth>MAX_AREA)problem="选区最多1024格，请分区填筑";
    }
    public void survey(ServerLevel level,SettlementRecord s,int budget) {
        if(ready || !problem.isEmpty())return;
        if(!level.hasChunkAt(first) || !s.contains(first) || !PitFillSurface.ground(level,first)
                || !level.getBlockState(first).getFluidState().isEmpty()) {
            problem="首点须选在真实、干燥的岸边地面，填至该地面高度";return;
        }
        int width=max.getX()-min.getX()+1,total=width*(max.getZ()-min.getZ()+1);
        while(budget-->0 && cursor<total) {
            int n=cursor++;var cap=min.offset(n%width,0,n/width);
            var column=new ArrayList<TerrainProject.Step>();boolean supported=false,blocked=false;
            for(int depth=0;depth<=MAX_DEPTH;depth++) {
                var at=cap.below(depth);
                if(level.isOutsideBuildHeight(at)||!level.hasChunkAt(at)) {problem="选区含未加载或越界位置："+at.toShortString();return;}
                var state=level.getBlockState(at);
                if(PlayerWorksService.protectedAt(s,at) || RoadSpaceData.get(level).contains(at)
                        || s.terrain().suppressed.contains(at.asLong())){blocked=true;break;}
                if(!state.isAir() && !TerrainService.replaceableWater(state) && !PitFillSurface.vegetation(state)) {
                    supported=PitFillSurface.ground(level,at);break;
                }
                if(PitFillSurface.vegetation(state) && state.getBlock() instanceof DoublePlantBlock) {
                    var other=state.getValue(DoublePlantBlock.HALF)==net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER?at.above():at.below();
                    if(!level.hasChunkAt(other) || PlayerWorksService.protectedAt(s,other) || RoadSpaceData.get(level).contains(other)
                            || s.terrain().suppressed.contains(other.asLong())){blocked=true;break;}
                }
                if(depth==MAX_DEPTH)break;
                column.add(new TerrainProject.Step(at,Blocks.COBBLESTONE.defaultBlockState(),state));
            }
            if(blocked || !supported){excluded++;continue;}
            // Mark the material while the whole column is still available.
            // Index zero is the cap until the existing bottom-up reversal.
            if(column.stream().anyMatch(v->TerrainService.replaceableWater(v.original()))){
                if(column.size()>1 && (!freeMouth(level,s,cap.above())
                        || column.stream().anyMatch(v->!v.original().isAir() && !v.original().is(Blocks.WATER)))){
                    excluded++;continue;
                }
                for(int i=1;i<column.size();i++){
                    var cell=column.get(i);
                    column.set(i,new TerrainProject.Step(cell.position(),Blocks.GRAVEL.defaultBlockState(),cell.original()));
                    gravel++;
                }
            }
            Collections.reverse(column);steps.addAll(column);
            water+=column.stream().filter(v->TerrainService.replaceableWater(v.original())).count();
        }
        ready=cursor==total;
        if(ready && steps.isEmpty())problem="选区没有可填坑洞；受保护、投放受阻、无支撑或超过32格深的列已排除";
    }
    private static boolean freeMouth(ServerLevel level,SettlementRecord s,BlockPos at){
        return !level.isOutsideBuildHeight(at) && level.getBlockState(at).isAir()
                && !PlayerWorksService.protectedAt(s,at) && !RoadSpaceData.get(level).contains(at)
                && !s.terrain().suppressed.contains(at.asLong());
    }
    public String description(ServerLevel level,SettlementRecord s) {
        var stock=FillSupply.publicStock(level,s);int available=stock.availableStone();
        return (problem.isEmpty()?"":problem+"\n")+"范围 "+min.toShortString()+" 至 "+max.toShortString()
                +"\n填筑顶面 Y="+PitFillSurface.top(first)+"（方块层 Y="+first.getY()+"）；填筑 "+steps.size()+" 格，其中水格 "+water+"，排除 "+excluded+" 列。"
                +(water>0?"\n砂砾：需要 "+gravel+" / 仓库可用 "+stock.availableGravel()+"（从岸边投下，落稳后封顶，投放通道受阻的列已排除）":"")
                +"\n圆石类：需要 "+(steps.size()-gravel)+" / 仓库可用 "+available
                +"\n同类石料可混用，居民按地基样式加工。最深32格；草丛先由居民清理，保留已有地面、土径、楼梯和设施。按库存分批扣料，缺料时等补货。";
    }
    public TerrainProject publish(ServerLevel level,SettlementRecord s,UUID owner) {
        if(!ready || !problem.isEmpty())throw new IllegalStateException(problem.isEmpty()?"尚未勘察完成":problem);
        for(var step:steps)if(!level.hasChunkAt(step.position()) || !level.getBlockState(step.position()).equals(step.original())
                || PlayerWorksService.protectedAt(s,step.position()) || RoadSpaceData.get(level).contains(step.position())
                || s.terrain().suppressed.contains(step.position().asLong()))throw new IllegalStateException("选区已经变化，请重新框选勘察");
        for(var step:steps)if(step.target().is(Blocks.GRAVEL) && step.position().getY()==min.getY()-1
                && !freeMouth(level,s,step.position().above(2)))throw new IllegalStateException("砂砾投放口已变化，请重新框选勘察");
        var marker=min.above(96);while(s.blueprintAt(marker)!=null)marker=marker.above();
        var site=s.addBlueprint(BuildingType.HOUSE,min,marker,Direction.NORTH,owner,false,1,Map.of());
        var project=new TerrainProject(site.id(),"框选填坑",min,steps);project.explicit=true;project.pitFill=true;
        if(water>0)project.wetPit=new WetPitWork(project);
        site.withTerrainProject(project);s.terrain().index(project);SettlementSavedData.get(level).touch();return project;
    }
    public static String guard(ServerLevel level,SettlementRecord s,TerrainProject project,TerrainProject.Step step) {
        if(project==null || !project.pitFill)return "";
        var at=step.position();var state=level.getBlockState(at);
        if(s.terrain().suppressed.contains(at.asLong()) || s.decorations().forbidden(at)
                || RoadSpaceData.get(level).contains(at) || com.hkin.exiledsettlement.road.BridgeService.column(s,at)
                || s.buildings().stream().anyMatch(b->b.active() && b.containsColumn(at))
                || s.formalBlueprints().stream().anyMatch(b->!b.cancellationQueued() && b.containsColumn(at))
                || s.terrain().projectsAt(at).stream().anyMatch(p->p!=project && !p.cancelled && !p.completed))return "PROTECTED_AREA";
        if(!step.fill()) {
            if(!PitFillSurface.vegetation(state) && !state.isAir())return "CONSTRUCTION_TARGET_CHANGED";
            boolean authorised=project.indices(at).stream().anyMatch(i->project.steps.get(i).fill());
            if(!authorised && PitFillSurface.vegetation(state) && state.getBlock() instanceof DoublePlantBlock) {
                var other=state.getValue(DoublePlantBlock.HALF)==net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER?at.above():at.below();
                authorised=level.getBlockState(other).is(state.getBlock())
                        && project.indices(other).stream().anyMatch(i->project.steps.get(i).fill());
            }
            return authorised?"":"PROTECTED_AREA";
        }
        if(!state.isAir() && !TerrainService.replaceableWater(state) && !PitFillSurface.vegetation(state))return "CONSTRUCTION_TARGET_CHANGED";
        if(!PitFillSurface.ground(level,at.below()))return "FARM_EARTHWORK_NO_SUPPORT";
        if(FoundationPlacement.occupied(level,at,false))return "FARM_EARTHWORK_OCCUPIED";
        return "";
    }
    private PitFillPlan(){throw new UnsupportedOperationException();}
}
