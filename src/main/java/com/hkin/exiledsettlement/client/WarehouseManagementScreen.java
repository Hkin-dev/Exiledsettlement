package com.hkin.exiledsettlement.client;
import com.hkin.exiledsettlement.network.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

public final class WarehouseManagementScreen extends SettlementPanel {
    private final Screen parent;
    private final BlockPos core;
    private WarehouseSnapshotPayload state;
    private EditBox search;
    private String initialQuery="";
    private int left,top,panelWidth;
    private int visibleRows=10,rowOffset,footer;
    public WarehouseManagementScreen(Screen parent,BlockPos core){super(Component.literal("库存管理"));this.parent=parent;this.core=core;}
    WarehouseManagementScreen(Screen parent,BlockPos core,String query){this(parent,core);initialQuery=query;}
    public static void receive(WarehouseSnapshotPayload p) {
        if(Minecraft.getInstance().screen instanceof WarehouseManagementScreen screen && screen.core.equals(p.core())) {
            if(screen.state==null || !java.util.Objects.equals(screen.state.warehouseId(),p.warehouseId()) || screen.state.page()!=p.page() || !screen.state.query().equals(p.query()))screen.rowOffset=0;
            screen.state=p;screen.rebuildWidgets();
        }
    }
    private void request(int warehouse,int page,String query,String item,int keep,boolean discard,boolean apply) {
        if(!query.isEmpty()) {
            var input=query.strip();
            var initial=net.minecraft.resources.ResourceLocation.tryParse(initialQuery);
            if(initial!=null && net.minecraft.core.registries.BuiltInRegistries.ITEM.containsKey(initial)
                    && new net.minecraft.world.item.ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.get(initial)).getHoverName().getString().equals(input))
                query=initialQuery;
            var exact=net.minecraft.core.registries.BuiltInRegistries.ITEM.stream().filter(i->new net.minecraft.world.item.ItemStack(i).getHoverName().getString().equals(input)).findFirst().orElse(null);
            var category=java.util.Arrays.stream(com.hkin.exiledsettlement.building.WarehouseDisplayCategory.visibleCategories())
                    .filter(c->Component.translatable(c.translationKey()).getString().equals(input)).findFirst().orElse(null);
            if(category!=null)query=category.filter();
            else if(exact!=null && !query.equals(initialQuery))query=net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(exact).toString();
            else query=switch(input){case "食物" -> "food";case "工具" -> "tools";case "装备" -> "equipment";case "材料" -> "materials";default -> query;};
        }
        var selected = state != null && warehouse == state.warehouse() ? state.warehouseId() : null;
        var version = apply ? state.rows().stream().filter(row -> row.item().equals(item))
                .findFirst().orElseThrow().ruleVersion() : null;
        PacketDistributor.sendToServer(new WarehouseRequestPayload(core,warehouse,page,query,item,keep,discard,apply,selected,version));
    }
    @Override protected void init() {
        visibleRows=Math.max(1,Math.min(10,(viewHeight()-172)/22));
        left=8;panelWidth=Math.min(580,viewWidth()-16);left=(viewWidth()-panelWidth)/2;
        top=Math.max(4,(viewHeight()-(172+visibleRows*22))/2);footer=129+visibleRows*22+3;
        if(state==null)request(-1,0,initialQuery,"",0,false,false);widgets();
    }
    private void widgets() {
        search=new EditBox(font,left+8,top+45,panelWidth-162,18,Component.literal("物品名、分类或物品ID"));search.setMaxLength(128);String query=state==null?"":state.query();
        for(var category:com.hkin.exiledsettlement.building.WarehouseDisplayCategory.visibleCategories())
            if(!query.isEmpty() && query.equals(category.filter()))query=Component.translatable(category.translationKey()).getString();
        if(!query.isEmpty() && query.equals(initialQuery)){
            var key=net.minecraft.resources.ResourceLocation.tryParse(query);
            if(key!=null && net.minecraft.core.registries.BuiltInRegistries.ITEM.containsKey(key))
                query=new net.minecraft.world.item.ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.get(key)).getHoverName().getString();
        }
        search.setValue(query);addRenderableWidget(search);
        addRenderableWidget(Button.builder(Component.literal("搜索"),b->request(state==null?-1:state.warehouse(),0,search.getValue(),"",0,false,false)).bounds(left+panelWidth-148,top+44,44,20).build());
        addRenderableWidget(Button.builder(Component.literal("刷新"),b->request(state==null?-1:state.warehouse(),state==null?0:state.page(),search.getValue(),"",0,false,false)).bounds(left+panelWidth-100,top+44,44,20).build());
        addRenderableWidget(Button.builder(Component.literal("返回"),b->onClose()).bounds(left+panelWidth-52,top+44,44,20).build());
        if(state==null)return;
        addRenderableWidget(Button.builder(Component.literal("< 建筑"),b->request(state.warehouse()<=-1?state.warehouses()-1:state.warehouse()-1,0,search.getValue(),"",0,false,false)).bounds(left+8,top+21,62,18).build());
        addRenderableWidget(Button.builder(Component.literal("建筑 >"),b->request(state.warehouse()+1>=state.warehouses()?-1:state.warehouse()+1,0,search.getValue(),"",0,false,false)).bounds(left+panelWidth-70,top+21,62,18).build());
        var categories=com.hkin.exiledsettlement.building.WarehouseDisplayCategory.visibleCategories();
        int categoryWidth=(panelWidth-16)/6;
        for(int k=0;k<categories.length;k++) {
            var category=categories[k];
            var button=addRenderableWidget(SettlementStyle.tab(Button.builder(Component.translatable(category.translationKey()),b->request(state.warehouse(),0,category.filter(),"",0,false,false))
                    .bounds(left+8+(k%6)*categoryWidth,top+67+(k/6)*21,categoryWidth-3,18).build()));
            button.active=!state.query().equals(category.filter());
        }
        int nameWidth=panelWidth-268;
        for(int i=rowOffset;i<Math.min(state.rows().size(),rowOffset+visibleRows);i++) {
            var row=state.rows().get(i);int y=top+129+(i-rowOffset)*22;
            if (state.readOnly()) continue;
            var keep=new EditBox(font,left+nameWidth+84,y,58,18,Component.literal("保留数量（0至200000）"));keep.setMaxLength(6);
            keep.setFilter(v->v.isEmpty() || v.matches("[0-9]{1,6}") && Integer.parseInt(v)<=200000);keep.setValue(Integer.toString(row.keep()));addRenderableWidget(keep);
            final boolean[] discard={row.discard()};
            var save=addRenderableWidget(Button.builder(Component.literal("保存"),b->{
                if(discard[0] && keep.getValue().isEmpty())return;
                saveRule(row,discard[0]?Integer.parseInt(keep.getValue()):row.keep(),discard[0]);
            }).bounds(left+nameWidth+220,y-1,40,20).build());
            save.visible=false;
            keep.visible=discard[0];
            keep.setEditable(discard[0]);
            Runnable update=()->{
                String input=keep.getValue();
                save.active=!discard[0] || !input.isEmpty();
                save.visible=row.mixed() || discard[0]!=row.discard()
                        || discard[0] && (input.isEmpty() || Integer.parseInt(input)!=row.keep());
            };
            keep.setResponder(v->update.run());
            addRenderableWidget(SettlementStyle.link(Button.builder(
                    Component.literal(row.mixed()?"混合规则":discard[0]?"超量销毁":"全部保留"),b->{
                discard[0]=!discard[0];
                keep.visible=discard[0];
                keep.setEditable(discard[0]);
                if(keep.getValue().isEmpty())keep.setValue(Integer.toString(row.keep()));
                b.setMessage(Component.literal(discard[0]?"超量销毁":"全部保留"));
                update.run();
            }).bounds(left+nameWidth+146,y-1,70,20)
                    .tooltip(Tooltip.create(Component.literal("超量销毁会让仓管销毁超出保留数量的物品。"))).build()));
        }
        addRenderableWidget(Button.builder(Component.literal("上一页"),b->{if(rowOffset>0){rowOffset=Math.max(0,rowOffset-visibleRows);rebuildWidgets();}else request(state.warehouse(),Math.max(0,state.page()-1),search.getValue(),"",0,false,false);}).bounds(left+8,top+footer,64,18).build());
        addRenderableWidget(Button.builder(Component.literal("下一页"),b->{if(rowOffset+visibleRows<state.rows().size()){rowOffset+=visibleRows;rebuildWidgets();}else request(state.warehouse(),Math.min(state.pages()-1,state.page()+1),search.getValue(),"",0,false,false);}).bounds(left+76,top+footer,64,18).build());
    }
    private void saveRule(WarehouseSnapshotPayload.Row row,int keep,boolean discard) {
        var snapshot=state;
        String query=search.getValue();
        Runnable submit=()->{
            if(state==snapshot) request(snapshot.warehouse(),snapshot.page(),query,row.item(),keep,discard,true);
        };
        if(!discard && !row.mixed()){submit.run();return;}
        boolean all=snapshot.warehouse()<0;
        String scope=all?"所有可管理仓库（逐仓生效）":snapshot.name();
        String result=discard ? "每仓保留 "+keep+" 件，超出部分由仓管销毁。以后入库也适用。"
                +(all?"":"按当前库存预计销毁 "+Math.max(0L,row.count()-keep)+" 件。")
                :"全部保留，不再销毁余量。";
        SettlementConfirm.ask(discard?"启用超量销毁":"统一保留规则",
                Component.literal(scope+" · "+row.sample().getHoverName().getString()+"\n"+
                        (row.mixed()?"将覆盖各仓不同的规则。":"")+result), submit);
    }
    @Override public boolean keyPressed(int key,int scan,int modifiers) {
        if(key==257 && search.isFocused()){request(state==null?-1:state.warehouse(),0,search.getValue(),"",0,false,false);return true;}
        return super.keyPressed(key,scan,modifiers);
    }
    @Override public void onClose(){Minecraft.getInstance().popGuiLayer();}
    @Override public boolean isPauseScreen(){return false;}
    @Override public void renderBackground(GuiGraphics g,int mx,int my,float partial) {
        // Screen.render invokes this after our labels; blur only before drawing the panel.
    }
    @Override protected void renderPanel(GuiGraphics g,int mx,int my,float partial) {
        SettlementStyle.frame(g,left,top,panelWidth,footer+38,20);
        SettlementStyle.heading(g,font,"库存管理 · "+(state==null?"读取中":state.name()),left+panelWidth/2,top+4,panelWidth-16);
        if(state!=null) {
            String total="共 "+state.used()+" / "+state.capacity()+" 件 · "+state.warehouses()+" 处库存";
            SettlementStyle.centered(g,font,font.plainSubstrByWidth(total,panelWidth-148),left+panelWidth/2,top+26,SettlementStyle.INK);
            g.fill(left+8,top+41,left+panelWidth-8,top+43,0xFFAD9267);
            int fill=state.capacity()==0?0:(int)((panelWidth-16)*Math.min(1.0,(double)state.used()/state.capacity()));
            g.fill(left+8,top+41,left+8+fill,top+43,0xFF456747);
            int nw=state.readOnly()?panelWidth-90:panelWidth-268;
            if(!state.readOnly())SettlementStyle.centered(g,font,"保留规则",left+nw+181,top+115,SettlementStyle.SUB);
            g.drawString(font,"物品",left+8,top+115,SettlementStyle.SUB,false);g.drawString(font,"件数",left+nw+24,top+115,SettlementStyle.SUB,false);if(!state.readOnly())g.drawString(font,"保留数",left+nw+84,top+115,SettlementStyle.SUB,false);
            for(int i=rowOffset;i<Math.min(state.rows().size(),rowOffset+visibleRows);i++) {
                var row=state.rows().get(i);int y=top+129+(i-rowOffset)*22;g.fill(left+5,y-2,left+panelWidth-5,y+19,(i%2==0)?SettlementStyle.ROW:SettlementStyle.ALT);g.renderItem(row.sample(),left+8,y);
                g.drawString(font,font.plainSubstrByWidth(row.sample().getHoverName().getString(),Math.max(12,nw-14)),left+28,y+5,SettlementStyle.INK,false);
                g.drawString(font,SettlementStyle.number(font,row.count(),false,56),left+nw+24,y+5,SettlementStyle.INK,false);
            }
            if(state.rows().isEmpty())SettlementStyle.centered(g,font,"未找到符合条件的库存",left+panelWidth/2,top+140,SettlementStyle.SUB);
            g.drawString(font,"第 "+(state.page()*((10+visibleRows-1)/visibleRows)+rowOffset/visibleRows+1)+" 页",left+150,top+footer+4,SettlementStyle.SUB,false);
            g.drawString(font,font.plainSubstrByWidth(state.feedback(),panelWidth-16),left+8,top+footer+25,SettlementStyle.INK,false);
        }
        drawWidgets(g,mx,my,partial);
        if(state!=null)for(int i=rowOffset;i<Math.min(state.rows().size(),rowOffset+visibleRows);i++) {
            int y=top+129+(i-rowOffset)*22;
            if(mx>=left+8 && mx<left+panelWidth-(state.readOnly()?68:246) && my>=y && my<y+20) {
                var row=state.rows().get(i);g.renderTooltip(font,Component.literal(row.item()+" · "+row.count()+" 件"),mx,my);
            }
        }
    }
}
