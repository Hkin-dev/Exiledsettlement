package com.hkin.exiledsettlement.client;

import com.hkin.exiledsettlement.blueprint.BlueprintTemplates;
import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.citizen.CitizenProfession;
import com.hkin.exiledsettlement.menu.SettlementCoreMenu;
import com.hkin.exiledsettlement.menu.BuildingCatalogEntry;
import com.hkin.exiledsettlement.network.RenameBuildingPayload;
import com.hkin.exiledsettlement.network.RequestBuildingManagementPayload;
import com.hkin.exiledsettlement.network.RequestOverviewSnapshotPayload;
import com.hkin.exiledsettlement.network.SettlementDetailsPayload;
import com.hkin.exiledsettlement.settlement.SettlementLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.network.PacketDistributor;

import com.hkin.exiledsettlement.network.CommunityLedgerData;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.UUID;

public final class SettlementCoreScreen extends AbstractContainerScreen<SettlementCoreMenu> {
    private static final int PANEL = SettlementStyle.PAPER;
    private static final int BORDER = 0xFF4A321E;
    private static final int HEADER = SettlementStyle.HEAD;
    private static final int CARD = SettlementStyle.ROW;
    private static final int TEXT = 0xFF2C2118;
    private static final int MUTED = SettlementStyle.SUB;
    private static final int CATALOG_PAGE_SIZE = 8;
    private static final int MANAGEMENT_PAGE_SIZE = 6;

    private float panelScale = 1;
    private boolean ledgerOutflow;
    private final Map<Integer, Component> catalogDimensions = new HashMap<>();
    private Tab tab = Tab.OVERVIEW;
    private int catalogPage;
    private int planningCategory;
    private List<Integer> catalogChoices = List.of();
    private boolean warehouseList;
    private com.hkin.exiledsettlement.network.CommunityLedgerData.Page ledgerPage;
    private int professionPage;
    private int managementPage;
    private String hoveredProject;
    private boolean emptyProjectFilter;
    private int projectPage, projectFilter;
    private Button projectButton, residentLink, housingLink;
    private static final int OVERVIEW_CARD_WIDTH = 174;
    private boolean advanced;
    private List<SettlementDetailsPayload.BuildingEntry> projects = List.of();

    private List<SettlementDetailsPayload.BuildingEntry> buildingDetails = List.of();
    private boolean detailsReceived;
    private UUID selectedBuildingId;
    private EditBox nameField;
    private Button autonomyButton, supplyButton, loadingButton, recruitButton, upgradeButton;
    private int upgradeBuildings = -1, upgradeRequirement = -2, upgradeRadius = -1;

    public SettlementCoreScreen(SettlementCoreMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 420;
        imageHeight = 352;
        inventoryLabelY = 1000;
    }

    @Override
    protected void init() {
        super.init();
        ClientPlacementController.observeTerritory(menu.corePosition(), menu.boundaryRadiusChunks());
        if (tab == Tab.INVENTORY && !warehouseList) requestLedger(ledgerPage == null ? 0 : ledgerPage.index());
        rebuildWidgets();
    }

    public static void receiveDetails(SettlementDetailsPayload payload) {
        // Paged replies start with an empty header, not an empty completed inventory.
        if (!payload.buildings().isEmpty()) receiveBuildings(payload.corePosition(), payload.buildings());
    }

    public static void receiveBuildings(BlockPos core, List<SettlementDetailsPayload.BuildingEntry> buildings) {
        if (Minecraft.getInstance().screen instanceof SettlementCoreScreen screen
                && screen.menu.corePosition().equals(core)) {
            screen.buildingDetails = List.copyOf(buildings);
            screen.detailsReceived = true;
            screen.projects = buildings.stream().sorted(java.util.Comparator.comparingInt(SettlementCoreScreen::priority)).toList();
            if (screen.selectedBuildingId != null && screen.selectedEntry() == null) screen.selectedBuildingId = null;
            int warehouseCount = (int) screen.buildingDetails.stream()
                    .filter(entry -> !entry.blueprint() && (entry.type().isStorage() || entry.type()==BuildingType.MINE)).count();
            screen.managementPage = Math.min(screen.managementPage,
                    Math.max(0, (warehouseCount - 1) / MANAGEMENT_PAGE_SIZE));
            if (screen.tab == Tab.MANAGEMENT || screen.tab == Tab.OVERVIEW || screen.tab == Tab.INVENTORY && screen.warehouseList) screen.rebuildWidgets();
        }
    }

