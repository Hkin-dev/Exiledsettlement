package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.BlueprintRecord;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.terrain.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;

/**
 * A resident in a closed hollow can sometimes reach an approved column
 * only after the crew working on the bank has raised its base. Coordinate
 * the two halves of that one job. The request is transient, the earthwork,
 * actual payments and actual support blocks survive a reload as usual.
 * No authority to dig, build a new column, or issue construction stock.
 */
public final class RescueAccess {
    private RescueAccess() {}
    private record Request(UUID resident, BlockPos boarding, long until) {}
    private static final Map<SettlementRecord, Map<UUID,Request>> requests=new WeakHashMap<>();

    private static Request active(ServerLevel level,SettlementRecord town,BlueprintRecord site) {
        var tasks=requests.get(town);
        if(tasks==null)return null;
        var ticket=tasks.get(site.id());
        if(ticket==null)return null;
        var c=town.citizen(ticket.resident());
        var p=site.terrainProject();
        if(c!=null && c.canWork() && c.nutrition()<=45 && level.getGameTime()<=ticket.until()
                && p!=null && !p.cancelled && !p.completed && !p.heightSuperseded
                && !site.cancellationQueued() && PublicWorkAreas.unattended(town,site)
                && TerrainService.allowed(town,site) && !town.terrain().publicPaused
                && c.lastPosition()!=null && c.lastPosition().distSqr(ticket.boarding())<=16*16)return ticket;
        tasks.remove(site.id());
        return null;
    }
    public static boolean assisting(ServerLevel level,SettlementRecord town,BlueprintRecord site){
        return active(level,town,site)!=null;
    }
    private static boolean column(Request ticket,BlockPos pos) {
        return ticket!=null && pos.getX()==ticket.boarding().getX() && pos.getZ()==ticket.boarding().getZ();
    }
    /** As for personal access work, finish this supported column
     * before unrelated rows. Never skip a lower step in the column. */
    public static boolean support(ServerLevel level, SettlementRecord town,BlueprintRecord site,TerrainProject.Step step){
        var ticket=active(level,town,site);
        return column(ticket,step.position()) && step.position().getY()<ticket.boarding().getY()
                && FoundationPlacement.applies(site.terrainProject(),step);
    }
    /** Leave the boarding step for the resident's PublicRescueLift. */
    public static boolean holding(ServerLevel level, SettlementRecord town,BlueprintRecord site,BlockPos at){
        var ticket=active(level,town,site);
        return column(ticket,at) && at.getY()>=ticket.boarding().getY();
    }

    static boolean request(ServerLevel level, SettlementRecord town, CitizenRecord c, SettlementCitizenEntity actor,
                           Collection<BlockPos> floor) {
        if(!town.autonomous() || !town.terrain().enabled || town.terrain().publicPaused
                || town.community().emergencySupply() || floor.isEmpty() || c.nutrition()>45)return false;
        for(var here:floor)for(var d:Direction.Plane.HORIZONTAL){
            var boarding=here.relative(d);
            if(!level.isPositionEntityTicking(boarding) || !town.contains(boarding)
                    || !level.getBlockState(boarding.below()).isAir())continue;
            for(var project:town.terrain().projectsAt(boarding)){
                var site=town.blueprint(project.id);
                if(site==null || site.terrainProject()!=project || project.regionOwner!=null || project.cancelled
                        || project.heightSuperseded || project.completed || site.cancellationQueued()
                        || !PublicWorkAreas.unattended(town,site) || !TerrainService.allowed(town,site))continue;
                var old=active(level,town,site);
                if(old!=null && !old.resident().equals(c.id()))continue;
                if(!suitable(level,town,c,actor,boarding,site))continue;
                var tasks=requests.computeIfAbsent(town,k->new HashMap<>());
                tasks.values().removeIf(v->v.resident().equals(c.id()));
                tasks.put(site.id(),new Request(c.id(),boarding.immutable(),level.getGameTime()+1200));
                if(old==null)TerrainLayerService.invalidate(town);
                return true;
            }
        }
        return false;
    }

    private static boolean suitable(ServerLevel level, SettlementRecord town,CitizenRecord c,
                                    SettlementCitizenEntity actor,BlockPos boarding,BlueprintRecord site) {
        var p=site.terrainProject();
        var bottom=boarding;
        while(level.getBlockState(bottom.below()).isAir()){
            if(boarding.getY()-bottom.getY()>=PitEscapeService.RESERVE)return false;
            bottom=bottom.below();
        }
        if(!TerrainSurface.bearing(level,bottom.below()))return false;
        int top=Math.min(p.anchor.getY()-1,boarding.getY()+PitEscapeService.RESERVE-1);
        for(int y=bottom.getY();y<=top;y++){
            var at=bottom.atY(y);
            if(!PublicRescueLift.clearable(level.getBlockState(at)) || !PitEscapeService.supportSite(level,town,at,p))
                return false;
            if(y<boarding.getY())continue;
            if(!PublicRescueLift.clearable(level.getBlockState(at.above()))
                    || !PublicRescueLift.clearable(level.getBlockState(at.above(2)))
                    || !PublicRescueLift.clearable(level.getBlockState(at.above(3))))return false;
            for(var d:Direction.Plane.HORIZONTAL){
                var exit=at.above(2).relative(d);
                if(!PitEscapeService.dryStanding(level,town,actor,exit)
                        || !PitEscapeService.rescueBank(level,town,actor,boarding,exit))continue;
                if(!WorkerAccessService.fundedColumn(level,town,site,bottom,y))return false;
                if(RescueJourney.escape(level,town,actor,exit)==SupplyPassage.Result.REACHED)return true;
            }
        }
        return false;
    }
}
