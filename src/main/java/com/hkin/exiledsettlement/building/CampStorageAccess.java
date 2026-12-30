package com.hkin.exiledsettlement.building;

import com.hkin.exiledsettlement.citizen.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.*;
import org.jetbrains.annotations.Nullable;
import java.util.*;

/** Open camp loading aprons. Plans are short lived movement hints, never inventory locks. */
public final class CampStorageAccess {
    private record Trip(UUID store, BlockPos at, long progressed, double distance,
                        boolean detour, net.minecraft.world.level.pathfinder.Path path, int node) { }
    private static final Map<SettlementCitizenEntity, Long> DETOUR_RETRY = new WeakHashMap<>();

    public static boolean usesDetour(SettlementCitizenEntity entity, BlockPos target) {
        var trip = TRIPS.get(entity);
        return trip != null && trip.detour() && trip.at().equals(target);
    }
    private static final Map<SettlementCitizenEntity,Trip> TRIPS=new WeakHashMap<>();
    private static final Map<SettlementCitizenEntity,Map<BlockPos,Long>> RETRY=new WeakHashMap<>();
    private CampStorageAccess() { }

    public static boolean applies(BuildingRecord store) {
        return store.type()==BuildingType.WAGON && store.templateVersion()>=3;
    }

    public static void release(LivingEntity entity) { TRIPS.remove(entity);RETRY.remove(entity);DETOUR_RETRY.remove(entity); }

    /** A failed interaction must retain the rejected destination until another route is tried. */
    public static void abandon(ServerLevel level, LivingEntity entity) {
        var old=TRIPS.remove(entity);
        if(old!=null && entity instanceof SettlementCitizenEntity citizen)
            RETRY.computeIfAbsent(citizen,e->new HashMap<>()).put(old.at(),level.getGameTime()+80);
    }

    private static boolean free(ServerLevel level, SettlementCitizenEntity entity, BlockPos at) {
        if(!WarehouseInventoryService.canStand(level,at))return false;
        var box=entity.getBoundingBox().move(at.getX()+.5-entity.getX(),at.getY()-entity.getY(),at.getZ()+.5-entity.getZ());
        return level.noCollision(entity,box) && level.getEntitiesOfClass(LivingEntity.class,box.inflate(.1,0,.1),
                other->other!=entity && other.isAlive()).isEmpty();
    }

    private static boolean visible(ServerLevel level, LivingEntity entity, BlockPos at, BlockPos barrel) {
        if(!CitizenInteractionRange.containsAt(at,barrel))return false;
        var eye=new Vec3(at.getX()+.5,at.getY()+entity.getEyeHeight(),at.getZ()+.5);
        var hit=level.clip(new ClipContext(eye,Vec3.atCenterOf(barrel),ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,entity));
        return hit.getType()==HitResult.Type.MISS || hit.getBlockPos().equals(barrel);
    }

    /** Every registered barrel contributes reachable floor space, including the yard outside the shed. */
    public static List<BlockPos> stations(ServerLevel level, BuildingRecord store, SettlementCitizenEntity entity) {
        Set<BlockPos> cells=new LinkedHashSet<>();
        Set<BlockPos> blocked=new HashSet<>();
        var barrels=WarehouseInventoryService.loadedContainers(level,store);
        for(var barrel:barrels)for(int dx=-4;dx<=4;dx++)for(int dz=-4;dz<=4;dz++)for(int dy=-2;dy<=2;dy++) {
            var at=barrel.position().offset(dx,dy,dz);
            if(cells.contains(at)||blocked.contains(at)||!CitizenInteractionRange.containsAt(at,barrel.position()))continue;
            if(!WarehouseInventoryService.canStand(level,at)||level.getBlockEntity(at.below()) instanceof net.minecraft.world.Container){
                blocked.add(at);
            }else if(visible(level,entity,at,barrel.position()))cells.add(at);
        }
        return List.copyOf(cells);
    }

