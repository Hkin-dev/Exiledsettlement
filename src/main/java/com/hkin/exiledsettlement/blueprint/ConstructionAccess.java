package com.hkin.exiledsettlement.blueprint;

import com.hkin.exiledsettlement.region.PastureResidentService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * A clear footprint is a time-dependent condition, not a property of terrain.
 * Survey and work both use the same ownership, loading and walkability rules.
 * No positions, riders or leash relations are changed by the planner.
 */
public final class ConstructionAccess {
    private ConstructionAccess() {}

    public static boolean wildlife(Animal animal) {
        return PastureResidentService.eligibleForClaim(animal) && !animal.isPersistenceRequired()
                && !animal.isSpectator() && !(animal instanceof AbstractHorse horse && horse.isTamed());
    }

    static boolean canWalk(Animal animal) {
        return wildlife(animal) && !animal.isInWater() && animal.onGround()
                && animal.level() instanceof ServerLevel level && level.isPositionEntityTicking(animal.blockPosition());
    }

    static boolean loaded(ServerLevel level, BlockPos min, BlockPos max) {
        for (int x=min.getX()>>4; x<=max.getX()>>4; x++)
            for (int z=min.getZ()>>4; z<=max.getZ()>>4; z++)
                if (!level.areEntitiesLoaded(ChunkPos.asLong(x,z))) return false;
        return true;
    }

    static AABB groundFloor(BuildingBlueprintTemplate plan) {
        int y=plan.anchor().getY();
        return AABB.encapsulatingFullBlocks(plan.minCorner().atY(y-2),plan.maxCorner().atY(y+2));
    }

    static List<Animal> occupants(ServerLevel level, AABB room) {
        return level.getEntitiesOfClass(Animal.class,room,a -> a.isAlive() && !a.isSpectator());
    }

    private static final List<Direction> INFLOW = List.of(Direction.NORTH,Direction.SOUTH,
            Direction.WEST,Direction.EAST,Direction.UP);

    /** Survey the opening the workers will actually cut, before any goods
     * are withdrawn or animals are asked to move. Every removed block can
     * admit fluid from above or from a shared side, even when its final state
     * is a solid wall. An intact buffer, a diagonal or a pool below a solid
     * floor cannot drain into it. Use only already loaded neighbouring cells. */
    static Optional<BlueprintService.Admission> excavation(ServerLevel level, Set<BlockPos> cuts) {
        var adjacent=new BlockPos.MutableBlockPos();
        for (var at:cuts) {
            if (!level.hasChunkAt(at)) return Optional.of(BlueprintService.Admission.LOADING);
            if (!level.getFluidState(at).isEmpty()) return Optional.of(BlueprintService.Admission.UNSUITABLE);
            for (var side:INFLOW) {
                adjacent.setWithOffset(at,side);
                if (cuts.contains(adjacent) || level.isOutsideBuildHeight(adjacent)) continue;
                if (!level.hasChunkAt(adjacent)) return Optional.of(BlueprintService.Admission.LOADING);
                if (!level.getFluidState(adjacent).isEmpty()) return Optional.of(BlueprintService.Admission.UNSUITABLE);
            }
        }
        return Optional.empty();
    }

    /** An unowned animal can yield, but only to an otherwise valid, affordable site.
     * A claimed or protected occupant rules the plot out. A later pass must recheck
     * both the actual vacancy and the quote before money or a site changes hands. */
    static Optional<BlueprintService.Admission> inspect(ServerLevel level, SettlementRecord town,
                                               BuildingBlueprintTemplate plan, boolean affordable,boolean mayMove) {
        if (!loaded(level,plan.minCorner(),plan.maxCorner())) return Optional.of(BlueprintService.Admission.LOADING);
        var room=groundFloor(plan);
        var animals=occupants(level,room);
        if (animals.isEmpty()) return Optional.empty();
        if (animals.stream().anyMatch(a -> !wildlife(a))) return Optional.of(BlueprintService.Admission.UNSUITABLE);
        if (!affordable) return Optional.of(BlueprintService.Admission.SHORT);
        if (!mayMove) return Optional.of(BlueprintService.Admission.OCCUPIED);
        // Rotate bounded path searches so two animals with no route cannot starve the rest.
        int paths=0;
        int start=Math.floorMod(level.getGameTime()/40,animals.size());
        for (int i=0;i<animals.size();i++) {
            var a=animals.get((start+i)%animals.size());
            if (!canWalk(a) || !a.getNavigation().isDone()) continue;
            walkOut(level,town,room,a);
            if (++paths>=2) break;
        }
        return Optional.of(BlueprintService.Admission.OCCUPIED);
    }

    static boolean safe(ServerLevel level, SettlementRecord town, BlockPos p) {
        return level.hasChunkAt(p) && level.isPositionEntityTicking(p) && town.contains(p)
                && level.getWorldBorder().isWithinBounds(p) && !town.community().danger(p)
                && level.getFluidState(p).isEmpty() && level.getFluidState(p.below()).isEmpty()
                && !level.getBlockState(p.below()).is(Blocks.MAGMA_BLOCK)
                && !level.getBlockState(p.below()).is(Blocks.POWDER_SNOW);
    }

    /** Try feet near each edge, not an arbitrarily chosen point through a wall.
     * A multi-target vanilla path accounts for the actual animal's dimensions. */
    static boolean walkOut(ServerLevel level, SettlementRecord town, AABB room, Animal animal) {
        var goals=new LinkedHashSet<BlockPos>();
        double offset=(int)(animal.getBbWidth()+1)*0.5;
        var feet=animal.blockPosition();
        for (var d:Direction.Plane.HORIZONTAL) {
            int distance=switch (d) {
                case EAST -> (int)Math.ceil(room.maxX)-feet.getX();
                case WEST -> feet.getX()-(int)Math.floor(room.minX);
                case NORTH -> feet.getZ()-(int)Math.floor(room.minZ);
                default -> (int)Math.ceil(room.maxZ)-feet.getZ();
            };
            if (distance>16) continue;
            var edge=feet.relative(d,distance+2);
            for (int i=-3;i<=3;i++) {
                var column=edge.relative(d.getClockWise(),i);
                for (int y=3;y>=-3;y--) {
                    var at=column.above(y);
                    if (!safe(level,town,at) || !level.getBlockState(at.below()).isFaceSturdy(level,at.below(),Direction.UP)) continue;
                    var body=animal.getBoundingBox().move(at.getX()+offset-animal.getX(),
                            at.getY()-animal.getY(),at.getZ()+offset-animal.getZ());
                    if (room.intersects(body) || !level.noCollision(animal,body)) continue;
                    goals.add(at);
                    break;
                }
            }
        }
        return navigate(level,town,animal,goals);
    }

    static boolean navigate(ServerLevel level, SettlementRecord town, Animal animal, java.util.Set<BlockPos> goals) {
        if (goals.isEmpty() || !canWalk(animal) || !animal.getNavigation().isDone()) return false;
        var path=animal.getNavigation().createPath(goals,0);
        if (path==null || !path.canReach()) return false;
        for (int i=0;i<path.getNodeCount();i++) if (!safe(level,town,path.getNodePos(i))) return false;
        return animal.getNavigation().moveTo(path,1.0D);
    }
}
