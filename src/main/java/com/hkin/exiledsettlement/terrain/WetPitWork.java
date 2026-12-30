package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.blueprint.BlueprintRecord;
import com.hkin.exiledsettlement.blueprint.SiteStock;
import com.hkin.exiledsettlement.citizen.*;
import com.hkin.exiledsettlement.road.BridgeConstructionSequence;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.nbt.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

import java.util.*;

/** New manual water orders only. A column is paid at launch and advances only
 * on a witnessed vanilla landing. Neither the worker nor a timer owns a drop. */
@EventBusSubscriber(modid="exiledsettlement")
public final class WetPitWork {
    private static final String KEY="exiledsettlement:pit_drop";
    private static final int SETTLE_TICKS=3;
    private record Column(int first,int cap) {}
    private final TerrainProject project;
    private final Map<Long,Column> columns=new LinkedHashMap<>();
    private final Map<Integer,Long> rejected=new HashMap<>();
    private int waterCells;
    public boolean onlyWater(){return waterCells==project.steps.size();}
    private final Map<Integer,Flight> flights=new HashMap<>();
    private static final class Flight {
        final UUID entity;
        final UUID worker, citizen;
        final SiteStock receipt;
        long landed=-1;
        String issue="";
        BlockSnapshot before;
        Flight(UUID entity,UUID worker,UUID citizen,SiteStock receipt){
            this.entity=entity;this.worker=worker;this.citizen=citizen;this.receipt=receipt;
        }
    }

    public WetPitWork(TerrainProject p) {
        project=p;
        if(!p.pitFill || !p.explicit)throw new IllegalArgumentException("Expected a manual pit");
        for(int i=0;i<p.steps.size();) {
            int start=i;
            long key=key(p.steps.get(i).position());
            boolean wet=false;
            while(i<p.steps.size() && key(p.steps.get(i).position())==key){
                wet|=TerrainService.replaceableWater(p.steps.get(i).original());
                i++;
            }
            if(!wet)continue;
            for(int k=start;k<i;k++){
                var step=p.steps.get(k);
                if(step.position().getY()!=p.anchor.getY()-(i-1-k) || step.target().is(Blocks.GRAVEL)!=(k<i-1))
                    throw new IllegalArgumentException("Broken wet pit column");
            }
            waterCells+=i-start;
            columns.put(key,new Column(start,i-1));
        }
    }
    private static long key(BlockPos at){return BlockPos.asLong(at.getX(),0,at.getZ());}
    public boolean owns(BlockPos at){return at!=null && columns.containsKey(key(at));}
    public boolean issued(int index){return flights.containsKey(index);}
    public int inTransit(){return flights.size();}
    private int next(Column col){return project.finished.nextClearBit(col.first);}
    public boolean current(BlockPos at){
        var col=columns.get(key(at));
        if(col==null)return false;
        int i=next(col);
        return i<=col.cap && !issued(i) && project.steps.get(i).position().equals(at);
    }
    public List<Integer> frontier(){
        var out=new ArrayList<Integer>();
        for(var col:columns.values()){
            int i=next(col);
            if(i<=col.cap && !issued(i))out.add(i);
        }
        return out;
    }

