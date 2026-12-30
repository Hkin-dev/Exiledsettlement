package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.BlueprintRecord;
import com.hkin.exiledsettlement.building.ConstructionOrder;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import java.util.*;

/** An access column belongs to the existing order. The ground crew erect it
 * bottom first. Existing mounted cells and their receipts are the durable state. */
final class DescentScaffold {
    private DescentScaffold(){}
    private static final Map<BlueprintRecord,Assembly> JOBS=new WeakHashMap<>();
    private record Tower(List<BlockPos> cells, BlockPos stand, BlockPos edge) {
        BlockPos root(){return cells.getFirst();}
        BlockPos top(){return cells.getLast();}
    }
    private static final class Assembly {
        final UUID resident;
        final Set<BlockPos> refused=new HashSet<>();
        Tower tower;
        UUID worker;
        long tryAgain;
        String reason="SCAFFOLDING_EGRESS_BLOCKED";
        Assembly(UUID id){resident=id;}
    }
    static boolean building(BlueprintRecord b,CitizenRecord c) {
        var a=JOBS.get(b);return a!=null && c.id().equals(a.worker);
    }
    static boolean waiting(BlueprintRecord b,CitizenRecord c){
        var a=b==null?null:JOBS.get(b);
        return a!=null && c.id().equals(a.resident);
    }

    static boolean assisting(SettlementRecord town,CitizenRecord c) {
        var b=town.blueprint(c.targetBlueprintId());
        return b!=null && building(b,c);
    }
    static boolean outstanding(SettlementRecord town,BlueprintRecord b){
        var a=JOBS.get(b);
        if(a==null)return false;
        var c=town.citizen(a.resident);
        if(c==null||!c.alive()||!b.anchor().equals(c.upperWorksite)){
            JOBS.remove(b);return false;
        }
        return true;
    }
    private static boolean owned(ServerLevel l,BlueprintRecord site,BlockPos at){
        return site.temporaryFootingItem(at)==Items.SCAFFOLDING && l.getBlockState(at).is(Blocks.SCAFFOLDING);
    }
    // A canceled building no longer has construction rights. Only this
    // resident's next paid support for an actual withdrawal can still be mounted.
    static boolean removalAccess(ServerLevel l,SettlementRecord s,BlueprintRecord b,
                                 SettlementCitizenEntity worker,BlockPos at) {
        var a=JOBS.get(b);
        if(a==null || a.tower==null || a.worker==null || !a.worker.equals(CitizenProjectionService.citizenId(worker))
                || b.temporaryFootingItem(at)!=Items.AIR || !outstanding(s,b))return false;
        var next=a.tower.cells().stream().filter(p->!owned(l,b,p)).findFirst().orElse(null);
        return at.equals(next) && eligibleCell(l,s,b,at) && l.isEmptyBlock(at)
                && worker.getEyePosition().distanceToSqr(Vec3.atCenterOf(at))<=16
                && CitizenWorkService.scaffoldSupported(l,at);
    }
    private static boolean eligibleCell(ServerLevel l,SettlementRecord s,BlueprintRecord b,BlockPos at) {
        if(!WorksiteDescent.usable(l,s,at) || s.decorations().forbidden(at)
                || s.corePosition().equals(at) || at.equals(b.markerPosition())
                || !ScaffoldSitePreparation.clearOfStructures(l,s,b,at))return false;
        var shape=com.hkin.exiledsettlement.blueprint.BlueprintTemplates.create(b);
        return at.getY()>=shape.minCorner().getY()-3 && at.getY()<=shape.maxCorner().getY()+1
                && (at.getX()<shape.minCorner().getX() || at.getX()>shape.maxCorner().getX()
                    || at.getZ()<shape.minCorner().getZ() || at.getZ()>shape.maxCorner().getZ())
                && (owned(l,b,at) || l.isEmptyBlock(at));
    }
    private static Tower route(ServerLevel l,SettlementRecord s,SettlementCitizenEntity e,WorksiteDescent.Place p,
                               BlockPos top) {
        var b=p.site();
        var direct=column(l,s,e,p,top,top,top);
        if(direct!=null)return direct;
        // A road or top slab may not support a pole. A short, supported
        // horizontal run above two blocks of clearance can reach solid ground.
        // No excavation, filling or replacing the existing path.
        int y=Math.max(p.shape().anchor().getY()+2,top.getY()-2);
        if(y>top.getY())return null;
        var bend=top.atY(y);
        if(owned(l,b,bend))return null;
        for(int offset=1;offset<=6;offset++)for(var d:Direction.Plane.HORIZONTAL){
            var base=bend.relative(d,offset);
            var run=column(l,s,e,p,base,bend,top);
            if(run!=null)return run;
        }
        return null;
    }
    private static Tower column(ServerLevel l, SettlementRecord s, SettlementCitizenEntity e,
                                 WorksiteDescent.Place p, BlockPos head, BlockPos end, BlockPos edge){
        var b=p.site();
        if(!WorksiteDescent.usable(l,s,end.above()) || !l.isEmptyBlock(end.above())
                || !l.isEmptyBlock(end.above(2)))return null;
        var cells=new LinkedList<BlockPos>();
        var at=head;
        while(at.getY()>=p.shape().minCorner().getY()-3){
            if(!eligibleCell(l,s,b,at))return null;
            cells.addFirst(at);
            var below=at.below();
            if(!owned(l,b,below)&&l.getBlockState(below).isFaceSturdy(l,below,Direction.UP))break;
            at=below;
        }
        if(at.getY()<p.shape().minCorner().getY()-3 || at.getY()>p.shape().anchor().getY()+1)return null;
        var walk=head;
        int dx=Integer.signum(end.getX()-head.getX()),dz=Integer.signum(end.getZ()-head.getZ());
        while(!walk.equals(end)){
            walk=walk.offset(dx,0,dz);
            if(!eligibleCell(l,s,b,walk) || !l.isEmptyBlock(walk.above()) || !l.isEmptyBlock(walk.above(2))
                    || !l.getBlockState(walk.below()).getCollisionShape(l,walk.below()).isEmpty()
                    || !l.getBlockState(walk.below(2)).getCollisionShape(l,walk.below(2)).isEmpty())return null;
            cells.add(walk);
        }
        BlockPos best=null;double distance=Double.MAX_VALUE;
        for(var direction:Direction.Plane.HORIZONTAL){
            var stand=at.relative(direction);
            if(!WorksiteDescent.usable(l,s,stand) || !p.ground(l,s,e,stand))continue;
            double d=Vec3.atCenterOf(end).distanceToSqr(Vec3.atBottomCenterOf(stand).add(0,e.getEyeHeight(),0));
            if(d<distance){distance=d;best=stand;}
        }
        if(best==null || !head.equals(end)&&distance>16)return null;
        return new Tower(List.copyOf(cells),best,edge);
    }

