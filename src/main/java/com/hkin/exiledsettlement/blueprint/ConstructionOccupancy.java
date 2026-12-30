package com.hkin.exiledsettlement.blueprint;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.core.Direction;
import java.util.ArrayList;
import java.util.List;

/** A real structure must not put its future collision volume into a living body. */
public final class ConstructionOccupancy {
    public static final String FAILURE="CONSTRUCTION_SPACE_OCCUPIED";
    public static boolean intersects(ServerLevel level,BuildingBlueprintTemplate template,BlueprintPlacement placement,AABB body) {
        for(var part:BlueprintPlacementGroups.parts(template,placement)) {
            var at=part.position();var state=BlueprintBlockStateResolver.resolve(level,part);
            for(var box:state.getCollisionShape(level,at).toAabbs())if(box.move(at).intersects(body))return true;
        }
        return false;
    }
    /** A horizontal floor may gently raise an occupant as the ground is
     * closed. Being able to push a body upward is not evidence of a way
     * back down from a post, wall or roof. Keep those positions vacant. */
    static boolean floor(BuildingBlueprintTemplate template,BlueprintPlacement part){
        return part.position().getY()<template.anchor().getY() && part.mode().isFinalStructure();
    }
    public static boolean occupied(ServerLevel level,BuildingBlueprintTemplate template,BlueprintPlacement placement,Entity worker) {
        if(worker!=null && worker.isAlive() && intersects(level,template,placement,worker.getBoundingBox()))return true;
        for(var part:BlueprintPlacementGroups.parts(template,placement)) {
            var at=part.position();var shape=BlueprintBlockStateResolver.resolve(level,part).getCollisionShape(level,at);
            if(shape.isEmpty())continue;
            for(var actor:level.getEntitiesOfClass(LivingEntity.class,shape.bounds().move(at),a->a.isAlive() && !a.isSpectator()))
                if(intersects(level,template,placement,actor.getBoundingBox()))return true;
        }
        return false;
    }
    public static boolean safeStanding(ServerLevel level,BuildingBlueprintTemplate template,BlueprintPlacement placement,Entity worker,BlockPos feet) {
        return !intersects(level,template,placement,bodyAt(worker,feet));
    }
    /** Collision after the staged write, including new arms on neighbouring fences.
     * A worker may already be clear even if the path has not reached its final node. */
    public record Space(List<AABB> boxes) {
        public boolean intersects(AABB body) {
            for (var box:boxes) if (box.intersects(body)) return true;
            return false;
        }
        /** Some operations also require the whole grid cell empty. Keep
         * that reservation as well as any volume above or outside it. */
        public Space reserveCell(BlockPos at) {
            if (boxes.isEmpty()) return this;
            var cell=new AABB(at);
            if (boxes.contains(cell)) return this;
            var reserved=new ArrayList<>(boxes);
            reserved.add(cell);
            return new Space(reserved);
        }
        public boolean occupied(ServerLevel level, Entity worker) {
            if (worker!=null && intersects(worker.getBoundingBox())) return true;
            for (var box:boxes)
                if (!level.getEntitiesOfClass(LivingEntity.class,box,LivingEntity::isAlive).isEmpty()) return true;
            return false;
        }
    }
    public static AABB bodyAt(Entity worker, BlockPos feet) {
        return worker.getBoundingBox().move(feet.getX()+.5-worker.getX(),feet.getY()-worker.getY(),feet.getZ()+.5-worker.getZ());
    }
    public static Space space(ServerLevel level,BuildingBlueprintTemplate template,BlueprintPlacement action) {
        var boxes=new ArrayList<AABB>();
        for (var part:BlueprintPlacementGroups.parts(template,action))
            boxes.addAll(space(level,part.position(),part.state()).boxes());
        return new Space(boxes);
    }
    public static Space space(ServerLevel level,BlockPos at,BlockState target) {
        if (target.isAir()) return new Space(List.of());
        var state=BlueprintBlockStateResolver.resolve(level,at,target);
        var boxes=new ArrayList<AABB>();
        for (var box:state.getCollisionShape(level,at).toAabbs()) boxes.add(box.move(at));
        if (!boxes.isEmpty()) for (var dir:Direction.Plane.HORIZONTAL) {
            var pos=at.relative(dir);
            if (!level.hasChunkAt(pos)) continue;
            var old=level.getBlockState(pos);
            if (!BlueprintBlockStateResolver.connectionState(old)) continue;
            var next=old.updateShape(dir.getOpposite(),state,level,pos,at);
            if (next==old || !next.is(old.getBlock())) continue;
            var added=Shapes.join(next.getCollisionShape(level,pos),old.getCollisionShape(level,pos),BooleanOp.ONLY_FIRST);
            for (var box:added.toAabbs()) boxes.add(box.move(pos));
        }
        return new Space(boxes);
    }
    private ConstructionOccupancy(){}
}
