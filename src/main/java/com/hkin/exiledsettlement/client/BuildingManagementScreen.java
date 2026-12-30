package com.hkin.exiledsettlement.client;

import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.settlement.SettlementInventoryLedgerService.Place;
import com.hkin.exiledsettlement.building.WorksiteAssignmentMode;
import com.hkin.exiledsettlement.building.WarehouseCategory;
import com.hkin.exiledsettlement.building.BuildingProductionService;
import com.hkin.exiledsettlement.building.BrewingRecipes;
import com.hkin.exiledsettlement.building.BuildingRecord;
import com.hkin.exiledsettlement.network.BuildingActionPayload;
import com.hkin.exiledsettlement.network.BuildingStaffPayload;
import com.hkin.exiledsettlement.network.OpenBuildingManagementPayload;
import com.hkin.exiledsettlement.network.RenameBuildingPayload;
import com.hkin.exiledsettlement.network.RequestBuildingManagementPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

public final class BuildingManagementScreen extends SettlementPanel {
    private static final int WIDTH = 380;
    private static final int HEIGHT = 322;
    private static final int PAGE_SIZE = 5;
    private static final int WAREHOUSE_PAGE_SIZE = 4;

    private OpenBuildingManagementPayload payload;
    @Nullable
    private final Screen parent;
    private int inventoryPage;
    private int shortageIndex;
    private int personnelPage;
    private int snapshotTicks;
    private boolean warehousePersonnelView;
    private boolean editingName;
    @Nullable
    private EditBox nameField;
    @Nullable
    private EditBox brewTargetField;

    private BuildingManagementScreen(OpenBuildingManagementPayload payload, @Nullable Screen parent) {
        super(Component.translatable("gui.exiledsettlement.building_management.title"));
        this.payload = payload;
        this.parent = parent;
    }

    public static void open(OpenBuildingManagementPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        if (payload.refreshOnly() && (!(minecraft.screen instanceof BuildingManagementScreen current)
                || !current.payload.settlementId().equals(payload.settlementId())
                || !current.payload.building().id().equals(payload.building().id()))) return;
        if (minecraft.screen instanceof BuildingManagementScreen screen
                && screen.payload.building().id().equals(payload.building().id())) {
            String editingName = screen.nameField != null && screen.nameField.isFocused()
                    ? screen.nameField.getValue() : null;
            String editingBrewTarget = screen.brewTargetField != null && screen.brewTargetField.isFocused()
                    ? screen.brewTargetField.getValue() : null;
            screen.payload = payload;
            ClientPlacementController.updateManagedBuilding(payload.building());
            int inventoryPageSize = (payload.building().type().isStorage() || payload.building().type()==BuildingType.MINE)
                    ? WAREHOUSE_PAGE_SIZE : PAGE_SIZE;
            screen.inventoryPage = Math.min(screen.inventoryPage,
                    Math.max(0, (payload.inventory().size() - 1) / inventoryPageSize));
            screen.personnelPage = Math.min(screen.personnelPage,
                    Math.max(0, (payload.personnel().size() - 1) / screen.personnelPageSize()));
            screen.rebuildWidgets();
            if (editingName != null && screen.nameField != null) {
                screen.nameField.setValue(editingName);
                screen.setFocused(screen.nameField);
            }
            if (editingBrewTarget != null && screen.brewTargetField != null) {
                screen.brewTargetField.setValue(editingBrewTarget);
                screen.setFocused(screen.brewTargetField);
            }
            return;
        }
        ClientPlacementController.updateManagedBuilding(payload.building());
        Screen parent = minecraft.screen;
        var next = new BuildingManagementScreen(payload, parent);
        if(parent instanceof SettlementCoreScreen) minecraft.pushGuiLayer(next);
        else minecraft.setScreen(next);
    }

    @Override
    protected void init() {
        rebuildWidgets();
    }

    @Override
    public void tick() {
        super.tick();
        // Workforce counts are live snapshots, not frozen at the moment the GUI opened.
        if (++snapshotTicks % 20 == 0 && (nameField == null || !nameField.isFocused())
                && (brewTargetField == null || !brewTargetField.isFocused())) {
            PacketDistributor.sendToServer(new RequestBuildingManagementPayload(
                    payload.corePosition(), payload.building().id(), true));
        }
    }

