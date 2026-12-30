package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.road.AdaptiveRoadService;
import com.hkin.exiledsettlement.road.AutoRoadService;
import com.hkin.exiledsettlement.road.RoadSpaceData;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import com.hkin.exiledsettlement.terrain.PublicGroundService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;

/** Getting off isolated ground is a movement need, even between shifts.
 * Observe only an active resident. All edits go through the paid support action. */
final class DryEgress {
    private BlockPos column;
    private long retryAt;
    private boolean raised;

    // A new floor changes the local graph. Inspect it on the next entity tick
    // rather than waiting for another job or an entire retry interval.
    void raised() { raised = true; }
    boolean reviewDue() { return raised; }

    // A one-step exit needs clearance at the current head height. A blocked
    // shoulder on all four sides rules out both a level walk and a step up.
    static boolean enclosed(BlockGetter world, BlockPos feet) {
        for (var dir : Direction.Plane.HORIZONTAL) {
            var side = feet.above().relative(dir);
            if (world instanceof ServerLevel level && !level.hasChunkAt(side)) return false;
            if (world.getBlockState(side).getCollisionShape(world,side).isEmpty()) return false;
        }
        return true;
    }

    void observe(ServerLevel level, SettlementCitizenEntity e) {
        boolean newFloor = raised;
        raised = false;
        if (!e.isAlive() || !e.onGround() || e.isInWater() || e.isPassenger() || e.isSleeping()
                || e.isDefending() || e.hasActiveConstructionMovement() || e.isConstructionAccessRetreating()
                || CitizenInteractionService.held(e)) {
            column = null;
            return;
        }
        var feet = e.navigationFeetPosition();
        // Count stillness across changes of work and life tasks. A single
        // footing can be open at head height yet have no walkable edge.
        long now = level.getGameTime();
        if (!feet.equals(column)) {
            column = feet;
            retryAt = now + 60;
        }
        // A body resting on the very edge of a full block beside a fence
        // cannot use a path starting at the blocked centre of that cell.
        // Re-establish an actual foothold immediately, even with an active goal.
        boolean edge = edgeStanding(level,e,feet);
        if (!newFloor && !edge && now < retryAt) return;
        retryAt = now + (newFloor ? 60 : 200);
        var id = CitizenProjectionService.settlementId(e);
        var resident = CitizenProjectionService.citizenId(e);
        if (id == null || resident == null) return;
        var data = SettlementSavedData.get(level);
        var s = data.findById(id).orElse(null);
        if (s == null || !s.active() || !data.simulation(level).contains(s)
                || !s.contains(feet) || s.community().danger(feet)) return;
        var c = s.citizen(resident);
        if (c == null || !c.canWork() || WorksiteReturn.inTransit(c) || c.pitEscape.exit != null || c.workerAccess.block != null
                || c.workerAccess.fillSite != null || c.workerAccess.advance != null) return;

        // Integer feet can round onto a narrow fence beside the actual
        // load-bearing surface. Walk back onto the overlapping floor
        // before looking for a route from the false centre.
        if((edge || CitizenGroundNavigation.raisedObstacle(level,feet)) && regainFooting(level,s,e,feet)){
            column=null;
            return;
        }
        boolean centered=e.canStandAtPosition(feet);
        if (centered && hasStep(level,e,feet)) return;
        // Prefer a proven walking exit. The actor may be balanced at the
        // edge of a solid floor alongside a non-centred obstruction.
        if(!centered && descend(level,s,e,feet)) {
            column=null;
            return;
        }
        if (centered) {
            // An open side may be a cliff. Prefer a free crossing, then
            // require a proven bank and an actual paid step to climb out.
            if (crossGap(level,s,e,feet) || descend(level,s,e,feet)
                    || (s.autonomous() && !newFloor && PitEscapeService.leaveColumn(level,s,c,e,feet))) column = null;
            return;
        }

        // A neighbour's paid fill can raise only the edge of an occupant's
        // hitbox. Use the actual takeoff block and measure the sweep from
        // the real position. No horizontal adjustment or placement is needed.
        if (!level.getBlockState(feet.below()).isAir() || !feet.equals(e.blockPosition())) return;
        for (var dir : Direction.Plane.HORIZONTAL) {
            var support = feet.relative(dir);
            if (!s.contains(support) || s.community().danger(support) || !fullFloor(level,support)
                    || !e.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(support))
                    || !e.canStandAtPosition(support) || hasStep(level,e,support)
                    || !safeGap(level,s,e,support,dir.getOpposite())) continue;
            if (e.beginLeapFrom(support,feet.relative(dir.getOpposite()),.65)) column = null;
            return;
        }
    }

    // Preserve ordinary movement, even on a partial block. Unknown terrain
    // cannot prove isolation.
    static boolean edgeStanding(ServerLevel level,SettlementCitizenEntity e,BlockPos feet){
        return e.onGround() && Math.abs(feet.getY()-e.getY())<.01 && fullFloor(level,feet)
                && !level.getBlockState(feet).getCollisionShape(level,feet).isEmpty()
                && !e.canStandAtPosition(feet);
    }
    private static boolean hasStep(ServerLevel level, SettlementCitizenEntity e, BlockPos feet) {
        for (var dir : Direction.Plane.HORIZONTAL) {
            var side = feet.relative(dir);
            if (!level.hasChunkAt(side)) return true;
            for (int dy = -1; dy <= 1; ++dy) {
                var step = side.above(dy);
                if (e.canStandAtPosition(step) && e.canTraverseRecordedConstructionEdge(feet,step)) return true;
            }
        }
        return false;
    }

    private static boolean regainFooting(ServerLevel level,SettlementRecord town,SettlementCitizenEntity actor,BlockPos feet) {
        if(Math.abs(feet.getY()-actor.getY())>.01)return false;
        var original=actor.getBoundingBox();
        for(int x=-1;x<=1;x++)for(int z=-1;z<=1;z++){
            if(x==0 && z==0)continue;
            var floor=feet.offset(x,0,z);
            if(!town.contains(floor) || town.community().danger(floor) || !fullFloor(level,floor)
                    || !original.intersects(new net.minecraft.world.phys.AABB(floor)) || !actor.canStandAtPosition(floor))continue;
            var delta=net.minecraft.world.phys.Vec3.atBottomCenterOf(floor).subtract(actor.position()).multiply(1,0,1);
            if(!level.noCollision(actor,original.expandTowards(delta)))continue;
            // Only the first short step is needed. Once over the real
            // support, ordinary navigation can start there on its own.
            actor.stopSettlementNavigation();
            actor.move(net.minecraft.world.entity.MoverType.SELF,delta.normalize().scale(Math.min(.22,delta.length())));
            return true;
        }
        return false;
    }
    private static boolean fullFloor(ServerLevel level, BlockPos at) {
        var below = at.below();
        return level.hasChunkAt(at) && level.getFluidState(below).isEmpty()
                && level.getBlockState(below).isCollisionShapeFullBlock(level,below);
    }

    /** A routine outward trip must be reversible. Egress solves the
     * opposite problem: the resident is already on a disconnected column.
     * Accept a descent only to a verified dry walking component, with the
     * entire body sweep clear and within this entity's safe fall distance.
     * Prefer a same-level exit; never spend dirt to raise an isolated peak. */
    static boolean descent(ServerLevel level, SettlementRecord s, SettlementCitizenEntity e, BlockPos feet, BlockPos bank) {
        int drop=feet.getY()-bank.getY();
        if(drop<2 || drop>e.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.SAFE_FALL_DISTANCE)
                || !level.hasChunkAt(feet) || !level.hasChunkAt(bank)
                || !s.contains(feet) || !s.contains(bank)
                || s.community().danger(feet) || s.community().danger(bank)
                || !TerrainWorkSafety.safeStation(level,feet) || !TerrainWorkSafety.safeStation(level,bank)
                || enclosed(level,bank) || !supportedTop(level,e,bank))return false;
        // The landing always needs a real, standable top. A future takeoff
        // needs one as well. Only the live origin can be off centre.
        return supportedTop(level,e,feet) && e.canBeginConstructionDropFrom(feet,bank)
                || feet.equals(e.navigationFeetPosition()) && e.clearDescentFromHere(bank);
    }

    private static boolean supportedTop(ServerLevel level,SettlementCitizenEntity actor,BlockPos at) {
        // Feet are recorded at an integer height. A stair can support the
        // actor at this height without filling the rest of its block. A
        // lower slab or path must not round a larger drop down to three.
        var below=at.below();
        if(!level.getFluidState(below).isEmpty() || !actor.canStandAtPosition(at))return false;
        var shape=level.getBlockState(below).getCollisionShape(level,below);
        return !shape.isEmpty() && Math.abs(shape.max(Direction.Axis.Y)-1)<1.0e-6;
    }

    private static boolean descend(ServerLevel level, SettlementRecord s, SettlementCitizenEntity e, BlockPos feet) {
        if (!feet.equals(e.blockPosition())) return false;
        double safe = Math.min(6, e.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.SAFE_FALL_DISTANCE));
        for (int drop=2; drop<=safe; drop++) for (var dir: Direction.Plane.HORIZONTAL) {
            var bank=feet.relative(dir).below(drop);
            if (descent(level,s,e,feet,bank) && PitEscapeService.walkOff(level,s,e,feet,bank)
                    && e.beginReturnDescent(s,bank,.65)) return true;
        }
        return false;
    }
    /** One missing tile, level takeoff and landing, and a walkable route
     * beyond it. Reuse the physical two-block step without placing anything. */
    private static boolean crossGap(ServerLevel level, SettlementRecord s, SettlementCitizenEntity e, BlockPos feet) {
        if (!feet.equals(e.blockPosition()) || !fullFloor(level,feet)) return false;
        for (var dir : Direction.Plane.HORIZONTAL) {
            if (safeGap(level,s,e,feet,dir))
                return e.beginConstructionLeapMovement(feet.relative(dir,2),.65);
        }
        return false;
    }

    private static boolean safeGap(ServerLevel level, SettlementRecord s, SettlementCitizenEntity e,
                                   BlockPos feet, Direction dir) {
        var gap = feet.relative(dir);
        var exit = gap.relative(dir);
        if (!s.contains(gap) || !s.contains(exit) || !level.hasChunkAt(gap) || !fullFloor(level,exit)
                || !level.getBlockState(gap.below()).isAir() || s.community().danger(gap)
                || !level.getFluidState(gap.below(2)).isEmpty()) return false;
        // Reserve the complete body sweep to the apex, including overhangs.
        for (var at : java.util.List.of(feet,gap,exit))
            for (int dy = 0; dy < 3; ++dy)
                if (!level.getBlockState(at.above(dy)).isAir()) return false;
        var bounds = e.getBoundingBox().expandTowards(exit.getX()+.5-e.getX(),.65,exit.getZ()+.5-e.getZ());
        return level.noCollision(e,bounds) && PitEscapeService.walkOff(level,s,e,feet,exit);
    }

    /** An old road buried below its replacement can no longer serve as an
     * exit. Only a movable automatic path in this sealed column may be covered.
     * The surface review, not this resident, owns the eventual road grade. */
    static boolean revisingPath(ServerLevel level, SettlementRecord s, BlockPos at) {
        var below = at.below();
        if (!s.autonomous() || !s.autoRoads().enabled || s.terrain().publicPaused
                || !level.getBlockState(below).is(Blocks.DIRT_PATH) || !enclosed(level,at)) return false;
        var roads = RoadSpaceData.get(level);
        if (!roads.contains(below) || roads.manualHeight(at) != null || roads.playerSurface(at) != null
                || !AdaptiveRoadService.editableSurface(level,s,below)) return false;
        var fixed = AutoRoadService.fixedConstructionSurface(s,at);
        if (fixed != null) return fixed.getY() >= at.getY();
        var planned = PublicGroundService.planningTargetAt(s,at);
        if (planned != null && planned >= at.getY()) return true;
        for (var route : s.autoRoads().routes.values()) {
            if (route.suppressed || route.manualBridge) continue;
            var cell = route.cellInColumn(at);
            if (cell != null && cell.getY() >= at.getY()) return true;
        }
        return false;
    }
}