    static String request(ServerLevel l,SettlementRecord s,CitizenRecord c,SettlementCitizenEntity e,
                          WorksiteDescent.Place p,Collection<BlockPos> reached){
        var b=p.site();
        if(b==null || s.blueprint(b.id())!=b)return null;
        var a=JOBS.computeIfAbsent(b,key->new Assembly(c.id()));
        if(a.tower!=null || !a.resident.equals(c.id()) || l.getGameTime()<a.tryAgain)return a.reason;
        var columns=new LinkedHashSet<BlockPos>();
        for(var launch:reached) {
            if(launch.getY()<=p.shape().anchor().getY()+1)continue;
            for(var d:Direction.Plane.HORIZONTAL){
                var top=launch.relative(d).below();
                if(!a.refused.contains(top) && eligibleCell(l,s,b,top))columns.add(top);
            }
        }
        var feet=e.navigationFeetPosition();
        for(var top:columns.stream().sorted(Comparator
                .comparing((BlockPos k)->!ExteriorScaffoldFrame.column(p.shape(),k))
                .thenComparingDouble(k->k.distSqr(feet)+k.getY())).limit(12).toList()){
            var candidate=route(l,s,e,p,top);
            if(candidate==null || owned(l,b,top))continue;
            a.tower=candidate;
            return a.reason;
        }
        a.refused.clear();a.tryAgain=l.getGameTime()+100;
        return null;
    }
    static void release(BlueprintRecord b, CitizenRecord c){
        var a=JOBS.get(b);
        if(a!=null && a.resident.equals(c.id()))JOBS.remove(b);
    }
    private static void other(Assembly a,String failure){
        a.refused.add(a.tower.edge());a.tower=null;a.worker=null;a.reason=failure;
    }
    /** Pending safety work survives the last ordinary installation. It
     * competes for the same available worker slot, including after a veto. */
    static boolean assign(ServerLevel l, SettlementRecord s, CitizenRecord c, SettlementCitizenEntity e,Set<BlockPos> claimed){
        if(JOBS.isEmpty() || e==null || e.hasActiveConstructionMovement() || !e.onGround()
                || c.upperWorksite!=null || c.workState()!=CitizenWorkState.IDLE || c.manualReleasePending()
                || c.worksiteReleasePending() || !CitizenWorkService.constructionCapable(c.profession())
                || CitizenWorkService.schedulePhase(l.getDayTime(),c)!=CitizenWorkService.SchedulePhase.WORK)return false;
        for(var b:s.blueprints()){
            if(!outstanding(s,b))continue;
            var a=JOBS.get(b);
            if(a.tower==null || l.getGameTime()<a.tryAgain || c.id().equals(a.resident))continue;
            if(a.worker!=null){
                var active=s.citizen(a.worker);
                if(active!=null&&active.alive()&&b.id().equals(active.targetBlueprintId())
                        && active.workState()==CitizenWorkState.TO_BLUEPRINT
                        && CitizenWorkService.builderWithinCap(s,active,b.id()))continue;
                a.worker=null;
            }
            var id=b.id();
            var at=a.tower.top();
            if(claimed.contains(at) || b.permission.waiting(l) || s.community().danger(at)
                    || !CitizenWorkService.blueprintWorkAllowed(s,c,b,at)
                    || !com.hkin.exiledsettlement.terrain.TerrainService.allowed(s,b)
                    || c.preferredWorksiteId()!=null && !id.equals(c.preferredWorksiteId())
                    || b.assignmentMode()==com.hkin.exiledsettlement.building.WorksiteAssignmentMode.MANUAL
                            && !id.equals(c.preferredWorksiteId())
                    || !id.equals(c.preferredWorksiteId()) && !WorkTaskService.automaticSlotAvailable(s,b,at))continue;
            if(c.startTask(CitizenWorkState.TO_BLUEPRINT,at,null,id)){
                a.worker=c.id();claimed.add(at);return true;
            }
        }
        return false;
    }
    static boolean assist(ServerLevel l, SettlementSavedData data,SettlementRecord s,CitizenRecord c,SettlementCitizenEntity e){
        if(JOBS.isEmpty() || c.upperWorksite!=null || c.workState()!=CitizenWorkState.TO_BLUEPRINT)return false;
        var b=s.blueprint(c.targetBlueprintId());
        var a=JOBS.get(b);
        if(a==null || a.tower==null || b==null || l.getGameTime()<a.tryAgain
                || b.permission.waiting(l))return false;
        var resident=s.citizen(a.resident);
        if(resident==null || !resident.alive() || !b.anchor().equals(resident.upperWorksite)){
            JOBS.remove(b);return false;
        }
        if(a.worker!=null){
            var helper=s.citizen(a.worker);
            if(helper==null||!helper.alive()||!b.id().equals(helper.targetBlueprintId())
                    || !CitizenWorkService.builderWithinCap(s,helper,b.id()))a.worker=null;
        }
        if(c.id().equals(a.resident) || a.worker!=null && !a.worker.equals(c.id())
                || !CitizenWorkService.builderWithinCap(s,c,b.id())
                || CitizenWorkService.schedulePhase(l.getDayTime(),c)!=CitizenWorkService.SchedulePhase.WORK
                || com.hkin.exiledsettlement.settlement.CommunityLifeService.pausesConstruction(s,c))return false;
        var feet=e.navigationFeetPosition();
        var t=a.tower;
        if(a.worker==null && feet.getY()>b.anchor().getY()+1)return false;
        a.worker=c.id();
        if(e.hasActiveConstructionMovement())return true;
        int index=0;
        while(index<t.cells().size() && owned(l,b,t.cells().get(index)))index++;
        if(index==t.cells().size()){JOBS.remove(b);return false;}
        var next=t.cells().get(index);
        if(!eligibleCell(l,s,b,next) || !l.isEmptyBlock(next) || !CitizenWorkService.scaffoldSupported(l,next)){
            other(a,"SCAFFOLDING_EGRESS_BLOCKED");return false;
        }
        boolean onColumn=feet.getX()==next.getX() && feet.getZ()==next.getZ()
                && (owned(l,b,feet)||owned(l,b,feet.below()));
        if(!onColumn && !feet.equals(t.stand())){
            var failure=e.navigateTo(t.stand(),CitizenWorkService.WALK_SPEED);
            if(CitizenWorkService.terminalNavigationFailure(failure)){other(a,failure);return false;}
            CitizenWorkService.setActivity(data,c,e,CitizenActivity.BUILDING,failure);return true;
        }
        if(!e.onGround()&&!e.onClimbable())return true;
        if(e.getEyePosition().distanceToSqr(Vec3.atCenterOf(next))>16){
            var goal=onColumn?feet.above():t.root();
            if(!owned(l,b,goal) || !e.beginRecordedConstructionRoute(List.of(goal),.65)){
                other(a,"SCAFFOLDING_EGRESS_BLOCKED");return false;
            }
            return true;
        }
        if(!l.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,new AABB(next),
                v->v.isAlive()&&!v.isSpectator()).isEmpty())return true;
        e.stopSettlementNavigation();
        CitizenWorkService.setActivity(data,c,e,CitizenActivity.BUILDING,"");
        if(!b.effort.ready(l,c,b.id(),next,ConstructionEffort.Action.SCAFFOLD,
                Blocks.SCAFFOLDING.defaultBlockState(),10,CitizenToolSpeed.multiplier(c)))return true;
        if(!ConstructionOrder.ensureAccess(l,s,b,Items.SCAFFOLDING)){
            a.reason="MATERIALS_MISSING";a.worker=null;
            a.tryAgain=l.getGameTime()+40;
            CitizenWorkService.setActivity(data,c,e,CitizenActivity.BLOCKED,a.reason);
            return false;
        }
        var parent=index==0?null:t.cells().get(index-1);
        if(!CitizenWorkService.placeAndRegisterTemporaryFooting(l,data,s,b,c,e,next,
                Blocks.SCAFFOLDING.defaultBlockState(),Items.SCAFFOLDING,parent)){
            other(a,"PROTECTED_AREA");return false;
        }
        e.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
        if(next.equals(t.top()))JOBS.remove(b);
        return true;
    }
}