    @Nullable public static BlockPos destination(ServerLevel level, BuildingRecord store, SettlementCitizenEntity entity) {
        if(WarehouseInventoryService.canInteract(level,store,entity)) { release(entity); return entity.navigationFeetPosition(); }
        var old=TRIPS.get(entity);
        if(old!=null && (level.getGameTime()-old.progressed()>40 || entity.getNavigation().isDone()
                && entity.distanceToSqr(Vec3.atBottomCenterOf(old.at()))<2.25)) {
            RETRY.computeIfAbsent(entity,e->new HashMap<>()).put(old.at(),level.getGameTime()+80);
            TRIPS.remove(entity);
        }
        return choose(level,store,entity,stations(level,store,entity),true);
    }

    @Nullable public static BlockPos waiting(ServerLevel level, BuildingRecord store, SettlementCitizenEntity entity) {
        var loading=new HashSet<>(stations(level,store,entity));
        Set<BlockPos> candidates=new LinkedHashSet<>();
        for(var at:loading)for(var direction:net.minecraft.core.Direction.Plane.HORIZONTAL)
            for(int distance=1;distance<=3;distance++) {
                var p=at.relative(direction,distance);
                if(!loading.contains(p) && WarehouseInventoryService.canStand(level,p))candidates.add(p);
            }
        return choose(level,store,entity,new ArrayList<>(candidates),false);
    }

    @Nullable private static BlockPos choose(ServerLevel level, BuildingRecord store, SettlementCitizenEntity entity,List<BlockPos> candidates,boolean loading) {
        long now=level.getGameTime();
        var retry=RETRY.computeIfAbsent(entity,e->new HashMap<>());retry.entrySet().removeIf(e->e.getValue()<=now);
        TRIPS.entrySet().removeIf(entry->!entry.getKey().isAlive() || entry.getKey().isRemoved()
                || entry.getKey().level()==level && (now<entry.getValue().progressed()
                || now-entry.getValue().progressed()>40));
        var old=TRIPS.get(entity);
        if(old!=null && old.store().equals(store.id()) && candidates.contains(old.at()) && free(level,entity,old.at())) {
            double distance=entity.distanceToSqr(Vec3.atBottomCenterOf(old.at()));
            var path=entity.getNavigation().getPath();
            int node=path==null?0:path.getNextNodeIndex();
            boolean advanced=distance<old.distance()-.1 || path!=null && path==old.path() && node>old.node();
            if(advanced || old.path()!=path)
                TRIPS.put(entity,new Trip(store.id(),old.at(),advanced?now:old.progressed(),
                        advanced?distance:old.distance(),old.detour(),path,node));
            return old.at();
        }
        TRIPS.remove(entity);
        // Prefer spreading approaching residents, without reserving or excluding a cell.
        // Only an actual body/collision can make a position unavailable.
        var traffic=new HashMap<BlockPos,Integer>();
        for(var entry:TRIPS.entrySet())if(entry.getKey().level()==level && entry.getValue().store().equals(store.id()))
            traffic.merge(entry.getValue().at(),1,Integer::sum);
        var origin=entity.blockPosition();
        var ranked=new ArrayList<>(candidates);
        ranked.sort(Comparator.comparingDouble(at->at.distSqr(origin)+16*traffic.getOrDefault(at,0)));
        ranked.removeIf(at->retry.containsKey(at)||!free(level,entity,at));
        var group=new ArrayList<BlockPos>();
        boolean triedNear=false;
        for(var at:ranked){
            group.add(at);
            if(!triedNear && group.size()==8){
                var choice=entity.findReachableStation(group);
                if(choice!=null)return remember(store,entity,choice,now,false);
                group.clear();
                triedNear=true;
            }
        }
        var choice=entity.findReachableStation(group);
        if(choice!=null)return remember(store,entity,choice,now,false);
        if(!loading || ranked.isEmpty() || now<DETOUR_RETRY.getOrDefault(entity,0L))return null;
        // A nearby apron can be separated by a cliff. Only widen after both ordinary probes failed.
        DETOUR_RETRY.put(entity,now+80);
        var detour=entity.findCampDetour(ranked);
        return detour==null?null:remember(store,entity,detour,now,true);
    }

    private static BlockPos remember(BuildingRecord store,SettlementCitizenEntity entity,BlockPos at,long now,boolean detour){
        TRIPS.put(entity,new Trip(store.id(),at,now,entity.distanceToSqr(Vec3.atBottomCenterOf(at)),detour,null,0));
        return at;
    }
}
