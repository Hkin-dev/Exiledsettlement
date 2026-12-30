package com.hkin.exiledsettlement.blueprint;

import com.hkin.exiledsettlement.citizen.CitizenRecord;
import com.hkin.exiledsettlement.citizen.SettlementCitizenEntity;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import com.hkin.exiledsettlement.terrain.FoundationPlacement;
import com.hkin.exiledsettlement.terrain.TerrainProject;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.phys.AABB;
import java.util.List;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Keep an unfinished room open until its occupants have a way out.
 * A refused operation goes back through normal, paid restoration first.
 * No occupant or world object is retained by a pending access decision.
 */
public final class ConstructionAnimalSafety {
    private ConstructionAnimalSafety() {}
    // A live animal can need an attending worker before a step becomes
    // clear. Dispatch can include this prerequisite. Payment and terrain
    // changes always require an independent, strictly vacant guard.
    public static final String YIELD="WILDLIFE_CLEARANCE_REQUIRED";
    private static final Map<Animal,Long> RETRY=new WeakHashMap<>();

    public static boolean dispatchable(String guard) {
        return guard.isEmpty() || YIELD.equals(guard);
    }

    private static AABB space(TerrainProject.Step step) {
        return new AABB(step.fill()?step.position():step.position().above());
    }

    private static List<Animal> affected(ServerLevel level,TerrainProject.Step step) {
        // A dig can remove support below feet even if a low path has
        // recessed them into the cell. A fill owns its actual block.
        if(step.fill())return ConstructionAccess.occupants(level,space(step));
        var at=step.position();
        return level.getEntitiesOfClass(Animal.class,new AABB(at).inflate(1,2,1),
                a->a.isAlive() && !a.isSpectator() && (a.blockPosition().below().equals(at)
                    || a.getBoundingBox().intersects(space(step))));
    }

    private static boolean movable(ServerLevel level,SettlementRecord town,Animal animal) {
        return ConstructionAccess.canWalk(animal) && !animal.isOnFire() && animal.hurtTime==0
                && !animal.isInLove() && !town.community().danger(animal.blockPosition())
                && town.contains(animal.blockPosition())
                && level.getGameTime()>=RETRY.getOrDefault(animal,0L);
    }

    public static String ground(ServerLevel level,SettlementRecord town,TerrainProject project,
                                TerrainProject.Step step,boolean region) {
        boolean request=false;
        for(var animal:affected(level,step)){
            if(!region && FoundationPlacement.publicLift(town,project,step)
                    && FoundationPlacement.liftable(level,step.position(),animal))continue;
            // Pasture transfer and excavation of a room have their own
            // safety plans. A worker may only ask unowned wildlife on an
            // outdoor work front to walk. Any protected occupant wins.
            if(region || project==null || project.regionOwner!=null || project.escapeFor!=null
                    || !(project.playerBridge!=null || project.road || project.publicGround)
                    || !movable(level,town,animal))return "ANIMAL_GROUND_OCCUPIED";
            request=true;
        }
        return request?YIELD:"";
    }

    public enum Space { OPEN, WALKING, WAIT }

    /** Called after the worker has reached the work area for this cell.
     * Resolve the current step again, including the price and any new
     * ownership. A path request is never evidence the cell is empty. */
    public static Space prepare(ServerLevel level,SettlementRecord town,BlueprintRecord site,BlockPos target) {
        if(site==null || site.terrainProject()==null || target==null
                || ConstructionAccess.occupants(level,new AABB(target).expandTowards(0,1,0)).isEmpty())return Space.OPEN;
        var project=site.terrainProject();
        if(site.cancellationQueued() || project.cancelled || project.completed || project.heightSuperseded
                || !com.hkin.exiledsettlement.terrain.TerrainService.allowed(town,site))return Space.WAIT;
        var pending=com.hkin.exiledsettlement.terrain.TerrainService.at(level,site,target);
        if(pending==null)return Space.WAIT;
        var step=project.steps.get(-pending.index()-1);
        var reason=com.hkin.exiledsettlement.terrain.TerrainService.guard(level,town,site,step);
        if(reason.isEmpty())return Space.OPEN;
        if(!YIELD.equals(reason) || step.fill()
                && !com.hkin.exiledsettlement.terrain.FillSupply.canFund(level,town,site,step))return Space.WAIT;
        return makeRoom(level,town,project,step)?Space.WALKING:Space.WAIT;
    }

