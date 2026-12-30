package com.hkin.exiledsettlement.network;

import com.hkin.exiledsettlement.ExiledSettlementMod;
import com.hkin.exiledsettlement.fortification.FortificationLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import java.util.ArrayList;
import java.util.List;

/** Sends bounded player intent only; terrain, costs and all resulting blocks are server-owned. */
public record PlanFortificationPayload(FortificationLayout layout) implements CustomPacketPayload {
    public static final Type<PlanFortificationPayload> TYPE=new Type<>(ExiledSettlementMod.id("plan_fortification"));
    public static final StreamCodec<RegistryFriendlyByteBuf,PlanFortificationPayload> STREAM_CODEC=StreamCodec.of(
        (b,p)->{
            var l=p.layout();b.writeUtf(l.mode(),24);writePoints(b,l.nodes());b.writeBoolean(l.insideRight());
            b.writeVarInt(l.gates().size());for(var g:l.gates()){b.writeBlockPos(g.position());b.writeInt(g.surface());}
            writePoints(b,l.stairs());b.writeInt(l.heightOffset());
        },b->{
            String mode=b.readUtf(24);var nodes=readPoints(b,32);boolean inside=b.readBoolean();
            int count=count(b,4);var gates=new ArrayList<FortificationLayout.Gate>(count);
            for(int i=0;i<count;i++)gates.add(new FortificationLayout.Gate(b.readBlockPos(),b.readInt()));
            return new PlanFortificationPayload(new FortificationLayout(mode,nodes,inside,gates,readPoints(b,8),b.readInt()));
        });
    private static int count(RegistryFriendlyByteBuf b,int maximum){
        int count=b.readVarInt();if(count<0||count>maximum)throw new IllegalArgumentException("城防节点数量超限");return count;
    }
    private static List<BlockPos> readPoints(RegistryFriendlyByteBuf b,int maximum){
        int count=count(b,maximum);var points=new ArrayList<BlockPos>(count);
        for(int i=0;i<count;i++)points.add(b.readBlockPos());return List.copyOf(points);
    }
    private static void writePoints(RegistryFriendlyByteBuf b,List<BlockPos> points){b.writeVarInt(points.size());points.forEach(b::writeBlockPos);}
    @Override public Type<? extends CustomPacketPayload> type(){return TYPE;}
}
