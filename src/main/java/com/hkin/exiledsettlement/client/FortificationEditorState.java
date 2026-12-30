package com.hkin.exiledsettlement.client;

import com.hkin.exiledsettlement.fortification.FortificationLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Client drafting intent only. Terrain, exact footprints and permission are server decisions. */
final class FortificationEditorState {
    static final int MAX_NODES=32, MAX_GATES=4, MAX_STAIRS=8;
    enum Part { NODE("墙点"), GATE("城门"), STAIR("登墙梯"); final String label; Part(String label){this.label=label;} }
    enum Action { ADD("添加"), MOVE("移动"), DELETE("删除"); final String label; Action(String label){this.label=label;} }
    record Draft(List<BlockPos> nodes,List<FortificationLayout.Gate> gates,List<BlockPos> stairs,boolean insideRight,int heightOffset) { }
    final List<BlockPos> nodes=new ArrayList<>(),stairs=new ArrayList<>();
    final List<FortificationLayout.Gate> gates=new ArrayList<>();
    private final ArrayDeque<Draft> undo=new ArrayDeque<>();
    Part part=Part.NODE;
    Action action=Action.ADD;
    boolean insideRight=true,gateAlongX=true;
    Direction gateFacing=Direction.NORTH;
    int heightOffset,selected=-1,selectedGate=-1;
    String mode="wall_wood",notice="连续左键添加墙点；右键打开编辑面板。";