    private static boolean makeRoom(ServerLevel level,SettlementRecord town,TerrainProject project,TerrainProject.Step step) {
        var group=affected(level,step);
        if(group.isEmpty() || group.stream().anyMatch(a->!movable(level,town,a)))return false;
        var room=space(step).inflate(.5,1,.5);
        for(var animal:group){
            if(FoundationPlacement.publicLift(town,project,step)
                    && FoundationPlacement.liftable(level,step.position(),animal))continue;
            if(!animal.getNavigation().isDone() || ConstructionAccess.walkOut(level,town,room,animal))return true;
            RETRY.put(animal,level.getGameTime()+200);
            return false;
        }
        return false;
    }

    private static final Map<BlueprintRecord, Wait> WAITING=new WeakHashMap<>();
    private static final class Wait {
        long nextWalk, nextSurvey, retryAfter;
        int failedWalks;
        UUID occupant;
        TemporaryPassage.Opening opening;
        BlockPos refused;
        boolean restoring;
        UUID triedFor;
        final Set<TemporaryPassage.Opening> tried=new HashSet<>();

        void restore() {
            restoring=true;
            if (!occupant.equals(triedFor)) tried.clear();
            triedFor=occupant;
            tried.add(opening);
        }
    }

    static boolean waitForExit(ServerLevel level,SettlementRecord town,BlueprintRecord site,
                               BuildingBlueprintTemplate plan,BlueprintPlacement next) {
        if (!town.autonomous() || !site.primaryMaterials() || site.terrainProject()!=null
                || site.customTemplate()!=null || !site.materials().ordered()
                || !next.mode().isFinalStructure() || next.state().isAir()) return false;
        // Open fields are not enclosed rooms. Check the actual obstruction
        // there; underground work also keeps a path across its bottom course.
        int floor=plan.anchor().getY();
        if (ExcavationAccess.keepStepOpen(level,town,site,plan,next)) return true;
        if (next.position().getY()<floor-1) return false;
        if ((site.type().isDynamicArea() || next.position().getY()<floor)
                && !ConstructionOccupancy.occupied(level,plan,next,null)) return false;
        if (!ConstructionAccess.loaded(level,plan.minCorner(),plan.maxCorner())) return true;
        var saved=site.passage();
        if (saved!=null && (!saved.inPlan(plan) || saved.restored(level,plan))) site.setPassage(null);
        var room=ConstructionAccess.groundFloor(plan).deflate(.7,0,.7);
        var animals=ConstructionAccess.occupants(level,room);
        if (animals.stream().noneMatch(ConstructionAccess::wildlife)) {
            WAITING.remove(site);
            return false;
        }
        var wait=WAITING.computeIfAbsent(site,k->new Wait());
        if (wait.opening==null) wait.opening=site.passage();
        if (wait.restoring) {
            // Close this route through the normal paid work queue before a
            // different animal or a different route can request another cut.
            if (!wait.opening.restored(level,plan)) return !wait.opening.cells().contains(next.position());
            wait.opening=null;
            wait.restoring=false;
            wait.failedWalks=0;
        }
        if (wait.refused!=null && wait.opening.cells().contains(next.position())) return false;
        long now=level.getGameTime();
        if (now<wait.nextWalk) return true;
        wait.nextWalk=now+40;
        var prior=wait.occupant;
        wait.occupant=null;
        boolean moving=false;
        for (var animal:animals) {
            if (!ConstructionAccess.canWalk(animal)) continue;
            if (!animal.getNavigation().isDone() || ConstructionAccess.walkOut(level,town,room,animal))
                moving=true;
            else if (wait.occupant==null) wait.occupant=animal.getUUID();
        }
        // Count actual unsuccessful route searches, not the time spent
        // unloaded. Find a route through a wall only for a previously closed
        // room with no player-owned, named, leashed or penned animals in it.
        if (wait.occupant==null || animals.stream().anyMatch(a -> !ConstructionAccess.wildlife(a))
                || moving && wait.opening!=null && wait.opening.closed(level)==0) {
            wait.failedWalks=0;
            return true;
        }
        wait.failedWalks=wait.occupant.equals(prior)?wait.failedWalks+1:1;
        // The placement's price is currently held outside the site stock.
        // Do not choose or price a replacement route inside this transaction.
        return true;
    }

