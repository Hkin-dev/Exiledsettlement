package com.hkin.exiledsettlement.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.Font;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

/** All settlement panels share a single type scale, independent of page content. */
final class SettlementStyle {
    static final int PAPER=0xFFD8C79C, EDGE=0xFF4A321E, HEAD=0xFF6A472A, LIGHT=0xFFFFF4DA;
    static final int INK=0xFF2C2118, SUB=0xFF554639, ROW=0xFFF1E4C6, ALT=0xFFE8D8B5;
    private SettlementStyle(){}
    static float scale(int width,int height){
        return Math.max(.01f,Math.min(1f,Math.min(width/426f,height/360f)));
    }
    // Keep normal Minecraft button input, narration and focus, with a quieter appearance for navigation.
    static Button tab(Button source) { return new Navigation(source, false); }
    static Button link(Button source) { return new Navigation(source, true); }

    private static final class Navigation extends Button {
        private final boolean link;
        Navigation(Button source, boolean link) {
            super(source.getX(), source.getY(), source.getWidth(), source.getHeight(), source.getMessage(),
                    b -> { source.onPress(); b.setMessage(source.getMessage()); }, DEFAULT_NARRATION);
            this.link = link;
            setTooltip(source.getTooltip());
        }
        @Override protected void renderWidget(GuiGraphics g,int mouseX,int mouseY,float tick) {
            Font font=Minecraft.getInstance().font;
            int x=getX(), y=getY(), w=getWidth(), h=getHeight();
            boolean hover=isHoveredOrFocused();
            if (hover || !active) g.fill(x,y,x+w,y+h,hover?LIGHT:ROW);
            if (!active || hover) g.fill(x,y+h-2,x+w,y+h,HEAD);
            String label=getMessage().getString()+(link?"  ›":"");
            if (font.width(label)>w-4) label=font.plainSubstrByWidth(label,w-12)+"…";
            centered(g,font,label,x+w/2,y+(h-8)/2,link?0xFF663615:INK);
        }
    }

    static void heading(GuiGraphics g,Font font,String text,int x,int y,int width) {
        emphasis(g,font,text,x,y,width,LIGHT,1.5f);
    }
    static void emphasis(GuiGraphics g,Font font,String text,int x,int y,int width,int color,float size) {
        int limit=(int)(width/size);
        if(font.width(text)>limit) text=font.plainSubstrByWidth(text,limit-font.width("…"))+"…";
        g.pose().pushPose();
        try {
            g.pose().translate(x,y,0);
            g.pose().scale(size,size,1);
            centered(g,font,text,0,0,color);
        } finally {g.pose().popPose();}
    }

    static void frame(GuiGraphics g,int x,int y,int w,int h,int header){
        g.fill(x,y,x+w,y+h,PAPER);
        g.renderOutline(x,y,w,h,EDGE);
        g.fill(x+1,y+1,x+w-1,y+header,HEAD);
    }
    static void centered(GuiGraphics g,Font font,String label,int x,int y,int color){
        g.drawString(font,label,x-font.width(label)/2,y,color,false);
    }
    static void centered(GuiGraphics g,Font font,net.minecraft.network.chat.Component label,int x,int y,int color){
        g.drawString(font,label,x-font.width(label)/2,y,color,false);
    }
    /** InventoryScreen uses window coordinates for its scissor rectangle. */
    static void preview(GuiGraphics g,float scale,int left,int top,int right,int bottom,int size,
                        int mouseX,int mouseY,net.minecraft.world.entity.LivingEntity entity){
        g.pose().pushPose();
        try{
            g.pose().scale(1f/scale,1f/scale,1);
            net.minecraft.client.gui.screens.inventory.InventoryScreen.renderEntityInInventoryFollowsMouse(
                    g,Math.round(left*scale),Math.round(top*scale),Math.round(right*scale),Math.round(bottom*scale),
                    Math.max(1,Math.round(size*scale)),0.0625F,mouseX*scale,mouseY*scale,entity);
        }finally{g.pose().popPose();}
    }

    static String number(Font font,long n,boolean signed,int width){
        String sign=signed && n>0?"+":"";
        String text=sign+String.format(java.util.Locale.ROOT,"%,d",n);
        if(font.width(text)<=width)return text;
        text=sign+n;
        if(font.width(text)<=width)return text;
        String[] units={"","K","M","G","T","P","E"};
        double value=n;
        int k=0;
        while(Math.abs(value)>=1000 && k<units.length-1){value/=1000;k++;}
        return sign+String.format(java.util.Locale.ROOT,"%.1f",value)+units[k];
    }
}