    /** The order's own new land becomes a station only after the cap and
     * its entire support column have passed actual settlement checks. */
    private boolean supported(ServerLevel level,Column col,int index){
        var bottom=project.steps.get(col.first).position().below();
        if(!TerrainSurface.ground(level,bottom) || !bearing(level,bottom))return false;
        for(int i=col.first;i<index;i++){
            var step=project.steps.get(i);
            if(!project.finished.get(i) || !level.getBlockState(step.position()).equals(step.target()))return false;
        }
        return true;
    }
    private boolean firm(ServerLevel level,BlockPos feet) {
        if(!level.hasChunkAt(feet) || !BridgeConstructionSequence.dryStand(level,feet)
                || !TerrainWorkSafety.safeStation(level,feet))return false;
        var ground=feet.below();
        var col=columns.get(key(ground));
        if(col!=null && (ground.getY()!=project.anchor.getY() || !supported(level,col,col.cap+1)))return false;
        var state=level.getBlockState(ground);
        if(!TerrainSurface.ground(level,ground,state) || !state.isFaceSturdy(level,ground,Direction.UP))return false;
        // A natural sand bank is valid when its sediment rests on solid ground.
        return bearing(level,ground);
    }
    private boolean bearing(ServerLevel level,BlockPos ground){
        while(level.getBlockState(ground).getBlock() instanceof FallingBlock){
            ground=ground.below();
            if(level.isOutsideBuildHeight(ground) || !TerrainSurface.ground(level,ground))return false;
        }
        return !FallingBlock.isFree(level.getBlockState(ground));
    }
    public boolean arrived(ServerLevel level,BlockPos feet,BlockPos target){
        int dx=Math.abs(feet.getX()-target.getX()), dz=Math.abs(feet.getZ()-target.getZ());
        return Math.max(dx,dz)==1 && Math.abs(feet.getY()-project.anchor.getY()-1)<=1 && firm(level,feet);
    }
    private boolean stations(ServerLevel level,BlockPos target,SettlementCitizenEntity actor,List<BlockPos> out){
        for(int dx=-1;dx<=1;dx++)for(int dz=-1;dz<=1;dz++)if(dx!=0||dz!=0){
            var base=target.offset(dx,0,dz).atY(project.anchor.getY()+1);
            for(int y=0;y<=2;y++){
                var feet=y==0?base:y==1?base.above():base.below();
                if(!firm(level,feet))continue;
                if(out==null)return true;
                if(actor.canStandAtPosition(feet))out.add(feet);
            }
        }
        return out!=null && !out.isEmpty();
    }
    public BlockPos approach(ServerLevel level,SettlementCitizenEntity actor,BlockPos target){
        var options=new ArrayList<BlockPos>();
        if(!stations(level,target,actor,options))return null;
        options.sort(Comparator.comparingDouble(a->a.distSqr(actor.blockPosition())));
        return actor.findReachableStation(options);
    }
    public String guard(ServerLevel l,BlockPos at){
        if(!current(at))return "FARM_EARTHWORK_LAYER_WAITING";
        var col=columns.get(key(at));
        int i=next(col);
        if(rejected.getOrDefault(i,0L)>l.getGameTime())return "PROTECTED_AREA";
        if(!supported(l,col,i))return "FARM_EARTHWORK_NO_SUPPORT";
        if(!stations(l,at,null,null))return "CONSTRUCTION_SITE_NO_ROUTE";
        if(i<col.cap && !clearPath(l,at))return "FARM_EARTHWORK_OCCUPIED";
        return "";
    }
    private BlockPos mouth(BlockPos at){return at.atY(project.anchor.getY()+1);}
    private boolean clearPath(ServerLevel l,BlockPos at){
        return openColumn(l,at) && !occupied(l,at,mouth(at).getY()+1);
    }
    private boolean openColumn(ServerLevel l,BlockPos at){
        var top=mouth(at);
        if(l.isOutsideBuildHeight(top)||!l.getBlockState(top).isAir())return false;
        for(int y=at.getY();y<top.getY();y++){
            var state=l.getBlockState(at.atY(y));
            if(!state.isAir() && !state.is(Blocks.WATER))return false;
        }
        return true;
    }
    private boolean occupied(ServerLevel l,BlockPos at,double ceiling){
        return !l.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                new AABB(at).expandTowards(0,Math.max(0,ceiling-at.getY()-1),0),e->e.isAlive()&&!e.isSpectator()).isEmpty()
                || WaterEgress.blocksExit(l,at);
    }

    /** Only call inside the regular one-unit payment and construction journal. */
    public String launch(ServerLevel l,SettlementRecord town,BlueprintRecord site,int index,SettlementCitizenEntity actor,UUID citizen,SiteStock receipt){
        var step=project.steps.get(index);
        var at=step.position();
        var source=mouth(at);
        if(!step.target().is(Blocks.GRAVEL)||!current(at)||!arrived(l,actor.navigationFeetPosition(),at)
                || !l.isPositionEntityTicking(at) || !clearPath(l,at))return "CONSTRUCTION_SITE_NO_ROUTE";
        if(PlayerWorksService.protectedAt(town,source) || town.terrain().suppressed.contains(source.asLong())
                || com.hkin.exiledsettlement.road.RoadSpaceData.get(l).contains(source))return "PROTECTED_AREA";
        var snapshot=BlockSnapshot.create(l.dimension(),l,source,FoundationPlacement.STAGED);
        var gravel=Blocks.GRAVEL.defaultBlockState();
        if(!l.setBlock(source,gravel,FoundationPlacement.STAGED))return "PROTECTED_AREA";
        if(EventHooks.onBlockPlace(actor,snapshot,Direction.UP) || !l.getBlockState(source).is(Blocks.GRAVEL)
                || site.cancellationQueued() || town.blueprint(project.id)!=site || project.cancelled){
            snapshot.restore(FoundationPlacement.STAGED);
            return "PROTECTED_AREA";
        }
        var entity=FallingBlockEntity.fall(l,source,gravel);
        if(l.getEntity(entity.getUUID())!=entity || !entity.isAlive())return "PROTECTED_AREA";
        var tag=new CompoundTag();
        tag.putUUID("Town",town.id());tag.putUUID("Order",project.id);tag.putInt("Index",index);
        entity.getPersistentData().put(KEY,tag);
        flights.put(index,new Flight(entity.getUUID(),actor.getUUID(),citizen,receipt));
        SettlementSavedData.get(l).touch();
        return "";
    }

    private record Active(SettlementRecord town,WetPitWork work,int index,Flight flight) {}
    private static Active owner(ServerLevel l,FallingBlockEntity e){
        var tag=e.getPersistentData().getCompound(KEY);
        if(!tag.hasUUID("Town")||!tag.hasUUID("Order"))return null;
        var town=SettlementSavedData.get(l).findById(tag.getUUID("Town")).orElse(null);
        var p=town==null?null:town.terrain().projects.get(tag.getUUID("Order"));
        if(p==null || p.wetPit==null)return null;
        int index=tag.getInt("Index");
        var f=p.wetPit.flights.get(index);
        return f!=null && f.entity.equals(e.getUUID())?new Active(town,p.wetPit,index,f):null;
    }
    /** Only the intercepted, still-live entity or a verified complete rollback
     * can return the signed lot. Missing entities never imply a credit. */
    private static void recover(ServerLevel level,Active active){
        var work=active.work;
        if(!work.flights.remove(active.index,active.flight))return;
        var site=active.town.blueprint(work.project.id);
        var stock=active.flight.receipt;
        if(site!=null && !site.cancellationQueued() && !work.project.cancelled){
            stock.transfer(level,site.materials());
            work.rejected.put(active.index,level.getGameTime()+80);
        }else active.town.refundConstruction(level,stock);
        SettlementSavedData.get(level).touch();
    }
    @SubscribeEvent
    public static void falling(EntityTickEvent.Pre event){
        if(!(event.getEntity() instanceof FallingBlockEntity e)||!(e.level() instanceof ServerLevel l)
                || !e.getPersistentData().contains(KEY))return;
        var active=owner(l,e);
        // A stale entity from a different chunk save cannot mint an item or
        // replace a block. A cancelled order has already paid for this drop.
        if(active==null || active.flight.landed>=0 || !active.flight.issue.isEmpty()){
            event.setCanceled(true);e.discard();return;
        }
        var work=active.work;
        var p=work.project;
        var at=p.steps.get(active.index).position();
        var f=active.flight;
        var site=active.town.blueprint(p.id);
        if(!active.town.construction.clear()){event.setCanceled(true);return;}
        // A passing resident can brush the mouth after launch. Never lose or
        // reissue that unit. Only the volume still ahead of the fall matters.
        if(site!=null && !site.cancellationQueued() && !p.cancelled && work.occupied(l,at,e.getBoundingBox().maxY)){
            event.setCanceled(true);return;
        }
        if(site==null || site.cancellationQueued() || p.cancelled
                || !work.supported(l,work.columns.get(key(at)),active.index)
                || key(e.blockPosition())!=key(at) || !work.openColumn(l,at)
                || !PitFillPlan.guard(l,active.town,p,p.steps.get(active.index)).isEmpty()){
            event.setCanceled(true);
            e.discard();
            recover(l,active);return;
        }
        f.before=BlockSnapshot.create(l.dimension(),l,at,Block.UPDATE_ALL);
    }
    @SubscribeEvent
    public static void landed(EntityTickEvent.Post event){
        if(!(event.getEntity() instanceof FallingBlockEntity e)||!(e.level() instanceof ServerLevel l)
                || !e.isRemoved() || !e.getPersistentData().contains(KEY))return;
        var active=owner(l,e);
        if(active==null)return;
        var p=active.work.project;
        var at=p.steps.get(active.index).position();
        var f=active.flight;
        if(f.before==null || !e.blockPosition().equals(at) || !l.getBlockState(at).is(Blocks.GRAVEL)){
            f.issue="砂砾落点异常，请核查";
        }else{
            var actor=l.getEntity(f.worker);
            if(EventHooks.onBlockPlace(actor==null?e:actor,f.before,Direction.UP)){
                if(l.getBlockState(at).is(Blocks.GRAVEL) && f.before.restore()
                        && l.getBlockState(at).equals(f.before.getState()))recover(l,active);
                else f.issue="落点受保护，回退结果待核查";
            }else if(!l.getBlockState(at).is(Blocks.GRAVEL)){
                f.issue="落点在保护检查中变化，请核查";
            }else{
                // A landed unit already belongs to the world even if the order
                // is cancelled during the stability check. Never debit it twice.
                f.landed=l.getGameTime();
                f.receipt.recordSpent(l,active.town,f.citizen);
            }
        }
        f.before=null;
        SettlementSavedData.get(l).touch();
    }

    public void tick(ServerLevel level,SettlementRecord town) {
        if(flights.isEmpty()||project.cancelled||project.completed)return;
        for(var it=flights.entrySet().iterator();it.hasNext();){
            var entry=it.next();var f=entry.getValue();int index=entry.getKey();
            if(f.landed<0 || !f.issue.isEmpty() || level.getGameTime()-f.landed<SETTLE_TICKS)continue;
            var at=project.steps.get(index).position();
            if(!level.hasChunkAt(at)||!level.isPositionEntityTicking(at))continue;
            if(!level.getBlockState(at).is(Blocks.GRAVEL)||!supported(level,columns.get(key(at)),index)){
                f.issue="落地砂砾或支撑已变化，请核查";
            }else{
                try(var receipt=town.construction.start(level,town,project.id,"pit_landed",at,
                        Blocks.GRAVEL.defaultBlockState(),null,0)){
                    if(!receipt.ready())continue;
                    project.mark(index);it.remove();receipt.commit();
                }
            }
            SettlementSavedData.get(level).touch();
        }
    }
    public String status(ServerLevel level){
        for(var e:flights.entrySet()){
            var f=e.getValue();var at=project.steps.get(e.getKey()).position();
            if(!f.issue.isEmpty())return f.issue+" @ "+at.toShortString();
            if(f.landed<0 && level.getEntity(f.entity)==null)return "等待核实在途砂砾 @ "+at.toShortString();
        }
        return "砂砾在途或待落稳 "+inTransit()+" 块";
    }
    public CompoundTag save(){
        var tag=new CompoundTag();tag.putInt("Version",1);
        var list=new ListTag();
        flights.forEach((index,f)->{
            var row=new CompoundTag();row.putInt("Index",index);row.putUUID("Entity",f.entity);
            row.putUUID("Citizen",f.citizen);row.put("Receipt",f.receipt.save());
            row.putUUID("Worker",f.worker);row.putLong("Landed",f.landed);row.putString("Issue",f.issue);
            list.add(row);
        });
        tag.put("Flights",list);return tag;
    }
    public static WetPitWork load(TerrainProject p,CompoundTag tag){
        if(tag.getInt("Version")!=1)throw new IllegalArgumentException("Unsupported wet pit order");
        var work=new WetPitWork(p);
        var list=tag.getList("Flights",Tag.TAG_COMPOUND);
        for(int i=0;i<list.size();i++){
            var row=list.getCompound(i);int index=row.getInt("Index");
            var step=p.steps.get(index);
            if(p.finished.get(index)||!step.target().is(Blocks.GRAVEL)||!work.current(step.position()))throw new IllegalArgumentException("Invalid gravel receipt");
            var receipt=new SiteStock();
            receipt.load(row.getCompound("Receipt"));
            var f=new Flight(row.getUUID("Entity"),row.getUUID("Worker"),row.getUUID("Citizen"),receipt);
            f.landed=row.getLong("Landed");f.issue=row.getString("Issue");work.flights.put(index,f);
        }
        return work;
    }
}
