package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.settlement.*;
import com.hkin.exiledsettlement.terrain.*;
import com.hkin.exiledsettlement.road.*;
import net.minecraft.core.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.*;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.phys.AABB;

/** Personal paid pit escape. Placed supports remain in the world, with no recovery job. */
public final class PitEscapeService {
    public static final int RESERVE = 16;
    private static final java.util.Set<Item> FILLER = java.util.Set.of(Items.DIRT, Items.COBBLESTONE,
            Items.STONE, Items.ANDESITE, Items.DIORITE, Items.GRANITE, Items.COBBLED_DEEPSLATE);
    public static boolean ordinary(ItemStack stack) {
        return !stack.isEmpty() && FILLER.contains(stack.getItem())
                && ItemStack.isSameItemSameComponents(stack, new ItemStack(stack.getItem()));
    }
    public static final class State {
        public BlockPos column, exit, cut;
        boolean rescue;
        public int ticks;
        public long lastTick, exitStarted;
        // Saved exits rediscover their route. Each placement rechecks only that short physical route.
        private java.util.List<BlockPos> exitRoute=java.util.List.of();
        public void clear() { rescue=false;column=null;exit=null;cut=null;ticks=0;lastTick=0;exitStarted=0;exitRoute=java.util.List.of(); }
        public CompoundTag save() {
            var t=new CompoundTag();if(column!=null)t.putLong("Column",column.asLong());
            if(exit!=null)t.putLong("Exit",exit.asLong());if(cut!=null)t.putLong("Cut",cut.asLong());
            if(rescue)t.putBoolean("Rescue",true);
            t.putInt("Ticks",ticks);t.putLong("LastTick",lastTick);t.putLong("ExitStarted",exitStarted);return t;
        }
        public void load(CompoundTag t) {
            clear();if(t.contains("Column"))column=BlockPos.of(t.getLong("Column"));
            if(t.contains("Exit"))exit=BlockPos.of(t.getLong("Exit"));if(t.contains("Cut"))cut=BlockPos.of(t.getLong("Cut"));
            rescue=exit!=null && t.getBoolean("Rescue");
            ticks=Math.max(0,t.getInt("Ticks"));lastTick=Math.max(0,t.getLong("LastTick"));
            exitStarted=Math.max(0,t.getLong("ExitStarted"));
        }
    }
    /**
     * Standby blocks are not equipment orders. Use compatible loose blocks
     * first. Stocking up is incidental to a real visit, never a reason for a
     * trip. Do not take masonry from a store, or pre-empt an active site for
     * spare soil. Actual rescues have their own payment path below.
     */
    public static void topUp(ServerLevel level, SettlementRecord town, CitizenRecord worker,
                             SettlementCitizenEntity entity) {
        if (worker.profession() != CitizenProfession.WORKER
                || worker.pitReserve().getCount() >= RESERVE) return;
        boolean constructing = !town.blueprints().isEmpty();
        int packed = worker.reservePitBlocks(stack -> !constructing || stack.is(Items.DIRT), RESERVE);
        if (packed > 0) SettlementSavedData.get(level).touch();
        var material = new ItemStack(Items.DIRT);
        int space = worker.pitCapacityFor(material);
        if (space == 0) return;
        if (town.creativeCoreInstalled() && SettlementCoreInteractionService.canReceiveSupply(level, town, entity)) {
            accept(level, town, worker, entity, null, material.copyWithCount(space));
            return;
        }
        for (var store : SettlementInventoryService.warehouses(town)) {
            if (!PublicStores.eligible(level, town, store)
                    || !WarehouseInventoryService.canInteract(level, store, entity)) continue;
            if (WarehouseInventoryService.hasCreativeSupply(level, store)) {
                accept(level, town, worker, entity, store, material.copyWithCount(space));
                return;
            }
            if (constructing) continue;
            var stock = WarehouseInventoryService.extractItemForResident(level, store, entity,
                    Items.DIRT, space, worker::pitCapacityFor);
            if (stock.isEmpty()) continue;
            accept(level, town, worker, entity, store, stock);
            return;
        }
    }
    private static void accept(ServerLevel level, SettlementRecord town, CitizenRecord worker,
                               SettlementCitizenEntity entity, BuildingRecord store, ItemStack stock) {
        int moved = worker.receivePitBlocks(stock);
        if (moved < stock.getCount() && store != null) {
            var remainder = WarehouseInventoryService.insertForResident(level, store, entity,
                    stock.copyWithCount(stock.getCount() - moved));
            if (!remainder.isEmpty()) entity.spawnAtLocation(remainder);
        }
        if (moved == 0) return;
        SettlementSavedData.get(level).touch();
        com.hkin.exiledsettlement.debug.SaveAcceptanceService.action(level, worker, "pit_reserve_pickup",
                store == null ? town.corePosition() : store.position(), stock.getItem().toString(), moved);
    }
    /** An autonomous resident can be trapped before ever reaching a
     * supply station. A verified open exit can use public construction
     * stock after the personal emergency slot. This is a quote only.
     * Recorded public work in the same column retains its own funding. */
    static int rescueStock(ServerLevel level,SettlementRecord town,CitizenRecord worker) {
        int carried=worker.inventory().stream().filter(PitEscapeService::ordinary).mapToInt(ItemStack::getCount).sum();
        if(carried>=RESERVE || !town.terrain().enabled || !town.autonomous()
                || !town.construction.clear())return carried;
        int missing=RESERVE-carried;
        var bill=java.util.Map.<Item,Integer>of(Items.DIRT,missing,Items.COBBLESTONE,missing);
        int shortfall=ConstructionOrder.shortages(level,town,bill,java.util.Map.of())
                .values().stream().mapToInt(Integer::intValue).sum();
        return Math.min(RESERVE,carried+missing*2-shortfall);
    }
    private static boolean placeAllowed(ServerLevel l, SettlementRecord s, BlockPos at) {
        return supportSite(l,s,at) && l.getBlockState(at).isAir();
    }
    static boolean supportSite(ServerLevel l, SettlementRecord s, BlockPos at) {
        return supportSite(l,s,at,null);
    }
    static boolean supportSite(ServerLevel l, SettlementRecord s, BlockPos at,TerrainProject payingOrder) {
        if(!l.hasChunkAt(at) || l.isOutsideBuildHeight(at) || !s.contains(at) || at.equals(s.corePosition())
                || s.community().danger(at) || s.decorations().forbidden(at)
                || s.terrain().suppressed.contains(at.asLong()) || BridgeService.column(s,at)
                || RoadSpaceData.get(l).contains(at) || RoadSpaceData.get(l).playerSurface(at)!=null)return false;
        if(s.buildings().stream().anyMatch(b->b.active() && b.contains(at)))return false;
        for(var b:s.formalBlueprints())if(!b.cancellationQueued()){
            var goal=BlueprintTemplates.create(b).placementAt(at);
            if(goal!=null && (goal.state().isAir() || goal.mode().isFinalStructure()))return false;
        }
        // A personal support must not occupy an unpaid operation of an active ground project.
        if(s.terrain().projectsAtStream(at).anyMatch(project -> {
            if (project==payingOrder) return false;
            var site=s.blueprint(project.id);
            if(site==null || site.cancellationQueued() || project.cancelled || project.completed || project.heightSuperseded)return false;
            return project.indices(at).stream().anyMatch(index -> index>=project.cursor
                    && !project.finished.get(index) && !project.abandoned.get(index));
        }))return false;
        return true;
    }
    private static boolean clearable(ServerLevel l, SettlementRecord s, CitizenRecord c, BlockPos at) {
        var state=l.getBlockState(at);
        if(!l.getFluidState(at).isEmpty())return false;
        if (state.isAir()) return true;
        // A worker may already be standing in wild grass. Remove it through the
        // protected clearance job before paying for the first support.
        if (state.getCollisionShape(l,at).isEmpty()
                && !(state.is(Blocks.SHORT_GRASS) || state.is(Blocks.TALL_GRASS) || state.is(Blocks.FERN))) return false;
        if(!WorkerAccessService.allowed(l,s,at,c))return false;
        var tag=state.is(BlockTags.MINEABLE_WITH_PICKAXE)?ItemTags.PICKAXES:
                state.is(BlockTags.MINEABLE_WITH_AXE)?ItemTags.AXES:state.is(BlockTags.MINEABLE_WITH_SHOVEL)?ItemTags.SHOVELS:null;
        return tag==null || c.hasInventoryItem(stack->stack.is(tag)
                && (!state.requiresCorrectToolForDrops() || stack.isCorrectToolForDrops(state)));
    }
    /** Read-only search for an existing bank, never a promised public ground height. */
    public static BlockPos preview(ServerLevel l, SettlementRecord s, CitizenRecord c, SettlementCitizenEntity e) {
        return preview(l,s,c,e,false);
    }
    private static BlockPos preview(ServerLevel l,SettlementRecord s,CitizenRecord c,SettlementCitizenEntity e,boolean navigationFailed){
        var feet=e.navigationFeetPosition();
        if(c.profession()!=CitizenProfession.WORKER || !e.onGround() || e.isInWater()
                || e.hasActiveConstructionMovement() || e.isConstructionAccessRetreating()
                || !l.getBlockState(feet.below()).isFaceSturdy(l,feet.below(),Direction.UP))return null;
        // A normal adjacent way out takes precedence over building a pillar.
        if(!navigationFailed)for(var d:Direction.Plane.HORIZONTAL)for(int dy:new int[]{0,-1}){
            var next=feet.relative(d).above(dy);
            if(e.canStandAtPosition(next) && l.getFluidState(next.below()).isEmpty()
                    && e.canTraverseRecordedConstructionEdge(feet,next))return null;
        }
        // A real one-block bank needs a bounded physical step, not a pillar.
        // This also works inside a protected building where placing at the
        // resident's feet would correctly be forbidden.
        for(var d:Direction.Plane.HORIZONTAL){
            var next=feet.relative(d).above();
            if(e.canStandAtPosition(next) && l.getFluidState(next.below()).isEmpty()
                    && e.canTraverseRecordedConstructionEdge(feet,next))return next;
        }
        return pillarExit(l,s,c,e,feet,navigationFailed);
    }

