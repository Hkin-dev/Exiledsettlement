package com.hkin.exiledsettlement.fortification;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.*;
import java.util.*;

/** A clicked shared endpoint reuses the old end, rather than assigning its cells twice. */
public final class FortificationConnections {
    private FortificationConnections(){}
    private record End(BlockPos baseline,Direction outward,Direction inward,int width,int foot,boolean gate){}
    private static long key(BlockPos p){return BlockPos.asLong(p.getX(),0,p.getZ());}
    private static Direction direction(BlockPos a,BlockPos b){
        int dx=Integer.compare(b.getX(),a.getX()),dz=Integer.compare(b.getZ(),a.getZ());
        return Math.abs((long)b.getX()-a.getX())>=Math.abs((long)b.getZ()-a.getZ())
                ?(dx>=0?Direction.EAST:Direction.WEST):(dz>=0?Direction.SOUTH:Direction.NORTH);
    }
    public static FortificationLayout resolve(SettlementRecord s,FortificationLayout intent){
        if(intent.standaloneGate())return intent;
        var templates=new ArrayList<BuildingBlueprintTemplate>();
        for(var b:s.buildings())if(b.active()&&!b.demolitionQueued()&&FortificationService.type(b.type()))templates.add(BlueprintTemplates.createForBuilding(b));
        for(var b:s.formalBlueprints())if(!b.cancellationQueued()&&FortificationService.type(b.type()))templates.add(BlueprintTemplates.create(b));
        if(templates.isEmpty())return intent;
        var occupied=new HashSet<Long>();var ends=new ArrayList<End>();
        for(var t:templates){
            occupied.addAll(FortificationService.columns(t));var data=CustomTemplateSnapshot.fortificationData(t);
            if(data.getBoolean("LegacySelection"))continue;
            long[] nodes=data.getLongArray("Nodes");if(nodes.length<2)continue;
            var feet=FortificationGroundContract.feet(t);boolean inside=data.getBoolean("InsideRight");int width=data.getString("Mode").endsWith("wood")?1:4;
            for(int i:new int[]{0,nodes.length-1}){
                var at=BlockPos.of(nodes[i]);var forward=i==0?direction(at,BlockPos.of(nodes[1])):direction(BlockPos.of(nodes[i-1]),at);
                var inward=inside?forward.getClockWise():forward.getCounterClockWise();
                var foot=feet.get(key(at));if(foot==null)continue;
                ends.add(new End(at,i==0?forward.getOpposite():forward,inward,width,foot,data.getString("Mode").startsWith("gate_")));
            }
        }
        var nodes=new ArrayList<>(intent.nodes());boolean insideRight=intent.insideRight();Boolean joinedInside=null;
        for(int index:new int[]{0,nodes.size()-1}){
            var at=nodes.get(index);if(!occupied.contains(key(at)))continue;
            var next=nodes.get(index==0?1:index-1);var toward=direction(at,next);
            End selected=null;
            for(var end:ends)for(int side=0;side<end.width();side++)if(key(at)==key(end.baseline().relative(end.inward(),side))
                    && toward!=end.outward().getOpposite() && (!end.gate()||toward==end.outward())){selected=end;break;}
            if(selected==null){
                if(WallJunctions.surveyedFoot(s,at)!=null)continue;
                throw new IllegalArgumentException("此处为受保护的城门或登墙设施，请从接口续墙");
            }
            // Ordinary walls may cross or start inside a wall. Gate interfaces retain their snap.
            if(!selected.gate())continue;
            // Match the old cross-section even if the player clicked its inner tile.
            var newForward=index==0?toward:toward.getOpposite();
            if(toward.getAxis()==selected.outward().getAxis()){
                boolean sameSide=newForward.getClockWise()==selected.inward();
                if(joinedInside!=null&&joinedInside!=sameSide)throw new IllegalArgumentException("两端城防的内外侧方向不一致，请调整墙线接头");
                insideRight=sameSide;joinedInside=sameSide;
            }
            var inward=insideRight?newForward.getClockWise():newForward.getCounterClockWise();int width=intent.stone()?4:1;
            BlockPos baseline=at.atY(selected.foot());
            if(toward.getAxis()==selected.outward().getAxis()){
                var face=new HashSet<Long>();for(int side=0;side<selected.width();side++)face.add(key(selected.baseline().relative(selected.inward(),side)));
                for(int side=0;side<selected.width();side++){
                    var candidate=selected.baseline().relative(selected.inward(),side).atY(selected.foot());boolean aligned=true;
                    for(int n=0;n<Math.min(width,selected.width());n++)if(!face.contains(key(candidate.relative(inward,n)))){aligned=false;break;}
                    if(aligned){baseline=candidate;break;}
                }
            }
            BlockPos free=null;
            for(int step=1;step<=16;step++){
                var candidate=baseline.relative(toward,step);boolean clear=true;
                for(int side=0;side<width;side++)if(occupied.contains(key(candidate.relative(inward,side)))){clear=false;break;}
                if(clear){free=candidate;break;}
            }
            if(free==null || (long)(next.getX()-free.getX())*toward.getStepX()+(long)(next.getZ()-free.getZ())*toward.getStepZ()<1)
                throw new IllegalArgumentException("新墙尚未离开已有墙体，请将下一墙点向外移开");
            nodes.set(index,free);
        }
        return new FortificationLayout(intent.mode(),nodes,insideRight,intent.gates(),intent.stairs(),intent.heightOffset());
    }
}
