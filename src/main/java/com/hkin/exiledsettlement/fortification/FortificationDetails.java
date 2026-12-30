package com.hkin.exiledsettlement.fortification;

import com.google.gson.JsonParser;
import com.hkin.exiledsettlement.blueprint.CustomTemplateSnapshot;
import com.hkin.exiledsettlement.road.RoadSpaceData;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.terrain.InstantTerrainService;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Predicate;

/** Oriented courses from the reviewed flat studies. All emitted cells enter the ordinary paid snapshot. */
final class FortificationDetails {
    private record Cell(int height,int inward,Block replaces,BlockState target){}
    private static final Map<String,Map<Integer,List<Cell>>> COURSES=load();
    private FortificationDetails(){}

    private static Map<String,Map<Integer,List<Cell>>> load(){
        String file="/data/exiledsettlement/fortification/architecture.json";
        try(var stream=Objects.requireNonNull(FortificationDetails.class.getResourceAsStream(file));
            var reader=new InputStreamReader(stream,StandardCharsets.UTF_8)){
            var out=new HashMap<String,Map<Integer,List<Cell>>>();
            for(var style:JsonParser.parseReader(reader).getAsJsonObject().entrySet()){
                var rows=new HashMap<Integer,List<Cell>>();
                for(var row:style.getValue().getAsJsonObject().entrySet()){
                    var cells=new ArrayList<Cell>();
                    for(var entry:row.getValue().getAsJsonArray()){
                        var b=entry.getAsJsonObject();
                        var target=BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(),b.get("target").getAsString(),false).blockState();
                        Block replaces=b.has("replaces")?BuiltInRegistries.BLOCK.get(ResourceLocation.parse(b.get("replaces").getAsString())):null;
                        cells.add(new Cell(b.get("height").getAsInt(),b.get("inward").getAsInt(),replaces,target));
                    }
                    rows.put(Integer.parseInt(row.getKey()),List.copyOf(cells));
                }
                out.put(style.getKey(),Map.copyOf(rows));
            }
            return Map.copyOf(out);
        }catch(Exception ex){throw new IllegalStateException("Invalid fortification architectural courses",ex);}
    }

    static int wallCourse(int index,int length){
        if(length==15)return index+1;
        if(index==0)return 1;
        if(index==length-1)return 15;
        return 4+Math.floorMod(index-3,8);
    }

    static void apply(String style,int course,BlockPos foot,Direction along,Direction inward,
                      ServerLevel level,SettlementRecord settlement,Map<BlockPos,BlockState> cells,
                      Predicate<BlockPos> protectedCell,Map<Long,Integer> extraFeet,Set<Long> detailPositions){
        var row=COURSES.get(style).getOrDefault(course,List.of());
        if(style.equals("wall_stone")){
            // Merlons follow world-coordinate parity, independently of where
            // the player starts a wall or reverses the construction direction.
            var graded=new ArrayList<Cell>();
            for(var c:row)if(c.height()!=7)graded.add(c);
            for(int side:new int[]{0,3})if(cells.getOrDefault(foot.relative(inward,side).above(6),Blocks.AIR.defaultBlockState()).is(Blocks.STONE_BRICKS))
                graded.add(new Cell(7,side,null,Blocks.STONE_BRICK_SLAB.defaultBlockState()));
            row=graded;
        }
        var outward=inward.getOpposite();
        var rotation=switch(outward){
            case SOUTH -> Rotation.CLOCKWISE_180;
            case EAST -> Rotation.CLOCKWISE_90;
            case WEST -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        };
        var additions=new LinkedHashMap<BlockPos,BlockState>();
        boolean fit=true;
        for(var cell:row){
            var p=foot.relative(inward,cell.inward()).above(cell.height());
            BlockState old=cells.get(p);
            var state=cell.target();
            if(along!=outward.getClockWise())state=state.mirror(Mirror.FRONT_BACK);
            state=state.rotate(rotation);
            if(cell.replaces()!=null){
                if(old!=null && old.is(cell.replaces()) && !protectedCell.test(p))cells.put(p,state);
                continue;
            }
            // Existing corner joins, staircases and platform cells always win.
            if(old!=null || protectedCell.test(p))continue;
            if(level.isOutsideBuildHeight(p)|| !level.hasChunkAt(p)|| !settlement.contains(p)
                    || !level.getBlockState(p).isAir() || InstantTerrainService.reserved(settlement,p)
                    || RoadSpaceData.get(level).columnHeight(p)!=null && !cells.containsKey(p.atY(foot.getY()))){
                fit=false;
                continue;
            }
            // Fortification work also clears two blocks above each column.
            // Let a constrained site keep its original clearance envelope.
            for(int dy=1;dy<=2;dy++)if(!cells.containsKey(p.above(dy)) &&
                    (level.isOutsideBuildHeight(p.above(dy)) || !level.getBlockState(p.above(dy)).isAir()))fit=false;
            additions.put(p,state);
        }
        // Optional projecting work yields as one course at obstacles or the
        // existing snapshot cell budget. It never clears an extra world cell.
        if(!fit || cells.size()+additions.size()>CustomTemplateSnapshot.MAX_BLOCKS)return;
        for(var entry:additions.entrySet()){
            var p=entry.getKey();cells.put(p,entry.getValue());detailPositions.add(p.asLong());
            extraFeet.putIfAbsent(BlockPos.asLong(p.getX(),0,p.getZ()),foot.getY());
        }
    }
}
