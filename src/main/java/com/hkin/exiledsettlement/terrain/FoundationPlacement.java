package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.blueprint.ConstructionAccess;
import com.hkin.exiledsettlement.citizen.SettlementCitizenEntity;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;

/** Shared collision check and physical lift for a paid ground fill. */
public final class FoundationPlacement {
    private FoundationPlacement() { }

    // Neighbor shape updates can enqueue irreversible work, e.g. a dirt path
    // converting next tick even if the block covering it has been rolled back.
    // Use the same silent flags for staging and restoring a rejected ground fill.
    public static final int STAGED = Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;

    /** Only publish a stable full ground block after the event and debit succeed. */
    public static void publish(ServerLevel level, BlockPos at, BlockState before) {
        var target = level.getBlockState(at);
        lift(before,target,level,at);
        level.markAndNotifyBlock(at,level.getChunkAt(at),before,target,Block.UPDATE_ALL,Block.UPDATE_LIMIT);
    }

    public static boolean applies(TerrainProject project, TerrainProject.Step step) {
        return project != null && !project.bridge && !project.areaClearance && step.fill()
                && (step.target().is(Blocks.DIRT) || step.target().is(Blocks.COBBLESTONE));
    }

    /** A building's foundation or an explicit pit retains a local fill column
     * even if its owner uses a fixed template without a production region. */
    public static boolean localColumn(TerrainProject project) {
        return project!=null && !project.publicGround && !project.road && !project.bridge
                && !project.areaClearance && !project.roadReclaim && project.escapeFor==null
                && (project.pitFill || !project.explicit && !project.dependencies.isEmpty());
    }

    public static boolean ordinary(ServerLevel level, BlockPos at, BlockState state) {
        return !state.hasBlockEntity() && state.getFluidState().isEmpty()
                && state.getDestroySpeed(level, at) >= 0;
    }

    public static boolean replaces(ServerLevel level, TerrainProject project, TerrainProject.Step step) {
        return applies(project, step) && !(project.pitFill && PitFillSurface.vegetation(level.getBlockState(step.position())))
                && ordinary(level, step.position(), level.getBlockState(step.position()));
    }

    /** Defer an obsolete dig until its final fill succeeds; never credit work in advance. */
    public static boolean coveredDig(ServerLevel level, TerrainProject project, TerrainProject.Step step) {
        if (step.fill()) return false;
        var goal = project.template().placementAt(step.position());
        if (goal == null) return false;
        return replaces(level, project, new TerrainProject.Step(step.position(), goal.state(), step.original()));
    }

    public static boolean occupied(ServerLevel level, BlockPos at, boolean ignoreResidents) {
        return occupied(level,at,ignoreResidents,false);
    }

    /** A public foundation can raise a wild animal already standing on the
     * column, just like a mine floor. Pens, buildings and walls retain their
     * own clearance rules. This never moves an animal during planning. */
    public static boolean publicLift(SettlementRecord town, TerrainProject project, TerrainProject.Step step) {
        return town.autonomous() && town.terrain().enabled && !town.terrain().publicPaused
                && applies(project,step) && project.publicGround && !project.explicit && !project.pitFill
                && !project.road && !project.roadReclaim && project.escapeFor == null;
    }

    public static boolean liftable(ServerLevel level, BlockPos at, Animal animal) {
        if (!ConstructionAccess.wildlife(animal) || !animal.onGround() || animal.isInWater()
                || !level.isPositionEntityTicking(at) || !animal.blockPosition().equals(at)
                || Math.abs(animal.getY()-at.getY()) > 1.0e-6
                || !level.getBlockState(at.below()).isFaceSturdy(level,at.below(),Direction.UP)
                || !level.getBlockState(at).isAir()) return false;
        var sweep = animal.getBoundingBox().expandTowards(0,1,0);
        return !level.getBlockCollisions(animal,sweep).iterator().hasNext() && !level.containsAnyLiquid(sweep);
    }

