package com.hkin.exiledsettlement.road;

import com.hkin.exiledsettlement.citizen.*;
import com.hkin.exiledsettlement.settlement.*;
import com.hkin.exiledsettlement.terrain.*;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import java.util.*;

/** The work crew and ordinary pedestrians must share the same physical
 * walking surface. A half-built pier is a column, not a staircase. */
public final class BridgeAccess {
    private BridgeAccess() {}

    public static boolean risingSupport(TerrainProject p,BlockPos feet){
        if(p==null || p.completed || p.cancelled || p.playerBridge==null || !p.playerBridge.buildingModel
                || !p.playerBridge.inWorkArea(feet))return false;
        return p.bridgeAnchors.contains(feet) || p.bridgeAnchors.contains(feet.below());
    }

    /** A beam is not a pedestrian crossing. Accessing an incomplete span
     * from land risks a fall before the guard rails exist. Keep a route
     * out for anyone already on that span (repair, load or displacement). */
    public static boolean pendingCut(TerrainProject p,BlockPos feet){
        if(p.completed || p.cancelled || p.playerBridge==null || !p.playerBridge.buildingModel)return false;
        var floor=feet.below();
        for(int i:p.indices(floor))if(i>=p.cursor && !p.finished.get(i) && !p.abandoned.get(i)
                && !p.steps.get(i).fill())return true;
        return false;
    }
    public static boolean stagingFloor(ServerLevel level,TerrainProject p,BlockPos feet){
        // Natural stone scheduled for excavation is as temporary
        // as an exposed beam. Keep ordinary traffic off both.
        if(pendingCut(p,feet))return true;
        var floor=feet.below();
        return !p.completed && !p.cancelled && p.playerBridge!=null && p.playerBridge.buildingModel
                && (p.bridgeBeams.contains(floor) || p.bridgeDeck.contains(floor))
                && BridgeService.matches(level,p,floor);
    }
    private static boolean bank(ServerLevel level,SettlementRecord town,TerrainProject p,BlockPos feet){
        return town.contains(feet) && !town.community().danger(feet)
                && !risingSupport(p,feet) && !pendingCut(p,feet) && BridgeConstructionSequence.dryStand(level,feet)
                && level.getBlockState(feet.below()).isFaceSturdy(level,feet.below(),Direction.UP)
                && TerrainWorkSafety.safeStation(level,feet);
    }

    /** The new floor must already have a way off it. A ledge over
     * water, another incomplete column or an isolated cap is not one. */
    private static boolean hasExit(ServerLevel level,SettlementRecord town,TerrainProject p,BlockPos top){
        for(var side:Direction.Plane.HORIZONTAL)for(int slope:new int[]{0,1,-1}){
            var first=top.relative(side).above(slope);
            if(!bank(level,town,p,first))continue;
            var head=(slope>0?top:first).above(2);
            if(slope!=0 && !level.getBlockState(head).isAir())continue;
            for(var next:Direction.Plane.HORIZONTAL)if(next!=side.getOpposite()){
                var landing=first.relative(next);
                if(bank(level,town,p,landing))return true;
            }
        }
        return false;
    }

    private static boolean movable(SettlementCitizenEntity e,SettlementRecord town){
        var id=CitizenProjectionService.citizenId(e);
        return id!=null && town.id().equals(CitizenProjectionService.settlementId(e))
                && town.citizen(id)!=null && town.citizen(id).alive() && e.isAlive() && e.onGround()
                && !e.isDefending() && !e.isSleeping() && !e.isInWater() && !e.isPassenger()
                && !CitizenInteractionService.held(e) && !e.hasActiveConstructionMovement()
                && !e.isConstructionAccessRetreating();
    }

    /** Same one-block, collision-checked lift as a paid foundation. Only
     * for residents already on a built support, beside a real dry exit.
     * Never lift onto a handrail, into a ceiling or past another person. */
    public static boolean canRaise(ServerLevel level,TerrainProject p,TerrainProject.Step step){
        var at=step.position();
        if(!step.fill() || p.playerBridge==null || !p.playerBridge.buildingModel
                || !p.bridgeBeams.contains(at) && !p.bridgeDeck.contains(at)
                || !step.target().isCollisionShapeFullBlock(level,at) || !level.getBlockState(at).isAir()
                || !level.isPositionEntityTicking(at) || !level.getBlockState(at.below()).isFaceSturdy(level,at.below(),Direction.UP)
                || !level.getFluidState(at.below()).isEmpty() || !TerrainWorkSafety.safeStation(level,at.above()))return false;
        var town=SettlementSavedData.get(level).findContaining(at).orElse(null);
        if(town==null || town.terrain().projects.get(p.id)!=p || town.community().danger(at))return false;
        var bodies=level.getEntitiesOfClass(LivingEntity.class,new AABB(at),e->e.isAlive()&&!e.isSpectator());
        if(bodies.isEmpty())return false;
        for(var actor:bodies){
            if(!(actor instanceof SettlementCitizenEntity worker) || !movable(worker,town)
                    || Math.abs(actor.getY()-at.getY())>1.0e-6)return false;
            var swept=actor.getBoundingBox().expandTowards(0,1,0);
            if(level.getBlockCollisions(actor,swept).iterator().hasNext() || level.containsAnyLiquid(swept)
                    || !level.getEntitiesOfClass(LivingEntity.class,swept,other->
                            other.isAlive() && !other.isSpectator() && !bodies.contains(other)).isEmpty())return false;
        }
        return hasExit(level,town,p,at.above())
                && !FoundationPlacement.blocksFill(level,at,level.getBlockState(at),step.target(),true);
    }

    /** Occupied cells normally never enter the assignable list. Move a
     * local resident off the work face before anyone needs to claim it.
     * Do not take over a player, animal or foreign resident's navigation. */
    static void clearPassage(ServerLevel level,SettlementRecord town,TerrainProject p){
        var b=p.playerBridge;
        var moved=new HashSet<UUID>();
        for(int i:b.activeIndices(p)){
            if(!b.admitted.get(i) || p.finished.get(i) || p.abandoned.get(i))continue;
            var step=p.steps.get(i);
            var at=step.position();
            if(!level.hasChunkAt(at) || town.community().danger(at))continue;
            var space=new AABB(step.fill()?at:at.above());
            for(var actor:level.getEntitiesOfClass(SettlementCitizenEntity.class,space)){
                if(!movable(actor,town) || !moved.add(actor.getUUID()))continue;
                var feet=actor.navigationFeetPosition();
                var choices=new ArrayList<BlockPos>();
                for(int dx=-2;dx<=2;dx++)for(int dz=-2;dz<=2;dz++){
                    if(dx==0 && dz==0)continue;
                    for(int dy:new int[]{0,-1,1}){
                        var to=feet.offset(dx,dy,dz);
                        if(to.getX()==at.getX() && to.getZ()==at.getZ()
                                || !bank(level,town,p,to) || !actor.canStandAtPosition(to))continue;
                        if(p.bridgeRails.contains(to) || p.bridgeRails.contains(to.above())
                                || p.bridgeBeams.contains(to) || p.bridgeDeck.contains(to))continue;
                        choices.add(to);
                    }
                }
                choices.sort(Comparator.comparingDouble(feet::distSqr));
                if(!choices.isEmpty()){
                    var exit=actor.findReachableStation(choices);
                    if(exit!=null)actor.navigateTo(exit,.65);
                }
            }
        }
    }
}