    @Override
    protected void rebuildWidgets() {
        clearWidgets();
        int left = viewWidth() / 2 - WIDTH / 2;
        int top = viewHeight() / 2 - HEIGHT / 2;
        nameField = null;
        brewTargetField = null;
        if (!payload.building().blueprint() && editingName) {
            nameField = new EditBox(font, left + 78, top + 45, 190, 20,
                    Component.translatable("gui.exiledsettlement.core.building_name"));
            nameField.setMaxLength(32);
            nameField.setValue(displayName());
            addRenderableWidget(nameField);
            addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.core.rename_building"), button -> {
                if (nameField != null && !nameField.getValue().isBlank()) {
                    PacketDistributor.sendToServer(new RenameBuildingPayload(
                            payload.corePosition(), payload.building().id(), nameField.getValue()));
                    editingName = false; rebuildWidgets();
                }
            }).bounds(left + 276, top + 45, 84, 20).build());
        }

        if (!payload.building().blueprint() && !editingName) {
            addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.core.rename_building"),
                    button -> { editingName = true; rebuildWidgets(); if (nameField != null) setFocused(nameField); })
                    .bounds(left + 276, top + 45, 84, 20).build());
        }

        if (payload.building().blueprint()
                && payload.building().status() != com.hkin.exiledsettlement.building.BuildingStatus.CANCELLATION_QUEUED) {
            addRenderableWidget(Button.builder(
                    Component.translatable("gui.exiledsettlement.building_management.cancel_construction"),
                    button -> SettlementConfirm.ask("终止施工", Component.literal(displayName()+" · "+payload.building().position().toShortString()+"\n"+
                            (fortification()?"相邻墙段仍在使用的交汇部分会保留。":"未用建材退回仓库，居民清理已施工部分。")),
                            () -> send(BuildingActionPayload.Action.CANCEL_CONSTRUCTION, 0, air())))
                    .bounds(left + 276, top + 72, 84, 20)
                    .tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable(
                            "gui.exiledsettlement.building_management.cancel_cleanup_hint"))).build());
        } else if (!payload.building().blueprint() && !payload.building().demolitionQueued()
                && payload.building().type() != BuildingType.WAGON) {
            addRenderableWidget(Button.builder(fortification()?Component.literal("拆除此墙段"):Component.translatable("gui.exiledsettlement.building_management.demolish"),
                    button -> SettlementConfirm.ask("安排拆除", Component.literal(displayName()+" · "+payload.building().position().toShortString()+"\n"+
                            (fortification()?"相邻墙段仍在使用的交汇部分会保留。":"居民将拆除这座建筑。")),
                            () -> send(BuildingActionPayload.Action.QUEUE_DEMOLITION, 0, air())))
                    .bounds(left + 276, top + 72, 84, 20).build());
        }
        if(fortification()){
            if(worksiteTaskMode())addWorksitePriorityWidgets(left,top);
            else addRenderableWidget(Button.builder(Component.literal("检查并安排维修"),
                    button->send(BuildingActionPayload.Action.INSPECT_FORTIFICATION,0,air()))
                    .bounds(left+120,top+212,140,20).build());
            addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.core.close"),button->onClose())
                    .bounds(left+150,top+HEIGHT-27,80,18).build());
            return;
        }
        boolean warehouse = !payload.building().blueprint() && (payload.building().type().isStorage() || payload.building().type()==BuildingType.MINE);
        if (warehouse) {
            addWarehouseViewButtons(left, top);
            if (warehousePersonnelView) addWarehouseStaffingWidgets(left, top);
            else addWarehouseWidgets(left, top);
        }
        if (townLedger()) {
            addLedgerWidgets(left, top);
        }
        if (!payload.building().blueprint() && (payload.building().type() == BuildingType.FARM_FIELD
                || payload.building().type() == BuildingType.MELON_FIELD
                || payload.building().type() == BuildingType.CHURCH
                || payload.building().type() == BuildingType.BRICK_KILN
                || payload.building().type() == BuildingType.PASTURE_AREA)) {
            addProductionWidgets(left, top);
        }
        if(payload.building().type()==BuildingType.TREE_FARM || payload.building().type()==BuildingType.PASTURE_AREA){
            var region=ClientRegionCache.get(payload.building().id());
            var groundButton=Button.builder(Component.literal(region!=null && region.status.contains("已暂缓")?"继续地面施工":"暂缓地面施工"),b->send(BuildingActionPayload.Action.TOGGLE_GROUND,0,air()))
                .bounds(left+110,top+96,110,20).build();
            if(region!=null)groundButton.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(region.status)));
            addRenderableWidget(groundButton);
        }
        if (worksiteTaskMode()) {
            addWorksitePriorityWidgets(left, top);
        } else if (!payload.building().blueprint() && !warehouse && !townLedger()) {
            addStaffingWidgets(left, top);
        }
        addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.core.close"), button -> onClose())
                .bounds(left + 150, top + HEIGHT - 27, 80, 18).build());
    }

    private void addWorksitePriorityWidgets(int left, int top) {
        if(!fortification() && payload.building().blueprint() && !payload.inventory().isEmpty()){
            addRenderableWidget(Button.builder(Component.literal("查询缺料库存"),b->{
                int i=Math.min(shortageIndex,payload.inventory().size()-1);
                minecraft.pushGuiLayer(new WarehouseManagementScreen(this,payload.corePosition(),
                        payload.inventory().get(i).itemId().toString()));
            }).bounds(left+20,top+72,108,20).build());
        }
        if (payload.building().blueprint() && payload.inventory().size() > 1) {
            shortageIndex = Math.min(shortageIndex, payload.inventory().size() - 1);
            Component page = Component.translatable("gui.exiledsettlement.building_management.shortage_page",
                    shortageLabel(shortageIndex), shortageIndex + 1, payload.inventory().size());
            addRenderableWidget(Button.builder(page, button -> {
                shortageIndex = (shortageIndex + 1) % payload.inventory().size();
                rebuildWidgets();
            }).bounds(left + 20, top + (fortification() ? 178 : 137), 220, 18)
                    .tooltip(net.minecraft.client.gui.components.Tooltip.create(page)).build());
        }
        WorksiteAssignmentMode nextMode = payload.building().worksiteAssignmentMode()
                == WorksiteAssignmentMode.AUTO ? WorksiteAssignmentMode.MANUAL : WorksiteAssignmentMode.AUTO;
        addRenderableWidget(Button.builder(Component.translatable(
                        payload.building().worksiteAssignmentMode() == WorksiteAssignmentMode.AUTO
                                ? "gui.exiledsettlement.building_management.worksite_mode_auto"
                                : "gui.exiledsettlement.building_management.worksite_mode_manual"),
                ignored -> send(BuildingActionPayload.Action.SET_WORKSITE_MODE, nextMode.ordinal(), air()))
                .bounds(left + 252, top + (fortification()?178:payload.building().blueprint() ? 137 : 88), 108, 18).build());
        int pageSize = personnelPageSize();
        int start = personnelPage * pageSize;
        int end = Math.min(payload.personnel().size(), start + pageSize);
        for (int index = start; index < end; index++) {
            OpenBuildingManagementPayload.PersonnelEntry entry = payload.personnel().get(index);
            int y = top + worksiteRowStart() + (index - start) * 25;
            Component action = Component.translatable(entry.releasePending()
                    ? "gui.exiledsettlement.building_management.worksite_release_pending"
                    : entry.lockedHere()
                    ? "gui.exiledsettlement.building_management.worksite_unassign"
                    : "gui.exiledsettlement.building_management.worksite_assign");
            Button button = Button.builder(action, ignored -> PacketDistributor.sendToServer(
                            new BuildingStaffPayload(payload.corePosition(), payload.building().id(),
                                    entry.citizenId(), entry.lockedHere(),
                                    payload.building().configurationRevision())))
                    .bounds(left + 252, y - 4, 108, 18).build();
            button.active = !entry.releasePending() && (entry.lockedHere() || (!entry.lockedElsewhere()
                    && payload.building().lockedWorkers() < payload.building().capacity()));
            addRenderableWidget(button);
        }
        int pages = Math.max(1, (payload.personnel().size() + pageSize - 1) / pageSize);
        if (pages > 1) {
            addRenderableWidget(Button.builder(Component.literal("<"), button -> {
                personnelPage = Math.max(0, personnelPage - 1); rebuildWidgets();
            }).bounds(left + 20, top + HEIGHT - 52, 24, 18).build());
            addRenderableWidget(Button.builder(Component.literal(">"), button -> {
                personnelPage = Math.min(pages - 1, personnelPage + 1); rebuildWidgets();
            }).bounds(left + 50, top + HEIGHT - 52, 24, 18).build());
        }
    }

    private void addProductionWidgets(int left, int top) {
        if (payload.building().type() == BuildingType.CHURCH) {
            addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.brewing.choose"),
                    button -> minecraft.pushGuiLayer(new BrewingProductScreen(this, payload.building().productionId(),
                            id -> send(BuildingActionPayload.Action.SET_PRODUCTION, 0, id))))
                    .bounds(left + 20, top + 122, 110, 20).build());
            brewTargetField = new EditBox(font, left + 138, top + 151, 48, 20,
                    Component.translatable("gui.exiledsettlement.brewing.target"));
            brewTargetField.setMaxLength(3);
            brewTargetField.setFilter(value -> value.isEmpty() || value.chars().allMatch(Character::isDigit));
            brewTargetField.setValue(Integer.toString(payload.building().brewStockTarget()));
            brewTargetField.setTooltip(net.minecraft.client.gui.components.Tooltip.create(
                    Component.translatable("gui.exiledsettlement.brewing.target_hint", BuildingRecord.MAX_BREW_STOCK_TARGET)));
            addRenderableWidget(brewTargetField);
            Button apply = addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.brewing.apply"),
                    button -> {
                        int target = enteredBrewTarget();
                        if (target >= 0 && target <= BuildingRecord.MAX_BREW_STOCK_TARGET) {
                            brewTargetField.setFocused(false);
                            send(BuildingActionPayload.Action.SET_BREW_STOCK_TARGET, target, air());
                        }
                    }).bounds(left + 194, top + 151, 62, 20).build());
            brewTargetField.setResponder(value -> apply.active = enteredBrewTarget() >= 0
                    && enteredBrewTarget() <= BuildingRecord.MAX_BREW_STOCK_TARGET
                    && enteredBrewTarget() != payload.building().brewStockTarget());
            apply.active = false;
            return;
        }
        if(payload.building().type()==BuildingType.BRICK_KILN) {
            var recipe=com.hkin.exiledsettlement.building.KilnRecipes.forOutput(BuiltInRegistries.ITEM.get(payload.building().productionId()));
            addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.kiln.choose"),
                    b -> minecraft.pushGuiLayer(new KilnProductScreen(this,payload.building().productionId(),id -> send(BuildingActionPayload.Action.SET_PRODUCTION,0,id))))
                    .bounds(left+58,top+137,112,20)
                    .tooltip(net.minecraft.client.gui.components.Tooltip.create(KilnProductScreen.details(recipe))).build());
            return;
        }
        java.util.List<ResourceLocation> choices = payload.building().type() == BuildingType.FARM_FIELD
                ? BuildingProductionService.FARM_PRODUCTIONS : payload.building().type() == BuildingType.MELON_FIELD
                ? BuildingProductionService.MELON_CROPS : payload.building().type() == BuildingType.BRICK_KILN
                ? BuildingProductionService.KILN_PRODUCTS : BuildingProductionService.PASTURE_ANIMALS;
        int current = Math.max(0, choices.indexOf(payload.building().productionId()));
        ResourceLocation previous = choices.get(Math.floorMod(current - 1, choices.size()));
        ResourceLocation next = choices.get(Math.floorMod(current + 1, choices.size()));
        addRenderableWidget(Button.builder(Component.literal("<"),
                button -> send(BuildingActionPayload.Action.SET_PRODUCTION, 0, previous))
                .bounds(left + 58, top + 137, 28, 20).build());
        addRenderableWidget(Button.builder(Component.literal(">"),
                button -> send(BuildingActionPayload.Action.SET_PRODUCTION, 0, next))
                .bounds(left + 294, top + 137, 28, 20).build());
    }

    private int enteredBrewTarget() {
        if (brewTargetField == null || brewTargetField.getValue().isBlank()) return -1;
        try { return Integer.parseInt(brewTargetField.getValue()); }
        catch (NumberFormatException ignored) { return -1; }
    }

    private void addStaffingWidgets(int left, int top) {
        if (payload.building().staffingProfessionOrdinal() < 0) {
            Button unavailable = Button.builder(
                    Component.translatable("gui.exiledsettlement.building_management.staffing_unavailable"),
                    button -> {}).bounds(left + 104, top + 96, 172, 20).build();
            unavailable.active = false;
            addRenderableWidget(unavailable);
            return;
        }
        Button decrease = Button.builder(Component.literal("−"), button -> send(
                        BuildingActionPayload.Action.SET_WORKER_TARGET,
                        Math.max(payload.building().lockedWorkers(), payload.building().workerTarget() - 1), air()))
                .bounds(left + 104, top + 96, 24, 20).build();
        decrease.active = payload.building().workerTarget() > payload.building().lockedWorkers();
        addRenderableWidget(decrease);
        Button increase = Button.builder(Component.literal("+"), button -> send(
                        BuildingActionPayload.Action.SET_WORKER_TARGET,
                        Math.min(payload.building().capacity(), payload.building().workerTarget() + 1), air()))
                .bounds(left + 252, top + 96, 24, 20).build();
        increase.active = payload.building().operational()
                && payload.building().workerTarget() < payload.building().capacity();
        addRenderableWidget(increase);

        int rowStart = payload.building().type() == BuildingType.CHURCH ? 216 : payload.building().type() == BuildingType.FARM_FIELD
                || payload.building().type() == BuildingType.MELON_FIELD
                || payload.building().type() == BuildingType.CHURCH
                || payload.building().type() == BuildingType.BRICK_KILN
                || payload.building().type() == BuildingType.PASTURE_AREA ? 202 : 146;
        int pageSize = personnelPageSize();
        int start = personnelPage * pageSize;
        int end = Math.min(payload.personnel().size(), start + pageSize);
        for (int index = start; index < end; index++) {
            OpenBuildingManagementPayload.PersonnelEntry entry = payload.personnel().get(index);
            int y = top + rowStart + (index - start) * 23;
            Component action = Component.translatable(entry.releasePending()
                    ? "gui.exiledsettlement.building_management.unlock_pending"
                    : entry.lockedHere()
                    ? "gui.exiledsettlement.building_management.unlock"
                    : entry.assignedHere()
                    ? "gui.exiledsettlement.building_management.lock_current"
                    : "gui.exiledsettlement.building_management.assign_lock");
            Button personnelButton = Button.builder(action, button -> PacketDistributor.sendToServer(
                            new BuildingStaffPayload(payload.corePosition(), payload.building().id(),
                                    entry.citizenId(), entry.lockedHere(),
                                    payload.building().configurationRevision())))
                    .bounds(left + 266, y - 3, 94, 18).build();
            personnelButton.active = !entry.releasePending() && (entry.lockedHere() || (!entry.lockedElsewhere()
                    && payload.building().operational()
                    && payload.building().lockedWorkers() < payload.building().capacity()));
            addRenderableWidget(personnelButton);
        }
        int pages = Math.max(1, (payload.personnel().size() + pageSize - 1) / pageSize);
        if (pages > 1) {
            addRenderableWidget(Button.builder(Component.literal("<"), button -> {
                personnelPage = Math.max(0, personnelPage - 1); rebuildWidgets();
            }).bounds(left + 20, top + HEIGHT - 52, 24, 18).build());
            addRenderableWidget(Button.builder(Component.literal(">"), button -> {
                personnelPage = Math.min(pages - 1, personnelPage + 1); rebuildWidgets();
            }).bounds(left + 50, top + HEIGHT - 52, 24, 18).build());
        }
    }

    private void addWarehouseWidgets(int left, int top) {
        addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.warehouse.deposit_all"),
                button -> send(BuildingActionPayload.Action.DEPOSIT_ALL, 0, air()))
                .bounds(left + 20, top + 91, 112, 20).build());
        if(payload.building().type()!=BuildingType.MINE) {
        addLimitButtons(left, top, true, payload.toolStockLimit(), 91);
        addLimitButtons(left, top, false, payload.equipmentStockLimit(), 116);
        if(payload.building().type()==BuildingType.WAREHOUSE || payload.building().type()==BuildingType.MARKET) {
            addRenderableWidget(Button.builder(Component.literal("统一库存与余量规则"),b->minecraft.pushGuiLayer(
                    new WarehouseManagementScreen(this,payload.corePosition()))).bounds(left+20,top+143,340,20).build());
        } else for (WarehouseCategory category : WarehouseCategory.values()) {
            int x = left + 20 + category.ordinal() * 86;
            boolean accepted = (payload.building().warehouseCategoryMask() & category.bit()) != 0;
            addRenderableWidget(Button.builder(Component.translatable(
                            accepted ? "gui.exiledsettlement.warehouse.category_allowed"
                                    : "gui.exiledsettlement.warehouse.category_blocked",
                            Component.translatable(category.translationKey())),
                    button -> send(BuildingActionPayload.Action.TOGGLE_CATEGORY, category.ordinal(), air()))
                    .bounds(x, top + 143, 80, 20).build());
        }

        }
        int start = inventoryPage * WAREHOUSE_PAGE_SIZE;
        int end = Math.min(payload.inventory().size(), start + WAREHOUSE_PAGE_SIZE);
        for (int index = start; index < end; index++) {
            OpenBuildingManagementPayload.InventoryEntry entry = payload.inventory().get(index);
            int y = top + 195 + (index - start) * 22;
            Button withdraw = Button.builder(Component.translatable("gui.exiledsettlement.warehouse.withdraw"),
                    button -> send(BuildingActionPayload.Action.WITHDRAW_STACK, 0, entry.itemId()))
                    .bounds(left + 294, y - 2, 66, 18).build();
            withdraw.active = !entry.itemId().equals(BuiltInRegistries.ITEM.getKey(
                    com.hkin.exiledsettlement.registry.ModItems.CREATIVE_SUPPLY_CORE.get()));
            addRenderableWidget(withdraw);
        }
        int pages = Math.max(1, (payload.inventory().size() + WAREHOUSE_PAGE_SIZE - 1) / WAREHOUSE_PAGE_SIZE);
        if (pages > 1) {
            addRenderableWidget(Button.builder(Component.literal("<"), button -> {
                inventoryPage = Math.max(0, inventoryPage - 1); rebuildWidgets();
            }).bounds(left + 20, top + 278, 24, 18).build());
            addRenderableWidget(Button.builder(Component.literal(">"), button -> {
                inventoryPage = Math.min(pages - 1, inventoryPage + 1); rebuildWidgets();
            }).bounds(left + 50, top + 278, 24, 18).build());
        }
    }

    private void addWarehouseViewButtons(int left, int top) {
        Button inventory = addRenderableWidget(Button.builder(
                Component.translatable("gui.exiledsettlement.core.inventory"), button -> {
                    warehousePersonnelView = false;
                    rebuildWidgets();
                }).bounds(left + 94, top + 168, 92, 18).build());
        inventory.active = warehousePersonnelView;
        Button personnel = addRenderableWidget(Button.builder(
                Component.translatable("gui.exiledsettlement.core.professions"), button -> {
                    warehousePersonnelView = true;
                    rebuildWidgets();
                }).bounds(left + 194, top + 168, 92, 18).build());
        personnel.active = !warehousePersonnelView;
    }

    private void addWarehouseStaffingWidgets(int left, int top) {
        if (payload.building().staffingProfessionOrdinal() < 0) return;
        Button decrease = Button.builder(Component.literal("−"), button -> send(
                        BuildingActionPayload.Action.SET_WORKER_TARGET,
                        Math.max(payload.building().lockedWorkers(), payload.building().workerTarget() - 1), air()))
                .bounds(left + 104, top + 137, 24, 20).build();
        decrease.active = payload.building().workerTarget() > payload.building().lockedWorkers();
        addRenderableWidget(decrease);
        Button increase = Button.builder(Component.literal("+"), button -> send(
                        BuildingActionPayload.Action.SET_WORKER_TARGET,
                        Math.min(payload.building().capacity(), payload.building().workerTarget() + 1), air()))
                .bounds(left + 252, top + 137, 24, 20).build();
        increase.active = payload.building().operational()
                && payload.building().workerTarget() < payload.building().capacity();
        addRenderableWidget(increase);

        int pageSize = 3;
        int start = personnelPage * pageSize;
        int end = Math.min(payload.personnel().size(), start + pageSize);
        for (int index = start; index < end; index++) {
            OpenBuildingManagementPayload.PersonnelEntry entry = payload.personnel().get(index);
            int y = top + 218 + (index - start) * 23;
            Component action = Component.translatable(entry.releasePending()
                    ? "gui.exiledsettlement.building_management.unlock_pending"
                    : entry.lockedHere() ? "gui.exiledsettlement.building_management.unlock"
                    : entry.assignedHere() ? "gui.exiledsettlement.building_management.lock_current"
                    : "gui.exiledsettlement.building_management.assign_lock");
            Button button = Button.builder(action, ignored -> PacketDistributor.sendToServer(
                            new BuildingStaffPayload(payload.corePosition(), payload.building().id(),
                                    entry.citizenId(), entry.lockedHere(),
                                    payload.building().configurationRevision())))
                    .bounds(left + 266, y - 3, 94, 18).build();
            button.active = !entry.releasePending() && (entry.lockedHere() || (!entry.lockedElsewhere()
                    && payload.building().operational()
                    && payload.building().lockedWorkers() < payload.building().capacity()));
            addRenderableWidget(button);
        }
        int pages = Math.max(1, (payload.personnel().size() + pageSize - 1) / pageSize);
        if (pages > 1) {
            addRenderableWidget(Button.builder(Component.literal("<"), button -> {
                personnelPage = Math.max(0, personnelPage - 1); rebuildWidgets();
            }).bounds(left + 20, top + 278, 24, 18).build());
            addRenderableWidget(Button.builder(Component.literal(">"), button -> {
                personnelPage = Math.min(pages - 1, personnelPage + 1); rebuildWidgets();
            }).bounds(left + 50, top + 278, 24, 18).build());
        }
    }

    private void addLimitButtons(int left, int top, boolean tools, int value, int y) {
        BuildingActionPayload.Action action = tools
                ? BuildingActionPayload.Action.SET_TOOL_LIMIT : BuildingActionPayload.Action.SET_EQUIPMENT_LIMIT;
        addRenderableWidget(Button.builder(Component.literal("−"),
                button -> send(action, Math.max(0, value - 16), air()))
                .bounds(left + 146, top + y, 22, 20).build());
        addRenderableWidget(Button.builder(Component.literal("+"),
                button -> send(action, Math.min(4096, value + 16), air()))
                .bounds(left + 338, top + y, 22, 20).build());
    }

    private void send(BuildingActionPayload.Action action, int value, ResourceLocation itemId) {
        PacketDistributor.sendToServer(new BuildingActionPayload(
                payload.corePosition(), payload.building().id(), action, value,
                payload.building().configurationRevision(), itemId));
    }

    @Override
    protected void renderPanel(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {

        int left = viewWidth() / 2 - WIDTH / 2;
        int top = viewHeight() / 2 - HEIGHT / 2;
        graphics.fill(left, top, left + WIDTH, top + HEIGHT, 0xF2D8C79C);
        graphics.renderOutline(left, top, WIDTH, HEIGHT, 0xFF4A321E);
        graphics.fill(left + 1, top + 1, left + WIDTH - 1, top + 35, 0xFF6A472A);
        drawWidgets(graphics, mouseX, mouseY, partialTick);
        SettlementStyle.heading(graphics,font,displayName(),viewWidth()/2,top+10,WIDTH-24);
        if (payload.building().blueprint() && payload.inventory().size() == 1) {
            Component line = shortageLabel(0);
            int y = top + (fortification() ? 183 : 142);
            graphics.drawString(font, font.plainSubstrByWidth(line.getString(), 220), left + 20, y, 0xFFA13A2A, false);
            if (mouseX >= left + 20 && mouseX < left + 240 && mouseY >= y && mouseY < y + 10)
                graphics.renderTooltip(font, line, mouseX, mouseY);
        }
        if(fortification()){
            renderFortification(graphics,left,top);
            return;
        }
        if(payload.building().blueprint())
            graphics.drawString(font,payload.building().position().toShortString(),left+20,top+51,SettlementStyle.SUB,false);
        int typeStatusY = payload.building().blueprint() ? top + 51 : top + 73;
        if (!payload.building().blueprint() && !displayName().equals(Component.translatable(payload.building().displayTypeKey()).getString()))
            graphics.drawString(font, Component.translatable(payload.building().displayTypeKey()),
                left + 20, typeStatusY, 0xFF2C2118, false);
        graphics.drawString(font, Component.translatable(payload.building().status().translationKey()),
                left + (payload.building().blueprint() ? 220 : 120), typeStatusY,
                payload.building().operational() ? 0xFF287A31 : 0xFFA13A2A, false);
        if (!payload.building().blueprint()) {
            if (editingName) graphics.drawString(font, Component.translatable("gui.exiledsettlement.core.building_name"),
                    left + 20, top + 51, 0xFF665647, false);
        } else {
            SettlementStyle.centered(graphics,font, Component.translatable(
                            "gui.exiledsettlement.building_management.construction_progress",
                            payload.building().constructionProgress(), payload.building().constructionTotal()),
                    viewWidth() / 2, top + 108, 0xFF2C2118);
            SettlementStyle.centered(graphics,font, Component.translatable("gui.exiledsettlement.ui.construction_details"),
                    viewWidth() / 2, top + 124, 0xFF665647);
        }
        boolean warehouse = !payload.building().blueprint() && (payload.building().type().isStorage() || payload.building().type()==BuildingType.MINE);
        if (warehouse) {
            if (warehousePersonnelView) renderWarehouseStaffing(graphics, left, top);
            else renderWarehouse(graphics, left, top);
            if(payload.building().type()==BuildingType.MINE){int y=top+164;
                for(String line:payload.fortificationSummary().split("\n")){
                    graphics.drawString(font,Component.literal(font.plainSubstrByWidth(line,WIDTH-40)),left+20,y,0xFF665647,false);y+=13;
                }
            }
        }
        if (townLedger()) {
            renderTownHallLedger(graphics,left,top,mouseX,mouseY);
        }
        if (!payload.building().blueprint() && (payload.building().type() == BuildingType.FARM_FIELD
                || payload.building().type() == BuildingType.MELON_FIELD
                || payload.building().type() == BuildingType.CHURCH
                || payload.building().type() == BuildingType.BRICK_KILN
                || payload.building().type() == BuildingType.PASTURE_AREA)) {
            renderProduction(graphics, left, top);
        }
        if (worksiteTaskMode()) renderWorksitePriority(graphics, left, top);
        else if (!payload.building().blueprint() && !warehouse && !townLedger()) renderStaffing(graphics, left, top);
        renderDetailTooltip(graphics, mouseX, mouseY, left, top);
    }

    private Component shortageLabel(int index) {
        var entry = payload.inventory().get(index);
        var item = BuiltInRegistries.ITEM.get(entry.itemId());
        var name = item == net.minecraft.world.item.Items.OAK_LOG ? Component.literal("任意原木")
                : item == net.minecraft.world.item.Items.OAK_PLANKS ? Component.literal("木板（原木可制）")
                : item == net.minecraft.world.item.Items.COBBLESTONE ? Component.literal("圆石类")
                : Component.translatable(item.getDescriptionId());
        return Component.translatable("gui.exiledsettlement.building_management.shortage_item", name, entry.count());
    }

    private void renderDetailTooltip(GuiGraphics graphics, int mouseX, int mouseY, int left, int top) {
        if (mouseX < left + 20 || mouseX >= left + WIDTH - 20) return;
        if(payload.building().type()==BuildingType.MINE && mouseY>=top+162 && mouseY<top+190 && !payload.fortificationSummary().isEmpty()){
            graphics.renderComponentTooltip(font,java.util.Arrays.stream(payload.fortificationSummary().split("\n")).map(Component::literal).map(c->(Component)c).toList(),mouseX,mouseY);return;
        }
        if (!payload.building().blueprint() && payload.building().type() == BuildingType.CHURCH) {
            if (mouseX >= left + 138 && mouseY >= top + 121 && mouseY < top + 144) {
                graphics.renderTooltip(font, BrewingRecipes.stack(payload.building().productionId()), mouseX, mouseY);
                return;
            }
            if (mouseY >= top + 176 && mouseY < top + 190) {
                graphics.renderTooltip(font, Component.translatable("gui.exiledsettlement.brewing.scope_hint"), mouseX, mouseY);
                return;
            }
        }
        if (payload.building().blueprint() && mouseY >= top + 119 && mouseY < top + 136) {
            graphics.renderComponentTooltip(font, java.util.List.of(
                    Component.translatable("gui.exiledsettlement.ui.construction_counts",
                            payload.building().remainingPlacements(), payload.building().foundationPlacements(),
                            payload.building().preparationActions()),
                    Component.translatable("gui.exiledsettlement.ui.suggested_workers", payload.building().suggestedWorkers())), mouseX, mouseY);
            return;
        }
        boolean warehouse = payload.building().type().isStorage() || payload.building().type() == BuildingType.MINE;
        boolean production = payload.building().type() == BuildingType.FARM_FIELD || payload.building().type() == BuildingType.MELON_FIELD
                || payload.building().type() == BuildingType.CHURCH
                || payload.building().type() == BuildingType.BRICK_KILN || payload.building().type() == BuildingType.PASTURE_AREA;
        int y = worksiteTaskMode() ? (payload.building().blueprint() ? 158 : 112) : warehouse ? 197
                : payload.building().type() == BuildingType.CHURCH ? 199 : production ? 185 : 124;
        if (!worksiteTaskMode() && (warehouse && !warehousePersonnelView || payload.building().staffingProfessionOrdinal() < 0)) return;
        if (mouseY >= top + y - 2 && mouseY < top + y + 12) graphics.renderTooltip(font,
                Component.translatable("gui.exiledsettlement.ui.personnel_counts", payload.building().arrivedWorkers(),
                        payload.building().workingWorkers(), payload.building().lockedWorkers()), mouseX, mouseY);
    }

    private void renderWorksitePriority(GuiGraphics graphics, int left, int top) {
        SettlementStyle.centered(graphics,font, Component.translatable("gui.exiledsettlement.ui.worksite_workers", payload.building().assignedWorkers()),
                viewWidth() / 2, top + (fortification()?204:payload.building().blueprint() ? 158 : 112), 0xFF2C2118);
        int pageSize = personnelPageSize();
        int start = personnelPage * pageSize;
        int end = Math.min(payload.personnel().size(), start + pageSize);
        for (int index = start; index < end; index++) {
            OpenBuildingManagementPayload.PersonnelEntry entry = payload.personnel().get(index);
            int y = top + worksiteRowStart() + (index - start) * 25;
            int color = entry.blocked() ? 0xFFA13A2A : entry.lockedHere() ? 0xFF287A31 : 0xFF2C2118;
            graphics.drawString(font, Component.literal(entry.name()), left + 20, y, color, false);
            graphics.drawString(font, Component.translatable(entry.releasePending()
                            ? "gui.exiledsettlement.building_management.worksite_release_pending"
                            : entry.assignedHere()
                            ? "gui.exiledsettlement.building_management.worksite_active"
                            : entry.lockedHere()
                            ? "gui.exiledsettlement.building_management.worksite_waiting"
                            : "gui.exiledsettlement.building_management.worksite_available"),
                    left + 128, y, color, false);
        }
    }

    private boolean worksiteTaskMode() {
        return payload.building().blueprint() || payload.building().demolitionQueued();
    }

    private int personnelPageSize() {
        if(fortification())return 2;
        if (worksiteTaskMode()) return payload.building().blueprint() ? 4 : 5;
        if (payload.building().type() == BuildingType.CHURCH) return 2;
        return payload.building().type() == BuildingType.FARM_FIELD
                || payload.building().type() == BuildingType.MELON_FIELD
                || payload.building().type() == BuildingType.CHURCH
                || payload.building().type() == BuildingType.BRICK_KILN
                || payload.building().type() == BuildingType.PASTURE_AREA ? 3 : 4;
    }

    private int worksiteRowStart() {
        if(fortification())return 222;
        return payload.building().blueprint() ? 174 : 137;
    }

    private boolean fortification(){return payload.building().type()==BuildingType.CITY_WALL;}
    private void renderFortification(GuiGraphics graphics,int left,int top){
        graphics.drawString(font,Component.literal(payload.building().type()==BuildingType.CITY_GATE?"城门管理":"墙段管理"),left+20,top+73,0xFF2C2118,false);
        graphics.drawString(font,Component.translatable(payload.building().status().translationKey()),left+120,top+73,
                payload.building().operational()?0xFF287A31:0xFFA13A2A,false);
        if(editingName)graphics.drawString(font,Component.literal("墙段名称"),left+20,top+51,0xFF665647,false);
        String summary=payload.fortificationSummary().isEmpty()?"正在读取城防资料…":payload.fortificationSummary();
        int y=top+102;for(String line:summary.split("\n")){
            graphics.drawString(font,Component.literal(line),left+20,y,0xFF2C2118,false);y+=14;
        }
        if(payload.building().blueprint())graphics.drawString(font,Component.translatable(
                "gui.exiledsettlement.building_management.construction_progress",payload.building().constructionProgress(),payload.building().constructionTotal()),left+20,top+164,0xFF2C2118,false);
        else graphics.drawString(font,Component.literal("待维修 "+payload.building().repairCount()+" 处 · 维修用料直接扣仓"),left+20,top+164,0xFF665647,false);
        if(worksiteTaskMode())renderWorksitePriority(graphics,left,top);
        else{
            graphics.drawString(font,Component.literal("维修消耗实际材料；拆段只回收本段独有部分。"),left+20,top+186,0xFF665647,false);
            graphics.drawString(font,Component.literal("交汇处会保留给仍在使用的相邻墙段。"),left+20,top+252,0xFF665647,false);
        }
    }

    private void renderStaffing(GuiGraphics graphics, int left, int top) {
        if (payload.building().staffingProfessionOrdinal() < 0) {
            SettlementStyle.centered(graphics,font, Component.translatable(
                            "gui.exiledsettlement.building_management.staffing_not_connected"),
                    viewWidth() / 2, top + 121, 0xFF8A5B16);
            return;
        }
        SettlementStyle.centered(graphics,font, Component.translatable(
                        "gui.exiledsettlement.building_management.staffing_numbers",
                        payload.building().assignedWorkers(),
                        payload.building().capacity()),
                viewWidth() / 2, top + 102, 0xFF2C2118);
        boolean productionArea = payload.building().type() == BuildingType.FARM_FIELD
                || payload.building().type() == BuildingType.MELON_FIELD
                || payload.building().type() == BuildingType.CHURCH
                || payload.building().type() == BuildingType.BRICK_KILN
                || payload.building().type() == BuildingType.PASTURE_AREA;
        SettlementStyle.centered(graphics,font, Component.translatable("gui.exiledsettlement.ui.personnel_details"),
                viewWidth() / 2, top + (payload.building().type() == BuildingType.CHURCH ? 199 : productionArea ? 185 : 124), 0xFF2C2118);
        int rowStart = payload.building().type() == BuildingType.CHURCH ? 216 : payload.building().type() == BuildingType.FARM_FIELD
                || payload.building().type() == BuildingType.MELON_FIELD
                || payload.building().type() == BuildingType.CHURCH
                || payload.building().type() == BuildingType.BRICK_KILN
                || payload.building().type() == BuildingType.PASTURE_AREA ? 202 : 146;
        int pageSize = personnelPageSize();
        int start = personnelPage * pageSize;
        int end = Math.min(payload.personnel().size(), start + pageSize);
        for (int index = start; index < end; index++) {
            OpenBuildingManagementPayload.PersonnelEntry entry = payload.personnel().get(index);
            int y = top + rowStart + (index - start) * 23;
            Component state = Component.translatable(entry.releasePending()
                    ? "gui.exiledsettlement.building_management.unlock_pending"
                    : entry.blocked()
                    ? "gui.exiledsettlement.building_management.locked_blocked"
                    : entry.lockedHere()
                    ? "gui.exiledsettlement.building_management.locked_here"
                    : entry.lockedElsewhere()
                    ? "gui.exiledsettlement.building_management.locked_elsewhere"
                    : entry.assignedHere()
                    ? "gui.exiledsettlement.building_management.auto_here"
                    : "gui.exiledsettlement.building_management.candidate");
            graphics.drawString(font, Component.literal(entry.name()), left + 20, y, 0xFF2C2118, false);
            graphics.drawString(font, state, left + 122, y,
                    entry.blocked() ? 0xFFAA3333 : entry.lockedHere() ? 0xFF8A5B16 : 0xFF287A31, false);
        }
    }

    private void renderProduction(GuiGraphics graphics, int left, int top) {
        BuildingType type = payload.building().type();
        if (type == BuildingType.CHURCH) {
            ItemStack potion = BrewingRecipes.stack(payload.building().productionId());
            graphics.renderItem(potion, left + 139, top + 124);
            graphics.drawString(font, font.plainSubstrByWidth(BrewingProductScreen.productName(
                    payload.building().productionId()).getString(), 196), left + 163, top + 128, 0xFF2C2118, false);
            graphics.drawString(font, Component.translatable("gui.exiledsettlement.brewing.target"),
                    left + 20, top + 157, 0xFF665647, false);
            SettlementStyle.centered(graphics,font, Component.translatable("gui.exiledsettlement.brewing.stock",
                            payload.building().productionCount(), payload.building().productionCapacity()),
                    viewWidth() / 2, top + 179, 0xFF665647);
            return;
        }
        ItemStack icon = new ItemStack(BuildingProductionService.displayItem(type, payload.building().productionId()));
        SettlementStyle.centered(graphics,font, Component.translatable((type == BuildingType.FARM_FIELD || type == BuildingType.MELON_FIELD)
                        ? "gui.exiledsettlement.production.crop" : type == BuildingType.BRICK_KILN ? "gui.exiledsettlement.production.building_material" : type == BuildingType.MINE ? "gui.exiledsettlement.production.mineral" : "gui.exiledsettlement.production.animal"),
                viewWidth() / 2, top + 123, 0xFF665647);
        graphics.renderItem(icon, left + 181, top + 135);
        Component productionName = type == BuildingType.MELON_FIELD
                ? Component.translatable("gui.exiledsettlement.production." + (payload.building().productionId().equals(BuildingProductionService.MIXED_MELONS)
                    ? "mixed_melons" : payload.building().productionId().equals(BuildingProductionService.PUMPKIN) ? "pumpkin" : "melon"))
                : type == BuildingType.FARM_FIELD
                ? (payload.building().productionId().equals(BuildingProductionService.MIXED_CROPS)
                    ? Component.translatable("gui.exiledsettlement.production.mixed_crops") : BuiltInRegistries.BLOCK.get(payload.building().productionId()).getName())
                : BuildingProductionService.animal(payload.building().productionId()) == null
                ? icon.getHoverName()
                : BuildingProductionService.animal(payload.building().productionId()).getDescription();
        SettlementStyle.centered(graphics,font, productionName, viewWidth() / 2, top + 160, 0xFF2C2118);
        net.minecraft.network.chat.MutableComponent detail = Component.empty();
        if (type == BuildingType.BRICK_KILN) detail.append(Component.translatable("gui.exiledsettlement.kiln.target"));
        if (type == BuildingType.PASTURE_AREA) detail.append(Component.translatable(
                "gui.exiledsettlement.production.capacity", payload.building().productionCount(),
                payload.building().productionCapacity()));
        if (payload.building().repairCount() > 0) {
            if (!detail.getString().isEmpty()) detail.append(" | ");
            detail.append(Component.translatable("gui.exiledsettlement.production.repairs",
                    payload.building().repairCount()));
        }
        SettlementStyle.centered(graphics,font, detail, viewWidth() / 2, top + 173,
                payload.building().repairCount() > 0 ? 0xFFAA3333 : 0xFF287A31);
    }

    private void renderWarehouse(GuiGraphics graphics, int left, int top) {
        graphics.drawString(font, Component.translatable("gui.exiledsettlement.warehouse.capacity",
                        payload.building().usedSlots(), payload.building().type()==BuildingType.WAREHOUSE
                        || payload.building().type()==BuildingType.MARKET || payload.building().type()==BuildingType.MINE
                        ? com.hkin.exiledsettlement.building.WarehouseStock.CAPACITY : payload.building().capacity()),
                left + 220, top + 73, 0xFF2C2118, false);
        if(payload.building().type()==BuildingType.MINE) {
            SettlementStyle.centered(graphics,font,Component.translatable("gui.exiledsettlement.mine.mixed"),viewWidth()/2,top+143,0xFF665647);
        } else {
        graphics.drawString(font, Component.translatable("gui.exiledsettlement.warehouse.tool_limit",
                        payload.toolStockLimit()), left + 178, top + 97, 0xFF2C2118, false);
        graphics.drawString(font, Component.translatable("gui.exiledsettlement.warehouse.equipment_limit",
                        payload.equipmentStockLimit()), left + 178, top + 122, 0xFF2C2118, false);
        }
        if (payload.building().creativeSupply()) {
            graphics.drawString(font, Component.translatable("gui.exiledsettlement.warehouse.creative_supply"),
                    left + 20, top + 169, 0xFF8A35C1, false);
        }
        int start = inventoryPage * WAREHOUSE_PAGE_SIZE;
        int end = Math.min(payload.inventory().size(), start + WAREHOUSE_PAGE_SIZE);
        for (int index = start; index < end; index++) {
            OpenBuildingManagementPayload.InventoryEntry entry = payload.inventory().get(index);
            int y = top + 195 + (index - start) * 22;
            ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.get(entry.itemId()));
            graphics.renderItem(stack, left + 20, y - 2);
            graphics.drawString(font, stack.getHoverName(), left + 44, y + 2, 0xFF2C2118, false);
            graphics.drawString(font, Component.literal("× " + entry.count()), left + 232, y + 2, 0xFF287A31, false);
        }
        if (payload.inventory().isEmpty()) {
            SettlementStyle.centered(graphics,font, Component.translatable("gui.exiledsettlement.warehouse.empty"),
                    viewWidth() / 2, top + 222, 0xFF665647);
        }
    }

    private void renderWarehouseStaffing(GuiGraphics graphics, int left, int top) {
        SettlementStyle.centered(graphics,font, Component.translatable(
                        "gui.exiledsettlement.building_management.staffing_numbers",
                        payload.building().assignedWorkers(), payload.building().capacity()),
                viewWidth() / 2, top + 143, 0xFF2C2118);
        SettlementStyle.centered(graphics,font, Component.translatable("gui.exiledsettlement.ui.personnel_details"),
                viewWidth() / 2, top + 197, 0xFF2C2118);
        int pageSize = 3;
        int start = personnelPage * pageSize;
        int end = Math.min(payload.personnel().size(), start + pageSize);
        for (int index = start; index < end; index++) {
            OpenBuildingManagementPayload.PersonnelEntry entry = payload.personnel().get(index);
            int y = top + 218 + (index - start) * 23;
            Component state = Component.translatable(entry.releasePending()
                    ? "gui.exiledsettlement.building_management.unlock_pending"
                    : entry.blocked() ? "gui.exiledsettlement.building_management.locked_blocked"
                    : entry.lockedHere() ? "gui.exiledsettlement.building_management.locked_here"
                    : entry.lockedElsewhere() ? "gui.exiledsettlement.building_management.locked_elsewhere"
                    : entry.assignedHere() ? "gui.exiledsettlement.building_management.auto_here"
                    : "gui.exiledsettlement.building_management.candidate");
            graphics.drawString(font, Component.literal(entry.name()), left + 20, y, 0xFF2C2118, false);
            graphics.drawString(font, state, left + 122, y,
                    entry.blocked() ? 0xFFAA3333 : entry.lockedHere() ? 0xFF8A5B16 : 0xFF287A31, false);
        }
    }

    private boolean townLedger() {
        return !payload.building().blueprint() && !worksiteTaskMode()
                && payload.building().type()==BuildingType.TOWN_HALL;
    }
    private int ledgerPages(){return Math.max(1,(payload.inventory().size()+PAGE_SIZE-1)/PAGE_SIZE);}
    private void addLedgerWidgets(int left,int top) {
        if(ledgerPages()<=1)return;
        var previous=addRenderableWidget(Button.builder(Component.literal("<"), ignored -> {
            inventoryPage=Math.max(0,inventoryPage-1);rebuildWidgets();
        }).bounds(left+121,top+265,24,18).build());
        var next=addRenderableWidget(Button.builder(Component.literal(">"), ignored -> {
            inventoryPage=Math.min(ledgerPages()-1,inventoryPage+1);rebuildWidgets();
        }).bounds(left+235,top+265,24,18).build());
        previous.active=inventoryPage>0;
        next.active=inventoryPage+1<ledgerPages();
    }
    private void right(GuiGraphics graphics,String text,int x,int y,int color){
        graphics.drawString(font,text,x-font.width(text),y,color,false);
    }
    private void renderTownHallLedger(GuiGraphics g,int left,int top,int mouseX,int mouseY){
        String base="gui.exiledsettlement.town_hall.";
        g.drawString(font,Component.translatable(base+"ledger"),left+20,top+99,SettlementStyle.INK,false);
        String[] labels={"public","carried","home","other"};
        for(int i=0;i<labels.length;i++)
            right(g,Component.translatable(base+labels[i]).getString(),left+192+56*i,top+99,SettlementStyle.SUB);
        var details=new java.util.ArrayList<Component>();
        int start=inventoryPage*PAGE_SIZE;
        for(int index=start;index<Math.min(payload.inventory().size(),start+PAGE_SIZE);index++){
            var entry=payload.inventory().get(index);
            int y=top+118+(index-start)*22;
            var stack=new ItemStack(BuiltInRegistries.ITEM.get(entry.itemId()));
            boolean hover=mouseX>=left+15 && mouseX<=left+364 && mouseY>=y-4 && mouseY<y+16;
            if(hover)g.fill(left+15,y-4,left+365,y+16,0x35FFFFFF);
            g.renderItem(stack,left+20,y-2);
            g.drawString(font,font.plainSubstrByWidth(stack.getHoverName().getString(),90),left+41,y+2,SettlementStyle.INK,false);
            long sum=entry.places().values().stream().mapToLong(Integer::longValue).sum();
            long carried=(long)entry.at(Place.BAG)+entry.at(Place.EQUIPMENT);
            long[] amounts={entry.count(),carried,entry.at(Place.HOME),sum-entry.count()-carried-entry.at(Place.HOME)};
            for(int i=0;i<amounts.length;i++){
                String value=Long.toString(amounts[i]);
                if(font.width(value)>52)value=amounts[i]/1000+"k";
                right(g,value,left+192+56*i,y+2,i==0?0xFF266430:SettlementStyle.INK);
            }
            if(hover){
                details.add(stack.getHoverName().copy().append("  × "+sum));
                for(var place:Place.values())if(entry.at(place)>0)
                    details.add(Component.translatable(place.key()).append("  "+entry.at(place)));
            }
        }
        if(payload.inventory().isEmpty())
            SettlementStyle.centered(g,font,Component.translatable("gui.exiledsettlement.warehouse.empty"),left+WIDTH/2,top+151,SettlementStyle.SUB);
        g.drawString(font,Component.translatable(base+"columns"),left+20,top+232,SettlementStyle.SUB,false);
        g.drawString(font,Component.translatable(base+"hint"),left+20,top+246,SettlementStyle.SUB,false);
        if(ledgerPages()>1)SettlementStyle.centered(g,font,Component.literal((inventoryPage+1)+" / "+ledgerPages()),left+WIDTH/2,top+270,SettlementStyle.INK);
        if(!details.isEmpty())g.renderComponentTooltip(font,details,mouseX,mouseY);
    }

    @Override
    public void onClose() {
        if(parent instanceof SettlementCoreScreen core){
            minecraft.popGuiLayer();
            if(minecraft.screen==core)core.refreshProjects();
        } else minecraft.setScreen(parent);
    }

    private String displayName() {
        if (payload.building().blueprint()) {
            Component name = payload.building().workKind().publicWorks() && !payload.building().name().isBlank()
                    ? Component.literal(payload.building().name())
                    : Component.translatable(payload.building().displayTypeKey());
            return name.getString();
        }
        return payload.building().name().isBlank()
                ? Component.translatable(payload.building().displayTypeKey()).getString()
                : payload.building().name();
    }

    private static ResourceLocation air() {
        return BuiltInRegistries.ITEM.getKey(Items.AIR);
    }
}