    public static boolean occupied(ServerLevel level, BlockPos at, boolean ignoreResidents, boolean publicLift) {
        return !level.getEntities((Entity) null, new AABB(at), entity -> entity.isAlive()
                && !entity.isSpectator() && entity instanceof LivingEntity
                && !(ignoreResidents && entity instanceof SettlementCitizenEntity)
                && !(publicLift && entity instanceof Animal animal && liftable(level,at,animal))).isEmpty();
    }

    // A path has a continuous walkable top, but its collision surface lies
    // below the next grid cell. A solid cover also flattens it back to dirt.
    // Keep this distinct from slabs, farmland, unsupported edges and fluids.
    private static boolean coversPath(ServerLevel level, BlockPos at, BlockState before, BlockState target) {
        return before.isAir() && target.isCollisionShapeFullBlock(level, at)
                && level.getBlockState(at.below()).is(Blocks.DIRT_PATH);
    }

    private static boolean standingOnPath(ServerLevel level, BlockPos at, BlockState before, BlockState target,
                                          LivingEntity actor) {
        if (!(actor instanceof SettlementCitizenEntity e) || !e.onGround()
                || !e.navigationFeetPosition().equals(at) || !coversPath(level,at,before,target)) return false;
        var below = at.below();
        double top = below.getY() + level.getBlockState(below).getCollisionShape(level,below).max(Direction.Axis.Y);
        return Math.abs(actor.getBoundingBox().minY - top) < 1.0e-6;
    }

    /** Called only after a successful, protection-checked placement. Vanilla
     * resolves at most one block per push, so resolve the path's recess first.
     * The normal path update owns its conversion. No extra block is placed. */
    public static void lift(BlockState before, BlockState target, ServerLevel level, BlockPos at) {
        if (coversPath(level,at,before,target)) {
            var below = at.below();
            Block.pushEntitiesUp(level.getBlockState(below),Blocks.DIRT.defaultBlockState(),level,below);
        }
        Block.pushEntitiesUp(before,target,level,at);
    }

    /** Require headroom over the full rise, measured from the real floor. */
    public static boolean blocksFill(ServerLevel level, BlockPos at, BlockState before, BlockState target, boolean foundation) {
        return blocksFill(level,at,before,target,foundation,false);
    }

    public static boolean blocksFill(ServerLevel level, BlockPos at, BlockState before, BlockState target,
                                     boolean foundation, boolean allowWildlife) {
        var added = Shapes.join(target.getCollisionShape(level, at), before.getCollisionShape(level, at), BooleanOp.ONLY_FIRST);
        if (added.isEmpty()) return false;
        var volume = added.move(at.getX(), at.getY(), at.getZ());
        var occupants = level.getEntitiesOfClass(LivingEntity.class, volume.bounds(), actor -> actor.isAlive() && !actor.isSpectator());
        // An unoccupied block may be the only route to air or out of
        // the water. Check before the debit and before any placement.
        if (com.hkin.exiledsettlement.citizen.WaterEgress.blocksExit(level, at)) return true;
        if (occupants.isEmpty()) return false;
        var boxes = volume.toAabbs();
        for (var actor : occupants) {
            var body = actor.getBoundingBox();
            double rise = 0;
            for (var box : boxes) {
                if (box.intersects(body)) rise = Math.max(rise, box.maxY - body.minY);
            }
            if (rise <= 0) continue;
            if (!foundation || rise > 1.000001D && !standingOnPath(level,at,before,target,actor)) return true;
            if (!(actor instanceof SettlementCitizenEntity) && !(allowWildlife
                    && actor instanceof Animal animal && ConstructionAccess.wildlife(animal))) return true;
            var overhead = new AABB(body.minX, body.maxY, body.minZ, body.maxX, body.maxY + rise, body.maxZ);
            if (level.getBlockCollisions(actor, overhead).iterator().hasNext()) return true;
        }
        return false;
    }
}
