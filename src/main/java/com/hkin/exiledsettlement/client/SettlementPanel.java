package com.hkin.exiledsettlement.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Fixed diagrams use the same logical coordinates for drawing and all pointer events. */
abstract class SettlementPanel extends Screen {
    protected SettlementPanel(Component title) { super(title); }
    final float fit() { return SettlementStyle.scale(width,height); }
    protected boolean blurWorld(){return true;}
    protected final int viewWidth() { return (int)(width/fit()); }
    protected final int viewHeight() { return (int)(height/fit()); }

    @Override public final void render(GuiGraphics g, int x, int y, float tick) {
        if(blurWorld())super.renderBackground(g,x,y,tick);
        float s = fit();
        g.pose().pushPose();
        try {
            g.pose().scale(s,s,1);
            renderPanel(g,(int)(x/s),(int)(y/s),tick);
        } finally { g.pose().popPose(); }
    }
    protected final void drawWidgets(GuiGraphics g,int x,int y,float tick) {
        super.render(g,x,y,tick);
    }
    protected abstract void renderPanel(GuiGraphics g,int x,int y,float tick);
    @Override public void renderBackground(GuiGraphics g,int x,int y,float tick) {}
    @Override public boolean mouseClicked(double x,double y,int key) { return super.mouseClicked(x/fit(),y/fit(),key); }
    @Override public boolean mouseReleased(double x,double y,int key) { return super.mouseReleased(x/fit(),y/fit(),key); }
    @Override public boolean mouseDragged(double x,double y,int key,double dx,double dy) {
        return super.mouseDragged(x/fit(),y/fit(),key,dx/fit(),dy/fit());
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        return super.mouseScrolled(x/fit(),y/fit(),dx,dy);
    }
}
