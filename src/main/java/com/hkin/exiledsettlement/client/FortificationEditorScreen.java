package com.hkin.exiledsettlement.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Wall-only adjustment. Gates have a separate one-position placement flow. */
public final class FortificationEditorScreen extends SettlementPanel {
    private boolean advanced;
    private int left,top,panelWidth,bottom,rowHeight;
    public FortificationEditorScreen(){super(Component.literal("城墙调整"));}
    private FortificationEditorState draft(){return ClientPlacementController.fortificationDraft();}
    @Override protected void init(){
        var d=draft();panelWidth=Math.min(viewWidth()-16,370);left=(viewWidth()-panelWidth)/2;
        if(viewHeight()<230)advanced=false;
        int panelHeight=advanced?236:166;top=Math.max(4,(viewHeight()-panelHeight)/2);bottom=Math.min(viewHeight()-4,top+panelHeight);rowHeight=23;
        add("继续画墙",0,0,()->{ClientPlacementController.changeFortificationTool(FortificationEditorState.Part.NODE,FortificationEditorState.Action.ADD);onClose();});
        var undo=add("撤销上一步",0,1,()->mutate(d::undo));undo.active&=d.canUndo();
        add("城内在"+(d.insideRight?"右侧":"左侧"),1,0,()->mutate(d::flip));
        var more=add(advanced?"收起调整":"更多调整",1,1,()->{advanced=!advanced;rebuildWidgets();});more.active&=viewHeight()>=230;
        if(advanced){
            add("墙高 −1",2,0,()->mutate(()->d.shiftHeight(-1)));add("墙高 +1",2,1,()->mutate(()->d.shiftHeight(1)));
            add("移动墙点",3,0,()->tool(FortificationEditorState.Part.NODE,FortificationEditorState.Action.MOVE));
            add("删除墙点",3,1,()->tool(FortificationEditorState.Part.NODE,FortificationEditorState.Action.DELETE));
            var stair=add("选择登墙口",4,0,()->tool(FortificationEditorState.Part.STAIR,FortificationEditorState.Action.ADD));stair.active&=d.stone();
            add("切换续画端",4,1,()->mutate(d::reverse));
        }
        int buttonWidth=(panelWidth-18)/2;
        var preview=addRenderableWidget(Button.builder(Component.literal("核对施工"),b->ClientPlacementController.surveyFortification()).bounds(left+6,bottom-27,buttonWidth,20).build());
        preview.active=!ClientPlacementController.fortificationPending()&&d.nodes.size()>=2&&d.selected<0;
        addRenderableWidget(Button.builder(Component.literal("取消本次画墙"),b->SettlementConfirm.ask("放弃画墙",Component.literal("未提交的 "+d.nodes.size()+" 个墙点将被清除。"),()->{ClientPlacementController.cancel();minecraft.setScreen(null);})).bounds(left+12+buttonWidth,bottom-27,buttonWidth,20).build());
    }
    private Button add(String text,int row,int column,Runnable action){
        int bw=(panelWidth-18)/2;
        var b=addRenderableWidget(Button.builder(Component.literal(text),ignored->action.run()).bounds(left+6+column*(bw+6),top+39+row*rowHeight,bw,20).build());
        b.active=!ClientPlacementController.fortificationPending();return b;
    }
    private void tool(FortificationEditorState.Part part,FortificationEditorState.Action action){ClientPlacementController.changeFortificationTool(part,action);onClose();}
    private void mutate(Runnable action){ClientPlacementController.mutateFortification(action);rebuildWidgets();}
    @Override protected boolean blurWorld(){return false;}
    @Override public void renderBackground(GuiGraphics g,int x,int y,float dt){}
    @Override protected void renderPanel(GuiGraphics g,int x,int y,float dt){
        var d=draft();SettlementStyle.frame(g,left,top,panelWidth,bottom-top,35);
        g.drawString(font,(d.stone()?"石城墙":"木寨墙")+" · 平顶优先",left+7,top+7,0xF0F6FF);
        g.drawString(font,"墙点 "+d.nodes.size()+" / 32　墙高偏移 "+d.heightOffset,left+7,top+22,SettlementStyle.LIGHT);
        String hint=ClientPlacementController.fortificationPending()?"正在勘察并登记工程，请稍候。":"确认后勘察并安排施工；城门从城防菜单单独放置。";
        g.drawString(font,font.plainSubstrByWidth(hint,panelWidth-14),left+7,bottom-43,SettlementStyle.SUB,false);
        drawWidgets(g,x,y,dt);
    }
    @Override public boolean keyPressed(int key,int scan,int modifiers){if(key==GLFW.GLFW_KEY_ENTER||key==GLFW.GLFW_KEY_KP_ENTER){ClientPlacementController.surveyFortification();return true;}return super.keyPressed(key,scan,modifiers);}
    @Override public boolean isPauseScreen(){return false;}
    @Override public void onClose(){minecraft.setScreen(null);}
}
