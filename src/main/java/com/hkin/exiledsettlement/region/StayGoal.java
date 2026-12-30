package com.hkin.exiledsettlement.region;

import com.hkin.exiledsettlement.blueprint.BlueprintTemplates;
import com.hkin.exiledsettlement.building.BuildingRecord;
import com.hkin.exiledsettlement.citizen.CitizenWorkService;
import com.hkin.exiledsettlement.citizen.PasturePairApproachGoal;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.goal.EatBlockGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import java.util.*;

import static com.hkin.exiledsettlement.region.PastureResidentService.inside;

/** One controller per registered animal. No random stroll, temptation, parent
 * following or panic goal can select a route through an open pasture gate. */
final class StayGoal extends Goal {
    final ServerLevel level;
    final SettlementRecord settlement;
    final BuildingRecord building;
    final Animal animal;
    private final EatBlockGoal graze;
    private final List<BlockPos> gates;
    private long nextWalk, nextPair, nextReturn;
    private Animal mate;
    private int courtship;
    boolean running;

    StayGoal(ServerLevel level, SettlementRecord settlement, BuildingRecord building, Animal animal) {
        this.level = level;
        this.settlement = settlement;
        this.building = building;
        this.animal = animal;
        gates = BlueprintTemplates.entrancesForBuilding(building).stream().map(e -> e.position()).toList();
        graze = animal instanceof Sheep ? animal.goalSelector.getAvailableGoals().stream()
                .map(w -> w.getGoal()).filter(EatBlockGoal.class::isInstance)
                .map(EatBlockGoal.class::cast).findFirst().orElse(null) : null;
        setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override public boolean canUse() {
        return animal.isAlive() && !animal.isRemoved() && !animal.isNoAi()
                && !animal.isLeashed() && !animal.isPassenger() && !animal.isVehicle()
                && !(animal instanceof TamableAnimal tame && tame.isTame())
                && !PastureGroundSafety.active(building.region())
                && building.active() && settlement.building(building.id()) == building;
    }

    @Override public boolean canContinueToUse() { return canUse(); }

    @Override public void start() {
        running = true;
        animal.getNavigation().stop();
        nextWalk = level.getGameTime() + animal.getRandom().nextInt(100);
    }

    @Override public void stop() {
        running = false;
        if (graze != null) graze.stop();
        animal.getNavigation().stop();
        mate = null;
        courtship = 0;
    }

    // Clip only the forbidden component of a proposed step. No position writes.
    // Check intermediate columns as well as the endpoint of a hard shove.
    Vec3 constrain(Vec3 step) {
        var box = animal.getBoundingBox();
        if (building.region() == null && building.productionSite() == null) {
            // Clamp the whole body, allowing a straddling animal to move inward.
            var land = building.workingLand();
            if (!land.inside(animal.blockPosition())) return step;
            double x = clip(step.x, land.min().getX() + 1 - box.minX, land.max().getX() - box.maxX);
            double z = clip(step.z, land.min().getZ() + 1 - box.minZ, land.max().getZ() - box.maxZ);
            return step.x == x && step.z == z ? step : new Vec3(x, step.y, z);
        }
        int y = animal.getBlockY();
        if (!fits(box.minX, box.maxX, box.minZ, box.maxZ, y)) return step;
        int count = Math.max(1, (int)Math.ceil(Math.max(Math.abs(step.x), Math.abs(step.z)) * 2));
        double x = 0, z = 0;
        for (int i = 1; i <= count; i++) {
            double dx = step.x * i / count, dz = step.z * i / count;
            if (!fits(box.minX + dx, box.maxX + dx, box.minZ + z, box.maxZ + z, y)
                    || !fits(box.minX + x, box.maxX + x, box.minZ + dz, box.maxZ + dz, y)
                    || !fits(box.minX + dx, box.maxX + dx, box.minZ + dz, box.maxZ + dz, y)) {
                if (fits(box.minX + dx, box.maxX + dx, box.minZ + z, box.maxZ + z, y)) x = dx;
                else if (fits(box.minX + x, box.maxX + x, box.minZ + dz, box.maxZ + dz, y)) z = dz;
                return new Vec3(x, step.y, z);
            }
            x = dx;
            z = dz;
        }
        return step;
    }

    private static double clip(double step, double low, double high) {
        return step < 0 ? Math.max(step, Math.min(low, 0)) : Math.min(step, Math.max(high, 0));
    }

    private boolean fits(double left, double right, double near, double far, int y) {
        return inside(building, BlockPos.containing(left,y,near)) && inside(building, BlockPos.containing(right,y,near))
                && inside(building, BlockPos.containing(left,y,far)) && inside(building, BlockPos.containing(right,y,far));
    }

    @Override public void tick() {
        long now = level.getGameTime();
        var here = animal.blockPosition();
        if (!inside(building, here)) {
            // Historic escapes can try the actual entrance. No extra search
            // territory and no teleportation if a closed fence blocks the way.
            if (now >= nextReturn && animal.getNavigation().isDone()) {
                nextReturn = now + 160;
                var target = CitizenWorkService.pastureCaptureDestination(level, building, here);
                if (target != null && level.hasChunkAt(target)) {
                    PastureResidentService.pathRequests++;
                    animal.getNavigation().moveTo(target.getX()+.5, target.getY(), target.getZ()+.5, 1.0);
                }
            }
            return;
        }
        if (graze != null && graze.canContinueToUse()) { graze.tick(); return; }
        if (animal.isInLove()) {
            court(now);
            return;
        }
        mate = null;
        courtship = 0;
        var partner = PasturePairApproachGoal.guidedPartner(animal);
        if (partner != null) {
            if (now >= nextPair) { walk(partner.blockPosition(), 1.0); nextPair = now + 20; }
            return;
        }
        if (!animal.getNavigation().isDone()) return;
        if (graze != null && graze.canUse()) { graze.start(); return; }
        if (now < nextWalk) return;
        nextWalk = now + 80 + animal.getRandom().nextInt(121);
        BlockPos target = null;
        for (int i = 0; i < 12; i++) {
            var at = here.offset(animal.getRandom().nextInt(9)-4, 0, animal.getRandom().nextInt(9)-4);
            if (here.equals(at) || !inside(building, at) || !level.isPositionEntityTicking(at)
                    || !level.getFluidState(at).isEmpty() || !level.getBlockState(at).getCollisionShape(level,at).isEmpty()
                    || gates.stream().anyMatch(g -> g.distSqr(at) <= 2)) continue;
            target = at;
            if (!(animal instanceof Sheep) || level.getBlockState(at.below()).is(Blocks.GRASS_BLOCK)) break;
        }
        if (target != null) walk(target, .85);
    }

    private void walk(BlockPos target, double speed) {
        if (!inside(building,target) || !level.isPositionEntityTicking(target)) return;
        PastureResidentService.pathRequests++;
        var path = animal.getNavigation().createPath(target, 0);
        if (path == null || !path.canReach()) return;
        for (int i = path.getNextNodeIndex(); i < path.getNodeCount(); i++) {
            var at = path.getNodePos(i);
            if (!inside(building,at) || !level.isPositionEntityTicking(at)) return;
        }
        animal.getNavigation().moveTo(path, speed);
    }

    private boolean match(Animal other) {
        return other != animal && other.isAlive() && !other.isLeashed() && !other.isPassenger()
                && animal.canMate(other) && PastureResidentService.ownedBy(settlement, building, other)
                && inside(building, other.blockPosition());
    }

    private void court(long now) {
        if (mate == null || !match(mate)) {
            mate = null;
            courtship = 0;
            if (now < nextPair) return;
            nextPair = now + 20;
            mate = level.getEntitiesOfClass(Animal.class, animal.getBoundingBox().inflate(8), this::match)
                    .stream().min(Comparator.comparingDouble(other -> animal.distanceToSqr(other))).orElse(null);
            if (mate == null) { animal.getNavigation().stop(); return; }
        }
        animal.getLookControl().setLookAt(mate, 10, animal.getMaxHeadXRot());
        if (animal.distanceToSqr(mate) >= 9 || !animal.hasLineOfSight(mate)) {
            if (now >= nextPair) { walk(mate.blockPosition(), 1.0); nextPair = now + 20; }
            return;
        }
        animal.getNavigation().stop();
        if (++courtship >= adjustedTickDelay(60)) {
            animal.spawnChildFromBreeding(level, mate);
            mate = null;
            courtship = 0;
        }
    }
}
