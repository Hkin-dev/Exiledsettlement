package com.hkin.exiledsettlement.blueprint;

import com.hkin.exiledsettlement.citizen.CitizenRecord;
import com.hkin.exiledsettlement.citizen.SettlementCitizenEntity;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.citizen.CitizenInteractionService;
import com.hkin.exiledsettlement.citizen.CitizenProjectionService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.phys.AABB;

/** Keep a way out while the excavation is being lined from the bottom up. */
public final class ExcavationAccess {
    private ExcavationAccess() {}

    private static boolean excavated(BlueprintRecord site,BuildingBlueprintTemplate plan) {
        return site.customTemplate()==null && site.terrainProject()==null
                && plan.minCorner().getY()<plan.anchor().getY()-1;
    }

    static boolean floor(BlueprintRecord site, BuildingBlueprintTemplate plan, BlueprintPlacement cell) {
        return excavated(site,plan)
                && cell.position().getY()==plan.minCorner().getY()
                && cell.mode().isFinalStructure() && !cell.state().isAir();
    }

    static boolean wouldSealFloor(ServerLevel level, BlueprintRecord site, BuildingBlueprintTemplate plan,
                                  BlueprintPlacement cell) {
        if (!excavated(site,plan)
                || cell.position().getY()!=plan.minCorner().getY()+1 || cell.state().isAir()) return false;
        var below=cell.position().below();
        var base=plan.placementAt(below);
        return base!=null && floor(site,plan,base) && level.getBlockState(below).isAir()
                && !level.getEntitiesOfClass(LivingEntity.class,new AABB(below),
                    e -> e.isAlive() && !e.isSpectator()).isEmpty();
    }

    /** Admission and recovery use the same route. A body can be in a future
     * corner with both its feet and head inside the order. Reserving only
     * the head cell beside it would leave no room to turn or step down. */
    private record Exit(SettlementCitizenEntity resident, ExcavationRoute.Path path) {}

    private static Exit exitFor(ServerLevel level, SettlementRecord town, BlueprintRecord site,
                                BuildingBlueprintTemplate plan, BlueprintPlacement cell) {
        var at=cell.position();
        if (!excavated(site,plan) || at.getY()>=plan.anchor().getY()
                || !cell.state().isCollisionShapeFullBlock(level,at) || !level.getBlockState(at).isAir()) return null;
        var area=new AABB(at).inflate(ExcavationRoute.MAX_STEPS,0,ExcavationRoute.MAX_STEPS);
        for (var resident:level.getEntitiesOfClass(SettlementCitizenEntity.class,area)) {
            if (!belongsTo(town,resident)) continue;
            var feet=resident.blockPosition();
            var head=feet.above();
            if (at.getY()!=head.getY() && at.getY()!=feet.getY()
                    || feet.atY(at.getY()).distManhattan(at)>ExcavationRoute.MAX_STEPS) continue;
            var roof=plan.placementAt(head);
            if (roof==null || !roof.state().isCollisionShapeFullBlock(level,head)
                    || !ConstructionOccupancy.intersects(level,plan,roof,resident.getBoundingBox())) continue;
            var path=ExcavationRoute.find(level,town,site,plan,resident);
            if (path!=null && (path.uses(at) || ConstructionOccupancy.intersects(level,plan,cell,resident.getBoundingBox())))
                return new Exit(resident,path);
        }
        return null;
    }

    private static boolean belongsTo(SettlementRecord town, SettlementCitizenEntity resident) {
        if (!resident.isAlive() || !town.id().equals(CitizenProjectionService.settlementId(resident))) return false;
        var c=town.citizen(CitizenProjectionService.citizenId(resident));
        return c!=null && c.alive();
    }

    static boolean keepStepOpen(ServerLevel level, SettlementRecord town, BlueprintRecord site,
                                BuildingBlueprintTemplate plan, BlueprintPlacement cell) {
        return exitFor(level,town,site,plan,cell)!=null;
    }

    /** One paid work action can recover at most one piece. Walking always uses
     * the resident's normal movement controller and its live collision checks.
     * Each removed position remains pending, with its actual drop held on site. */
    static boolean leaveLedge(ServerLevel level,SettlementRecord town,BlueprintRecord site,
                              BuildingBlueprintTemplate plan,BlueprintPlacement cell,
                              CitizenRecord worker,SettlementCitizenEntity actor) {
        var exit=exitFor(level,town,site,plan,cell);
        if (exit==null) return false;
        var resident=exit.resident;
        if (!resident.onGround() || resident.isSleeping() || resident.isDefending() || resident.isPassenger()
                || resident.isInWater() || resident.hasActiveConstructionMovement()
                || resident.isConstructionAccessRetreating() || CitizenInteractionService.held(resident)) return false;
        var barrier=exit.path.obstacle(level);
        if (barrier==null) return exit.path.walk(resident);
        return TemporaryPassage.removeOne(level,town,site,plan,barrier,worker,actor);
    }

    /** Wild animals in an unfinished wall can stand still indefinitely when no
     * player is around. Ask their normal navigator to walk onto the built
     * chamber floor. This never moves or leashes an entity directly. */
    public static void requestExit(ServerLevel level, SettlementRecord town, BlueprintRecord site,
                                   BlueprintPlacement cell) {
        var plan=BlueprintTemplates.create(site);
        if (!excavated(site,plan) || cell.position().getY()>=site.anchor().getY()) return;
        for (var animal : level.getEntitiesOfClass(Animal.class,new AABB(cell.position()))) {
            if (!ConstructionAccess.canWalk(animal)
                    || !animal.getNavigation().isDone()) continue;
            var places=new java.util.LinkedHashSet<net.minecraft.core.BlockPos>();
            var foot=animal.blockPosition();
            for (int r=1;r<=4;r++) for (var side : Direction.Plane.HORIZONTAL) {
                var at=foot.relative(side,r);
                var goal=plan.placementAt(at);
                if (goal==null || !goal.state().isAir() || !level.hasChunkAt(at)
                        || !town.contains(at) || town.community().danger(at)
                        || !level.getBlockState(at).isAir() || !level.getBlockState(at.below()).isFaceSturdy(level,at.below(),Direction.UP)) continue;
                var dest=animal.getBoundingBox().move(at.getX()+.5-animal.getX(),at.getY()-animal.getY(),at.getZ()+.5-animal.getZ());
                if (level.noCollision(animal,dest) && !ConstructionOccupancy.intersects(level,plan,cell,dest)) places.add(at);
            }
            ConstructionAccess.navigate(level,town,animal,places);
        }
    }

    // A resumed order can have closed the space for one last floor cell.
    // Restore its headroom through the same recoverable-material transaction
    // used by above-ground openings. The original paid wall remains pending.
    static boolean clearHeadroom(ServerLevel level,SettlementRecord town,BlueprintRecord site,
                                 BuildingBlueprintTemplate plan,BlueprintPlacement cell,
                                 CitizenRecord worker,SettlementCitizenEntity actor) {
        var at=cell.position();
        if (!floor(site,plan,cell) || !level.getBlockState(at).isAir()) return false;
        var occupants=ConstructionAccess.occupants(level,new AABB(at));
        if (occupants.isEmpty() || occupants.stream().anyMatch(a->!ConstructionAccess.canWalk(a))) return false;
        return TemporaryPassage.removeOne(level,town,site,plan,at.above(),worker,actor);
    }
}