    /** A hauler can be under an intact road with a shaft a couple of steps away.
     * Look for a proven exit on dry, connected footing. Walk one edge at a time
     * and run the full safety check again on arrival before changing any block. */
    static BlockPos stepTowardOpening(ServerLevel l, SettlementRecord s, CitizenRecord c, SettlementCitizenEntity e) {
        var here = e.navigationFeetPosition();
        if (!e.onGround() || e.isInWater() || e.hasActiveConstructionMovement()
                || e.isConstructionAccessRetreating() || !dryStanding(l,s,e,here)) return null;
        record Walk(BlockPos at, BlockPos first, int steps) {}
        var queue = new java.util.ArrayDeque<Walk>();
        var seen = new java.util.HashSet<BlockPos>();
        queue.add(new Walk(here, null, 0));
        seen.add(here);
        int reach=s.autonomous()?5:3;
        while (!queue.isEmpty() && seen.size() <= 32) {
            var walk = queue.removeFirst();
            var at = walk.at();
            if (l.canSeeSky(at.above()) && pillarExit(l,s,c,e,at,true) != null) return walk.first();
            if (walk.steps() == reach) continue;
            for (var d : Direction.Plane.HORIZONTAL) for (int y : new int[]{0,-1,1}) {
                var next = at.relative(d).above(y);
                if (seen.contains(next) || Math.abs(next.getY() - here.getY()) > reach-2 || !dryStanding(l,s,e,next)
                        || !e.canTraverseRecordedConstructionEdge(at,next)) continue;
                seen.add(next);
                queue.add(new Walk(next, walk.first() == null ? next : walk.first(), walk.steps() + 1));
            }
        }
        return null;
    }

