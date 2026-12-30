package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.terrain.BuriedFillMaterials;
import com.hkin.exiledsettlement.terrain.FillSupply;
import com.hkin.exiledsettlement.terrain.TerrainProject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import net.minecraft.core.registries.BuiltInRegistries;
import java.util.*;

/** Public purchasing requirements of loaded work. Site credit is private to one order.
 * Backpacks, home stores and transfers in progress cannot fund an order. */
public final class ConstructionShortageReport {
    private ConstructionShortageReport() { }
    private record Flexible(TerrainProject project, TerrainProject.Step step, String location) {}
    private record Allocation(Flexible cell, FillSupply.Selection unit) {}

    /** Inventory is charged by physical item. A purchase recommendation
     * groups work by what can actually replace the missing unit instead.
     * An embankment, a stair and a soil layer are never interchangeable
     * just because they all happen to quote cobblestone on an empty store. */
    private static final class Demand {
        int open, missing;
        final Set<String> sites=new LinkedHashSet<>();
        void add(int count,int gap,Collection<String> places) {
            open+=count;
            missing+=gap;
            if(gap>0)sites.addAll(places);
        }
        String line(String kind){
            return kind+"：缺 "+missing+"，待用 "+open
                    +(sites.isEmpty()?"":"；"+String.join("、",sites.stream().limit(2).toList())
                    +(sites.size()>2?" 等"+sites.size()+"处":""));
        }
    }
    private static String name(Item item){
        if(item==Items.OAK_LOG)return "任意原木";
        if(item==Items.OAK_PLANKS)return "木板（每根原木可制4块）";
        if(item==Items.COBBLESTONE)return "圆石类";
        return "{{"+item.getDescriptionId()+"}}";
    }
    public static List<String> lines(ServerLevel level, SettlementRecord settlement) {
        if(!settlement.construction.clear())return List.of(settlement.construction.issue());
        var needed=new LinkedHashMap<Item,Integer>();
        var supply=FillSupply.publicStock(level,settlement);
        var flexible=new ArrayList<Flexible>();
        var locations=new LinkedHashMap<Item,LinkedHashSet<String>>();
        boolean primary = false, legacyBoards = false;
        for(var site:settlement.blueprints()) {
            if(site.cancellationQueued() || !BlueprintRecord.supportsStructureVersion(site.structureVersion()))continue;
            var template=BlueprintTemplates.create(site);
            boolean simple=template.primaryMaterials() || site.terrainProject()!=null && site.terrainProject().categoryPrice();
            primary |= simple;
            legacyBoards |= !simple && template.requirements().containsKey(Items.OAK_PLANKS);
            var workKind=com.hkin.exiledsettlement.network.WorksiteDisplayKind.of(settlement,site);
            String label=workKind.publicWorks()?"{{"+workKind.translationKey()+"}}":"{{"+site.type().translationKey()+"}}";
            if (site.materials().ordered() && site.terrainProject()==null) {
                var outstanding=ConstructionOrder.bill(level,template,true);
                outstanding.forEach((item,count)-> {
                    int shortfall=site.materials().shortfall(level,item,count);
                    if(shortfall>0) add(needed,locations,item,shortfall,label+" @ "+site.anchor().toShortString());
                });
                continue;
            }
            var terrain=site.terrainProject();
            var held=terrain==null?new LinkedHashMap<>(site.materials().balance(level)):supply.site(terrain);
            placements: for(var p:template.placements()) {
                if(FarmConstructionSequence.tillGoal(template,p)) {
                    if(level.hasChunkAt(p.position()) && !FarmEarthworkPlan.soil(level.getBlockState(p.position())))
                        add(needed,locations,Items.DIRT,label+" @ "+site.anchor().toShortString());
                    continue;
                }
                if(FarmConstructionSequence.applies(template) && p.state().is(net.minecraft.world.level.block.Blocks.DIRT)) {
                    if(level.hasChunkAt(p.position()) && !BlueprintService.placementSatisfied(level,template,p))
                        add(needed,locations,Items.DIRT,label+" @ "+site.anchor().toShortString());
                    continue;
                }
                if(level.hasChunkAt(p.position()) && IrrigationConstructionService.applies(template,p)){
                    for(var item:IrrigationConstructionService.remainingMaterials(level,template,p))add(needed,locations,item,label+" @ "+site.anchor().toShortString());
                    continue;
                }
                if(p.material()==null || p.material()==Items.AIR || p.mode()==BlueprintPlacementMode.CLEARANCE
                        || p.mode()==BlueprintPlacementMode.OPTIONAL_SUPPORT || !level.hasChunkAt(p.position())
                        || BlueprintPlacementGroups.isPaired(p.state()) && !BlueprintPlacementGroups.isPrimary(p.state())
                        || BlueprintPlacementGroups.satisfied(level,template,p))continue;
                if(terrain!=null)for(int i:terrain.indices(p.position())){
                    var step=terrain.steps.get(i);
                    if(!step.fill())continue;
                    if(!BuriedFillMaterials.outstanding(level,settlement,terrain,i))continue placements;
                    if(BuriedFillMaterials.flexible(level,settlement,terrain,step)){
                        flexible.add(new Flexible(terrain,step,label+" @ "+site.anchor().toShortString()));
                        continue placements;
                    }
                }
                int covered=Math.min(held.getOrDefault(p.material(),0),p.materialCount());
                if (covered>0) held.merge(p.material(),-covered,Integer::sum);
                if (covered<p.materialCount()) add(needed,locations,p.material(),p.materialCount()-covered,label+" @ "+site.anchor().toShortString());
            }
        }
        for(var building:settlement.buildings()) {
            if(!building.active() || building.demolitionQueued() || building.repairPositions().isEmpty()
                    || !BlueprintTemplates.hasTemplate(building))continue;
            var template=BlueprintTemplates.createForBuilding(building);
            primary |= template.primaryMaterials();
            legacyBoards |= !template.primaryMaterials() && template.requirements().containsKey(Items.OAK_PLANKS);
            var charged = new HashSet<BlockPos>();
            for(BlockPos at:building.repairPositions()) {
                var check=settlement.repairs.inspect(level,settlement,building,at);
                if(!check.ready())continue;
                var action=check.action();
                var p=action.charge();
                if(!charged.add(p.position()))continue;
                var label="维修 {{"+building.type().translationKey()+"}} @ "+building.position().toShortString();
                if(action.irrigation()){
                    for(var item:IrrigationConstructionService.remainingMaterials(level,template,action.goal()))
                        add(needed,locations,item,label);
                }else if(p.material()!=null)add(needed,locations,p.material(),p.materialCount(),label);
            }
        }
        for(var at:settlement.roadRepairPositions()){
            var check=settlement.repairs.inspect(level,settlement,null,at);
            if(!check.ready())continue;
            var p=check.action().charge();
            if(p.material()!=null)add(needed,locations,p.material(),p.materialCount(),"道路维修 @ "+at.toShortString());
        }
        // Reserve rigid requirements first. Every project draws once from the same
        // finite stock while already paid materials stay local to their own order.
        var rigid=new LinkedHashMap<>(needed);
        var choices=new ArrayList<Allocation>();
        needed.forEach(supply::reserve);
        var exact=new LinkedHashMap<Item,Integer>();
        for(var cell:flexible) {
            var unit=supply.assign(cell.project(),cell.step());
            if(unit.source()==FillSupply.Source.SITE)continue;
            needed.merge(unit.item(),1,Integer::sum);
            choices.add(new Allocation(cell,unit));
            if (!cell.project().categoryPrice()) exact.merge(unit.item(),1,Integer::sum);
        }
        // A worker waiting for access is a status, not an extra unit of the building bill.
        // Several workers may wait for the same support or use recovered scaffolding.
        long waiting = settlement.citizens().stream().filter(c -> c.alive()
                && (c.workFailure().equals("FOOTING_MATERIAL_MISSING")
                || c.workFailure().equals("SCAFFOLD_FRAME_MATERIAL_MISSING"))).count();
        boolean combine = primary && !legacyBoards;
        var gaps=new LinkedHashMap<>(ConstructionOrder.shortages(level,settlement,needed,exact));
        var demand=new LinkedHashMap<String,Demand>();
        // Claim each deficit exactly once. Spend on mandatory uses first.
        // A unit selected as unavailable gets the gap before one provisionally
        // backed by a bin. Conversions and family variants may cover the rest.
        if(!gaps.isEmpty())for(boolean unavailable:new boolean[]{true,false})for(var choice:choices) {
            var cell=choice.cell();
            var unit=choice.unit();
            if((unit.source()==FillSupply.Source.MISSING)!=unavailable)continue;
            int count=gaps.getOrDefault(unit.item(),0);
            if(count>0)gaps.put(unit.item(),count-1);
            String kind=BuriedFillMaterials.materialLabel(level,settlement,cell.project(),cell.step(),unit.item());
            demand.computeIfAbsent(kind,k->new Demand()).add(1,count>0?1:0,List.of(cell.location()));
        }
        gaps.values().removeIf(n->n<=0);
        var remaining=PrimaryMaterials.display(gaps,combine);
        var display=PrimaryMaterials.display(rigid,combine);
        if(combine && locations.containsKey(Items.OAK_PLANKS))
            locations.computeIfAbsent(Items.OAK_LOG,k -> new LinkedHashSet<>()).addAll(locations.get(Items.OAK_PLANKS));
        for(var entry:display.entrySet().stream().sorted(Comparator.comparing(e->BuiltInRegistries.ITEM.getKey(e.getKey()).toString())).toList()){
            var item=entry.getKey();
            demand.computeIfAbsent(name(item),k->new Demand()).add(entry.getValue(),remaining.getOrDefault(item,0),
                    locations.getOrDefault(item,new LinkedHashSet<>()));
        }
        var rows=new ArrayList<String>();
        demand.forEach((kind,need)->{if(need.missing>0)rows.add(need.line(kind));});
        var lines=new ArrayList<String>();
        lines.add("—— 工程缺料 ——");
        if (settlement.pendingRefunds()>0) lines.add("尚有 "+settlement.pendingRefunds()+" 批工程余料待退回 · "+settlement.refundSummary());
        if(waiting>0)lines.add("临时支撑缺料，"+waiting+" 名工人等待。");
        if(rows.isEmpty())lines.add("已加载工程暂无建材缺口。");
        else {
            lines.add("只计已加载工程。已扣除各工地已付材料和可用公共库存。");
            // Pack related rows under the existing report packet's bounded line count.
            for(int i=0;i<rows.size();i+=3)lines.add(String.join("\n",rows.subList(i,Math.min(i+3,rows.size()))));
        }
        return lines;
    }
    private static void add(Map<Item,Integer> need,Map<Item,LinkedHashSet<String>> sites,Item item,String site) {
        add(need,sites,item,1,site);
    }
    private static void add(Map<Item,Integer> need,Map<Item,LinkedHashSet<String>> sites,Item item,int count,String site) {
        need.merge(item,count,Integer::sum);sites.computeIfAbsent(item,k->new LinkedHashSet<>()).add(site);
    }
}