    void reset(String mode){
        this.mode=mode;
        nodes.clear();gates.clear();stairs.clear();undo.clear();insideRight=true;heightOffset=0;
        selected=-1;selectedGate=-1;part=mode.startsWith("gate_")?Part.GATE:Part.NODE;action=Action.ADD;
        gateFacing=Direction.NORTH;
        notice=standaloneGate()?"R旋转，左键放置城门；勘察通过后自动安排施工。":"左键连续画墙；右键结束并安排施工。城墙先定高，地形围着墙脚整理。";
    }
    boolean stone(){return mode.endsWith("stone");}
    boolean standaloneGate(){return mode.startsWith("gate_");}
    void rotateGate(){gateFacing=gateFacing.getClockWise();if(!gates.isEmpty()){
        var g=gates.getFirst();nodes.clear();nodes.addAll(FortificationLayout.gate(mode,g.position(),gateFacing,g.surface()).nodes());
    }notice="城门朝向已旋转；左键选择位置。";}
    FortificationLayout layout(){return standaloneGate()?FortificationLayout.gate(mode,gates.getFirst().position(),gateFacing,gates.getFirst().surface()):new FortificationLayout(mode,List.copyOf(nodes),insideRight,List.copyOf(gates),List.copyOf(stairs),heightOffset);}
    void remember(){
        if(undo.size()==64)undo.removeFirst();
        undo.addLast(new Draft(List.copyOf(nodes),List.copyOf(gates),List.copyOf(stairs),insideRight,heightOffset));
    }
    void undo(){
        if(undo.isEmpty()){notice="没有可撤销的编辑。";return;}
        var d=undo.removeLast();nodes.clear();nodes.addAll(d.nodes());gates.clear();gates.addAll(d.gates());
        stairs.clear();stairs.addAll(d.stairs());insideRight=d.insideRight();heightOffset=d.heightOffset();
        selected=-1;selectedGate=-1;notice="已撤销上一次编辑。";
    }
    boolean canUndo(){return !undo.isEmpty();}
    void tool(Part part,Action action){
        this.part=part;this.action=action;selected=-1;
        notice=action==Action.MOVE?"先点选"+part.label+"，再点击新位置。":action.label+part.label+"：在世界中左键选择。";
    }
    void flip(){remember();insideRight=!insideRight;notice="已翻转城内侧；青色箭头指向城内。";}
    void reverse(){
        if(nodes.size()<2){notice="至少两个墙点才能反转续画端。";return;}
        remember();Collections.reverse(nodes);insideRight=!insideRight;selected=-1;
        notice="已切换续画端，城内方向保持。";
    }
    void shiftHeight(int delta){
        int next=Math.clamp(heightOffset+delta,-2,8);
        if(next==heightOffset){notice="墙高调整范围为 -2～+8 格；实际可行性仍需勘察。";return;}
        remember();heightOffset=next;notice="墙高偏移："+(next>=0?"+":"")+next+" 格；需要重新勘察。";
    }
    void gateHeight(int delta,boolean automatic){
        if(selectedGate<0 || selectedGate>=gates.size()){notice="先添加或点选一座城门，再调整门槛高度。";return;}
        var old=gates.get(selectedGate);int base=old.surface()==Integer.MIN_VALUE?old.position().getY():old.surface();
        remember();gates.set(selectedGate,new FortificationLayout.Gate(old.position(),automatic?Integer.MIN_VALUE:base+delta));
        notice=automatic?"该门恢复自动选高。":"该门地坪 Y="+(base+delta)+"；固定道路冲突由服务端勘察。";
    }
    void click(BlockPos at){
        if(standaloneGate()){
            gates.clear();gates.add(new FortificationLayout.Gate(at,Integer.MIN_VALUE));selectedGate=0;
            nodes.clear();nodes.addAll(FortificationLayout.gate(mode,at,gateFacing,Integer.MIN_VALUE).nodes());return;
        }
        if(part==Part.STAIR && !stone()){notice="木寨墙没有墙顶步道；请使用石城墙添加登墙梯。";return;}
        if(action==Action.ADD){add(at);return;}
        if(action==Action.MOVE && selected>=0){
            BlockPos destination=part==Part.NODE?at:snap(at);
            if(destination==null){notice="请点击距墙线三格以内的位置。";return;}
            remember();
            if(part==Part.NODE)nodes.set(selected,destination.immutable());
            else if(part==Part.GATE){var old=gates.get(selected);gates.set(selected,new FortificationLayout.Gate(destination,old.surface()));selectedGate=selected;}
            else stairs.set(selected,destination.immutable());
            selected=-1;notice="位置已更新；勘察将核对转角、门柱和通路。";return;
        }
        int index=nearest(at);
        if(index<0){notice="附近没有可"+action.label+"的"+part.label+"。";return;}
        if(part==Part.GATE)selectedGate=index;
        if(action==Action.MOVE){selected=index;notice="已选中"+part.label+" "+(index+1)+"；点击新位置。";return;}
        remember();
        if(part==Part.NODE)nodes.remove(index);else if(part==Part.GATE){gates.remove(index);selectedGate=-1;}else stairs.remove(index);
        selected=-1;notice="已删除"+part.label+"；其他构件保留，冲突会在勘察中提示。";
    }
    private void add(BlockPos at){
        if(part==Part.NODE){
            if(nodes.size()>=MAX_NODES){notice="本次最多 32 个墙点，未添加新点；可移动、删除或另起一条墙线。";return;}
            if(!nodes.isEmpty() && sameColumn(nodes.getLast(),at)){notice="此处已经是最后一个墙点。";return;}
            if(nodes.size()>2 && sameColumn(nodes.getFirst(),nodes.getLast())){notice="墙线已经闭合；先撤销闭合点才能继续添加。";return;}
            remember();nodes.add(at.immutable());notice="墙点 "+nodes.size()+" / 32；继续左键，右键或 Enter 结束并安排施工。";return;
        }
        if(part==Part.GATE && gates.size()>=MAX_GATES){notice="本次最多 4 座城门，未添加。";return;}
        if(part==Part.STAIR && stairs.size()>=MAX_STAIRS){notice="本次最多 8 处登墙梯，未添加。";return;}
        BlockPos destination=nodes.isEmpty() && part==Part.GATE?at:snap(at);
        if(destination==null){notice="先画墙线，再点击距墙线三格以内的位置。空草稿可先放城门。";return;}
        if(part==Part.GATE && gates.stream().anyMatch(g->sameColumn(g.position(),destination))
                || part==Part.STAIR && stairs.stream().anyMatch(p->sameColumn(p,destination))){notice="此处已经有同类构件。";return;}
        remember();
        if(nodes.isEmpty()){
            nodes.add(at.offset(gateAlongX?-6:0,0,gateAlongX?0:-6));nodes.add(at.offset(gateAlongX?6:0,0,gateAlongX?0:6));
        }
        if(part==Part.GATE){gates.add(new FortificationLayout.Gate(destination.immutable(),Integer.MIN_VALUE));selectedGate=gates.size()-1;}
        else stairs.add(destination.immutable());
        notice=part==Part.GATE?"城门已标记；门槛默认自动选高，可在面板调整。":"登墙口已标记；完整梯道占地在服务端预览中显示。";
    }
    private int nearest(BlockPos at){
        int best=-1;double distance=10.0;
        int count=part==Part.NODE?nodes.size():part==Part.GATE?gates.size():stairs.size();
        for(int i=0;i<count;i++){
            var p=part==Part.NODE?nodes.get(i):part==Part.GATE?gates.get(i).position():stairs.get(i);
            double d=(p.getX()-at.getX())*(double)(p.getX()-at.getX())+(p.getZ()-at.getZ())*(double)(p.getZ()-at.getZ());
            if(d<distance){distance=d;best=i;}
        }return best;
    }
    private BlockPos snap(BlockPos at){
        BlockPos best=null;double distance=10.0;
        for(int i=1;i<nodes.size();i++){
            var a=nodes.get(i-1);var b=nodes.get(i);double dx=b.getX()-a.getX(),dz=b.getZ()-a.getZ(),length=dx*dx+dz*dz;
            if(length==0)continue;double t=Math.clamp(((at.getX()-a.getX())*dx+(at.getZ()-a.getZ())*dz)/length,0.0,1.0);
            var p=new BlockPos((int)Math.round(a.getX()+dx*t),at.getY(),(int)Math.round(a.getZ()+dz*t));
            double d=(p.getX()-at.getX())*(double)(p.getX()-at.getX())+(p.getZ()-at.getZ())*(double)(p.getZ()-at.getZ());
            if(d<distance){distance=d;best=p;}
        }return best;
    }
    private static boolean sameColumn(BlockPos a,BlockPos b){return a.getX()==b.getX()&&a.getZ()==b.getZ();}
}
