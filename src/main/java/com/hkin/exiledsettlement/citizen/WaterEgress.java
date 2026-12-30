package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.ai.control.MoveControl;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

import java.util.ArrayDeque;
import java.util.HashSet;

/**
 * A dry walk, a swim across open water and a swim under a bank have different
 * clearance requirements. The movement controller and foundation builders use
 * the same small, live survey. A route is only a steering intention: normal
 * movement, collision, oxygen, protection and damage continue to apply.
 */
public final class WaterEgress extends MoveControl {
    private static final int RADIUS = 12;
    private static final int STALLED_TICKS = 60;
    private final SettlementCitizenEntity resident;
    private final ArrayDeque<BlockPos> steps = new ArrayDeque<>();
    private BlockPos anchor;
    private int lastProgress, lastWet, retryAt, stepUntil;
    private boolean lookingForAir;

    WaterEgress(SettlementCitizenEntity resident) {
        super(resident);
        this.resident = resident;
    }

    @Override public void tick() {
        boolean swimming = false;
        if (resident.level() instanceof ServerLevel level) {
            BlockPos step = waypoint(level);
            if (step != null) {
                // Vanilla JUMPING keeps the original heading until grounded.
                // A floating resident must be able to turn before reaching land.
                operation = Operation.MOVE_TO;
                setWantedPosition(step.getX() + .5, resident.getY(), step.getZ() + .5, 1.0);
                swimming = resident.isInWater();
                resident.getJumpControl().jump();
                grip(level,step);
            }
        }
        super.tick();
        // Ground MoveControl uses walking speed for the forward input.
        // Water travel instead scales the input by its own stroke strength.
        // A fraction of a stroke cannot overcome flowing water even when
        // the entire lane is clear. Keep vanilla turning, drift and collision.
        if (swimming) resident.setZza(1.0F);
    }

    /** At a one-block bank the swimmer can reach the lip while still afloat.
     * Apply normal climbing velocity against the face while collision permits
     * it. Do not step onto a fence or start a rise under a low ceiling. */
    private void grip(ServerLevel level, BlockPos landing) {
        if (!resident.horizontalCollision || resident.isUnderWater() || lookingForAir
                || steps.size()!=1 || resident.getY() >= landing.getY()) return;
        var column = resident.blockPosition().atY(landing.getY()-1);
        var delta = landing.below().subtract(column);
        if (Math.abs(delta.getX())+Math.abs(delta.getZ())!=1 || !water(level,column.below())
                || resident.getEyeY() < landing.getY() || horizontalDistanceSqr(resident,landing)>1.21) return;
        if (!climbable(level,resident,column.below(),landing.below())) return;
        var motion=resident.getDeltaMovement();
        if (motion.y<.2) resident.setDeltaMovement(motion.x,.2,motion.z);
    }

    private static boolean climbable(ServerLevel level,SettlementCitizenEntity actor,BlockPos water,BlockPos lip) {
        if (!bank(level,actor,lip)) return false;
        var direction = Direction.fromDelta(water.getX()-lip.getX(),0,water.getZ()-lip.getZ());
        return direction!=null && level.getBlockState(lip).isFaceSturdy(level,lip,direction)
                && actor.canTraverseRecordedConstructionEdge(water.above(),lip.above());
    }

    private void reset() {
        anchor = null;
        steps.clear();
        retryAt = 0;
    }

