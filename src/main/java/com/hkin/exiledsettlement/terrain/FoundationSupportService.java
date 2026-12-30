package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.citizen.WorkTaskService;
import com.hkin.exiledsettlement.citizen.TreeSurvey;
import com.hkin.exiledsettlement.citizen.ResidentTreeFelling;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import java.util.*;

/** Resolve both ends of a surveyed column before selecting its next layer.
 * A cut depends on the tree it supports. A fill depends on a solid base. */
public final class FoundationSupportService {
    private static final Map<TerrainProject,Long> CHECKED=new WeakHashMap<>();
    public static void review(ServerLevel l,SettlementRecord s,BlueprintRecord site){
        var p=site.terrainProject();
        if(p==null || p.cancelled || p.heightSuperseded || p.bridge || p.roadReclaim || p.areaClearance)return;
        var parents=p.dependencies.stream().map(s::blueprint).filter(b->WorkTaskService.building(s,b)).toList();
        if(parents.isEmpty() && !p.publicGround && !p.road)return;
        long now=l.getGameTime();var checked=CHECKED.get(p);if(checked!=null && now-checked>=0 && now-checked<20)return;CHECKED.put(p,now);
        var extra=new ArrayList<TerrainProject.Step>();
        if(p.road || p.publicGround) roots(l, s, site, extra);
        var bottoms=new HashMap<Long,TerrainProject.Step>();
        for(int i=0;i<p.steps.size();i++){
            var step=p.steps.get(i);if(p.abandoned.get(i) || !step.fill()
                    || !step.target().is(Blocks.COBBLESTONE) && !step.target().is(Blocks.DIRT)
                    || parents.stream().noneMatch(b->WorkTaskService.essential(s,p,b,step.position()))
                        && !(p.publicGround && p.groundSurfaces.stream().anyMatch(at->at.getX()==step.position().getX()
                                && at.getZ()==step.position().getZ() && at.getY()>=step.position().getY()))
                        && !(p.road && s.autoRoads().routes.values().stream().anyMatch(route->!route.suppressed
                                && p.dependencies.contains(route.id) && route.cells.stream().anyMatch(at->at.getX()==step.position().getX()
                                        && at.getZ()==step.position().getZ() && at.getY()>=step.position().getY()))))continue;
            var finalGoal=p.template().placementAt(step.position());if(finalGoal==null || finalGoal.state().isAir())continue;
            long column=new BlockPos(step.position().getX(),0,step.position().getZ()).asLong();var old=bottoms.get(column);
            if(old==null || step.position().getY()<old.position().getY())bottoms.put(column,step);
        }
        for(var bottom:bottoms.values()){
            var at=bottom.position().below();if(!l.hasChunkAt(at) || FarmEarthworkPlan.support(l,at))continue;
            var gap=new ArrayList<TerrainProject.Step>();boolean supported=false;
            // Only a bounded air gap in this same registered foundation column.
            // Fluids, occupied ordinary solids and protected objects stop review.
            for(int depth=0;depth<16 && !l.isOutsideBuildHeight(at) && l.hasChunkAt(at);depth++,at=at.below()){
                if(FarmEarthworkPlan.support(l,at)){supported=true;break;}
                if(!l.getBlockState(at).isAir() || !p.indices(at).isEmpty()
                        || !TerrainService.guard(l,s,site,new TerrainProject.Step(at,Blocks.COBBLESTONE.defaultBlockState(),l.getBlockState(at))).isEmpty())break;
                gap.add(new TerrainProject.Step(at,Blocks.COBBLESTONE.defaultBlockState(),l.getBlockState(at)));
            }
            if(supported)extra.addAll(gap);
        }
        if(!extra.isEmpty()){p.appendFoundationSupport(extra);TerrainLayerService.invalidate(s);SettlementSavedData.get(l).touch();}
    }
    /** A tree can start *above* the clearance envelope. Only its own
     * column may request this prerequisite. It belongs to the original
     * work group, has no fill price, and the original soil stays pending.
     * A second column of a large tree can name the same object. Normal
     * whole-tree claims and live checks serialize its one physical cut. */
    private static void roots(ServerLevel level, SettlementRecord town, BlueprintRecord site,
                              List<TerrainProject.Step> extra) {
        var project = site.terrainProject();
        for (int i=project.cursor; i<project.steps.size(); i++) {
            var step=project.steps.get(i);
            if (step.fill() || project.finished.get(i) || project.abandoned.get(i)) continue;
            var soil=step.position();
            if (!level.hasChunkAt(soil)) continue;
            var stem=soil.above();
            if (!project.indices(stem).isEmpty()) continue;
            var tree=TreeSurvey.supportedTree(level,soil,level.getBlockState(soil));
            if (tree==null || !ResidentTreeFelling.plannable(level,town,tree)
                    || !TerrainService.guard(level,town,site,step).equals("CLEARANCE_REQUIRED")) continue;
            if (town.terrain().projectsAt(stem).stream().anyMatch(other -> other.pendingAt(stem))) continue;
            var cut=new TerrainProject.Step(stem,Blocks.AIR.defaultBlockState(),tree.parts().get(stem));
            if (TerrainService.guard(level,town,site,cut).isEmpty()) extra.add(cut);
        }
    }
    private FoundationSupportService(){}
}
