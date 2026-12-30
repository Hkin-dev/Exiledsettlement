package com.hkin.exiledsettlement.fortification;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.registry.ModBlocks;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import java.util.*;

/** Read-only, sliced survey; the resulting immutable blueprint owns all real construction. */
public final class FortificationPlan {
    public final boolean stone, gate, alongX;
    public final BlockPos first;
    public final int length, depth;
    private final boolean reversed;
    private final int interiorSign;
    private final int endY;
    public String problem="";
    public CustomTemplateSnapshot snapshot;
    public final Map<BlockPos,BlockState> clearances=new LinkedHashMap<>();
    private final Map<BlockPos,BlockState> cells=new LinkedHashMap<>();
    private final Map<Long,Integer> coreFeet=new LinkedHashMap<>(),detailFeet=new LinkedHashMap<>();
    private final Set<Long> detailPositions=new LinkedHashSet<>();
    private int column, detailRow, check;
    private CustomTemplateSnapshot candidate;
    private List<BlueprintPlacement> placements;
    public static boolean mode(String mode){return Set.of("wall_wood","wall_stone","gate_wood","gate_stone").contains(mode);}
    public FortificationPlan(String mode,BlockPos a,BlockPos b){
        stone=mode.endsWith("stone");gate=mode.startsWith("gate");
        alongX=Math.abs((long)a.getX()-b.getX())>=Math.abs((long)a.getZ()-b.getZ());
        reversed=(alongX?a.getX():a.getZ())>(alongX?b.getX():b.getZ());
        interiorSign=alongX?(reversed?-1:1):(reversed?1:-1);
        int lo=Math.min(alongX?a.getX():a.getZ(),alongX?b.getX():b.getZ());
        long span=Math.abs((long)(alongX?a.getX():a.getZ())-(alongX?b.getX():b.getZ()))+1;
        length=(int)Math.min(129,span);depth=stone?4:1;
        int startY=gate?a.getY():reversed?b.getY():a.getY();endY=gate?a.getY():reversed?a.getY():b.getY();
        first=alongX?new BlockPos(lo,startY,a.getZ()):new BlockPos(a.getX(),startY,lo);
        if(!mode(mode)||span<(stone?9:gate?7:2)||span>64)problem="请选择"+(stone?9:gate?7:2)+"～64格长的墙段；第二点沿主方向对齐";
        if(Math.abs((long)a.getY()-b.getY())>8)problem="墙段两端高差超过8格，请分段规划";
    }
    public Direction normal(){return alongX?(interiorSign>0?Direction.NORTH:Direction.SOUTH):(interiorSign>0?Direction.WEST:Direction.EAST);}
    public BlockPos at(int row,int side,int y){return alongX?new BlockPos(first.getX()+row,y,first.getZ()+side*interiorSign):new BlockPos(first.getX()+side*interiorSign,y,first.getZ()+row);}
    private void put(int row,int side,int y,BlockState state){cells.put(at(row,side,y),state);}
    public void survey(ServerLevel level,SettlementRecord settlement,int budget){
        if(!problem.isEmpty()||snapshot!=null)return;
        try{
            while(column<length && budget-->0)buildColumn(level,settlement,column++);
            if(column<length)return;
            while(detailRow<length && budget-->0)detail(level,settlement,detailRow++);
            if(detailRow<length)return;
            if(placements==null){
                var entries=gate?List.of(new BlueprintEntrance(at(length/2,-1,first.getY()+1),normal()),new BlueprintEntrance(at(length/2,depth,first.getY()+1),normal().getOpposite()))
                    :List.of(new BlueprintEntrance(at(length-1,depth,endY+1),normal().getOpposite()));
                placements=cells.entrySet().stream().map(e->new BlueprintPlacement(e.getKey(),e.getValue(),e.getValue().getBlock().asItem())).toList();
                var forward=alongX?Direction.EAST:Direction.SOUTH;
                var center=at(length/2,0,first.getY());
                var metadata=new FortificationLayout(stone?"wall_stone":"wall_wood",List.of(first,at(length-1,0,endY)),
                        forward.getClockWise()==normal().getOpposite(),gate?List.of(new FortificationLayout.Gate(center,first.getY())):List.of(),List.of(),0).save();
                // Two-point plans keep their original end stair and gate footprint.
                metadata.putBoolean("LegacySelection",true);
                metadata.putLongArray("CoreGroundProfiles",packedFeet(coreFeet));
                var allFeet=new LinkedHashMap<>(coreFeet);detailFeet.forEach(allFeet::putIfAbsent);
                metadata.putLongArray("GroundProfiles",packedFeet(allFeet));
                metadata.putLongArray("ArchitectureDetails",detailPositions.stream().mapToLong(Long::longValue).toArray());
                candidate=CustomTemplateSnapshot.createFortification((stone?"石":"木")+(gate?"城门":"城墙"),gate?BuildingType.CITY_GATE:BuildingType.CITY_WALL,first,normal(),placements,entries,metadata);
                placements=ConstructionWorkArea.template(candidate.template()).placements();
                String conflict=BlueprintService.validateProjectionReservations(settlement,ConstructionWorkArea.template(candidate.template()));
                if(!conflict.isEmpty())throw new IllegalArgumentException(conflict);
            }
            for(int n=0;n<256 && check<placements.size();n++,check++){
                String error=BlueprintService.validateCustomCell(level,settlement,ConstructionWorkArea.template(candidate.template()),placements.get(check),clearances);
                if(!error.isEmpty())throw new IllegalArgumentException(error);
            }
            if(check==placements.size())snapshot=candidate;
        }catch(IllegalArgumentException error){problem=error.getMessage();}
    }
    private static long[] packedFeet(Map<Long,Integer> feet){
        return feet.entrySet().stream().mapToLong(e->BlockPos.of(e.getKey()).atY(e.getValue()).asLong()).toArray();
    }
    private static long xz(BlockPos p){return BlockPos.asLong(p.getX(),0,p.getZ());}
    private void detail(ServerLevel level,SettlementRecord settlement,int row){
        var forward=alongX?Direction.EAST:Direction.SOUTH;
        int base=(int)Math.round(first.getY()+(endY-first.getY())*(double)row/Math.max(1,length-1));
        int across=row-length/2;
        boolean portal=gate && Math.abs(across)<=3;
        int course=portal?4+(forward==normal().getClockWise()?across:-across):FortificationDetails.wallCourse(row,length);
        FortificationDetails.apply((portal?"gate_":"wall_")+(stone?"stone":"wood"),course,at(row,0,base),
                portal?normal().getClockWise():forward,normal().getOpposite(),level,settlement,cells,p->{
                    int side=((alongX?p.getZ()-first.getZ():p.getX()-first.getX())*interiorSign);
                    int height=p.getY()-base;
                    if(gate && Math.abs(across)<=1 && height>=0 && height<=4)return true;
                    if(stone && (side==1 || side==2) && height>=4 && height<=7)return true;
                    return stone && row==0 && side>=4 && side<=5;
                },detailFeet,detailPositions);
    }
    private void buildColumn(ServerLevel level,SettlementRecord s,int row){
        int base=(int)Math.round(first.getY()+(endY-first.getY())*(double)row/Math.max(1,length-1));
        if(stone && row==0)buildStairs(level,s);
        int width=stone?4:1;
        for(int side=0;side<width;side++){
            BlockPos foot=at(row,side,base);
            coreFeet.put(xz(foot),base);
            if(!s.contains(foot)||!level.hasChunkAt(foot))throw new IllegalArgumentException("墙基超出领地或区块未加载："+foot.toShortString());
            int bottom=base;boolean found=false;
            for(int down=1;down<=16;down++){
                BlockPos below=foot.below(down);
                if(!level.hasChunkAt(below)||level.isOutsideBuildHeight(below))break;
                var current=level.getBlockState(below);
                if(!current.getFluidState().isEmpty())throw new IllegalArgumentException("普通墙段不跨河，请避开水体或另留水门");
                if(FarmEarthworkPlan.support(level,below)){bottom=below.getY()+1;found=true;break;}
            }
            if(!found)throw new IllegalArgumentException("墙脚下16格内没有支撑，请缩短或移动墙段");
            int top=base+4;
            boolean opening=gate && Math.abs(row-length/2)<=1;
            for(int y=bottom;y<=top;y++){
                if(opening && y>base)continue;
                put(row,side,y,opening?Blocks.COBBLESTONE.defaultBlockState():stone?Blocks.STONE_BRICKS.defaultBlockState():Blocks.SPRUCE_LOG.defaultBlockState());
            }
            if(stone){
                if(opening)put(row,side,base+5,Blocks.STONE_BRICKS.defaultBlockState());
                else if((side==0 || side==3) && !(side==3 && row==0)){
                    put(row,side,base+5,Blocks.STONE_BRICKS.defaultBlockState());
                    if(row%2==0)put(row,side,base+6,Blocks.STONE_BRICKS.defaultBlockState());
                }
            }else if(opening)put(row,side,base+5,Blocks.SPRUCE_LOG.defaultBlockState());
            if(opening && side==(stone?1:0))for(int y=1;y<=4;y++)put(row,side,base+y,ModBlocks.CITY_GATE_PANEL.get().defaultBlockState()
                .setValue(CityGateBlock.FACING,normal()).setValue(CityGateBlock.COLUMN,reversed?length/2+1-row:row-(length/2-1)).setValue(CityGateBlock.ROW,y-1));
            for(int y=bottom;y<=top;y++)if(com.hkin.exiledsettlement.road.RoadSpaceData.get(level).contains(foot.atY(y)) && (!opening || y!=base))throw new IllegalArgumentException("墙线穿过道路或门洞标高不匹配，请调整城门段");
        }
        if(!stone && gate && (row==length/2-2 || row==length/2+2))put(row,0,base+4,Blocks.SPRUCE_LOG.defaultBlockState());
    }
    private void buildStairs(ServerLevel level,SettlementRecord s){
        int base=first.getY();
        for(int row=-4;row<=0;row++)for(int side=4;side<=5;side++){
            var foot=at(row,side,base);
            coreFeet.put(xz(foot),base);
            if(!s.contains(foot)||!level.hasChunkAt(foot))throw new IllegalArgumentException("端部登墙梯超出已加载领地");
            int bottom=base;boolean found=false;
            for(int down=1;down<=16;down++){
                var below=foot.below(down);
                if(level.isOutsideBuildHeight(below)||!level.hasChunkAt(below))break;
                if(!level.getBlockState(below).getFluidState().isEmpty())throw new IllegalArgumentException("登墙梯不能跨水体");
                if(FarmEarthworkPlan.support(level,below)){bottom=below.getY()+1;found=true;break;}
            }
            if(!found)throw new IllegalArgumentException("登墙梯下方缺少支撑");
            int top=base+(row<0?row+5:4);
            for(int y=bottom;y<=top;y++)put(row,side,y,Blocks.STONE_BRICKS.defaultBlockState());
            if(row<0)put(row,side,top,Blocks.STONE_BRICK_STAIRS.defaultBlockState().setValue(StairBlock.FACING,alongX?Direction.EAST:Direction.SOUTH));
            for(int y=bottom;y<=top;y++)if(com.hkin.exiledsettlement.road.RoadSpaceData.get(level).contains(foot.atY(y)))throw new IllegalArgumentException("登墙梯与道路冲突，请调整墙段端点");
        }
    }
    public String description(){return !problem.isEmpty()?problem:(stone?"石":"木")+(gate?"城门":"城墙")+"，墙段长"+length+"格；"+(gate?"门洞3格宽、4格高，连接内外道路；":"")+"共"+snapshot.template().placements().size()+"个施工方块，清理"+clearances.size()+"格。"+(stone?"登墙梯在端部内侧，向端部外伸4格、向城内伸2格；":"")+"确认时从仓库扣除建材，缺料不登记。";}
}
