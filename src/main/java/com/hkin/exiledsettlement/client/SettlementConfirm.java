package com.hkin.exiledsettlement.client;

import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Confirmation never changes the underlying menu or applies on dismissal. */
final class SettlementConfirm extends SettlementPanel {
    private final Component detail;
    private final String action;
    private final Consumer<Boolean> callback;
    private List<FormattedCharSequence> lines=List.of();
    private int left,top,rows,scroll,delay=5;
    private boolean finished;
    private Button confirm;

    static void ask(String action, Component detail, Runnable submit) {
        var game=Minecraft.getInstance();
        var parent=game.screen;
        var dialog=new SettlementConfirm(action+"？",detail,action,ok->{
            if(parent==null)game.setScreen(null);
            else game.popGuiLayer();
            if(ok && game.screen==parent)submit.run();
        });
        if(parent==null)game.setScreen(dialog);
        else game.pushGuiLayer(dialog);
    }

    SettlementConfirm(String heading, Component detail, String action, Consumer<Boolean> callback) {
        super(Component.literal(heading));
        this.action=action;
        this.detail=detail;
        this.callback=callback;
    }

    @Override protected void init(){
        lines=font.split(detail,330);
        rows=Math.clamp(lines.size(),3,17);
        scroll=Math.clamp(scroll,0,Math.max(0,lines.size()-rows));
        left=(viewWidth()-364)/2;
        top=(viewHeight()-104-rows*13)/2;
        int y=top+rows*13+70;
        addRenderableWidget(Button.builder(Component.literal("返回"),b->finish(false))
                .bounds(left+16,y,158,21).build());
        confirm=addRenderableWidget(Button.builder(Component.literal(action),b->finish(true))
                .bounds(left+190,y,158,21).build());
        confirm.active=delay==0;
    }
    private void finish(boolean ok){
        if(finished || minecraft.screen!=this || ok && delay>0)return;
        finished=true;
        callback.accept(ok);
    }
    @Override public void tick(){if(delay>0 && --delay==0)confirm.active=true;}
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy){
        scroll=Math.clamp(scroll-(int)Math.signum(dy)*3,0,Math.max(0,lines.size()-rows));
        return true;
    }
    @Override protected void renderPanel(GuiGraphics g,int x,int y,float tick){
        SettlementStyle.frame(g,left,top,364,104+rows*13,30);
        SettlementStyle.heading(g,font,title.getString(),left+182,top+8,340);
        for(int i=0;i<rows && i+scroll<lines.size();i++)
            g.drawString(font,lines.get(i+scroll),left+17,top+43+13*i,SettlementStyle.INK,false);
        if(lines.size()>rows)g.drawString(font,"滚轮查看  "+(scroll+1)+"–"+(scroll+rows)+" / "+lines.size(),
                left+17,top+rows*13+51,SettlementStyle.SUB,false);
        drawWidgets(g,x,y,tick);
    }
    @Override public void onClose(){finish(false);}
    @Override public boolean isPauseScreen(){return false;}
}