    @Override
    protected void rebuildWidgets() {
        panelScale = SettlementStyle.scale(width,height);
        leftPos = ((int) (width / panelScale) - imageWidth) / 2;
        topPos = ((int) (height / panelScale) - imageHeight) / 2;
        clearWidgets();
        pendingRoster=null;
        nameField = null;
        addTabButton(Tab.OVERVIEW, 6, "gui.exiledsettlement.core.overview");
        addTabButton(Tab.PROFESSIONS, 110, "gui.exiledsettlement.core.professions");
        addTabButton(Tab.CATALOG, 214, "gui.exiledsettlement.core.buildings");
        addTabButton(Tab.INVENTORY, 318, "gui.exiledsettlement.core.inventory");

        switch (tab) {
            case OVERVIEW -> addOverviewWidgets();
            case PROFESSIONS -> addProfessionWidgets();
            case CATALOG -> addCatalogWidgets();
            case MANAGEMENT -> addManagementWidgets();
            case INVENTORY -> addInventoryWidgets();
        }
        addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.core.close"), button -> onClose())
                .bounds(leftPos + (tab == Tab.OVERVIEW && advanced ? 218 : 180), tab == Tab.PROFESSIONS ? professionFooterY() + 24 : topPos + 328, 60, 18).build());
    }

    private static int priority(SettlementDetailsPayload.BuildingEntry e) {
        return switch(e.status()) {
            case CONSTRUCTION_BLOCKED, ENTRANCE_BLOCKED, MISSING_BED, MISSING_DOOR, MISSING_CONTAINER,
                    MISSING_WATER, CONTROLLER_MISSING -> 0;
            default -> !e.blueprint() && e.repairCount()>0 ? 0 :
                    e.blueprint() || e.demolitionQueued() ? (e.workKind().publicWorks()?2:1) : 3;
        };
    }

    private void projectRow(SettlementDetailsPayload.BuildingEntry e, int y) {
        String name=displayName(e).getString();
        String status=Component.translatable(e.status().translationKey()).getString();
        String count=e.blueprint()? "  "+e.constructionProgress()+"/"+e.constructionTotal()
                : e.repairCount()>0 ? "  待修 "+e.repairCount()+" 处":"";
        String label=(priority(e)==0?"!  ":"")+font.plainSubstrByWidth(name,130)+"   "+status+count;
        String detail=name+" · "+e.position().toShortString()+
                (e.blueprint()?"   已分配 "+e.assignedWorkers()+" 人 · 正在施工 "+e.workingWorkers()+" 人":"");
        ItemStack icon=e.workKind().publicWorks()?new ItemStack(e.workKind().icon()):buildingIcon(e.type());
        String location=font.plainSubstrByWidth(e.position().getX()+", "+e.position().getZ(),72);
        String shortName=font.plainSubstrByWidth(name,110);
        addRenderableWidget(new Button(leftPos+28,topPos+y,364,20,Component.literal(label),b->
                PacketDistributor.sendToServer(new RequestBuildingManagementPayload(menu.corePosition(),e.id())),message->message.get()){
            @Override protected void renderWidget(GuiGraphics g,int mx,int my,float tick){
                int x=getX(),y=getY();
                boolean alert=priority(e)==0;
                int ink=alert?0xFF922E18:0xFF36533E;
                bordered(g,x,y,x+364,y+20,isHoveredOrFocused()?0xFFFFF0C6:CARD,isHoveredOrFocused()?BORDER:0xFFAD9267);
                g.fill(x+1,y+1,x+4,y+19,ink);
                g.renderItem(icon,x+7,y+2);
                g.drawString(font,shortName,x+27,y+6,TEXT,false);
                g.drawString(font,location,x+142,y+6,MUTED,false);
                g.drawString(font,(alert?"! ":"")+status,x+218,y+6,ink,false);
                g.drawString(font,count,x+345-font.width(count),y+6,TEXT,false);
                g.drawString(font,">",x+351,y+6,ink,false);
                if(isHoveredOrFocused() && tab==Tab.OVERVIEW && !advanced)
                    SettlementStyle.centered(g,font,font.plainSubstrByWidth(detail,364),leftPos+210,topPos+299,MUTED);
                if(isHoveredOrFocused() && tab==Tab.MANAGEMENT){
                    hoveredProject=detail;
                }
                if(e.blueprint() && e.constructionTotal()>0){
                    g.fill(x+218,y+16,x+345,y+18,0xFFBCA77B);
                    g.fill(x+218,y+16,x+218+Math.clamp((int)(127.0*e.constructionProgress()/e.constructionTotal()),0,127),y+18,ink);
                }
            }
        });
    }

    private void showProjects(int filter) {
        projectPage=0;
        projectFilter=filter;
        tab=Tab.MANAGEMENT;
        rebuildWidgets();
    }

    private void addOverviewWidgets() {
        var important=projects.stream().filter(e->priority(e)<3).limit(2).toList();
        for(int i=0;i<important.size();i++)projectRow(important.get(i),167+i*24);
        projectButton=addRenderableWidget(SettlementStyle.link(Button.builder(Component.literal("全部建筑"),
                b->showProjects(0)).bounds(leftPos+28,topPos+217,364,20).build()));
        addRenderableWidget(Button.builder(Component.literal("聚落事务"),b->PacketDistributor.sendToServer(
                new com.hkin.exiledsettlement.network.CommunityActionPayload(menu.corePosition(),"management")))
                .bounds(leftPos+220,topPos+244,164,22).build());
        addRenderableWidget(SettlementStyle.link(Button.builder(Component.literal(advanced?"收起管理":"更多管理"),
                b->{advanced=!advanced;rebuildWidgets();}).bounds(leftPos+(advanced?286:252),topPos+328,advanced?98:132,18).build()));
        addRenderableWidget(Button.builder(Component.literal("成员名册"),
                button -> roster("members"))
                .bounds(leftPos + 36, topPos + 328, 84, 18).build()).visible=advanced;
        residentLink = addRenderableWidget(SettlementStyle.link(Button.builder(Component.translatable("gui.exiledsettlement.overview.roster"),
                button -> roster("residents")).bounds(leftPos+29,topPos+135,86,20).build()));
        housingLink = addRenderableWidget(SettlementStyle.link(Button.builder(Component.translatable("gui.exiledsettlement.overview.plan_homes"), b -> {
            planningCategory = BuildingPlanningCatalog.category(BuildingType.HOUSE);
            catalogPage = 0;
            tab = Tab.CATALOG;
            rebuildWidgets();
        }).bounds(leftPos + 115, topPos + 135, 86, 20).build()));
        addRenderableWidget(SettlementStyle.link(Button.builder(Component.translatable("gui.exiledsettlement.overview.view_stock"), b -> {
            tab = Tab.INVENTORY;
            warehouseList = false;
            requestLedger(0);
            rebuildWidgets();
        }).bounds(leftPos + 219, topPos + 135, OVERVIEW_CARD_WIDTH - 2, 20).build()));
        supplyButton = addRenderableWidget(Button.builder(Component.empty(),
                button -> request(SettlementCoreMenu.CREATIVE_CORE_BUTTON))
                .bounds(leftPos + 36, topPos + 298, 164, 20).build());
        autonomyButton = null;
        if (advanced) {
            autonomyButton = addRenderableWidget(Button.builder(Component.empty(),
                    button -> request(SettlementCoreMenu.AUTONOMY_BUTTON))
                    .bounds(leftPos + 128, topPos + 328, 82, 18).build());
            autonomyButton.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(
                    "由居民安排生产、选址建造和招募。离开后轮流运行。关闭后保留已有工程。")));
        }
        loadingButton = addRenderableWidget(Button.builder(Component.empty(),
                button -> request(SettlementCoreMenu.CHUNK_LOADING_BUTTON))
                .bounds(leftPos + 220, topPos + 298, 164, 20).build());
        upgradeButton = addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.core.upgrade"),
                button -> request(SettlementCoreMenu.UPGRADE_BUTTON))
                .bounds(leftPos + 36, topPos + 272, 164, 20).build());
        recruitButton = addRenderableWidget(Button.builder(Component.empty(),
                button -> request(SettlementCoreMenu.RECRUIT_BUTTON))
                .bounds(leftPos + 36, topPos + 244, 164, 22).build());
        upgradeButton.visible = supplyButton.visible = loadingButton.visible = advanced;
        upgradeBuildings = -1;
        updateOverviewActions();
        addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.core.optimize_housing"),
                button -> request(SettlementCoreMenu.OPTIMIZE_HOUSING_BUTTON))
                .bounds(leftPos + 220, topPos + 272, 164, 20).build()).visible=advanced;
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        if (tab == Tab.OVERVIEW) updateOverviewActions();
        if (tab == Tab.PROFESSIONS) updateReductions();
    }

    private void updateOverviewActions() {
        projectButton.setMessage(Component.literal("全部建筑 · "+menu.operationalBuildings()+" 座启用 · "+menu.pendingBlueprints()+" 项待建"));
        supplyButton.setMessage(Component.translatable(menu.creativeCoreInstalled()
                ? "gui.exiledsettlement.core.creative_remove" : "gui.exiledsettlement.core.creative_install"));
        if (autonomyButton != null) autonomyButton.setMessage(Component.literal(menu.autonomous() ? "自治：开" : "自治：关"));
        loadingButton.setMessage(Component.translatable(menu.chunkLoadingEnabled()
                        ? "gui.exiledsettlement.core.chunk_loading_disable" : "gui.exiledsettlement.core.chunk_loading_enable",
                menu.forcedChunkCount(), menu.chunkLoadingLimit()));
        boolean needsHousing = menu.aliveCitizens() >= menu.housingCapacity();
        housingLink.visible = needsHousing;
        residentLink.setWidth(needsHousing ? housingLink.getWidth() : OVERVIEW_CARD_WIDTH - 2);
        String obstacle = menu.populationCap()>0 && menu.aliveCitizens()>=menu.populationCap() ? "人口已满"
                : needsHousing ? "住房不足"
                : menu.availableFood()<menu.recruitmentCost() ? "食物不足" : null;
        recruitButton.active = obstacle == null;
        recruitButton.setMessage(obstacle == null ? Component.translatable("gui.exiledsettlement.ui.recruit_cost", menu.recruitmentCost())
                : Component.literal("招募 · "+obstacle));
        if (upgradeBuildings != menu.operationalBuildings() || upgradeRequirement != menu.nextLevelBuildingRequirement()
                || upgradeRadius != menu.nextBoundaryRadiusChunks()) {
            upgradeBuildings = menu.operationalBuildings();
            upgradeRequirement = menu.nextLevelBuildingRequirement();
            upgradeRadius = menu.nextBoundaryRadiusChunks();
            upgradeButton.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable(
                    "gui.exiledsettlement.ui.upgrade_details", upgradeBuildings,
                    upgradeRequirement < 0 ? "—" : upgradeRequirement, upgradeRadius)));
        }
    }

    private String pendingRoster;

    private void roster(String type) {
        pendingRoster=type;
        PacketDistributor.sendToServer(new com.hkin.exiledsettlement.network.CommunityActionPayload(menu.corePosition(),type+":0"));
    }

    void openRoster(com.hkin.exiledsettlement.network.CommunitySnapshotPayload snapshot) {
        if(menu.corePosition().equals(snapshot.core()) && snapshot.settings().get("roster").equals(pendingRoster)){
            pendingRoster=null;
            minecraft.pushGuiLayer(new SettlementRosterScreen(snapshot));
        }
    }

    private final java.util.Map<CitizenProfession, Button> reductions = new java.util.EnumMap<>(CitizenProfession.class);

    private void updateReductions() {
        reductions.forEach((job, button) -> button.visible = menu.professionTarget(job)>0);
    }

    private void addProfessionWidgets() {
        reductions.clear();
        addRenderableWidget(Button.builder(Component.literal("居民名册"),b->roster("residents"))
                .bounds(leftPos+24,topPos+328,136,18).build());
        addRenderableWidget(Button.builder(Component.literal("工作异常"),b->roster("blocked"))
                .bounds(leftPos+260,topPos+328,136,18).build());
        professionPage = Math.max(0, Math.min(professionPage, professionPageCount() - 1));
        int y = 79;
        for (CitizenProfession profession : visibleProfessions()) {
            if (profession.specialist()) {
                reductions.put(profession, addRenderableWidget(SettlementStyle.tab(Button.builder(Component.literal("−"),
                        button -> request(SettlementCoreMenu.professionDecreaseButton(profession)))
                        .bounds(leftPos + 349, topPos + y + 4, 24, 18).build())));
                addRenderableWidget(SettlementStyle.tab(Button.builder(Component.literal("+"),
                        button -> request(SettlementCoreMenu.professionIncreaseButton(profession)))
                        .bounds(leftPos + 380, topPos + y + 4, 24, 18).build()));
            }
            y += 30;
        }
        updateReductions();
        Button previous = addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.core.previous_page"), button -> {
            professionPage = Math.max(0, professionPage - 1);
            rebuildWidgets();
        }).bounds(leftPos + 80, professionFooterY(), 88, 18).build());
        previous.active = professionPage > 0;
        Button next = addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.core.next_page"), button -> {
            professionPage = Math.min(professionPageCount() - 1, professionPage + 1);
            rebuildWidgets();
        }).bounds(leftPos + 252, professionFooterY(), 88, 18).build());
        next.active = professionPage + 1 < professionPageCount();
    }

    private int professionFooterY() {
        return topPos + 304;
    }

    private int professionsPerPage() {
        return Math.max(1, (professionFooterY() - (topPos + 79) - 6) / 30);
    }

    private int professionPageCount() {
        return Math.max(1, (CitizenProfession.values().length + professionsPerPage() - 1) / professionsPerPage());
    }

    private List<CitizenProfession> visibleProfessions() {
        List<CitizenProfession> professions = List.of(CitizenProfession.values());
        int start = Math.min(professions.size(), professionPage * professionsPerPage());
        return professions.subList(start, Math.min(professions.size(), start + professionsPerPage()));
    }

    private void catalogCard(int id,int x,int y,Component name) {
        addRenderableWidget(new Button(leftPos+x,topPos+y,188,41,name,b->request(id),message->message.get()){
            @Override protected void renderWidget(GuiGraphics g,int mx,int my,float tick){
                int left=getX(),top=getY();
                if(isHoveredOrFocused())g.renderOutline(left,top,188,41,0xFF2E5C37);
                g.drawString(font,"›",left+176,top+16,0xFF5F4A2B,false);
            }
        });
    }

    private void addCatalogWidgets() {
        addPlanningTabs();
        for (int category = 0; category < BuildingPlanningCatalog.CATEGORY_COUNT; category++) {
            final int selected = category;
            var button = addRenderableWidget(SettlementStyle.tab(Button.builder(Component.translatable("gui.exiledsettlement.planning.category." + category), b -> {
                planningCategory = selected; catalogPage = 0; rebuildWidgets();
            }).bounds(leftPos + 14 + category * 56, topPos + 99, 55, 18).build()));
            button.active = planningCategory != category;
        }
        if (planningCategory == 5) {
            String[] modes={"wall_wood","wall_stone","gate_wood","gate_stone"};
            for(int i=0;i<modes.length;i++){
                final String mode=modes[i];
                addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.fortification." + mode), b ->
                    PacketDistributor.sendToServer(new com.hkin.exiledsettlement.network.CommunityActionPayload(menu.corePosition(),"works_"+mode)))
                    .bounds(leftPos + 24 + (i % 2) * 196, topPos + 133 + (i / 2) * 42, 176, 32)
                    .tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable(mode.startsWith("gate_")
                            ? "gui.exiledsettlement.overview.gate_hint" : "gui.exiledsettlement.overview.wall_hint"))).build());
            }
            return;
        }
        if (planningCategory == 3) {
            for (int index = 0; index < 4; index++) {
                final int id = index < 3 ? SettlementCoreMenu.ROAD_LEVEL_1_BUTTON + index : SettlementCoreMenu.BRIDGE_BUTTON;
                catalogCard(id,18+index%2*200,123+index/2*60,index<3?
                        Component.translatable("gui.exiledsettlement.core.plan_road_level",index+1):
                        Component.translatable("gui.exiledsettlement.planning.bridge"));
            }
            return;
        }
        catalogChoices = BuildingPlanningCatalog.indices(SettlementCoreMenu.BUILDING_CHOICES, planningCategory);
        var choices = catalogChoices;
        catalogPage = Math.clamp(catalogPage, 0, BuildingPlanningCatalog.pages(choices.size()) - 1);
        int start = catalogPage * BuildingPlanningCatalog.PAGE_SIZE;
        for (int index = start; index < Math.min(choices.size(), start + BuildingPlanningCatalog.PAGE_SIZE); index++) {
            int local = index - start, x = 18 + (local % 2) * 200, y = 123 + (local / 2) * 47;
            final int id = choices.get(index);
            catalogCard(id,x,y,Component.translatable(SettlementCoreMenu.BUILDING_CATALOG[id].translationKey()));
        }
        int pages = BuildingPlanningCatalog.pages(choices.size());
        var previous = addRenderableWidget(Button.builder(Component.literal("<"), b -> {catalogPage--;rebuildWidgets();})
                .bounds(leftPos + 116, topPos + 269, 34, 18).build());
        previous.active = catalogPage > 0;
        var next = addRenderableWidget(Button.builder(Component.literal(">"), b -> {catalogPage++;rebuildWidgets();})
                .bounds(leftPos + 270, topPos + 269, 34, 18).build());
        next.active = catalogPage + 1 < pages;
        if (planningCategory == 4) {
            addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.planning.fill_pits"),
                    b -> PacketDistributor.sendToServer(new com.hkin.exiledsettlement.network.CommunityActionPayload(menu.corePosition(), "works_fill_pits")))
                    .bounds(leftPos + 18, topPos + 294, 188, 22)
                    .tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable("gui.exiledsettlement.planning.fill_pits_hint"))).build());
            addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.planning.projection"),
                    b -> minecraft.pushGuiLayer(new SchematicImportScreen(this, menu.corePosition(), menu.boundaryRadiusChunks())))
                    .bounds(leftPos + 218, topPos + 294, 188, 22).build());
        }
    }

    private void addPlanningTabs() {
        var plan = addRenderableWidget(SettlementStyle.tab(Button.builder(Component.translatable("gui.exiledsettlement.planning.new"), b -> {
            tab = Tab.CATALOG; rebuildWidgets();
        }).bounds(leftPos + 105, topPos + 75, 100, 18).build()));
        plan.active = tab != Tab.CATALOG;
        var manage = addRenderableWidget(SettlementStyle.tab(Button.builder(Component.translatable("gui.exiledsettlement.core.manage_buildings"), b -> {
            tab = Tab.MANAGEMENT; rebuildWidgets();
        }).bounds(leftPos + 215, topPos + 75, 100, 18).build()));
        manage.active = tab != Tab.MANAGEMENT;
    }

    private void addRoadButton(int level, int x) {
        addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.core.plan_road_level", level),
                button -> request(SettlementCoreMenu.ROAD_LEVEL_1_BUTTON + level - 1))
                .bounds(leftPos + x, topPos + 296, 90, 22).build());
    }

    private List<SettlementDetailsPayload.BuildingEntry> filteredProjects() {
        return projects.stream().filter(e->switch(projectFilter){
            case 1 -> priority(e)==0;
            case 2 -> e.blueprint() && !e.workKind().publicWorks();
            case 4 -> e.workKind().publicWorks();
            case 3 -> !e.blueprint();
            default -> true;
        }).toList();
    }

    private void addManagementWidgets() {
        addPlanningTabs();
        String[] filters={"全部","异常与维修","在建","已建","公共工程"};
        for(int i=0;i<filters.length;i++){
            int index=i;
            addRenderableWidget(SettlementStyle.tab(Button.builder(Component.literal(filters[i]),b->showProjects(index))
                    .bounds(leftPos+28+i*73,topPos+99,71,18).build())).active=i!=projectFilter;
        }
        var rows=filteredProjects();
        emptyProjectFilter=rows.isEmpty();
        int last=Math.max(0,(rows.size()-1)/7);
        projectPage=Math.clamp(projectPage,0,last);
        for(int i=0;i<7 && projectPage*7+i<rows.size();i++)projectRow(rows.get(projectPage*7+i),121+22*i);
        addRenderableWidget(Button.builder(Component.literal("上一页"),b->{projectPage--;rebuildWidgets();})
                .bounds(leftPos+28,topPos+277,76,18).build()).active=projectPage>0;
        addRenderableWidget(Button.builder(Component.literal("下一页"),b->{projectPage++;rebuildWidgets();})
                .bounds(leftPos+316,topPos+277,76,18).build()).active=projectPage<last;
        addRenderableWidget(Button.builder(Component.literal("刷新 "+(projectPage+1)+"/"+(last+1)),b->requestDetails())
                .bounds(leftPos+155,topPos+277,110,18).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.management.enter"),
                b->request(SettlementCoreMenu.MANAGEMENT_VIEW_BUTTON)).bounds(leftPos+28,topPos+301,180,20).build());
        addRenderableWidget(Button.builder(Component.translatable(SeasonClientConfig.BOUNDARY.get()
                        ? "gui.exiledsettlement.boundary.hide" : "gui.exiledsettlement.boundary.show"),
                b->{ClientPlacementController.toggleBoundary(); rebuildWidgets();})
                .bounds(leftPos+212,topPos+301,180,20).build());
    }

    public static boolean receiveLedger(com.hkin.exiledsettlement.network.CommunitySnapshotPayload payload) {
        if (!(Minecraft.getInstance().screen instanceof SettlementCoreScreen screen)
                || !screen.menu.corePosition().equals(payload.core())) return false;
        screen.ledgerOutflow = payload.settings().containsKey(CommunityLedgerData.OUTFLOW_SETTING);
        screen.ledgerPage = com.hkin.exiledsettlement.network.CommunityLedgerData.decode(payload.lines());
        // Late replies update the cache without changing the user's current tab or subpage.
        if (screen.tab == Tab.INVENTORY && !screen.warehouseList) screen.rebuildWidgets();
        return true;
    }

    private void requestLedger(int page) {
        PacketDistributor.sendToServer(new com.hkin.exiledsettlement.network.CommunityActionPayload(menu.corePosition(), CommunityLedgerData.request(page, ledgerOutflow)));
    }

    private void addInventoryWidgets() {
        var stock = addRenderableWidget(SettlementStyle.tab(Button.builder(Component.translatable("gui.exiledsettlement.inventory.flows"), b -> {
            warehouseList = false; requestLedger(ledgerPage == null ? 0 : ledgerPage.index()); rebuildWidgets();
        }).bounds(leftPos + 18, topPos + 76, 92, 18).build())); stock.active = warehouseList;
        var list = addRenderableWidget(SettlementStyle.tab(Button.builder(Component.translatable("gui.exiledsettlement.inventory.warehouses"), b -> {
            warehouseList = true; requestDetails(); rebuildWidgets();
        }).bounds(leftPos + 116, topPos + 76, 92, 18).build())); list.active = !warehouseList;
        addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.inventory.rules"),
                b -> minecraft.pushGuiLayer(new WarehouseManagementScreen(this, menu.corePosition())))
                .bounds(leftPos + 214, topPos + 76, 92, 18).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.ledger.management"),
                b -> PacketDistributor.sendToServer(new com.hkin.exiledsettlement.network.CommunityActionPayload(menu.corePosition(), "management")))
                .bounds(leftPos + 312, topPos + 76, 92, 18).build());
        if (warehouseList) { addWarehouseListWidgets(); return; }
        int page = ledgerPage == null ? 0 : ledgerPage.index();
        addRenderableWidget(Button.builder(Component.translatable(ledgerOutflow
                        ? "gui.exiledsettlement.ledger.filter_out" : "gui.exiledsettlement.ledger.filter_all"),
                b -> PacketDistributor.sendToServer(new com.hkin.exiledsettlement.network.CommunityActionPayload(
                        menu.corePosition(), CommunityLedgerData.request(0, !ledgerOutflow))))
                .bounds(leftPos + 92, topPos + 291, 108, 18)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable("gui.exiledsettlement.ledger.filter_hint"))).build());
        var previous = addRenderableWidget(Button.builder(Component.literal("<"), b -> requestLedger(page - 1))
                .bounds(leftPos + 18, topPos + 291, 30, 18).build()); previous.active = page > 0;
        var next = addRenderableWidget(Button.builder(Component.literal(">"), b -> requestLedger(page + 1))
                .bounds(leftPos + 54, topPos + 291, 30, 18).build());
        next.active = ledgerPage != null && page + 1 < ledgerPage.pages();
        addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.ledger.refresh"), b -> requestLedger(page))
                .bounds(leftPos + 330, topPos + 291, 74, 18).build());
    }

    private void renderInventory(GuiGraphics graphics) {
        if (warehouseList) { renderWarehouseList(graphics); return; }
        String[] headers = {"item", "stock", "outgoing", "incoming", "change"};
        int[] xs = {18, 142, 211, 280, 349};
        for (int i = 0; i < headers.length; i++) graphics.drawString(font,
                Component.translatable("gui.exiledsettlement.ledger." + headers[i]), leftPos + xs[i], topPos + 101, MUTED, false);
        if (ledgerPage == null) {
            SettlementStyle.centered(graphics,font, Component.translatable("gui.exiledsettlement.inventory.loading"), leftPos + 210, topPos + 174, MUTED); return;
        }
        for (int i = 0; i < ledgerPage.rows().size(); i++) {
            var row = ledgerPage.rows().get(i); int y = topPos + 116 + i * 14;
            graphics.fill(leftPos + 16, y - 2, leftPos + 405, y + 11, i % 2 == 0 ? 0x448B6B42 : 0x228B6B42);
            var item = new ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse(row.item())));
            String name = item.isEmpty() ? row.item() : item.getHoverName().getString();
            graphics.drawString(font, font.plainSubstrByWidth(name, 116), leftPos + 18, y, TEXT, false);
            ledgerNumber(graphics, row.stock(), 142, y, false, TEXT);
            ledgerNumber(graphics, row.outgoing(), 211, y, false, 0xFF9A3C25);
            ledgerNumber(graphics, row.incoming(), 280, y, false, 0xFF287A31);
            ledgerNumber(graphics, row.change(), 349, y, true, row.change() < 0 ? 0xFF9A3C25 : row.change() == 0 ? MUTED : 0xFF287A31);
        }
        if (ledgerPage.rows().isEmpty()) SettlementStyle.centered(graphics,font, Component.translatable(ledgerOutflow ? "gui.exiledsettlement.ledger.empty_out" : "gui.exiledsettlement.ledger.empty"), leftPos + 210, topPos + 174, MUTED);
        SettlementStyle.centered(graphics,font, Component.translatable("gui.exiledsettlement.core.page_number", ledgerPage.index() + 1, ledgerPage.pages()), leftPos + 264, topPos + 296, TEXT);
        graphics.drawString(font, Component.translatable(ledgerPage.partial() ? "gui.exiledsettlement.ledger.day_partial" : "gui.exiledsettlement.ledger.day", ledgerPage.day() + 1), leftPos + 18, topPos + 314, MUTED, false);
        graphics.drawString(font, Component.translatable("gui.exiledsettlement.inventory.scope"), leftPos + 340, topPos + 314, MUTED, false);
    }

    private void ledgerNumber(GuiGraphics graphics, long value, int x, int y, boolean signed, int color) {
        graphics.drawString(font,SettlementStyle.number(font,value,signed,54),leftPos+x,y,color,false);
    }

    private void renderLedgerTooltip(GuiGraphics graphics, int pointerX, int pointerY) {
        int mouseX = (int) (pointerX / panelScale);
        int mouseY = (int) (pointerY / panelScale);
        if (tab != Tab.INVENTORY || warehouseList || ledgerPage == null) return;
        if (mouseX >= leftPos + 330 && mouseX <= leftPos + 405 && mouseY >= topPos + 312 && mouseY < topPos + 326) {
            graphics.renderComponentTooltip(font, List.of(Component.translatable(ledgerPage.legacyStores() > 0
                    ? "gui.exiledsettlement.ledger.scope_legacy" : "gui.exiledsettlement.ledger.scope_daily", ledgerPage.legacyStores())), pointerX, pointerY); return;
        }
        int index = (mouseY - topPos - 114) / 14;
        if (mouseY < topPos + 114 || mouseX < leftPos + 16 || mouseX > leftPos + 405 || index >= ledgerPage.rows().size()) return;
        var row = ledgerPage.rows().get(index);
        var item = new ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse(row.item())));
        graphics.renderComponentTooltip(font, List.of(item.isEmpty() ? Component.literal(row.item()) : item.getHoverName(),
                Component.translatable("gui.exiledsettlement.ledger.stock").append(": " + row.stock()),
                Component.translatable("gui.exiledsettlement.ledger.outgoing").append(": " + row.outgoing()),
                Component.translatable("gui.exiledsettlement.ledger.incoming").append(": " + row.incoming()),
                Component.translatable("gui.exiledsettlement.ledger.change").append(": " + row.change())), pointerX, pointerY);
    }

    private void addWarehouseListWidgets() {
        addRenderableWidget(Button.builder(Component.literal("刷新仓库"),button -> requestDetails())
                .bounds(leftPos+145,topPos+291,80,18).build());
        List<SettlementDetailsPayload.BuildingEntry> warehouses = warehouseEntries();
        int start = managementPage * MANAGEMENT_PAGE_SIZE;
        int end = Math.min(warehouses.size(), start + MANAGEMENT_PAGE_SIZE);
        for (int index = start; index < end; index++) {
            SettlementDetailsPayload.BuildingEntry entry = warehouses.get(index);
            int y = 103 + (index - start) * 27;
            addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.warehouse.manage"),
                    button -> PacketDistributor.sendToServer(new RequestBuildingManagementPayload(
                            menu.corePosition(), entry.id())))
                    .bounds(leftPos + 338, topPos + y + 4, 62, 18).build());
        }
        int pages = Math.max(1, (warehouses.size() + MANAGEMENT_PAGE_SIZE - 1) / MANAGEMENT_PAGE_SIZE);
        if (pages > 1) {
            addRenderableWidget(Button.builder(Component.literal("<"), button -> {
                managementPage = Math.max(0, managementPage - 1); rebuildWidgets();
            }).bounds(leftPos + 18, topPos + 291, 24, 18).build());
            addRenderableWidget(Button.builder(Component.literal(">"), button -> {
                managementPage = Math.min(pages - 1, managementPage + 1); rebuildWidgets();
            }).bounds(leftPos + 48, topPos + 291, 24, 18).build());
        }
    }

    private void addTabButton(Tab target, int x, String key) {
        var button = addRenderableWidget(SettlementStyle.tab(Button.builder(Component.translatable(key), b -> {
            advanced = false;
            tab = target;
            if (target == Tab.INVENTORY) {
                warehouseList = false; requestLedger(ledgerPage == null ? 0 : ledgerPage.index());
            }
            rebuildWidgets();
        }).bounds(leftPos + x, topPos + 50, 96, 20).build()));
        button.active = tab != target && !(target == Tab.CATALOG && tab == Tab.MANAGEMENT);
    }

    private void request(int id) {
        if (minecraft != null && minecraft.gameMode != null) minecraft.gameMode.handleInventoryButtonClick(menu.containerId, id);
    }

    void refreshProjects() { requestDetails(); }

    private void requestDetails() {
        detailsReceived = false;
        PacketDistributor.sendToServer(new RequestOverviewSnapshotPayload(menu.corePosition()));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.pose().pushPose();
        graphics.pose().scale(panelScale, panelScale, 1);
        hoveredProject=null;
        super.render(graphics, (int) (mouseX / panelScale), (int) (mouseY / panelScale), partialTick);
        graphics.pose().popPose();
        renderLedgerTooltip(graphics, mouseX, mouseY);
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.pose().pushPose();
        graphics.pose().scale(1f / panelScale, 1f / panelScale, 1);
        renderTransparentBackground(graphics);
        graphics.pose().popPose();
        renderBg(graphics, partialTick, mouseX, mouseY);
    }

    @Override public boolean mouseScrolled(double x,double y,double dx,double dy){
        int delta=-(int)Math.signum(dy);
        if(tab==Tab.MANAGEMENT){
            projectPage+=delta;
        }else if(tab==Tab.PROFESSIONS){
            professionPage+=delta;
        }else if(tab==Tab.CATALOG && planningCategory!=3 && planningCategory!=5){
            catalogPage+=delta;
        }else return super.mouseScrolled(x/panelScale,y/panelScale,dx,dy);
        rebuildWidgets();
        return true;
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        return super.mouseClicked(x / panelScale, y / panelScale, button);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        return super.mouseReleased(x / panelScale, y / panelScale, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return super.mouseDragged(x / panelScale, y / panelScale, button, dx / panelScale, dy / panelScale);
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        bordered(graphics, leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, PANEL, BORDER);
        graphics.fill(leftPos + 1, topPos + 1, leftPos + imageWidth - 1, topPos + 44, HEADER);
        switch (tab) {
            case OVERVIEW -> renderOverview(graphics);
            case PROFESSIONS -> renderProfessions(graphics);
            case CATALOG -> renderCatalog(graphics);
            case MANAGEMENT -> renderManagement(graphics);
            case INVENTORY -> renderInventory(graphics);
        }
    }

    private void renderOverview(GuiGraphics graphics) {
        int people = menu.aliveCitizens();
        int food = menu.availableFood();
        int cap = menu.populationCap();
        String key = "gui.exiledsettlement.overview.";
        overviewCard(graphics, 28, key+"population", people+" / "+cap,
                people>=cap ? Component.translatable(key+"full") : Component.empty(), people>=cap);
        int cost = menu.recruitmentCost();
        overviewCard(graphics, 218, "gui.exiledsettlement.ui.food",
                food==Short.MAX_VALUE ? "32,767+" : Integer.toString(food),
                food<cost ? Component.translatable(key+"food_short") : Component.translatable(key+"cost",cost),food<cost);
        if (projects.isEmpty() || priority(projects.getFirst())==3)
            SettlementStyle.centered(graphics,font,detailsReceived?"暂无待建或报修项目":"正在读取工程…",leftPos+210,topPos+178,MUTED);
    }

    private void overviewCard(GuiGraphics graphics,int x,String label,String value,Component note,boolean warning) {
        int center=leftPos+x+OVERVIEW_CARD_WIDTH/2;
        bordered(graphics,leftPos+x,topPos+84,leftPos+x+OVERVIEW_CARD_WIDTH,topPos+156,CARD,0xFF8B6B42);
        SettlementStyle.centered(graphics,font,Component.translatable(label),center,topPos+90,MUTED);
        SettlementStyle.emphasis(graphics,font,value,center,topPos+103,OVERVIEW_CARD_WIDTH-12,TEXT,1.5f);
        SettlementStyle.centered(graphics,font,note,center,topPos+122,warning?0xFF893E24:MUTED);
    }

    private void renderProfessions(GuiGraphics graphics) {
        SettlementStyle.centered(graphics,font,"普通工人 "+menu.professionActual(CitizenProfession.WORKER)+" 人",leftPos+210,topPos+291,TEXT);
        int y = topPos + 79;
        for (CitizenProfession profession : visibleProfessions()) {
            bordered(graphics, leftPos + 18, y, leftPos + 404, y + 26, CARD, 0xFF8B6B42);
            graphics.drawString(font, Component.translatable(profession.translationKey()), leftPos + 29, y + 9, TEXT, false);
            graphics.drawString(font, Component.literal("在岗 "+menu.professionActual(profession)+
                    (profession.specialist()?"   目标 "+menu.professionTarget(profession)+"   容量 "+menu.professionCapacity(profession):"")),
                    leftPos + 125, y + 9, MUTED, false);
            y += 30;
        }
        SettlementStyle.centered(graphics,font, Component.translatable("gui.exiledsettlement.core.page_number",
                professionPage + 1, professionPageCount()), leftPos + imageWidth / 2, professionFooterY() + 5, TEXT);
    }

    private void renderCatalog(GuiGraphics graphics) {
        if(planningCategory==5){
            graphics.drawWordWrap(font, Component.translatable("gui.exiledsettlement.overview.wall_hint"),
                    leftPos + 26, topPos + 221, 368, TEXT);
            graphics.drawWordWrap(font, Component.translatable("gui.exiledsettlement.overview.gate_hint"),
                    leftPos + 26, topPos + 259, 368, MUTED);
            return;
        }
        if (planningCategory == 3) {
            for (int index = 0; index < 4; index++) {
                int x = leftPos + 18 + (index % 2) * 200, y = topPos + 123 + (index / 2) * 60;
                bordered(graphics, x, y, x + 188, y + 41, CARD, 0xFF8B6B42);
                graphics.renderItem(index < 3 ? roadIcon(index + 1) : new ItemStack(Items.STONE_BRICKS), x + 8, y + 12);
                graphics.drawString(font, index < 3 ? Component.translatable("gui.exiledsettlement.core.plan_road_level", index + 1)
                        : Component.translatable("gui.exiledsettlement.planning.bridge"), x + 31, y + 6, TEXT, false);
            }
            return;
        }
        var choices = catalogChoices;
        int start = catalogPage * BuildingPlanningCatalog.PAGE_SIZE;
        int end = Math.min(choices.size(), start + BuildingPlanningCatalog.PAGE_SIZE);
        for (int index = start; index < end; index++) {
            int local = index - start;
            int x = leftPos + 18 + (local % 2) * 200;
            int y = topPos + 123 + (local / 2) * 47;
            BuildingCatalogEntry entry = SettlementCoreMenu.BUILDING_CATALOG[choices.get(index)];
            BuildingType type = entry.type();
            bordered(graphics, x, y, x + 188, y + 41, CARD, 0xFF8B6B42);
            graphics.renderItem(buildingIcon(type), x + 8, y + 12);
            graphics.drawString(font, Component.translatable(entry.translationKey()), x + 31, y + 6, TEXT, false);
            Component dimensions = catalogDimensions.computeIfAbsent(choices.get(index), this::catalogSize);
            graphics.drawString(font, dimensions, x + 31, y + 23, MUTED, false);
        }
        SettlementStyle.centered(graphics,font, Component.translatable("gui.exiledsettlement.core.page_number",
                catalogPage + 1, BuildingPlanningCatalog.pages(choices.size())), leftPos + 210, topPos + 274, TEXT);
    }

    private Component catalogSize(int index) {
        var entry = SettlementCoreMenu.BUILDING_CATALOG[index];
        var type = entry.type();
        if (BlueprintTemplates.flexibleProduction(type, entry.templateVersion())
                || type.isDynamicArea() && !BlueprintTemplates.fixedProduction(type, entry.templateVersion())) {
            return Component.translatable("gui.exiledsettlement.area.catalog_size", type.minimumAreaSize(), com.hkin.exiledsettlement.blueprint.BlueprintService.MAX_DYNAMIC_AREA_BLOCKS);
        }
        var template = BlueprintTemplates.create(type, BlockPos.ZERO, Direction.NORTH, entry.templateVersion());
        return Component.literal(template.width() + "×" + template.depth() + "×" + template.height());
    }

    private void renderManagement(GuiGraphics graphics) {
        if(!detailsReceived || emptyProjectFilter)
            SettlementStyle.centered(graphics,font,detailsReceived?"此分类暂无建筑":"正在读取工程…",leftPos+210,topPos+185,MUTED);
    }

    private void renderWarehouseList(GuiGraphics graphics) {
        List<SettlementDetailsPayload.BuildingEntry> warehouses = warehouseEntries();
        int start = managementPage * MANAGEMENT_PAGE_SIZE;
        int end = Math.min(warehouses.size(), start + MANAGEMENT_PAGE_SIZE);
        if (warehouses.isEmpty()) {
            SettlementStyle.centered(graphics,font, detailsReceived
                            ? Component.translatable("gui.exiledsettlement.warehouse.none")
                            : Component.literal("正在读取已登记仓库…"),
                    leftPos + imageWidth / 2, topPos + 120, MUTED);
            return;
        }
        for (int index = start; index < end; index++) {
            int y = topPos + 103 + (index - start) * 27;
            SettlementDetailsPayload.BuildingEntry entry = warehouses.get(index);
            bordered(graphics, leftPos + 18, y, leftPos + 404, y + 26, CARD, 0xFF8B6B42);
            graphics.drawString(font, displayName(entry), leftPos + 27, y + 5, TEXT, false);
            graphics.drawString(font, Component.translatable("gui.exiledsettlement.warehouse.capacity",
                            entry.usedSlots(), entry.type()==com.hkin.exiledsettlement.building.BuildingType.WAREHOUSE
                            || entry.type()==com.hkin.exiledsettlement.building.BuildingType.MARKET
                            ? com.hkin.exiledsettlement.building.WarehouseStock.CAPACITY : entry.capacity()), leftPos + 174, y + 5,
                    entry.operational() ? 0xFF287A31 : 0xFFA13A2A, false);
            if (entry.creativeSupply()) {
                graphics.drawString(font, Component.translatable("gui.exiledsettlement.warehouse.creative_supply_short"),
                        leftPos + 174, y + 14, 0xFF8A35C1, false);
            }
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        SettlementStyle.heading(graphics,font,title.getString(),imageWidth / 2,6,imageWidth-24);
        if (tab == Tab.OVERVIEW) {
            var levels = SettlementLevel.values();
            var level = levels[Math.clamp(menu.levelOrdinal(), 0, levels.length - 1)];
            SettlementStyle.centered(graphics,font, Component.translatable("gui.exiledsettlement.overview.region",
                    Component.translatable(level.translationKey()), menu.boundaryRadiusChunks()),
                    imageWidth / 2, 27, 0xFFFFF4DA);
        } else if(hoveredProject!=null)SettlementStyle.centered(graphics,font,font.plainSubstrByWidth(hoveredProject,400),imageWidth/2,27,SettlementStyle.LIGHT);
        else SettlementStyle.centered(graphics,font, Component.translatable("gui.exiledsettlement.core.summary",
                menu.aliveCitizens(), menu.populationCap(), menu.operationalBuildings(), menu.activeBuildings(), menu.pendingBlueprints()),
                imageWidth / 2, 27, 0xFFFFF4DA);
    }

    private SettlementDetailsPayload.BuildingEntry selectedEntry() {
        if (selectedBuildingId == null) return null;
        return buildingDetails.stream().filter(entry -> entry.id().equals(selectedBuildingId)).findFirst().orElse(null);
    }

    private List<SettlementDetailsPayload.BuildingEntry> warehouseEntries() {
        return buildingDetails.stream().filter(entry -> !entry.blueprint() && (entry.type().isStorage() || entry.type()==BuildingType.MINE)).toList();
    }

    private static Component displayName(SettlementDetailsPayload.BuildingEntry entry) {
        return entry.name().isBlank() ? Component.translatable(entry.displayTypeKey()) : Component.literal(entry.name());
    }

    private static ItemStack buildingIcon(BuildingType type) {
        return switch (type) {
            case CITY_WALL -> new ItemStack(Blocks.STONE_BRICKS);
            case CITY_GATE -> new ItemStack(com.hkin.exiledsettlement.registry.ModItems.CITY_GATE_PANEL.get());
            case HOUSE, HOUSE_2, HOUSE_3, SPRUCE_HOME, GALLERY_HOME, COURTYARD_HOME, STARTER_CAMP -> new ItemStack(Blocks.RED_BED);
            case ADVANCED_HOUSE_1, ADVANCED_HOUSE_2, ADVANCED_HOUSE_3 -> new ItemStack(Blocks.BRICKS);
            case WAREHOUSE, MARKET -> new ItemStack(Blocks.BARREL);
            case FARM_FIELD -> new ItemStack(Items.WHEAT_SEEDS);
            case PASTURE_AREA -> new ItemStack(Blocks.OAK_FENCE);
            case HUNTING_LODGE -> new ItemStack(Blocks.SMOKER);
            case TOOL_WORKSHOP -> new ItemStack(Blocks.ANVIL);
            case FORESTER_LODGE -> new ItemStack(Blocks.OAK_SAPLING);
            case TREE_FARM -> new ItemStack(Blocks.OAK_LEAVES);
            case TOWN_HALL -> new ItemStack(Blocks.LECTERN);
            case FISHING_HUT -> new ItemStack(Items.COD);
            case MINE -> new ItemStack(Items.IRON_PICKAXE);
            case SAWMILL -> new ItemStack(Blocks.STONECUTTER);
            case SCHOOL -> new ItemStack(Blocks.BOOKSHELF);
            case APARTMENT -> new ItemStack(Blocks.WHITE_BED);
            case BRICK_KILN -> new ItemStack(Blocks.FURNACE);
            case CHURCH -> new ItemStack(Blocks.BREWING_STAND);
            case MELON_FIELD -> new ItemStack(Items.MELON_SEEDS);
            case TAVERN -> new ItemStack(Items.HONEY_BOTTLE);
            case RESTAURANT -> new ItemStack(Items.COOKED_BEEF);
            case LEISURE_GARDEN -> new ItemStack(Blocks.POPPY);
            case LAMP_SMALL, LAMP_ARM, LAMP_DOUBLE -> new ItemStack(Blocks.LANTERN);
            case BENCH -> new ItemStack(Blocks.SPRUCE_STAIRS);
            case FLOWERBED -> new ItemStack(Blocks.FLOWER_POT);
            case SIGNPOST -> new ItemStack(Items.SPRUCE_SIGN);
            case WELL -> new ItemStack(Items.WATER_BUCKET);
            case WOODSHED -> new ItemStack(Blocks.SPRUCE_LOG);
            case WAGON -> new ItemStack(Blocks.CHEST);
        };
    }

    private static ItemStack roadIcon(int level) {
        return level == 1 ? new ItemStack(Items.DIRT)
                : new ItemStack(level == 2 ? Blocks.GRAVEL : Blocks.STONE_BRICKS);
    }

    private static void bordered(GuiGraphics graphics, int left, int top, int right, int bottom, int fill, int border) {
        graphics.fill(left, top, right, bottom, border);
        graphics.fill(left + 1, top + 1, right - 1, bottom - 1, fill);
    }

    private enum Tab { OVERVIEW, PROFESSIONS, CATALOG, MANAGEMENT, INVENTORY }
}