    private record Search(BlockPos feet, long checkAt, long walkingUntil) {}
    private static final java.util.Map<CitizenRecord,Search> BANKS=new java.util.WeakHashMap<>();

    /** A stalled worker sometimes gets a new digging assignment every few
     * seconds inside the same hollow. Check physical movement across those
     * assignments, then approach a proven exit one ordinary edge at a time. */
    static boolean seekBank(ServerLevel l, SettlementRecord s, CitizenRecord c,
                            SettlementCitizenEntity e, long lastAction) {
        if (!s.autonomous() || c.profession()!=CitizenProfession.WORKER
                || c.workState()!=CitizenWorkState.TO_BLUEPRINT || c.targetPosition()==null
                || c.workerAccess.block!=null || c.workerAccess.fillSite!=null || c.pitEscape.exit!=null
                || e.isConstructionAccessRetreating() || e.isPassenger()) return false;
        var feet=e.navigationFeetPosition();
        var now=l.getGameTime();
        var old=BANKS.get(c);
        boolean walking=old!=null && old.walkingUntil()>now;
        if (walking && e.hasActiveConstructionMovement()) return true;
        if (!e.onGround() || e.isInWater() || e.hasActiveConstructionMovement()) return false;
        if (now-lastAction<240 || !walking && (feet.getY()>s.corePosition().getY()-4
                || feet.getY()+3>c.targetPosition().getY())) {
            BANKS.remove(c);
            return false;
        }
        if (!walking) {
            if (old==null || feet.distSqr(old.feet())>25 || now-old.checkAt()>600) {
                BANKS.put(c,new Search(feet.immutable(),now+240,0));
                return false;
            }
            if (now<old.checkAt()) return false;
        }
        BANKS.put(c,new Search(feet.immutable(),now+240,0));
        if (onBuilding(l,s,feet) || s.community().danger(feet)) return false;
        var step=stepTowardOpening(l,s,c,e);
        if (step!=null && e.beginAdjacentConstructionMovement(step,.65)) {
            BANKS.put(c,new Search(feet.immutable(),now+240,walking ? old.walkingUntil() : now+100));
            return true;
        }
        return l.canSeeSky(feet.above()) && pillarExit(l,s,c,e,feet,true)!=null && request(l,s,c,e);
    }

    /** A pending public fill must be paid as engineering work. Its final cap can
     * be well above an existing bank. Climb just far enough to step out, checking
     * the live column again after each normal work action. */
    static Integer publicBank(ServerLevel level, SettlementRecord s, CitizenRecord c,
                              SettlementCitizenEntity e, BlueprintRecord site, BlockPos feet) {
        if (!s.autonomous() || !site.terrainProject().publicGround || s.terrain().publicPaused
                || c.pitEscape.exit!=null || e.isConstructionAccessRetreating()
                || s.community().danger(feet)
                || !level.getBlockState(feet.below()).isFaceSturdy(level,feet.below(),Direction.UP)
                || !level.getFluidState(feet).isEmpty()) return null;
        // A hillside can contain a pit above the core. Only inspect local
        // walkability when an actual column is waiting under this resident.
        Integer top=WorkerAccessService.foundationColumnSurface(site,feet);
        if (top==null || groundWayOut(level,s,e,feet)) return null;
        for (int y=feet.getY(); y<=top; y++) {
            var landing=feet.atY(y+1);
            for (var dir:Direction.Plane.HORIZONTAL) for (int dy:new int[]{0,1,-1}) {
                var exit=landing.relative(dir).above(dy);
                if (exit.getY()<=feet.getY()+1 || !dryStanding(level,s,e,exit)
                        || !e.canTraverseRecordedConstructionEdge(landing,exit)
                        || !groundExit(level,s,e,feet,exit)) continue;
                if (WorkerAccessService.canRaiseFoundation(level,s,c,e,site,feet,y)) return y;
            }
        }
        return null;
    }

