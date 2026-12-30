package com.hkin.exiledsettlement.client;

import com.hkin.exiledsettlement.citizen.CitizenProfession;
import com.hkin.exiledsettlement.compat.YsmCompatibility;
import com.hkin.exiledsettlement.network.AssignCitizenPayload;
import com.hkin.exiledsettlement.network.OpenCitizenAssignmentPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import com.hkin.exiledsettlement.citizen.CitizenRecord;
import com.hkin.exiledsettlement.citizen.SettlementCitizenEntity;
import com.hkin.exiledsettlement.registry.ModEntities;
import net.minecraft.world.entity.EquipmentSlot;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.List;

public final class CitizenAssignmentScreen extends Screen {
    private static final int WIDTH = 400;
    private static final int HEIGHT = 262;
    private com.hkin.exiledsettlement.network.CitizenThermalPayload thermal;
    public static void receiveThermal(com.hkin.exiledsettlement.network.CitizenThermalPayload p) {
        if(Minecraft.getInstance().screen instanceof CitizenAssignmentScreen screen && screen.payload.citizenId().equals(p.citizen())) {
            screen.thermal=p;if(screen.preview!=null)screen.preview.setVisibleGarment(p.garment());
        }
    }
    private final OpenCitizenAssignmentPayload payload;
    private CitizenProfession profession;
    private int workplaceIndex;
    private int page, workplacePage;
    private boolean allJobs, workerOnly;
    private boolean hasVacancy(CitizenProfession job) {
        return !job.specialist() || payload.workplaces().stream().anyMatch(e ->
                !e.blueprint() && e.operational() && job.acceptsWorkplace(e.type())
                && (e.lockedWorkers()<e.capacity() || payload.manual() && e.id().equals(payload.workBuildingId())));
    }
    private static final String[] TABS={"近况","工作","随身物品"};
    private SettlementCitizenEntity preview;
    private float uiScale = 1.0F;
    private ItemStack hoveredStack = ItemStack.EMPTY;
    private Component hoveredSlotLabel;

    private CitizenAssignmentScreen(OpenCitizenAssignmentPayload payload) {
        super(Component.literal(payload.citizenName()));
        this.payload = payload;
        this.profession = payload.profession();
        this.workplaceIndex = initialWorkplaceIndex();
    }