    /** An entity can still be resting on the corner of a bank when
     * the column under its centre is already water. Do not wait for it
     * to fall in. Only steer away from a shelf with no dry way out. */
    private static boolean overWater(ServerLevel level, SettlementCitizenEntity actor) {
        if (!actor.onGround() || actor.isInWater()) return false;
        var feet=actor.blockPosition();
        return water(level,feet.below()) && passable(level,feet)
                && !actor.canStandAtPosition(feet) && breathable(level,feet.below());
    }
    private BlockPos waypoint(ServerLevel level) {
        int now = resident.tickCount;
        boolean wet = resident.isInWater();
        boolean poised = !wet && overWater(level,resident);
        if (wet) lastWet = now;
        if ((!wet && !poised && (anchor == null || resident.onGround() || now-lastWet > 8))
                || resident.isSleeping() || resident.isPassenger() || resident.isInLava()
                || resident.hasActiveConstructionMovement() || CitizenInteractionService.held(resident)) {
            if (anchor != null) reset();
            return null;
        }
        BlockPos at = resident.blockPosition();
        if (anchor == null || horizontalDistanceSqr(resident, anchor) > 2.25) {
            anchor = at;
            lastProgress = now;
        }
        if (!steps.isEmpty()) {
            if (lookingForAir && !resident.isUnderWater()) {
                steps.clear();
                lastProgress = now;
                return null;
            }
            while (!steps.isEmpty() && horizontalDistanceSqr(resident, steps.getFirst()) < .14) {
                steps.removeFirst();
                stepUntil = now+40;
                lastProgress = now;
            }
            if (!steps.isEmpty()) {
                var next = steps.getFirst();
                if (now < stepUntil && horizontalDistanceSqr(resident,next) <= 4 && level.hasChunkAt(next)
                        && passable(level,next) && passable(level,lookingForAir ? next.below() : next.above())) return next;
                steps.clear();
            }
        }
        if ((!wet && !poised) || now < retryAt || !resident.isUnderWater() && now-lastProgress < STALLED_TICKS) return null;
        var top = surface(level,resident);
        if (top == null) return null;
        lookingForAir = resident.isUnderWater() && !breathable(level, top);
        if (!lookingForAir && now-lastProgress < STALLED_TICKS) return null;
        var end = find(level, resident, top, lookingForAir, null);
        retryAt = now+(lookingForAir ? 10 : STALLED_TICKS);
        if (end == null) return null;
        for (var n = end; n.previous != null; n = n.previous) steps.addFirst(n.feet);
        stepUntil = now+40;
        return steps.peekFirst();
    }

    private static double horizontalDistanceSqr(SettlementCitizenEntity actor, BlockPos pos) {
        double dx = actor.getX()-pos.getX()-.5, dz = actor.getZ()-pos.getZ()-.5;
        return dx*dx + dz*dz;
    }

    /** Keep a swimmer's last usable exit open. This is a query, including when
     * it runs during construction validation. It never orders movement. */
    public static boolean blocksExit(ServerLevel level, BlockPos at) {
        // A stroke briefly lifts the body out of the fluid. The column
        // below is still water until the resident actually lands.
        var nearby = level.getEntitiesOfClass(SettlementCitizenEntity.class, new AABB(at).inflate(3),
                e -> e.isAlive() && !e.isPassenger() && (e.isInWater() || !e.onGround() || overWater(level,e)));
        for (var actor : nearby) {
            var top = surface(level,actor);
            if (top == null || at.getY()<top.getY()-1 || at.getY()>top.getY()+2) continue;
            boolean air = !breathable(level,top);
            if (sameColumn(top,at)) {
                if (at.getY()>top.getY() && !air) return true;
                continue; // Direct occupancy and safe one-block lifts are checked by the caller.
            }
            if (!air && at.getY()<=top.getY()) continue;
            var exit = find(level,actor,top,air,null);
            for (var n=exit; n!=null; n=n.previous) {
                if (sameColumn(n.feet,at) && find(level,actor,top,air,at)==null) return true;
            }
        }
        return false;
    }

    private static boolean sameColumn(BlockPos p, BlockPos q) {
        return q!=null && p.getX()==q.getX() && p.getZ()==q.getZ();
    }

    private static BlockPos surface(ServerLevel level, SettlementCitizenEntity body) {
        var top=body.blockPosition();
        if (!water(level,top)) top=top.below();
        if (!water(level,top) && body.getMoveControl() instanceof WaterEgress swim
                && swim.anchor!=null && body.tickCount-swim.lastWet<=8 && !body.onGround()) top=top.below();
        if (!water(level,top)) return null;
        // Deeper open water is left to normal buoyancy until near the surface.
        for (int i=0; i<4 && water(level,top.above()); i++) top=top.above();
        return water(level,top.above()) ? null : top;
    }

    private record Step(BlockPos feet, Step previous, int depth) {}