    public static boolean makePassage(ServerLevel level,SettlementRecord town,BlueprintRecord site,
                                       BlueprintPlacement cell,CitizenRecord worker,SettlementCitizenEntity actor) {
        if (!TemporaryPassage.eligible(town,site)) return false;
        var plan=BlueprintTemplates.create(site);
        if (ExcavationAccess.leaveLedge(level,town,site,plan,cell,worker,actor)) return true;
        if (ExcavationAccess.floor(site,plan,cell))
            return ExcavationAccess.clearHeadroom(level,town,site,plan,cell,worker,actor);
        var wait=WAITING.get(site);
        if (wait==null || wait.occupant==null || wait.failedWalks<10 || wait.restoring
                || site.type().isDynamicArea() || level.getGameTime()<wait.retryAfter) return false;
        if (!(level.getEntity(wait.occupant) instanceof net.minecraft.world.entity.animal.Animal a)
                || !ConstructionAccess.canWalk(a) || !a.getNavigation().isDone()
                || !ConstructionAccess.groundFloor(plan).intersects(a.getBoundingBox())) return false;
        // Called after the failed placement has returned all reserved goods.
        // Old saves without a stored passage can now recognize an existing
        // paid gap even when its last log was just held for this placement.
        long now=level.getGameTime();
        if (wait.opening==null) {
            if (now<wait.nextSurvey) return false;
            wait.nextSurvey=now+200;
            if (!wait.occupant.equals(wait.triedFor)) wait.tried.clear();
            wait.opening=TemporaryPassage.find(level,town,site,plan,a,wait.tried);
            if (wait.opening==null) {
                if (!wait.tried.isEmpty()) {
                    wait.tried.clear();
                    wait.nextSurvey=now+TemporaryPassage.RECHECK_TICKS;
                }
                return false;
            }
            if (wait.opening.closed(level)<wait.opening.cells().size()) {
                site.setPassage(wait.opening);
                if (wait.opening.closed(level)==0) {
                    wait.failedWalks=0;
                    return false;
                }
            }
        }
        var opening=wait.opening;
        if (!opening.viable(level,town,site,plan) || opening.closed(level)==0) {
            // Ten unsuccessful walks with an open passage can mean two
            // occupants are separated by furnishings. Restore before retrying.
            if (wait.refused==null) wait.restore();
            return false;
        }
        var next=opening.cells().stream().filter(p->!level.getBlockState(p).isAir()).findFirst().orElseThrow();
        if (wait.refused!=null) {
            if (opening.closed(level)!=opening.cells().size()) return false;
            next=wait.refused;
        }
        if (!TemporaryPassage.removeOne(level,town,site,plan,next,worker,actor)) {
            wait.refused=next;
            wait.retryAfter=level.getGameTime()+2400;
            return false;
        }
        site.setPassage(opening);
        if (opening.closed(level)==0) wait.failedWalks=0;
        wait.refused=null;
        return true;
    }
}