    public static void open(OpenCitizenAssignmentPayload payload) {
        Minecraft.getInstance().setScreen(new CitizenAssignmentScreen(payload));
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override
    protected void init() {
        uiScale = SettlementStyle.scale(width,height);
        if (minecraft != null && minecraft.level != null) {
            preview = ModEntities.SETTLEMENT_CITIZEN.get().create(minecraft.level);
            if (preview != null) {
                preview.setItemSlot(EquipmentSlot.MAINHAND, payload.mainHand().copy());
                for (int slot = 0; slot < CitizenRecord.EQUIPMENT_SLOTS.size(); slot++) {
                    EquipmentSlot equipmentSlot = CitizenRecord.EQUIPMENT_SLOTS.get(slot);
                    preview.setItemSlot(equipmentSlot, equipmentSlot.isArmor() && !payload.armorWorn()
                            ? ItemStack.EMPTY : payload.equipment().get(slot).copy());
                }
                preview.setYsmModelSelection(payload.ysmModelId(), payload.ysmTextureName());
            }
        }
        workplacePage=Math.max(0,workplaceIndex/5);
        if(thermal!=null && preview!=null)preview.setVisibleGarment(thermal.garment());
        rebuild();
    }

    private int panelLeft() { return ((int)(width / uiScale) - WIDTH) / 2; }
    private int panelTop() { return ((int)(height / uiScale) - HEIGHT) / 2; }

    private void rebuild() {
        clearWidgets();
        int left = panelLeft();
        int top = panelTop();
        for(int i=0;i<TABS.length;i++){
            int next=i;
            addRenderableWidget(SettlementStyle.tab(Button.builder(Component.literal(TABS[i]),b->{page=next;rebuild();})
                    .bounds(left+12+i*100,top+30,96,19).build())).active=page!=i;
        }
        addRenderableWidget(Button.builder(Component.translatable("gui.exiledsettlement.core.close"),b->onClose())
                .bounds(left+316,top+30,72,19).build());
        if(page==0 && YsmCompatibility.available())
            addRenderableWidget(Button.builder(Component.translatable(payload.ysmModelId().isBlank()
                    ?"gui.exiledsettlement.citizen.ysm_model_inactive":"gui.exiledsettlement.citizen.ysm_model_active"),
                    b->minecraft.pushGuiLayer(new CitizenYsmModelScreen(payload)))
                    .bounds(left+124,top+230,152,22).build());
        if(page!=1)return;
        var jobs=java.util.Arrays.stream(CitizenProfession.values())
                .filter(job->allJobs || job==profession || job==payload.profession() || hasVacancy(job)).toList();
        workerOnly=jobs.size()==1 && !profession.specialist();
        if(allJobs || jobs.size()<CitizenProfession.values().length)
            addRenderableWidget(SettlementStyle.link(Button.builder(Component.literal(allJobs?"收起职业":"全部职业"),
                    b->{allJobs=!allJobs;rebuild();}).bounds(left+12,top+(workerOnly?103:207),175,18).build()));
        for(int i=0;i<jobs.size();i++){
            var job=jobs.get(i);
            addRenderableWidget(SettlementStyle.tab(Button.builder(Component.translatable(job.translationKey()),b->{
                profession=job;
                workplaceIndex=initialWorkplaceIndex();
                workplacePage=Math.max(0,workplaceIndex/5);
                rebuild();
            }).bounds(left+12+i%2*89,top+74+i/2*16,workerOnly?175:86,16).build())).active=job!=profession;
        }
        var entries=compatibleWorkplaces();
        for(int i=workplacePage*5;i<Math.min(entries.size(),workplacePage*5+5);i++){
            int index=i;
            var e=entries.get(i);
            String name=workplaceName(e);
            String label=(index==workplaceIndex?"✓ ":"")+font.plainSubstrByWidth(name,100)+
                    (e.operational()?"  已指定 "+e.lockedWorkers()+"/"+e.capacity():"  未启用");
            var b=addRenderableWidget(Button.builder(Component.literal(label),k->{workplaceIndex=index;rebuild();})
                    .bounds(left+198,top+76+i%5*22,190,20)
                    .tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(name+" · 目标 "+e.workerTarget()+" 人"))).build());
            b.active=e.operational() && index!=workplaceIndex;
        }
        if(entries.size()>5){
            addRenderableWidget(Button.builder(Component.literal("上一页"),b->{workplacePage--;rebuild();})
                    .bounds(left+198,top+188,62,18).build()).active=workplacePage>0;
            addRenderableWidget(Button.builder(Component.literal("下一页"),b->{workplacePage++;rebuild();})
                    .bounds(left+326,top+188,62,18).build()).active=(workplacePage+1)*5<entries.size();
        }
        var chosen=selectedWorkplace();
        boolean valid=!profession.specialist() || chosen!=null && chosen.operational()
                && (chosen.lockedWorkers()<chosen.capacity() || payload.manual() && chosen.id().equals(payload.workBuildingId()));
        addRenderableWidget(Button.builder(Component.literal("确认指派"),b->apply())
                .bounds(left+12,top+233,181,20).build()).active=valid;
        if(payload.manual() && !payload.manualReleasePending()) addRenderableWidget(Button.builder(Component.literal("恢复自动分配"),b->clear())
                .bounds(left+198,top+233,190,20).build());
    }

    private String workplaceName(OpenCitizenAssignmentPayload.WorkplaceEntry e){
        return e.name().isBlank()?Component.translatable(e.type().translationKey()).getString():e.name();
    }

    @Override public boolean mouseScrolled(double x,double y,double dx,double dy){
        if(page!=1 || x/uiScale<panelLeft()+198)return false;
        workplacePage=Math.clamp(workplacePage-(int)Math.signum(dy),0,Math.max(0,(compatibleWorkplaces().size()-1)/5));
        rebuild();
        return true;
    }

    private void apply() {
        OpenCitizenAssignmentPayload.WorkplaceEntry workplace = selectedWorkplace();
        PacketDistributor.sendToServer(new AssignCitizenPayload(payload.settlementId(), payload.citizenId(), false,
                profession, workplace == null ? null : workplace.id(),
                workplace == null ? 0 : workplace.configurationRevision()));
    }

    private void clear() {
        PacketDistributor.sendToServer(new AssignCitizenPayload(payload.settlementId(), payload.citizenId(), true,
                profession, null, currentWorkplaceRevision()));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(graphics, mouseX, mouseY, partialTick);
        graphics.pose().pushPose();
        graphics.pose().scale(uiScale, uiScale, 1.0F);
        mouseX = (int)(mouseX / uiScale);
        mouseY = (int)(mouseY / uiScale);
        hoveredStack = ItemStack.EMPTY;
        hoveredSlotLabel = null;
        int left = panelLeft();
        int top = panelTop();
        int center = left + WIDTH / 2;
        graphics.fill(left, top, left + WIDTH, top + HEIGHT, 0xF2D8C79C);
        graphics.renderOutline(left, top, WIDTH, HEIGHT, 0xFF4A321E);
        graphics.fill(left + 1, top + 1, left + WIDTH - 1, top + 26, 0xFF6A472A);
        super.render(graphics, mouseX, mouseY, partialTick);
        SettlementStyle.heading(graphics,font,title.getString(),center,top+7,WIDTH-20);
        if(page==1){
            String current=Component.translatable(payload.profession().translationKey()).getString();
            String next=Component.translatable(profession.translationKey()).getString();
            SettlementStyle.centered(graphics,font,profession==payload.profession()?"当前 · "+current:current+" → "+next,left+99,top+59,0xFF2C2118);
            SettlementStyle.centered(graphics,font,"工作地点",left+293,top+59,0xFF2C2118);
            var chosen=selectedWorkplace();
            if(workerOnly) {
                if(preview!=null) SettlementStyle.preview(graphics,uiScale,left+40,top+128,left+158,top+219,40,mouseX,mouseY,preview);
                SettlementStyle.centered(graphics,font,"普通工人由聚落派工",left+293,top+84,SettlementStyle.INK);
                SettlementStyle.centered(graphics,font,"暂无其他空缺岗位",left+293,top+106,SettlementStyle.SUB);
            } else if(compatibleWorkplaces().isEmpty()) {
                SettlementStyle.centered(graphics,font,profession.specialist()?"没有匹配的工作地点":"普通工人由聚落派工",
                        left+293,top+113,profession.specialist()?0xFF893E24:SettlementStyle.INK);
            }
            if(compatibleWorkplaces().size()>5)SettlementStyle.centered(graphics,font,(workplacePage+1)+"/"+((compatibleWorkplaces().size()+4)/5),left+293,top+192,0xFF2C2118);
            if(chosen!=null)SettlementStyle.centered(graphics,font,font.plainSubstrByWidth(
                    !chosen.operational()?"所选建筑尚未启用":chosen.lockedWorkers()>=chosen.capacity() && !(payload.manual() && chosen.id().equals(payload.workBuildingId()))
                    ?"指定岗位已满":"已选 "+workplaceName(chosen),188),left+293,top+214,0xFF6A472A);
        } else if(page==2){
            renderEquipment(graphics,left,top+56,mouseX,mouseY);
            graphics.drawString(font,Component.translatable("gui.exiledsettlement.citizen.inventory"),left+110,top+148,0xFF2C2118,false);
            renderInventory(graphics,left+110,top+163,mouseX,mouseY);
            if(!hoveredStack.isEmpty())graphics.renderTooltip(font,hoveredStack,mouseX,mouseY);
            else if(hoveredSlotLabel!=null)graphics.renderTooltip(font,hoveredSlotLabel,mouseX,mouseY);
        } else {
        var place=payload.workplaces().stream().filter(e->e.id().equals(payload.workBuildingId())).findFirst();
        String headline=Component.translatable(payload.profession().translationKey()).getString()+
                place.map(e->" · "+workplaceName(e)).orElse("");
        SettlementStyle.centered(graphics,font,font.plainSubstrByWidth(headline,WIDTH-30),center,top+65,0xFF2C2118);
            SettlementStyle.centered(graphics,font, Component.translatable(payload.manualReleasePending()
                            ? "gui.exiledsettlement.citizen.manual_release_pending"
                            : payload.manual() ? "gui.exiledsettlement.citizen.manual_active"
                            : "gui.exiledsettlement.citizen.automatic_active"),
                    center, top + 92, payload.manual() ? 0xFF8A5B16 : 0xFF287A31);
            graphics.drawString(font, Component.translatable("gui.exiledsettlement.citizen.activity",
                            Component.translatable(payload.activity().translationKey())),
                    left + 20, top + 106, 0xFF665647, false);
            if (!payload.workFailure().isBlank()) {
                Component failure = Component.translatable("gui.exiledsettlement.citizen.blocked", workFailureLabel(payload.workFailure()));
                graphics.drawString(font, font.plainSubstrByWidth(failure.getString(), WIDTH - 40),
                        left + 20, top + 119, 0xFFAA3333, false);
            }
            graphics.drawString(font, Component.translatable("gui.exiledsettlement.ui.resident_details"),
                    left + 20, top + 132, 0xFF665647, false);
            graphics.drawString(font, Component.translatable("gui.exiledsettlement.citizen.nutrition", payload.nutrition()),
                    left + 20, top + 145, 0xFF665647, false);
            Component life = payload.projectionLoaded() ? Component.translatable("gui.exiledsettlement.citizen.life",
                    String.format(java.util.Locale.ROOT, "%.1f", payload.life()), String.format(java.util.Locale.ROOT, "%.1f", payload.maxLife()))
                    : Component.translatable("gui.exiledsettlement.citizen.life_unloaded");
            graphics.drawString(font, life, left + 210, top + 145, 0xFF665647, false);
            if (thermal != null) {
                Component state = Component.translatable(thermal.body() < 36 ? "gui.exiledsettlement.ui.cold"
                        : thermal.wet() >= 0.5F ? "gui.exiledsettlement.ui.wet" : "gui.exiledsettlement.ui.comfortable");
                Component garment = Component.translatable(thermal.garment() == 1 ? "gui.exiledsettlement.ui.wool"
                        : thermal.garment() == 2 ? "gui.exiledsettlement.ui.leather" : "gui.exiledsettlement.ui.no_garment");
                graphics.drawString(font, Component.translatable("gui.exiledsettlement.ui.warmth", state, garment),
                        left + 20, top + 159, thermal.body() < 36 ? 0xFFAA3333 : 0xFF365846, false);
            }
            int xp = payload.professionExperience().get(payload.profession().ordinal());
            int jobLevel = com.hkin.exiledsettlement.citizen.CitizenProfessionExperience.levelFor(xp);
            String progress = jobLevel == 4 ? "MAX" : com.hkin.exiledsettlement.citizen.CitizenProfessionExperience.progressFor(xp) + "/"
                    + com.hkin.exiledsettlement.citizen.CitizenProfessionExperience.costFor(jobLevel);
            Component experience = Component.translatable("gui.exiledsettlement.citizen.profession_experience", jobLevel, progress,
                    String.format(java.util.Locale.ROOT, "%s", jobLevel * 12.5));
            if (payload.profession() == CitizenProfession.PRIEST)
                experience = Component.translatable("gui.exiledsettlement.citizen.priest_experience", jobLevel, progress);
            if (payload.profession() == CitizenProfession.TEACHER) experience = Component.empty().append(experience).append(
                    Component.translatable("gui.exiledsettlement.citizen.teaching_points", payload.teachingPointsToday()));
            graphics.drawString(font, font.plainSubstrByWidth(experience.getString(), WIDTH - 40), left + 20, top + 198, 0xFF365846, false);
            if (!payload.workFailure().isBlank() && mouseX >= left + 20 && mouseX < left + WIDTH - 20
                    && mouseY >= top + 117 && mouseY < top + 130)
                graphics.renderTooltip(font, workFailureLabel(payload.workFailure()), mouseX, mouseY);
            else if (payload.profession() == CitizenProfession.PRIEST && mouseX >= left + 20 && mouseX < left + WIDTH - 20
                    && mouseY >= top + 196 && mouseY < top + 208)
                graphics.renderTooltip(font, Component.translatable("gui.exiledsettlement.citizen.priest_experience_hint"), mouseX, mouseY);
            else if (mouseX >= left + 20 && mouseX < left + WIDTH - 20
                    && (mouseY >= top + 130 && mouseY < top + 142 || mouseY >= top + 157 && mouseY < top + 171)) {
                var details = new java.util.ArrayList<Component>();
                if (payload.targetPosition() != null) details.add(Component.translatable("gui.exiledsettlement.citizen.target_position",
                        payload.targetPosition().getX(), payload.targetPosition().getY(), payload.targetPosition().getZ()));
                if (thermal != null) {
                    details.add(Component.translatable("gui.exiledsettlement.ui.thermal_details",
                            String.format(java.util.Locale.ROOT, "%.2f", thermal.body()),
                            thermal.change() > .001F ? "↑" : thermal.change() < -.001F ? "↓" : "→",
                            String.format(java.util.Locale.ROOT, "%.1f", thermal.ambient()), Math.round(thermal.wet() * 100)));
                    if (thermal.maxDamage() > 0) details.add(Component.translatable("gui.exiledsettlement.ui.garment_durability",
                            Math.max(0, thermal.maxDamage() - thermal.damage()), thermal.maxDamage()));
                    if (!thermal.reason().isBlank()) details.add(Component.literal(thermal.reason()));
                }
                if (!details.isEmpty()) graphics.renderComponentTooltip(font, details, mouseX, mouseY);
            }
        }
        graphics.pose().popPose();
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // The background is drawn once, before the panel. The Screen.render call
        // used for widgets must not blur or darken the already drawn panel.
    }

    private void renderInventory(GuiGraphics graphics, int startX, int startY, int mouseX, int mouseY) {
        for (int slot = 0; slot < 36; slot++) {
            int currentSlot = slot;
            int x = startX + (slot % 9) * 20;
            int y = startY + (slot / 9) * 20;
            OpenCitizenAssignmentPayload.InventoryEntry entry = payload.inventory().stream()
                    .filter(value -> value.slot() == currentSlot).findFirst().orElse(null);
            graphics.fill(x, y, x + 18, y + 18, entry != null && entry.active() ? 0xFFFFC857 : 0xFF8B6B42);
            graphics.fill(x + 1, y + 1, x + 17, y + 17, 0xFFBCA77B);
            if (entry == null || entry.stack().isEmpty()) continue;
            ItemStack stack = entry.stack();
            graphics.renderItem(stack, x + 1, y + 1);
            graphics.renderItemDecorations(font, stack, x + 1, y + 1);
            if (mouseX >= x && mouseX < x + 18 && mouseY >= y && mouseY < y + 18) {
                hoveredStack = stack;
            }
        }
    }

    private void renderEquipment(GuiGraphics graphics, int left, int top, int mouseX, int mouseY) {
        if (preview != null) SettlementStyle.preview(graphics,uiScale, left + 160, top, left + 240, top + 84, 36, mouseX, mouseY, preview);
        String[] labels = {"head", "chest", "legs", "feet", "offhand", "mainhand"};
        // Match the player-style reference: armor around the body, hands outside.
        int[] slotX = {138, 138, 244, 244, 110, 272};
        int[] slotY = {6, 54, 6, 54, 30, 30};
        for (int slot = 0; slot < 6; slot++) {
            int x = left + slotX[slot];
            int y = top + slotY[slot];
            ItemStack stack = slot == 5 ? payload.mainHand() : payload.equipment().get(slot);
            graphics.fill(x, y, x + 18, y + 18, 0xFF8B6B42);
            graphics.fill(x + 1, y + 1, x + 17, y + 17, 0xFFBCA77B);
            Component label = Component.translatable("gui.exiledsettlement.citizen.equipment." + labels[slot]);
            int labelX = slot == 0 || slot == 1 || slot == 4 ? x - font.width(label) - 4 : x + 23;
            graphics.drawString(font, label, labelX, y + 5, 0xFF665647, false);
            if (!stack.isEmpty()) {
                graphics.renderItem(stack, x + 1, y + 1);
                graphics.renderItemDecorations(font, stack, x + 1, y + 1);
            }
            if (mouseX >= x && mouseX < x + 18 && mouseY >= y && mouseY < y + 18) {
                hoveredSlotLabel = label;
                hoveredStack = stack;
            }
        }
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        return super.mouseClicked(x / uiScale, y / uiScale, button);
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        return super.mouseReleased(x / uiScale, y / uiScale, button);
    }

    static Component workFailureLabel(String failure) {
        String[] detail = failure.split("\\|", 6);
        if (detail.length == 6 && (detail[0].equals("FARM_EARTHWORK") || detail[0].equals("TERRAIN_EARTHWORK"))) {
            return Component.translatable(detail[0].equals("TERRAIN_EARTHWORK")?"work_failure.exiledsettlement.terrain_earthwork_detail":"work_failure.exiledsettlement.farm_earthwork_detail",
                    detail[2],detail[3],detail[4],detail[5],workFailureLabel(detail[1]));
        }
        if (detail.length == 6 && detail[0].equals("SCAFFOLD_ACCESS")) {
            return Component.translatable("work_failure.exiledsettlement.scaffold_access_detail",
                    detail[2], detail[3], detail[4], detail[5], workFailureLabel(detail[1]));
        }
        return com.hkin.exiledsettlement.citizen.CitizenWorkFailureText.component(failure);
    }

    private int initialWorkplaceIndex() {
        List<OpenCitizenAssignmentPayload.WorkplaceEntry> entries = compatibleWorkplaces();
        if (payload.workBuildingId()!=null)
            for (int i=0;i<entries.size();i++) if(entries.get(i).id().equals(payload.workBuildingId())) return i;
        for(int i=0;i<entries.size();i++){
            var entry=entries.get(i);
            if(entry.operational() && entry.lockedWorkers()<entry.capacity())return i;
        }
        return entries.isEmpty() ? -1 : 0;
    }

    private List<OpenCitizenAssignmentPayload.WorkplaceEntry> compatibleWorkplaces() {
        if (!profession.specialist()) return List.of();
        return payload.workplaces().stream()
                .filter(entry -> !entry.blueprint() && profession.acceptsWorkplace(entry.type()))
                .toList();
    }

    private OpenCitizenAssignmentPayload.WorkplaceEntry selectedWorkplace() {
        List<OpenCitizenAssignmentPayload.WorkplaceEntry> entries = compatibleWorkplaces();
        return workplaceIndex >= 0 && workplaceIndex < entries.size() ? entries.get(workplaceIndex) : null;
    }

    private int currentWorkplaceRevision() {
        if (payload.workBuildingId() == null) return 0;
        return payload.workplaces().stream()
                .filter(entry -> entry.id().equals(payload.workBuildingId()))
                .mapToInt(OpenCitizenAssignmentPayload.WorkplaceEntry::configurationRevision)
                .findFirst().orElse(0);
    }
}
