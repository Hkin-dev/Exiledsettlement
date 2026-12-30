package com.hkin.exiledsettlement.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.AABB;
import java.util.ArrayList;

/** Deliberately labelled drafting geometry; server preview supplies the exact terrain solution. */
final class FortificationEditorPreview {
    private FortificationEditorPreview(){}
    static void render(PoseStack poses,VertexConsumer lines,FortificationEditorState draft,BlockPos cursor,boolean valid){
        if(draft.standaloneGate()){
            if(cursor==null)return;var side=draft.gateFacing.getClockWise();var inner=draft.gateFacing.getOpposite();
            for(int across=-3;across<=3;across++)for(int depth=0;depth<(draft.stone()?4:1);depth++){
                var p=cursor.relative(side,across).relative(inner,depth);
                LevelRenderer.renderLineBox(poses,lines,new AABB(p.getX(),p.getY()+1,p.getZ(),p.getX()+1,p.getY()+6,p.getZ()+1),valid?.3F:1F,valid?.8F:.2F,1F,.65F);
            }return;
        }
        var points=new ArrayList<>(draft.nodes);
        if(cursor!=null && draft.part==FortificationEditorState.Part.NODE && draft.action==FortificationEditorState.Action.ADD
                && points.size()<FortificationEditorState.MAX_NODES)points.add(cursor);
        for(int segment=1;segment<points.size();segment++){
            var a=points.get(segment-1);var b=points.get(segment);
            double dx=b.getX()-a.getX(),dz=b.getZ()-a.getZ(),length=Math.hypot(dx,dz);
            if(length<.1)continue;
            int samples=Math.min(1024,Math.max(Math.abs(b.getX()-a.getX()),Math.abs(b.getZ()-a.getZ())));
            boolean temporary=segment==draft.nodes.size();
            float red=temporary&&!valid?1F:.3F,green=temporary&&!valid?.2F:.8F;
            for(int i=0;i<=samples;i++){
                double t=(double)i/samples;int x=(int)Math.round(a.getX()+dx*t),z=(int)Math.round(a.getZ()+dz*t);
                double y=a.getY()+1+(b.getY()-a.getY())*t;
                LevelRenderer.renderLineBox(poses,lines,new AABB(x,y+.025,z,x+1,y+.14,z+1),red,green,1F,.75F);
            }
            double middleX=(a.getX()+b.getX())*.5+.5,middleZ=(a.getZ()+b.getZ())*.5+.5;
            double y=(a.getY()+b.getY())*.5+1.3;
            double sign=draft.insideRight?1:-1,nx=-dz/length*sign,nz=dx/length*sign;
            double endX=middleX+nx*2,endZ=middleZ+nz*2;
            line(poses,lines,middleX,y,middleZ,endX,y,endZ,.25F,1F,.8F);
            line(poses,lines,endX,y,endZ,endX-nx*.65-dx/length*.45,y,endZ-nz*.65-dz/length*.45,.25F,1F,.8F);
            line(poses,lines,endX,y,endZ,endX-nx*.65+dx/length*.45,y,endZ-nz*.65+dz/length*.45,.25F,1F,.8F);
        }
        for(int i=0;i<draft.nodes.size();i++){
            var p=draft.nodes.get(i);boolean selected=draft.part==FortificationEditorState.Part.NODE&&draft.selected==i;
            LevelRenderer.renderLineBox(poses,lines,new AABB(p.above()).inflate(.12),selected?1F:.5F,1F,selected?.2F:1F,1F);
        }
        for(int i=0;i<draft.gates.size();i++){
            var gate=draft.gates.get(i);var p=gate.position();int y=gate.surface()==Integer.MIN_VALUE?p.getY():gate.surface();
            LevelRenderer.renderLineBox(poses,lines,new AABB(p.getX()+.15,y+1,p.getZ()+.15,p.getX()+.85,y+3,p.getZ()+.85),1F,.72F,.15F,1F);
            if(i==draft.selectedGate)LevelRenderer.renderLineBox(poses,lines,new AABB(p.above()).inflate(.3),1F,1F,.4F,.9F);
        }
        for(var p:draft.stairs)LevelRenderer.renderLineBox(poses,lines,new AABB(p.above()).inflate(.1),.8F,.5F,1F,1F);
        if(cursor!=null)LevelRenderer.renderLineBox(poses,lines,new AABB(cursor).inflate(.035),valid?.3F:1F,valid?1F:.2F,.25F,1F);
    }
    private static void line(PoseStack poses,VertexConsumer vertices,double x1,double y1,double z1,double x2,double y2,double z2,float r,float g,float b){
        float dx=(float)(x2-x1),dy=(float)(y2-y1),dz=(float)(z2-z1),length=(float)Math.sqrt(dx*dx+dy*dy+dz*dz);
        if(length<.001F)return;
        vertices.addVertex(poses.last().pose(),(float)x1,(float)y1,(float)z1).setColor(r,g,b,1F).setNormal(poses.last(),dx/length,dy/length,dz/length);
        vertices.addVertex(poses.last().pose(),(float)x2,(float)y2,(float)z2).setColor(r,g,b,1F).setNormal(poses.last(),dx/length,dy/length,dz/length);
    }
    static void hud(GuiGraphics graphics,Font font,FortificationEditorState draft,boolean pending,boolean exact){
        int panelWidth=Math.min(graphics.guiWidth()-16,480),left=(graphics.guiWidth()-panelWidth)/2;
        String title=draft.standaloneGate()?(draft.stone()?"独立石城门":"独立木城门")+" · "+switch(draft.gateFacing){case NORTH->"朝北";case SOUTH->"朝南";case EAST->"朝东";default->"朝西";}:(draft.stone()?"石城墙":"木寨墙")+" · 平顶优先 · 墙点 "+draft.nodes.size()+" / 32";
        String help=draft.standaloneGate()?"左键选址｜"+ClientPlacementController.ROTATE_KEY.getTranslatedKeyMessage().getString()+" 旋转｜右键或 ESC 取消":"左键选点｜右键核对｜退格撤销｜"+ClientPlacementController.ROTATE_KEY.getTranslatedKeyMessage().getString()+" 翻内侧｜G 调整｜ESC 取消";
        String status=draft.notice;
        var wrapped=font.split(Component.literal(status),panelWidth-12);
        int lineCount=Math.min(3,wrapped.size()),height=43+lineCount*11,top=graphics.guiHeight()-height-6;
        graphics.fill(left,top,left+panelWidth,top+height,0xDE101720);
        graphics.drawString(font,font.plainSubstrByWidth(title,panelWidth-12),left+6,top+6,0xE9F4FF);
        graphics.drawString(font,font.plainSubstrByWidth(help,panelWidth-12),left+6,top+18,0xB9D4E7);
        for(int i=0;i<lineCount;i++)graphics.drawString(font,wrapped.get(i),left+6,top+31+i*11,0xFFE0A0);
        if(!exact)graphics.drawString(font,font.plainSubstrByWidth(draft.standaloneGate()?"城门独立施工；选位后自动勘察门洞、平台和基础。":"青色箭头指城内；结束画线后勘察通过即施工。",panelWidth-12),left+6,top+height-11,0xA8C4D5);
    }
}
