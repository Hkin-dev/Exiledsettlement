package com.hkin.exiledsettlement.client;

import com.hkin.exiledsettlement.network.CommunityActionPayload;
import com.hkin.exiledsettlement.network.CommunitySnapshotPayload;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

final class SettlementRosterScreen extends SettlementPanel {
    private CommunitySnapshotPayload snapshot;
    private int offset,visible;
    private String detail="",hover="";
    private final boolean members;

    SettlementRosterScreen(CommunitySnapshotPayload data){
        super(Component.literal(switch(data.settings().get("roster")){
            case "members" -> "成员名册";
            case "blocked" -> "工作异常";
            default -> "居民名册";
        }));
        snapshot=data;
        members=type().equals("members");
    }

    private String type(){return snapshot.settings().get("roster");}
    private int total(){return Integer.parseInt(snapshot.settings().get("total"));}
    private int page(){return Integer.parseInt(snapshot.settings().get("page"));}
    private int count(){return snapshot.lines().size()/6;}
    private int panel(){return Math.min(viewWidth()-16,480);}
    private int left(){return (viewWidth()-panel())/2;}
    void update(CommunitySnapshotPayload data){
        if(!data.core().equals(snapshot.core()) || !type().equals(data.settings().get("roster")))return;
        int old=page();
        snapshot=data;
        detail="";
        offset=page()<old?Math.max(0,count()-visible):page()>old?0:Math.min(offset,Math.max(0,count()-visible));
        rebuildWidgets();
    }
    private void request(int index){
        PacketDistributor.sendToServer(new CommunityActionPayload(snapshot.core(),type()+":"+index));
    }
    private void move(int delta){
        detail="";
        if(delta>0 && offset+visible>=count()){
            if(page()*48+count()<total())request(page()+1);
        }else if(delta<0 && offset==0){
            if(page()>0)request(page()-1);
        }else{
            offset=Math.clamp(offset+delta,0,Math.max(0,count()-visible));
            rebuildWidgets();
        }
    }
    @Override protected void init(){
        visible=Math.max(1,(viewHeight()-123)/23);
        offset=Math.min(offset,Math.max(0,count()-visible));
        int x=left()+8,w=panel()-16;
        for(int i=offset;i<Math.min(offset+visible,count());i++){
            var row=snapshot.lines().subList(i*6,i*6+6);
            String role=members?row.get(1):Component.translatable(row.get(1)).getString();
            String state=members?row.get(2):Component.translatable(row.get(2)).getString();
            String failure=row.get(5).isEmpty()?"":CitizenAssignmentScreen.workFailureLabel(row.get(5)).getString();
            String info=members?"UUID  "+row.get(3)+"\n点击复制 UUID":
                    "上次位置  "+row.get(3)+"\n床位  "+row.get(4)+(failure.isEmpty()?"":"\n"+failure);
            String label=font.plainSubstrByWidth(row.get(0),w/3)+"  ·  "+role+"  ·  "+(failure.isEmpty()?state:"! "+failure);
            int stripe=i%2==0?SettlementStyle.ROW:SettlementStyle.ALT;
            var entry=addRenderableWidget(new Button(x,60+(i-offset)*23,w,21,Component.literal(label),b->{
                if(members)minecraft.keyboardHandler.setClipboard(row.get(3));
                detail=members?"已复制 "+row.get(0)+" 的 UUID":row.get(0)+"  ·  上次位置 "+row.get(3)+"  ·  床位 "+row.get(4);
            },message->message.get()){
                @Override protected void renderWidget(GuiGraphics g,int mx,int my,float tick){
                    int y=getY();
                    g.fill(x,y,x+w,y+21,isHoveredOrFocused()?0xFFFFF0C6:stripe);
                    if(isHoveredOrFocused())hover=members?"点击复制 UUID · "+row.get(3):
                            "上次位置 "+row.get(3)+"  ·  床位 "+row.get(4);
                    if(isHoveredOrFocused())g.renderOutline(x,y,w,21,SettlementStyle.EDGE);
                    g.drawString(font,font.plainSubstrByWidth(row.get(0),w/3-12),x+7,y+6,SettlementStyle.INK,false);
                    g.drawString(font,role,x+w/3,y+6,SettlementStyle.SUB,false);
                    g.drawString(font,font.plainSubstrByWidth(failure.isEmpty()?state:"! "+failure,w*4/9-12),
                            x+w*5/9,y+6,failure.isEmpty()?SettlementStyle.INK:0xFF922E18,false);
                }
            });
            if(!failure.isEmpty() || font.width(row.get(0))>w/3-12)entry.setTooltip(Tooltip.create(Component.literal(row.get(0)+" · "+role+" · "+state+"\n"+info)));
            entry.setTooltipDelay(java.time.Duration.ofMillis(550));
        }
        String[] labels={"上一页","下一页","刷新","返回"};
        Runnable[] calls={()->move(-visible),()->move(visible),()->request(page()),this::onClose};
        for(int i=0;i<4;i++){
            int k=i;
            var b=addRenderableWidget(Button.builder(Component.literal(labels[i]),v->calls[k].run())
                    .bounds(x+i*(w/4),viewHeight()-34,w/4-3,20).build());
            if(i==0)b.active=offset>0||page()>0;
            if(i==1)b.active=page()*48+offset+visible<total();
        }
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy){
        if(dy!=0)move(-(int)Math.signum(dy)*3);
        return true;
    }
    @Override public void renderBackground(GuiGraphics g,int x,int y,float tick){
        SettlementStyle.frame(g,left(),7,panel(),viewHeight()-14,31);
        g.fill(left(),7,left()+panel(),38,0xFF6A472A);
    }
    @Override protected void renderPanel(GuiGraphics g,int x,int y,float tick){
        hover="";
        drawWidgets(g,x,y,tick);
        int from=page()*48+offset;
        int x0=left()+8,w=panel()-16;
        g.drawString(font,"姓名",x0+7,45,SettlementStyle.SUB,false);
        g.drawString(font,members?"身份":"职业",x0+w/3,45,SettlementStyle.SUB,false);
        g.drawString(font,members?"在线状态":"当前情况",x0+w*5/9,45,SettlementStyle.SUB,false);
        SettlementStyle.centered(g,font,title.getString()+"   "+(total()==0?"0":(from+1)+"–"+Math.min(from+visible,page()*48+count())+" / "+total()),viewWidth()/2,18,0xFFF8E8C8);
        SettlementStyle.centered(g,font,font.plainSubstrByWidth(hover.isEmpty()||members && !detail.isEmpty()?detail:hover,panel()-12),viewWidth()/2,viewHeight()-51,0xFF4A321E);
        if(total()==0)SettlementStyle.centered(g,font,"暂无记录",viewWidth()/2,viewHeight()/2,0xFF654B31);
    }
    @Override public void onClose(){minecraft.popGuiLayer();}
    @Override public boolean isPauseScreen(){return false;}
}
