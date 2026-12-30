package com.hkin.exiledsettlement.fortification;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import java.util.*;

/** Player intent only. Resolved geometry belongs to the immutable server snapshot. */
public record FortificationLayout(String mode, List<BlockPos> nodes, boolean insideRight,
        List<Gate> gates, List<BlockPos> stairs, int heightOffset) {
    public static final int MAX_NODES=32, MAX_GATES=4, MAX_STAIRS=8;
    public record Gate(BlockPos position,int surface) {
        public Gate { position=Objects.requireNonNull(position).immutable(); }
    }
    public FortificationLayout {
        if(!Set.of("wall_wood","wall_stone","gate_wood","gate_stone").contains(mode))throw new IllegalArgumentException("请选择城墙或独立城门");
        if(nodes==null || nodes.size()<2 || nodes.size()>MAX_NODES)throw new IllegalArgumentException("墙线需要2～32个节点");
        if(gates==null || gates.size()>MAX_GATES || stairs==null || stairs.size()>MAX_STAIRS)throw new IllegalArgumentException("每条墙线最多4座城门、8处登墙口");
        if(heightOffset < -2 || heightOffset > 8)throw new IllegalArgumentException("墙基调整范围为-2～8格");
        nodes=nodes.stream().map(p->Objects.requireNonNull(p).immutable()).toList();
        gates=List.copyOf(gates);stairs=stairs.stream().map(p->Objects.requireNonNull(p).immutable()).toList();
        if(mode.endsWith("wood")&&!stairs.isEmpty())throw new IllegalArgumentException("木寨墙没有墙顶步道，请移除登墙口");
        if(mode.startsWith("gate_")&&(gates.size()!=1||nodes.size()!=2||!stairs.isEmpty()))throw new IllegalArgumentException("独立城门只需一个位置，不接受墙线或登墙口");
        if(mode.startsWith("gate_")){
            var a=nodes.getFirst();var b=nodes.getLast();var center=gates.getFirst().position();
            if(!insideRight || heightOffset!=0 || a.getY()!=b.getY() || center.getY()!=a.getY()
                    || Math.abs((long)b.getX()-a.getX())+Math.abs((long)b.getZ()-a.getZ())!=6
                    || a.getX()!=b.getX()&&a.getZ()!=b.getZ()
                    || (long)a.getX()+b.getX()!=2L*center.getX() || (long)a.getZ()+b.getZ()!=2L*center.getZ())
                throw new IllegalArgumentException("独立城门只接受七格宽的水平门体，请重新选位旋转");
        }
        int minX=Integer.MAX_VALUE,minZ=minX,maxX=Integer.MIN_VALUE,maxZ=maxX;
        for(var p:nodes){
            if(Math.abs((long)p.getX())>30_000_000L || Math.abs((long)p.getZ())>30_000_000L)throw new IllegalArgumentException("墙线坐标超出世界范围");
            minX=Math.min(minX,p.getX());maxX=Math.max(maxX,p.getX());minZ=Math.min(minZ,p.getZ());maxZ=Math.max(maxZ,p.getZ());
        }
        var attachments=new ArrayList<BlockPos>(stairs);gates.forEach(g->attachments.add(g.position()));
        for(var p:attachments)if((long)p.getX()<minX-32L || (long)p.getX()>maxX+32L || (long)p.getZ()<minZ-32L || (long)p.getZ()>maxZ+32L)
            throw new IllegalArgumentException("城门或登墙口离墙线太远");
        for(int i=1;i<nodes.size();i++)if(nodes.get(i).getX()==nodes.get(i-1).getX()&&nodes.get(i).getZ()==nodes.get(i-1).getZ())
            throw new IllegalArgumentException("相邻墙线节点不能重合");
    }
    public boolean stone(){return mode.endsWith("stone");}
    public boolean standaloneGate(){return mode.startsWith("gate_");}
    public static FortificationLayout gate(String mode,BlockPos center,net.minecraft.core.Direction outward,int surface){
        if(!Set.of("gate_wood","gate_stone").contains(mode)||!outward.getAxis().isHorizontal())throw new IllegalArgumentException("城门类型或方向无效");
        var forward=outward.getClockWise();
        return new FortificationLayout(mode,List.of(center.relative(forward,-3),center.relative(forward,3)),true,List.of(new Gate(center,surface)),List.of(),0);
    }
    public CompoundTag save(){
        var tag=new CompoundTag();tag.putInt("Version",1);tag.putString("Mode",mode);tag.putBoolean("InsideRight",insideRight);
        tag.putInt("HeightOffset",heightOffset);tag.putLongArray("Nodes",nodes.stream().mapToLong(BlockPos::asLong).toArray());
        var list=new ListTag();for(var g:gates){var t=new CompoundTag();t.putLong("At",g.position().asLong());t.putInt("Surface",g.surface());list.add(t);}tag.put("Gates",list);
        tag.putLongArray("Stairs",stairs.stream().mapToLong(BlockPos::asLong).toArray());return tag;
    }
    public static FortificationLayout load(CompoundTag tag){
        if(tag.getInt("Version")!=1)throw new IllegalArgumentException("墙线数据版本不支持");
        long[] points=tag.getLongArray("Nodes"),steps=tag.getLongArray("Stairs");var input=tag.getList("Gates",Tag.TAG_COMPOUND);
        if(points.length>MAX_NODES || steps.length>MAX_STAIRS || input.size()>MAX_GATES)throw new IllegalArgumentException("墙线节点或构件超限");
        var gates=new ArrayList<Gate>();for(int i=0;i<input.size();i++){var t=input.getCompound(i);gates.add(new Gate(BlockPos.of(t.getLong("At")),t.contains("Surface")?t.getInt("Surface"):Integer.MIN_VALUE));}
        return new FortificationLayout(tag.getString("Mode"),Arrays.stream(points).mapToObj(BlockPos::of).toList(),tag.getBoolean("InsideRight"),gates,
                Arrays.stream(steps).mapToObj(BlockPos::of).toList(),tag.getInt("HeightOffset"));
    }
}