    /** From under a ledge, seek air without asking a land pathfinder to find a
     * walkable node underwater. On the surface use only open lanes and finish
     * on real dry support. Never plan to dive beneath an obstruction. */
    private static Step find(ServerLevel level, SettlementCitizenEntity actor, BlockPos top,
                             boolean air, BlockPos forbidden) {
        var owner = CitizenProjectionService.settlementId(actor);
        SettlementRecord town = owner == null ? null : SettlementSavedData.get(level).findById(owner).orElse(null);
        var open = new ArrayDeque<Step>();
        var visited = new HashSet<BlockPos>();
        open.add(new Step(top,null,0));
        visited.add(top);
        Step highBank=null, shelf=null;
        boolean poised=!air && overWater(level,actor);
        while (!open.isEmpty()) {
            var node=open.removeFirst();
            if (node.depth>=RADIUS) continue;
            for (var d:Direction.Plane.HORIZONTAL) {
                var p=node.feet.relative(d);
                if (!visited.add(p) || sameColumn(p,forbidden) || !level.hasChunkAt(p)
                        || !level.getWorldBorder().isWithinBounds(p) || town!=null && town.community().danger(p)) continue;
                boolean lane=water(level,p) && passable(level,p);
                if(air) {
                    if (!lane || !passable(level,p.below())) continue;
                    if (breathable(level,p)) return new Step(p,node,node.depth+1);
                    open.addLast(new Step(p,node,node.depth+1));
                    continue;
                }
                if(lane && breathable(level,p)){
                    open.addLast(new Step(p,node,node.depth+1));
                    continue;
                }
                // A frozen lip can have water underneath. Evaluate the
                // side face and the standing cell, not just the lower fluid.
                BlockPos out=null;
                if(!lane && bank(level,actor,p))out=p.above();
                else if(climbable(level,actor,node.feet,p.above()))out=p.above(2);
                if(out==null)continue;
                var landing=new Step(out,node,node.depth+1);
                if(!wayOff(level,actor,out,forbidden)){
                    if(shelf==null)shelf=landing;
                    continue;
                }
                if(out.getY()==p.getY()+1)return landing;
                if(highBank==null)highBank=landing;
            }
        }
        // For a swimmer even a small ledge can save a life. A resident
        // already balanced on a dry ledge never leaves for another dead end.
        return highBank!=null?highBank:poised?null:shelf;
    }

    private static boolean wayOff(ServerLevel level, SettlementCitizenEntity actor, BlockPos landing, BlockPos forbidden) {
        for(var d:Direction.Plane.HORIZONTAL){
            var side=landing.relative(d);
            if(!level.hasChunkAt(side) || sameColumn(side,forbidden))continue;
            for(int dy:new int[]{0,1,-1}){
                var p=side.above(dy);
                if(bank(level,actor,p.below()) && actor.canTraverseRecordedConstructionEdge(landing,p)
                        && actor.canTraverseRecordedConstructionEdge(p,landing))return true;
            }
        }
        return false;
    }

    private static boolean bank(ServerLevel l, SettlementCitizenEntity actor, BlockPos support) {
        return l.getFluidState(support).isEmpty() && safe(l,support)
                && actor.canStandAtPosition(support.above()) && safe(l,support.above())
                && safe(l,support.above(2));
    }

    private static boolean water(ServerLevel l,BlockPos p) {
        return l.getFluidState(p).is(FluidTags.WATER);
    }

    private static boolean safe(ServerLevel l,BlockPos p) {
        var b=l.getBlockState(p);
        return !b.is(BlockTags.FIRE) && !b.is(Blocks.MAGMA_BLOCK) && !b.is(Blocks.CACTUS)
                && !b.is(Blocks.CAMPFIRE) && !b.is(Blocks.SOUL_CAMPFIRE) && !b.is(Blocks.POWDER_SNOW)
                && !b.is(Blocks.SWEET_BERRY_BUSH) && !b.is(Blocks.COBWEB)
                && !b.getFluidState().is(FluidTags.LAVA);
    }

    private static boolean passable(ServerLevel l, BlockPos p) {
        return safe(l,p) && l.getBlockState(p).getCollisionShape(l,p).isEmpty();
    }

    private static boolean breathable(ServerLevel l, BlockPos p) {
        return l.getFluidState(p.above()).isEmpty() && passable(l,p.above()) && passable(l,p.above(2));
    }
}