    private static BlockPos pillarExit(ServerLevel l, SettlementRecord s, CitizenRecord c,
                                       SettlementCitizenEntity e, BlockPos feet, boolean navigationFailed) {
        // Failure to reach a work/supply goal is not evidence of a pit. Search
        // the actual connected footing before changing the resident's column.
        if(groundWayOut(l,s,e,feet))return null;
        int stock=c.inventory().stream().filter(PitEscapeService::ordinary).mapToInt(ItemStack::getCount).sum();
        for(int rise=1;rise<=Math.min(RESERVE,stock);rise++){
            var landing=feet.above(rise);boolean valid=true;
            for(int y=0;y<rise;y++){
                var at=feet.above(y);
                if(l.getBlockState(at).isAir()?!placeAllowed(l,s,at):!clearable(l,s,c,at)){valid=false;break;}
            }
            if(!valid || !clearable(l,s,c,landing) || !clearable(l,s,c,landing.above()))continue;
            for(var d:Direction.Plane.HORIZONTAL)for(int dy:new int[]{0,-1}){
                var exit=landing.relative(d).above(dy);
                // A flat neighbour inside a wide pit did not provide the
                // failed journey's exit. Pillar only to a real raised bank,
                // never one block up followed by walking back to the pit floor.
                if(navigationFailed && exit.getY()<=feet.getY()+1)continue;
                if(e.canStandAtPosition(exit) && l.getFluidState(exit).isEmpty() && l.getFluidState(exit.below()).isEmpty()
                        && e.canTraverseRecordedConstructionEdge(landing,exit)
                        && groundExit(l,s,e,feet,exit))return exit;
            }
        }
        return null;
    }
    /** The last step of a climb is a walk, not another foundation.
     * A shaped surface (path or stair) can be walked on if it rests
     * on actual ground. Never use it to start a new support column. */
    static boolean landing(ServerLevel level,BlockPos feet) {
        var at=feet.below();
        if(TerrainSurface.bearing(level,at))return true;
        return TerrainSurface.ground(level,at)
                && TerrainSurface.bearing(level,at.below());
    }
    static boolean dryStanding(ServerLevel l,SettlementRecord s,SettlementCitizenEntity e,BlockPos at){
        return l.hasChunkAt(at) && s.contains(at) && !s.community().danger(at)
                && l.getFluidState(at.below()).isEmpty() && e.canStandAtPosition(at);
    }
    static boolean onBuilding(ServerLevel l,SettlementRecord s,BlockPos feet){
        var floor=feet.below();
        for(var b:s.buildings())if(b.active() && aboveFootprint(floor,b.minCorner(),b.maxCorner())
                && (!com.hkin.exiledsettlement.fortification.FortificationService.type(b.type()) || b.containsColumn(floor)))return true;
        for(var b:s.formalBlueprints())if(!b.cancellationQueued()){
            var t=BlueprintTemplates.create(b);
            if(aboveFootprint(floor,t.minCorner(),t.maxCorner())
                    && (!com.hkin.exiledsettlement.fortification.FortificationService.type(t.type())
                    || com.hkin.exiledsettlement.fortification.FortificationService.column(t,floor)))return true;
        }
        return false;
    }
    private static boolean aboveFootprint(BlockPos at,BlockPos min,BlockPos max){
        return at.getX()>=min.getX() && at.getX()<=max.getX() && at.getZ()>=min.getZ()
                && at.getZ()<=max.getZ() && at.getY()>=min.getY();
    }
    /** Bounded, read-only local search, used only when requesting escape. Unknown space never proves entrapment. */
    private static boolean groundWayOut(ServerLevel l,SettlementRecord s,SettlementCitizenEntity e,BlockPos origin){
        return !HollowExit.contained(l,s,e,origin);
    }
    // Moving off a work face never authorizes a pillar or any block edit.
    // A walk may start inside a structure. Its destination must still lead
    // to supported ground outside, not the edge of a second roof.
    private enum ExitUse { WALK, BUILD_STEP, RESCUE }
    static boolean walkOff(ServerLevel l,SettlementRecord s,SettlementCitizenEntity e,BlockPos origin,BlockPos exit){
        return !groundRoute(l,s,e,origin,exit,ExitUse.WALK).isEmpty();
    }
    static boolean rescueBank(ServerLevel l,SettlementRecord s,SettlementCitizenEntity e,BlockPos origin,BlockPos exit){
        return !groundRoute(l,s,e,origin,exit,ExitUse.RESCUE).isEmpty();
    }
    static boolean groundExit(ServerLevel l,SettlementRecord s,SettlementCitizenEntity e,BlockPos origin,BlockPos exit){
        return !groundRoute(l,s,e,origin,exit).isEmpty();
    }
    private static java.util.List<BlockPos> groundRoute(ServerLevel l,SettlementRecord s,SettlementCitizenEntity e,BlockPos origin,BlockPos exit){
        return groundRoute(l,s,e,origin,exit,ExitUse.BUILD_STEP);
    }
    private static java.util.List<BlockPos> groundRoute(ServerLevel l,SettlementRecord s,SettlementCitizenEntity e,BlockPos origin,BlockPos exit,ExitUse use){
        if(!dryStanding(l,s,e,exit) || use!=ExitUse.WALK && onBuilding(l,s,exit))return java.util.List.of();
        var queue=new java.util.ArrayDeque<BlockPos>();var seen=new java.util.HashSet<BlockPos>();
        var previous=new java.util.HashMap<BlockPos,BlockPos>();
        // Test actual support at the lower end of either a climb or a descent.
        int base=Math.min(origin.getY(),exit.getY())-1;
        queue.add(exit);seen.add(exit);int visited=0;
        // A dry shelf is a walking surface, not a foundation. For an
        // emergency journey check the walk one edge at a time through
        // to an actual bearing column at least three blocks inland.
        boolean emergency=use==ExitUse.RESCUE;
        int reach=emergency?RESERVE:4;
        int limit=emergency?256:64;
        while(!queue.isEmpty() && visited++<limit){
            var at=queue.removeFirst();
            int distance=Math.abs(at.getX()-origin.getX())+Math.abs(at.getZ()-origin.getZ());
            if(distance>=3 && groundColumn(l,at,base) && !onBuilding(l,s,at)){
                var path=new java.util.LinkedList<BlockPos>();
                for(var node=at;node!=null;node=previous.get(node))path.addFirst(node);
                return java.util.List.copyOf(path);
            }
            for(var d:Direction.Plane.HORIZONTAL)for(int dy:new int[]{0,-1,1}){
                var next=at.relative(d).above(dy);
                // Judge the grade one step at a time. A bank may keep
                // climbing after the first landing. Require solid ground
                // under the climb, never a suspended span or another pit.
                int run=Math.abs(next.getX()-exit.getX())+Math.abs(next.getZ()-exit.getZ());
                if(run>reach || seen.contains(next) || next.getY()<exit.getY()-1
                        || next.getY()>exit.getY()+run
                        || !emergency && next.getY()>exit.getY() && !groundColumn(l,next,base))continue;
                if(emergency && !landing(l,next))continue;
                if(dryStanding(l,s,e,next) && (use==ExitUse.WALK || !onBuilding(l,s,next))
                        && e.canTraverseRecordedConstructionEdge(at,next)){seen.add(next);previous.put(next,at);queue.addLast(next);}
            }
        }
        return java.util.List.of();
    }
    private static boolean groundColumn(ServerLevel l,BlockPos at,int bottom){
        if(!landing(l,at))return false;
        for(int y=at.getY()-2;y>=bottom;y--){
            var p=new BlockPos(at.getX(),y,at.getZ());
            if(!com.hkin.exiledsettlement.terrain.TerrainSurface.bearing(l,p))return false;
        }
        return true;
    }
    static boolean rescue(ServerLevel l,SettlementSavedData data,SettlementRecord s,
                          CitizenRecord c,SettlementCitizenEntity e,BlockPos exit){
        var work=c.pitEscape;
        var feet=e.navigationFeetPosition();
        var route=groundRoute(l,s,e,feet,exit,ExitUse.RESCUE);
        if(route.isEmpty() || !HollowExit.canRaise(l,s,c,e,feet,exit.getY()))return false;
        work.clear();
        work.rescue=true;
        work.column=feet.immutable();
        work.exit=exit.immutable();
        work.exitRoute=route;
        work.lastTick=l.getGameTime();
        data.touch();
        return true;
    }
    public static boolean request(ServerLevel l, SettlementRecord s, CitizenRecord c, SettlementCitizenEntity e) {
        if(c.pitEscape.exit!=null)return true;
        var exit=preview(l,s,c,e,true);if(exit==null)return false;
        c.reservePitBlocks(PitEscapeService::ordinary,RESERVE);
        c.pitEscape.column=e.navigationFeetPosition().immutable();c.pitEscape.exit=exit;
        if(exit.getY()>c.pitEscape.column.getY()+1)c.pitEscape.exitRoute=groundRoute(l,s,e,c.pitEscape.column,exit);
        if(exit.getY()==c.pitEscape.column.getY()+1
                && e.canTraverseRecordedConstructionEdge(c.pitEscape.column,exit)){
            if(!e.beginAdjacentConstructionMovement(exit,.65)){c.pitEscape.clear();return false;}
            c.pitEscape.exitStarted=l.getGameTime();
            com.hkin.exiledsettlement.debug.SaveAcceptanceService.action(l,c,"worker_pit_step_start",exit,"",0);
        }
        c.pitEscape.lastTick=l.getGameTime();c.workerAccess.clear();SettlementSavedData.get(l).touch();return true;
    }
    public static String observation(ServerLevel l,SettlementRecord s,CitizenRecord c,SettlementCitizenEntity e) {
        var at=e.navigationFeetPosition();var work=c.pitEscape;
        return "column="+work.column+",exit="+work.exit+",onGround="+e.onGround()+",centered="+e.isCenteredOnConstructionBlock(at)
                +",moving="+e.hasActiveConstructionMovement()+",footFillAllowed="+placeAllowed(l,s,at)
                +",reserve="+c.pitReserve()+",ticks="+work.ticks+",exitStarted="+work.exitStarted
                +",personal="+CommunityLifeService.handles(c)+",constructionPaused="+CommunityLifeService.pausesConstruction(s,c);
    }
    // For a two-block bank the final hop sweeps a third cell overhead.
    // Clear the reachable part of that sweep before spending the next lift.
    private static BlockPos firstObstruction(ServerLevel l, BlockPos feet, State work){
        if(!work.rescue)return !l.getBlockState(feet).isAir()?feet
                :l.getBlockState(feet.above(2)).isAir()?feet.above():feet.above(2);
        for(int y=feet.getY();y<=Math.min(work.exit.getY()+1,feet.getY()+3);y++)
            if(!l.getBlockState(feet.atY(y)).isAir())return feet.atY(y);
        return feet;
    }
    public static boolean tick(ServerLevel l, SettlementSavedData data, SettlementRecord s, CitizenRecord c, SettlementCitizenEntity e) {
        var work=c.pitEscape;if(work.exit==null)return false;
        var feet=e.navigationFeetPosition();
        if((work.rescue ? !c.canWork() || !s.autonomous() : c.profession()!=CitizenProfession.WORKER)
                || work.column==null || !e.canStandAtPosition(work.exit)
                || feet.getX()!=work.column.getX() || feet.getZ()!=work.column.getZ()
                || feet.getY()<work.column.getY() || feet.getY()>work.column.getY()+RESERVE){work.clear();data.touch();return false;}
        boolean pillar=work.exit.getY()>work.column.getY()+1;
        if(pillar || work.rescue){
            if(work.rescue && (Math.abs(work.column.getX()-work.exit.getX())+Math.abs(work.column.getZ()-work.exit.getZ())!=1
                    || !HollowExit.canRaise(l,s,c,e,feet,work.exit.getY()) || onBuilding(l,s,feet))){
                work.clear();data.touch();return false;
            }
            if(work.exitRoute.isEmpty()){
                if(feet.equals(work.column) && groundWayOut(l,s,e,feet)){
                    e.stopSettlementNavigation();work.clear();data.touch();return false;
                }
                work.exitRoute=groundRoute(l,s,e,work.column,work.exit,work.rescue?ExitUse.RESCUE:ExitUse.BUILD_STEP);
            }
            // Recheck the few selected cells before any movement, head cutting,
            // or payment. No neighbourhood search is repeated for a live route.
            if(work.exitRoute.isEmpty() || !routeStillGrounded(l,s,e,work)){
                e.stopSettlementNavigation();work.clear();data.touch();return false;
            }
        }
        if(e.hasActiveConstructionMovement()){
            if(work.exitStarted==0)work.exitStarted=l.getGameTime();
            if(l.getGameTime()-work.exitStarted<=200)return true;
            e.stopSettlementNavigation();work.exitStarted=0;data.touch();return true;
        }
        if(!e.onGround() || e.isInWater())return true;
        if(!e.isCenteredOnConstructionBlock(feet)){
            if(e.beginConstructionCentering(feet,.65)){work.exitStarted=l.getGameTime();data.touch();return true;}
            work.clear();data.touch();return false;
        }
        if(feet.getY()>=(work.rescue ? work.exit.getY()-1 : work.exit.getY()) && feet.getY()-work.exit.getY()<=1
                && e.canTraverseRecordedConstructionEdge(feet,work.exit)){
            if(e.beginAdjacentConstructionMovement(work.exit,.65)){
                work.exitStarted=l.getGameTime();work.cut=null;work.ticks=0;data.touch();return true;
            }
            work.clear();data.touch();return false;
        }
        e.stopSettlementNavigation();
        if(work.rescue && feet.getY()+1<work.exit.getY()) {
            var lift=PublicRescueLift.find(l,s,c,e,feet,work.exit.getY());
            if(lift!=null){
                if(l.getGameTime()-work.lastTick<10)return true;
                work.lastTick=l.getGameTime();
                if(!lift.raise(l,data,s,c,e,feet)){work.clear();data.touch();}
                return true;
            }
        }
        final var head=firstObstruction(l,feet,work);
        if(!l.getBlockState(head).isAir()){
            if(!(work.rescue ? HollowExit.trimmable(l,s,c,head) : clearable(l,s,c,head))
                    || !(work.rescue ? CitizenInteractionRange.visible(e,head)
                            || CitizenInteractionRange.visibleOverhead(e,head)
                            : CitizenInteractionRange.contains(e,head))
                    || !l.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,new AABB(head).inflate(1,2,1),
                        a->a.isAlive() && a.blockPosition().below().equals(head)).isEmpty()){
                work.clear();data.touch();return false;
            }
            var state=l.getBlockState(head);
            var tag=state.is(BlockTags.MINEABLE_WITH_PICKAXE)?ItemTags.PICKAXES:
                    state.is(BlockTags.MINEABLE_WITH_AXE)?ItemTags.AXES:state.is(BlockTags.MINEABLE_WITH_SHOVEL)?ItemTags.SHOVELS:null;
            int slot=tag==null?-1:c.findInventorySlot(stack->stack.is(tag) && (!state.requiresCorrectToolForDrops() || stack.isCorrectToolForDrops(state)));
            if(!head.equals(work.cut)){work.cut=head;work.ticks=0;work.lastTick=l.getGameTime();}
            var tool=slot<0?ItemStack.EMPTY:c.inventoryItem(slot);long now=l.getGameTime();
            work.ticks+=(int)Math.min(10,Math.max(0,now-work.lastTick));work.lastTick=now;
            c.updateActivity(CitizenActivity.BUILDING);e.setActivity(CitizenActivity.BUILDING);
            if(slot>=0)c.selectActiveSlot(slot);e.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
            int duration=Math.max(24,(int)Math.ceil(state.getDestroySpeed(l,head)*30/Math.max(1,tool.getDestroySpeed(state))));
            if(work.ticks<duration){data.touch();return true;}
            var result=work.rescue && SiteClearance.wildLeaf(state)
                    ? SiteClearance.prune(l,head,e,part->HollowExit.trimmable(l,s,c,part))
                    : SiteClearance.clear(l,head,e,tool,part->WorkerAccessService.allowed(l,s,part,c));
            if(!result.failure().isEmpty()){c.updateWorkFailure(result.failure());work.clear();data.touch();return true;}
            for(var drop:result.drops()){var left=ResidentIntake.salvage(s,c,null,head,drop);if(!left.isEmpty())Block.popResource(l,head,left);}
            if(slot>=0)c.damageInventoryItem(slot,1);
            com.hkin.exiledsettlement.debug.SaveAcceptanceService.action(l,c,"worker_pit_head_cut",head,state.getBlock().asItem().toString(),1);
            CitizenWorkService.recordActualEngineeringAction(l,e);e.navigationGeometryChanged(l.getGameTime());
            work.cut=null;work.ticks=0;data.touch();return true;
        }
        // Once one ordinary step reaches the bank, never pay for another lift.
        if(work.rescue && feet.getY()+1>=work.exit.getY()){work.clear();data.touch();return false;}
        if(l.getGameTime()-work.lastTick<10)return true;
        work.lastTick=l.getGameTime();
        return placeSupport(l,data,s,c,e,feet);
    }

    /** A sealed column may strand a resident between jobs. Select one
     * connected, dry bank. One refusal ends this attempt for every direction. */
    static boolean leaveColumn(ServerLevel l, SettlementRecord s, CitizenRecord c, SettlementCitizenEntity e,
                               BlockPos feet) {
        if (onBuilding(l,s,feet) || s.community().danger(feet)) return false;
        for (var dir : Direction.Plane.HORIZONTAL) {
            var exit = feet.relative(dir).above(2);
            if (!safeRise(l,s,c,e,feet,exit)) continue;
            if (!placeRise(l,s,c,e,feet,exit)) return false;
            if (e.navigationFeetPosition().equals(feet.above()) && e.canTraverseRecordedConstructionEdge(feet.above(),exit))
                e.beginAdjacentConstructionMovement(exit,.65);
            return true;
        }
        return false;
    }

    static boolean allowedHaulRise(ServerLevel l, SettlementRecord s, CitizenRecord c, SettlementCitizenEntity e,
                                   BlockPos bank, BlockPos exit) {
        return SurfaceHaulRoute.mayMakeHaulStep(l,c) && safeRise(l,s,c,e,bank,exit);
    }

    /** Geometry is shared by the haul, emergency meal and return journeys.
     * Each journey checks its own authority independently before any payment. */
    static boolean safeRise(ServerLevel l, SettlementRecord s, CitizenRecord c, SettlementCitizenEntity e,
                            BlockPos bank, BlockPos exit) {
        if(exit.getY()!=bank.getY()+2 || Math.abs(exit.getX()-bank.getX())+Math.abs(exit.getZ()-bank.getZ())!=1
                || !l.hasChunkAt(bank) || !l.hasChunkAt(exit) || !placeAllowed(l,s,bank)
                || !l.getFluidState(bank.below()).isEmpty() || !l.getBlockState(bank.above()).isAir()
                || !l.getBlockState(bank.above(2)).isAir() || !dryStanding(l,s,e,exit)
                || !e.canTraverseRecordedConstructionEdge(bank.above(),exit)
                || !ordinary(c.pitReserve()) && !c.hasInventoryItem(PitEscapeService::ordinary))return false;
        boolean standing = com.hkin.exiledsettlement.terrain.TerrainSurface.bearing(l,bank.below())
                && !onBuilding(l,s,bank) && PublicGroundService.acceptsPersonalStep(l,s,bank);
        return (standing || DryEgress.revisingPath(l,s,bank)) && groundExit(l,s,e,bank,exit);
    }

    static boolean placeHaulRise(ServerLevel l, SettlementRecord s, CitizenRecord c, SettlementCitizenEntity e,
                                 BlockPos bank, BlockPos exit) {
        return SurfaceHaulRoute.mayMakeHaulStep(l,c) && placeRise(l,s,c,e,bank,exit);
    }

    /** A vertical support needs the resident's footprint over the new block.
     * Exact centering belongs to the subsequent horizontal step. Occupants
     * pushed toward opposite walls can both stand fully on one paid support. */
    private static boolean overSupport(SettlementCitizenEntity actor, BlockPos at) {
        var body = actor.getBoundingBox();
        return actor.navigationFeetPosition().equals(at)
                && body.minX >= at.getX()-1.0e-6 && body.maxX <= at.getX()+1.000001
                && body.minZ >= at.getZ()-1.0e-6 && body.maxZ <= at.getZ()+1.000001;
    }

    static boolean placeRise(ServerLevel l, SettlementRecord s, CitizenRecord c, SettlementCitizenEntity e,
                             BlockPos bank, BlockPos exit) {
        if(c.pitEscape.exit!=null || c.workerAccess.block!=null || !e.onGround() || e.isInWater()
                || e.isDefending() || e.isSleeping() || CitizenInteractionService.held(e)
                || !overSupport(e,bank) || !safeRise(l,s,c,e,bank,exit))return false;
        placeSupport(l,SettlementSavedData.get(l),s,c,e,bank);
        return !l.getBlockState(bank).isAir() && s.terrain().escapeSupport(bank,l.getBlockState(bank));
    }

    /** A single authorised source, not a request to repack the citizen.
     * A protection event may run arbitrary callbacks. Do not retire a
     * delivery, change the reserve or consume a block on a failed edit. */
    private record PersonalSupport(int slot,Item material) {
        static PersonalSupport available(CitizenRecord actor) {
            var reserve=actor.pitReserve();
            if(ordinary(reserve))return new PersonalSupport(-1,reserve.getItem());
            int slot=actor.findInventorySlot(PitEscapeService::ordinary);
            return slot<0?null:new PersonalSupport(slot,actor.inventoryItem(slot).getItem());
        }
        boolean commit(SettlementRecord town,CitizenRecord actor,BlockPos at) {
            var current=slot<0?actor.pitReserve():actor.inventoryItem(slot);
            if(!ordinary(current) || !current.is(material))return false;
            var spent=slot<0?actor.takePitBlock():actor.extractInventorySlot(slot,1);
            if(spent.isEmpty())return false;
            town.ledger().personalStep(actor.id(),at,spent.getItem());
            return true;
        }
    }
    private static boolean placeSupport(ServerLevel l, SettlementSavedData data, SettlementRecord s,
                                        CitizenRecord c, SettlementCitizenEntity e, BlockPos feet) {
        var work=c.pitEscape;
        boolean path = DryEgress.revisingPath(l,s,feet);
        if(!placeAllowed(l,s,feet) || !path && !com.hkin.exiledsettlement.terrain.TerrainSurface.bearing(l,feet.below())
                // Every permitted filler is a full cube. Check the entire lift
                // (including headroom for bystanders and nearby water exits) before payment.
                || FoundationPlacement.blocksFill(l,feet,l.getBlockState(feet),Blocks.DIRT.defaultBlockState(),true)){
            work.clear();data.touch();return false;
        }
        // Vanilla block lifting queries active entities. An unloaded actor must
        // not receive a block while absent from that physical query.
        if(l.getEntities((net.minecraft.world.entity.Entity)null,new AABB(feet),actor->actor==e).isEmpty())return true;
        var personal=PersonalSupport.available(c);
        boolean publicStep=personal==null;
        if(publicStep && (!work.rescue || !s.autonomous() || !s.terrain().enabled)) {
            work.clear();c.updateWorkFailure("MATERIALS_MISSING");data.touch();return false;
        }
        Item material=publicStep ? (ConstructionOrder.available(l,s,Items.DIRT,1)?Items.DIRT:Items.COBBLESTONE)
                : personal.material();
        var target=((BlockItem)material).getBlock().defaultBlockState();var original=l.getBlockState(feet);
        try(var receipt=s.construction.start(l,s,c.id(),publicStep?"RescueStep":"PersonalStep",feet,target,material,1);
            var payment=receipt.ready() && publicStep ? ConstructionOrder.reserve(l,s,c.id(),c.id(),material,1):null){
            if(!receipt.ready()){work.clear();data.touch();return false;}
            if(publicStep && !payment.ready()){
                work.clear();c.updateWorkFailure("MATERIALS_MISSING");data.touch();return false;
            }
            var snapshot=net.neoforged.neoforge.common.util.BlockSnapshot.create(l.dimension(),l,feet,FoundationPlacement.STAGED);
            if(!l.setBlock(feet,target,FoundationPlacement.STAGED) || net.neoforged.neoforge.event.EventHooks.onBlockPlace(e,snapshot,Direction.UP)
                    || !l.getBlockState(feet).equals(target)){
                snapshot.restore();work.clear();c.updateWorkFailure("PROTECTED_AREA");data.touch();return true;
            }
            if(personal!=null && !personal.commit(s,c,feet)){
                snapshot.restore();work.clear();c.updateWorkFailure("MATERIALS_MISSING");data.touch();return false;
            }
            FoundationPlacement.publish(l,feet,original);
            s.terrain().recordEscapeSupport(feet,target);
            PublicGroundService.personalStepPlaced(s,feet);
            if(publicStep)payment.commit();
            receipt.commit();
            if (path) {
                RoadSpaceData.get(l).remove(feet.below());
                PublicGroundService.queueSurfaceReview(s,feet,true);
            }
            com.hkin.exiledsettlement.debug.SaveAcceptanceService.action(l,c,"worker_pit_fill",feet,material.toString(),1);
            CitizenWorkService.recordActualEngineeringAction(l,e);e.navigationGeometryChanged(l.getGameTime());
            c.updateActivity(CitizenActivity.BUILDING);c.updateWorkFailure("");e.setActivity(CitizenActivity.BUILDING);
            e.swing(net.minecraft.world.InteractionHand.MAIN_HAND);data.touch();return true;
        }
    }
    private static boolean routeStillGrounded(ServerLevel l,SettlementRecord s,SettlementCitizenEntity e,State work){
        BlockPos previous=null;
        for(var at:work.exitRoute){
            if(!dryStanding(l,s,e,at) || onBuilding(l,s,at)
                    || previous!=null && !e.canTraverseRecordedConstructionEdge(previous,at))return false;
            previous=at;
        }
        return previous!=null && groundColumn(l,previous,work.column.getY()-1);
    }
    private PitEscapeService() {}
}
