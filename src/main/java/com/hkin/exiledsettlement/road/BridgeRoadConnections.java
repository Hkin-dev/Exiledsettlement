package com.hkin.exiledsettlement.road;

import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.citizen.CitizenArrivalService;
import com.hkin.exiledsettlement.citizen.CitizenProjectionService;
import com.hkin.exiledsettlement.citizen.SupplyPassage;
import com.hkin.exiledsettlement.terrain.TerrainProject;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import java.util.*;

/** Roads consume the two saved bridge exits; they never own or gate bridge construction. */
public final class BridgeRoadConnections {
    private BridgeRoadConnections() {}
    public static TerrainProject bridge(SettlementRecord s,UUID id){
        var p=s.terrain().projects.get(id);
        return p!=null && p.playerBridge!=null && !p.cancelled?p:null;
    }
    public static List<BlockPos> entrances(SettlementRecord s,UUID id){
        var p=bridge(s,id);
        return p==null?List.of():List.of(entrance(p.playerBridge,false),entrance(p.playerBridge,true));
    }
    private static BlockPos entrance(PlayerBridgePlan plan,boolean high) {
        int row=high?plan.maxRow():plan.minRow();
        return plan.at(row+(high?1:-1),plan.sideMin+plan.width/2,
                (plan.buildingModel?plan.surface:plan.heightAt(row))-1);
    }
    private static List<BlockPos> landingRow(PlayerBridgePlan plan,BlockPos end) {
        Direction across=plan.alongX?Direction.SOUTH:Direction.EAST;
        return List.of(end,end.relative(across),end.relative(across.getOpposite()));
    }
    /** The first walking row on either shore belongs to the crossing
     * even before a route to a warehouse has been selected. Public
     * grading may adapt to these rows, never replace them with a wall. */
    public static List<BlockPos> landings(SettlementRecord town){
        if(town.terrain().playerBridges().isEmpty() || !town.autoRoads().enabled
                || town.terrain().publicPaused)return List.of();
        var result=new java.util.LinkedHashSet<BlockPos>();
        for(var p:town.terrain().playerBridges())if(!p.cancelled && p.playerBridge.buildingModel && !p.playerBridge.paused){
            for(var end:entrances(town,p.id)){
                var previous=town.autoRoads().routes.get(p.id+":"+end.asLong());
                if(previous!=null && previous.suppressed)continue;
                for(var cell:landingRow(p.playerBridge,end)){
                    // Some older bridges turn across the first row. A
                    // longitudinal stair on a committed approach belongs
                    // to that approach. The end itself is always level.
                    var step=previous==null || previous.p0Invalidated
                            || cell.equals(end)?null:previous.cellInColumn(cell);
                    if(step!=null && Math.abs(step.getY()-end.getY())==1
                            && previous.centerline.contains(step))continue;
                    result.add(cell);
                }
            }
        }
        return List.copyOf(result);
    }
    public static BlockPos deck(SettlementRecord s,UUID id,BlockPos entrance){
        var p=bridge(s,id);if(p==null)return null;var exits=entrances(s,id);int i=exits.indexOf(entrance);if(i<0)return null;
        var direction=p.playerBridge.alongX?Direction.EAST:Direction.SOUTH;
        return entrance.relative(i==0?direction:direction.getOpposite());
    }
    /**
     * Three-wide landings occupy a square at a turn. Their footprints can
     * still touch diagonally even when their row centres are three steps
     * apart. Only a registered bridge branch has that short landing at both
     * ends. This permits omitting a blocked shoulder, never the centre.
     */
    static boolean touching(BlockPos a,BlockPos b) {
        return Math.abs(a.getX()-b.getX())<=2 && Math.abs(a.getZ()-b.getZ())<=2
                && Math.abs(a.getY()-b.getY())<=1;
    }
    static boolean throat(SettlementRecord town,BlockPos cell,BlockPos start,BlockPos end) {
        if(cell.distManhattan(start)<=2 || cell.distManhattan(end)<=2)return true;
        if(!touching(cell,start) && !touching(cell,end))return false;
        for(var project:town.terrain().playerBridges()){
            if(!project.playerBridge.buildingModel)continue;
            var ports=entrances(town,project.id);
            if(ports.contains(end) || ports.contains(start))return true;
        }
        return false;
    }
    /** Retry ownership is per port, so a blocked bank never stalls the other bank. */
    public static UUID retryKey(SettlementRecord s,UUID id,BlockPos end){
        return bridge(s,id)==null?id:UUID.nameUUIDFromBytes((id+":bridge-port:"+end.asLong()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    /** A road consumes the entire walking row, including wide bridges. */
    public static List<BlockPos> deckRow(SettlementRecord s,BlockPos at){
        var p=BridgeService.owner(s,at);if(p==null || p.playerBridge==null || !p.accessSurfaces.contains(at))return List.of();
        var b=p.playerBridge;var result=new ArrayList<BlockPos>();
        for(int side=b.sideMin;side<b.sideMin+b.width;side++){
            var cell=b.at(b.longitudinal(at),side,at.getY());if(p.accessSurfaces.contains(cell))result.add(cell);
        }
        return result;
    }
    /** Only the axial gap between a confirmed bridge end and its bank may cross water.
     * Existing route cells retain their authorization while residents build the approach. */
    public static boolean approachGap(ServerLevel level,SettlementRecord s,BlockPos at){
        for(var project:s.terrain().playerBridges()){
            var b=project.playerBridge;int lateral=b.alongX?at.getZ():at.getX();
            // Landing search includes the selected width and one three-wide turn.
            // This is permission to compare routes, never a rectangular fill target.
            int center=b.sideMin+b.width/2;
            if(lateral<Math.min(b.sideMin,center-1)-3||lateral>Math.max(b.sideMin+b.width-1,center+1)+3)continue;
            for(var end:entrances(s,project.id)){
                if(!side(s,project.id,end,at))continue;
                var port=deck(s,project.id,end);var outward=Direction.fromDelta(end.getX()-port.getX(),0,end.getZ()-port.getZ());
                int distance=Math.abs(b.longitudinal(at)-b.longitudinal(port));
                if(distance<1 || distance>64)continue;
                if(Math.abs(at.getY()-end.getY())>distance/2)continue;
                if(s.autoRoads().routes.values().stream().anyMatch(r->r.building.equals(project.id)&&r.entrance.equals(end)
                        &&!r.suppressed&&!r.p0Invalidated&&r.containsCell(at)))return true;
                boolean gap=true;
                for(int row=1;row<=distance;row++){
                    // Shorelines are irregular: each lateral lane ends at its own
                    // dry bank, not at an unrelated dry cell on the centre line.
                    var column=b.at(b.longitudinal(port)+(whichOutward(outward)*row),lateral,port.getY());
                    if(!level.hasChunkAt(column)||!s.contains(column)){gap=false;break;}
                    var top=column.atY(level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,column.getX(),column.getZ())-1);
                    if(!com.hkin.exiledsettlement.citizen.TreeSurvey.candidate(level.getBlockState(top))
                            && AdaptiveRoadService.walkSurface(level,top)){gap=false;break;}
                }
                if(gap)return true;
            }
        }
        return false;
    }
    private static int whichOutward(Direction direction){return direction==Direction.EAST||direction==Direction.SOUTH?1:-1;}
    public record LandingAdvice(String warning,int standingY) {}
    private record Landing(String warning, Integer grade) {
        Landing(String warning){this(warning,null);}
    }

    /** Inspect the two three-wide ports. A height suggestion is a new
     * survey request, never a change to a paid plan or the rectangle. */
    public static LandingAdvice advice(ServerLevel level,SettlementRecord town,PlayerBridgePlan plan) {
        if(!plan.buildingModel)return new LandingAdvice("",plan.surface);
        if(!plan.problem.isEmpty()){
            var at=plan.conflict;
            if(at!=null && at.getY()>=plan.surface && level.hasChunkAt(at)
                    && com.hkin.exiledsettlement.terrain.TerrainService.replaceableWater(level.getBlockState(at))) {
                int dry=PlayerBridgePlan.dryHeight(level,at);
                if(dry<=level.getMaxBuildHeight()-5)return new LandingAdvice("",dry);
            }
            return new LandingAdvice("",plan.surface);
        }
        var warnings=new ArrayList<String>();
        var grades=new HashSet<Integer>();
        boolean clear=true;
        for(boolean high:new boolean[]{false,true}){
            var end=entrance(plan,high);
            var risk=landingRisk(level,town,plan,end);
            if(risk.grade()!=null)grades.add(risk.grade()+1);
            else if(!risk.warning().isEmpty())clear=false;
            if(!risk.warning().isEmpty())warnings.add(((high==(plan.direction()<0))?"起点":"终点")+risk.warning());
        }
        if(grades.size()>1)warnings.add("两端固定高度不同，请给坡道留出空间");
        int y=clear && grades.size()==1?grades.iterator().next():plan.surface;
        // Lowering into water would send the player back and forth
        // between two incompatible recommendations.
        if(y<plan.surface && (y<level.getMinBuildHeight()+3 || plan.floodedAt(y))
                || y>level.getMaxBuildHeight()-5)return new LandingAdvice(String.join("，",warnings),plan.surface);
        return new LandingAdvice(String.join("，",warnings),y);
    }

    /** The first three columns on each bank have a defined position and
     * grade before publication. Everything beyond them belongs to a route
     * not yet chosen. Measure real voids now, without reserving any stock,
     * advancing a road search or turning a frozen river into a foundation. */
    public record LandingFill(int cells,boolean overWater,boolean measured) {}
    public static LandingFill landingFill(ServerLevel level,SettlementRecord town,PlayerBridgePlan plan,boolean first) {
        var end=entrance(plan,first==plan.originHigh());
        int cells=0;
        boolean water=false;
        for(var top:landingRow(plan,end)) {
            if(!town.contains(top) || !level.hasChunkAt(top))return new LandingFill(0,false,false);
            for(var at=top;;at=at.below()){
                if(level.isOutsideBuildHeight(at))return new LandingFill(0,false,false);
                var state=level.getBlockState(at);
                boolean wet=com.hkin.exiledsettlement.terrain.TerrainService.replaceableWater(state)
                        || com.hkin.exiledsettlement.terrain.TerrainSurface.frozenWater(level,at);
                if(!wet && com.hkin.exiledsettlement.terrain.TerrainSurface.columnBase(level,at,state))break;
                if(!wet && !state.isAir() && !RoadEarthworkService.undergrowth(state))
                    return new LandingFill(0,false,false);
                water|=wet;
                cells++;
            }
        }
        return new LandingFill(cells,water,true);
    }
    public static String landingWork(ServerLevel level,SettlementRecord town,PlayerBridgePlan plan){
        if(!plan.buildingModel || !plan.ready || !plan.problem.isEmpty())return "";
        var first=landingFill(level,town,plan,true);
        var last=landingFill(level,town,plan,false);
        if(!first.measured() || !last.measured())return "桥头支撑未查清，接路另行勘察和扣料。";
        int count=first.cells()+last.cells();
        if(count==0)return "";
        return "桥头首排预计填 "+count+" 格（起点 "+first.cells()+"，终点 "+last.cells()
                +"），坡道和挡墙另算。接路按实分批扣仓。"
                +(first.overWater() || last.overWater()?"把端点移到岸上可减少填水。":"");
    }
    public static String landingWarning(ServerLevel level, SettlementRecord town, PlayerBridgePlan plan) {
        return advice(level,town,plan).warning();
    }

    private static Landing landingRisk(ServerLevel level,SettlementRecord town,PlayerBridgePlan plan,BlockPos end) {
        int dir=plan.longitudinal(end)>plan.maxRow()?1:-1;
        String limit="";
        int outside=0;
        boolean narrow=false;
        for(int row=0;row<=2;row++)for(int side=-1;side<=1;side++){
            var floor=plan.at(plan.longitudinal(end)+row*dir,plan.sideMin+plan.width/2+side,end.getY());
            if(!town.contains(floor)){
                if(side==0)outside=Math.max(outside,3-row);
                else narrow=true;
                continue;
            }
            if(!level.hasChunkAt(floor)){limit="岸边未加载";continue;}
            if(town.community().danger(floor))return new Landing("邻近危险区 "+floor.toShortString());
            for(int dy=0;dy<=RoadEarthworkService.ROAD_CLEARANCE_HEIGHT;dy++){
                var p=floor.above(dy);var state=level.getBlockState(p);
                if(state.getFluidState().is(net.minecraft.tags.FluidTags.LAVA))
                    return new Landing("邻近熔岩 "+p.toShortString());
                if(com.hkin.exiledsettlement.citizen.TerrainWorkSafety.danger(state))
                    limit="邻近危险方块 "+p.toShortString();
                if(row==0 && (state.hasBlockEntity() || state.getDestroySpeed(level,p)<0))
                    limit="出口有受保护方块 "+p.toShortString();
            }
        }
        if(!limit.isEmpty())return new Landing(limit);
        if(outside>0)return new Landing("接路超出领地，可将该端向内收 "+outside+" 格，给接路留出 3 排");
        if(narrow)return new Landing("接路侧边超出领地，请横向调整桥位");
        var grade=com.hkin.exiledsettlement.terrain.PublicGroundService.landingCheckpoint(town,end);
        if(grade==null || grade==end.getY())return new Landing("",grade);
        return new Landing("接路碰到固定地坪，建议将站立高度"+(grade>end.getY()?"升":"降")+"至 "+(grade+1)
                +" 格，或向内收短桥面给坡道留空间",grade);
    }

    public static boolean plan(ServerLevel level,SettlementRecord s){
        for(var p:s.terrain().playerBridges()){
            if(p.cancelled || p.playerBridge.paused)continue;
            for(var end:entrances(s,p.id)){
                String key=p.id+":"+end.asLong();
                var retry=retryKey(s,p.id,end);
                long now=level.getGameTime();
                if(now<s.autoRoads().accessRetry.getOrDefault(retry,0L))continue;
                var old=s.autoRoads().routes.get(key);
                if(old!=null){
                    // Reaching the first dry work station is a prerequisite
                    // for this bridge. It cannot wait for optional polishing
                    // of the same inaccessible terrain to finish.
                    if (old.suppressed || old.manualBridge || now<old.reviewAfter || !connecting(s,p)) continue;
                    s.autoRoads().accessRetry.put(retry,now+1200);
                    // An old shoulder can occupy the space above the
                    // commissioned deck. Resolve the seam independently
                    // of the quota for optional public earthworks.
                    if(p.playerBridge.buildingModel && old.cells.stream().allMatch(level::hasChunkAt)
                            && RoadColumnPlan.conflicting(s,old)){
                        try(var scope=RoadEarthworkService.planningScope(s,true)){
                            if(AdaptiveRoadService.keepAlignment(level,s,key)){
                                com.hkin.exiledsettlement.settlement.SettlementSavedData.get(level).touch();
                                return true;
                            }
                        }
                    }
                    if(!disconnected(level,s,old)){
                        if(!old.accessConnected && BridgeSupplyApron.prepare(level,s,p,end))return true;
                        continue;
                    }
                }
                try(var scope=RoadEarthworkService.planningScope(s,true)){
                    if(!level.hasChunkAt(end) || !RoadEarthworkService.plannable(level,s,end)){
                        var warning=landingRisk(level,s,p.playerBridge,end).warning();
                        s.autoRoads().accessFailure.put(retry,warning.isEmpty()?"桥端保护、地形或加载条件尚未满足":warning);
                        s.autoRoads().accessRetry.put(retry,level.getGameTime()+100);continue;
                    }
                    var root=root(level,s,p.id,end);
                    if(root==null){
                        s.autoRoads().accessRetry.put(retry,level.getGameTime()+100);
                        if(BridgeSupplyApron.prepare(level,s,p,end))return true;
                        s.autoRoads().accessFailure.put(retry,"等待桥口和供给区加载，确认可步行的接路起点");
                        continue;
                    }
                    AutoRoadPlanner.begin(level,s,p.id,root,end,key);
                    s.autoRoads().status="正在规划桥梁端部接路："+end.toShortString();return true;
                }
            }
        }
        return false;
    }
    public static String portStatus(SettlementRecord s,UUID id,BlockPos end){
        return portStatus(null,s,id,end);
    }
    public static String portStatus(ServerLevel level,SettlementRecord s,UUID id,BlockPos end){
        var route=s.autoRoads().routes.values().stream().filter(r->r.building.equals(id)&&r.entrance.equals(end)).findFirst().orElse(null);
        if(route!=null){
            if(route.suppressed)return "已撤销";
            if(route.p0Invalidated)return "等待重新规划";
            int paved=route.completed.cardinality();
            if(route.accessConnected && paved==route.cells.size())return "已接通并铺完";
            var progress=(route.accessConnected?"可通行":route.status)+"，铺面 "+paved+"/"+route.cells.size();
            if(level!=null)for(var work:s.terrain().dependingOn(route.id)){
                if(!work.road || work.roadReclaim || work.bridge)continue;
                var shortage=com.hkin.exiledsettlement.terrain.FillSupply.firstShortage(level,s,work);
                if(!shortage.isBlank())return progress+"，桥头路基"+shortage;
            }
            return progress;
        }
        return s.autoRoads().accessFailure.getOrDefault(retryKey(s,id,end),"等待规划");
    }
    /** A road can be owned by a house while relying on a span. Road
     * planning consumes the full walking row of a registered deck.
     * A matching walking surface at BOTH ends proves a crossing, as
     * opposed to a shoulder touching one bank or a path underneath.
     * This also works for old roads without explicit sourceBridges.
     * Ownership transfer and completion of the house do not remove
     * the need to get to and from that house. */
    public static boolean crossing(SettlementRecord town, AutoRoadState.Route route) {
        if(route.suppressed || route.p0Invalidated)return false;
        var port=bridge(town,route.building);
        if(port!=null)return !port.playerBridge.paused;
        for(var span:town.terrain().playerBridges()){
            var plan=span.playerBridge;
            if(!plan.buildingModel || plan.paused)continue;
            if(usesEnd(route,span,false) && usesEnd(route,span,true))return true;
        }
        return false;
    }
    private static boolean usesEnd(AutoRoadState.Route route,TerrainProject span,boolean last) {
        var plan=span.playerBridge;
        var floor=plan.at(last?plan.maxRow():plan.minRow(),plan.sideMin+plan.width/2,plan.surface-1);
        return span.accessSurfaces.contains(floor) && route.containsCell(floor);
    }
    /** One road column can belong to more than one live path. Resolve by
     * saved dependency and column, never merely by proximity to a bridge. */
    public static AutoRoadState.Route approach(SettlementRecord s,TerrainProject work,BlockPos target){
        if(work==null || !work.road || work.roadReclaim || work.cancelled || target==null)return null;
        AutoRoadState.Route ready=null;
        for(var route:s.autoRoads().routes.values()) {
            if(!work.dependencies.contains(route.id) || route.cellInColumn(target)==null || !crossing(s,route))continue;
            if(!route.accessConnected)return route;
            ready=route;
        }
        return ready;
    }
    /** Construction of either bank is independent. A worker on the other
     * bank must not be dispatched across an unguarded work surface.
     * Workers already within the local work area may finish their task. */
    public static boolean servedFrom(SettlementRecord s,TerrainProject project,BlockPos target,BlockPos feet){
        var route=approach(s,project,target);
        if(route==null)return true;
        var span=bridge(s,route.building);
        // A through road has no single owning bank. BridgeService
        // gates its work at the first unfinished crossing on the route.
        if(span==null || span.completed || !span.playerBridge.buildingModel)return true;
        if(feet==null)return false;
        if(side(s,route.building,route.entrance,feet))return true;
        return Math.abs(feet.getX()-target.getX())<=4 && Math.abs(feet.getZ()-target.getZ())<=4
                && Math.abs(feet.getY()-route.cellInColumn(target).getY())<=4;
    }
    /** Excavation and embankment open the crossing. Cosmetic surfacing is secondary. */
    public static boolean opensCrossing(SettlementRecord s,TerrainProject work,BlockPos at){
        var route=approach(s,work,at);
        return route!=null && !route.accessConnected;
    }
    /** Each approach stays on its own exterior side; it cannot loop under or around its bridge. */
    public static boolean side(SettlementRecord s,UUID id,BlockPos end,BlockPos at){
        var p=bridge(s,id);if(p==null)return true;int which=entrances(s,id).indexOf(end);if(which<0)return true;
        return which==0?p.playerBridge.longitudinal(at)<=p.playerBridge.longitudinal(end)
                :p.playerBridge.longitudinal(at)>=p.playerBridge.longitudinal(end);
    }
    public static BlockPos root(ServerLevel level,SettlementRecord s,UUID id,BlockPos end){
        try(var scope=RoadEarthworkService.planningScope(s,true)){return findRoot(level,s,id,end);}
    }
    /** A mathematical endpoint is useful only when an edge can actually
     * leave it. In particular a warehouse threshold surrounded by water
     * is not a source for a road on this bank. */
    private static boolean connectable(ServerLevel level,SettlementRecord s,UUID id,BlockPos end,BlockPos at){
        // Two level intervals make a complete three-row landing. Counting
        // height in the horizontal run rejected a level terminal at the
        // boundary while accepting a steeper one in the very same column.
        int intervals=Math.abs(at.getX()-end.getX())+Math.abs(at.getZ()-end.getZ());
        if(!side(s,id,end,at) || intervals<2 || !level.hasChunkAt(at)
                || !RoadEarthworkService.plannable(level,s,at))return false;
        for(var dir:Direction.Plane.HORIZONTAL)for(int dy:new int[]{0,1,-1}){
            var p=at.relative(dir).above(dy);
            if(side(s,id,end,p) && level.hasChunkAt(p) && RoadEarthworkService.plannable(level,s,p))return true;
        }
        return false;
    }
    private static BlockPos findRoot(ServerLevel level,SettlementRecord s,UUID id,BlockPos end){
        return supplyRoot(level,s,id,end,bank(level,s,id,end),false);
    }

    /** Finishing the deck releases the far bank for work. It cannot end
     * review of the way to that work. Once the complete crossing has
     * commissioned approaches, leave later maintenance to ordinary review. */
    private static boolean connecting(SettlementRecord town, TerrainProject span) {
        if (!span.completed) return true;
        for (var end : entrances(town,span.id)) {
            var route=town.autoRoads().routes.get(span.id+":"+end.asLong());
            if (route==null || !route.suppressed && (!route.accessConnected
                    || route.completed.cardinality()<route.cells.size())) return true;
        }
        return false;
    }

    /** Treat the source of an approach as a physical endpoint as well.
     * An older geometric route may have started on an unreachable shelf.
     * Reuse valid landings, including partly paid ones. If a better start
     * cannot be proven, keep the existing order intact. */
    static boolean disconnected(ServerLevel level,SettlementRecord town,AutoRoadState.Route route){
        var span=bridge(town,route.building);
        if(span==null || !span.playerBridge.buildingModel || !connecting(town,span)
                || route.manualBridge || route.suppressed || route.centerline.isEmpty()
                || !side(town,route.building,route.entrance,town.corePosition()))return false;
        var start=route.centerline.getFirst();
        if(!level.hasChunkAt(start) || !level.isPositionEntityTicking(start))return false;
        try(var scope=RoadEarthworkService.planningScope(town,true)){
            var connected=supplyRoot(level,town,route.building,route.entrance,start,true);
            return connected!=null && !start.equals(connected);
        }
    }

    private static int gradeChange(SettlementRecord s,BlockPos p){
        var goal=com.hkin.exiledsettlement.terrain.PublicGroundService.planningTargetAt(s,p);
        return goal==null?0:Math.abs(goal-p.getY());
    }
    /** A road into a high embankment needs a descent from the
     * inhabited terrace. A low beach a short Euclidean distance
     * away may be separated by the entire protected settlement.
     * Use a dry origin in the settlement's connected component with
     * room for the required flights and their terminal landing. */
    private static boolean raisedApproach(ServerLevel level,SettlementRecord s,BlockPos end){
        if(!level.hasChunkAt(end))return false;
        // Height is a physical observation, not a permission check.
        // A payment can move from the live to the retired registry
        // during review. That must not change the choice of bank.
        var above=end.above(RoadEarthworkService.clearanceHeight(s,end)+1);
        return com.hkin.exiledsettlement.terrain.TerrainSurface.ground(level,above);
    }
    private static boolean roomForGrade(BlockPos from,BlockPos end){
        int run=RoadGradePlanner.minimumRun(from.getY()-end.getY());
        int across=Math.abs(from.getX()-end.getX()),out=Math.abs(from.getZ()-end.getZ());
        return run==0 ? across+out>=2 : Math.max(across,out)>=run+2;
    }
    private static BlockPos supplyRoot(ServerLevel level,SettlementRecord s,UUID id,BlockPos end,BlockPos bank,boolean existing){
        // On the supply side, use the same pedestrian origin as arrivals.
        // Do not require the opposite bank to be reachable before the
        // deck exists. No search may move the player's selected ends.
        // A neighboring road's already accepted grade applies to the
        // search origin just as it does to every subsequent expansion.
        // A root on another floor of that column can never be reached.
        var old=s.autoRoads().routes.get(id+":"+end.asLong());
        var columns=RoadColumnPlan.otherRoutes(s,old);
        if(bank!=null && !columns.accepts(bank))bank=null;
        if(!side(s,id,end,s.corePosition()))return bank;
        var body=s.citizens().stream().filter(c->c.alive())
                .map(c->CitizenProjectionService.findTickingProjection(level,c))
                .filter(Objects::nonNull).findFirst().orElse(null);
        // The endpoint's height cannot establish that its bank is
        // connected. On load, tickets, stock and residents can become
        // available on different ticks. Defer instead of committing an
        // otherwise plausible start before there is a walking origin.
        if(body==null)return s.aliveCitizenCount()==0 ? bank : null;
        if(!level.isPositionEntityTicking(end))return null;
        var access=new SupplyPassage(level,s,1280).bridgeAccess(body);
        if(access.stations().isEmpty())return null;
        boolean elevated=raisedApproach(level,s,end);
        var proof = bank!=null && body.canStandAtPosition(bank.above())
                ? new SupplyPassage(level,s,1280).fromStations(body,access.stations(),bank.above())
                : SupplyPassage.Result.BLOCKED;
        // Geometry is for choosing a new approach. Never replace a working
        // one just because an alternative now has more room for stairs.
        if (existing && proof==SupplyPassage.Result.REACHED) return bank;
        boolean reached=proof==SupplyPassage.Result.REACHED && gradeChange(s,bank)==0;
        if(reached && roomForGrade(bank,end) && (!elevated || bank.getY()>end.getY()))return bank;
        // Never prefer a doorstep which the public grading plan is
        // about to bury over a nearby, permanent connection.
        var component=CitizenArrivalService.supplyGround(level,s,body,access);
        // Rank room for stairs before the distance to the exit. A
        // ten-block rise does not fit a two-step horizontal landing.
        // Keep tight shelves as alternatives if no open run exists.
        var order=Comparator.comparingInt((BlockPos p)->roomForGrade(p,end)?0:1)
                .thenComparingInt(p->gradeChange(s,p))
                .thenComparingDouble(p->p.distSqr(end)).thenComparing(BlockPos::compareTo);
        var ground=component.stream().filter(p->side(s,id,end,p)).map(BlockPos::below).toList();
        // A bounded path query may run out of nodes. A complete walk
        // from a loading station is still positive evidence. A stranded
        // dry beach alone must never outrank that evidence.
        if(existing && ground.contains(bank))return bank;
        // Compare dry floors and one supportable outward extension
        // together. An exposed patch behind a camp can be farther by
        // road than an apron on the shore-facing side.
        var candidates=new LinkedHashSet<BlockPos>();
        var seen=new HashSet<>(ground);
        for(var floor:ground){
            if(floor.distManhattan(end)>=3 && columns.accepts(floor) && connectable(level,s,id,end,floor))candidates.add(floor);
            for(var direction:Direction.Plane.HORIZONTAL){
                var next=floor.relative(direction);
                if(!seen.add(next) || next.distManhattan(end)<3 || !columns.accepts(next)
                        || !connectable(level,s,id,end,next))continue;
                // PublicWorkAreas.approach works a surveyed column from
                // its road grade. The worker stays on the proven adjacent
                // floor. plannable() checks the entire column down to real
                // support, including protected blocks and water. Testing
                // reach to the bottom here would make the chosen ramp
                // change each time a worker added a layer of foundation.
                if(!com.hkin.exiledsettlement.citizen.TerrainWorkSafety.safeStation(level,floor.above()))continue;
                if(existing && next.equals(bank))return bank;
                candidates.add(next);
            }
        }
        if(reached)candidates.add(bank);
        var costs=new HashMap<BlockPos,Double>();
        return candidates.stream().min(Comparator
                .comparingInt((BlockPos p)->roomForGrade(p,end)?0:1)
                .thenComparingInt(p->elevated && p.getY()<=end.getY()?1:0)
                .thenComparingDouble(p->costs.computeIfAbsent(p,k->shoreCost(level,s,k,end)))
                .thenComparing(order)).orElse(null);
    }

    private static double shoreCost(ServerLevel level,SettlementRecord s,BlockPos p,BlockPos end){
        // Sample both orthogonal bends for detours around protected plots.
        // The corridor search still verifies every actual cell.
        int dx=end.getX()-p.getX(),dz=end.getZ()-p.getZ();
        int xFirst=0,zFirst=0;
        for(int d=1;d<Math.abs(dx)+Math.abs(dz);d++){
            int x=Math.min(d,Math.abs(dx)),z=Math.min(d,Math.abs(dz));
            if(RoadEarthworkService.reservedStructure(s,p.offset(Integer.signum(dx)*x,0,Integer.signum(dz)*(d-x))))xFirst++;
            if(RoadEarthworkService.reservedStructure(s,p.offset(Integer.signum(dx)*(d-z),0,Integer.signum(dz)*z)))zFirst++;
        }
        return p.distManhattan(end)+2*Math.min(xFirst,zFirst)+gradeChange(s,p)*2D
                +RoadEarthworkService.constructionEffort(level,s,p)*.25;
    }
    private static BlockPos bank(ServerLevel level,SettlementRecord s,UUID id,BlockPos end){
        // Keep using a real, open road on this side in preference to
        // creating new work. The bridge is independent of remote facilities.
        var nearby=s.autoRoads().routes.values().stream().filter(r->!r.suppressed && !r.p0Invalidated && !r.building.equals(id))
                .flatMap(r->r.cells.stream()).distinct()
                .filter(p->side(s,id,end,p)&&p.distManhattan(end)>=3&&level.hasChunkAt(p)
                        &&RoadSpaceData.get(level).contains(p)&&AutoRoadService.safeCell(level,s,p))
                .sorted(Comparator.comparingDouble(p->p.distSqr(end)))
                .filter(p->connectable(level,s,id,end,p)).findFirst().orElse(null);
        var port=deck(s,id,end);if(port==null)return nearby;
        var outward=Direction.fromDelta(end.getX()-port.getX(),0,end.getZ()-port.getZ());
        // A bank is a destination in its own right. A coincidentally closer
        // building in another pocket of land cannot hold both ports hostage.
        // A landing is three blocks wide. Measure the first usable bank
        // including the two rows beside the end; on a spit those can be
        // the ONLY land before another channel. Prefer straight exits and
        // space to turn within one landing, then stop at that bank.
        BlockPos landing=null;
        BlockPos tightLanding=null;
        int bestTurn=Integer.MAX_VALUE;
        int stop=64;
        var bridge=bridge(s,id).playerBridge;
        int center=bridge.sideMin+bridge.width/2;
        int extent=Math.max(center-bridge.sideMin,bridge.sideMin+bridge.width-1-center)+3;
        for(int distance=1;distance<=stop;distance++){
            if(nearby!=null && distance*distance>=nearby.distSqr(end))break;
            var column=end.relative(outward,distance);
            if(!level.hasChunkAt(column)||!s.contains(column))break;
            for(int offset=0;offset<=2*extent;offset++){
                int across=(offset%2==0?1:-1)*((offset+1)/2);
                var lane=column.relative(outward.getClockWise(),across);
                if(!level.hasChunkAt(lane) || !s.contains(lane))continue;
                var ground=lane.atY(level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,lane.getX(),lane.getZ())-1);
                int run=RoadGradePlanner.minimumRun(ground.getY()-end.getY());
                if(distance<run || com.hkin.exiledsettlement.citizen.TreeSurvey.candidate(level.getBlockState(ground))
                        || !AdaptiveRoadService.walkSurface(level,ground) || !connectable(level,s,id,end,ground))continue;
                // A road or an existing village path on this bank wins
                // over replacing it to reach a more distant branch.
                if(nearby!=null && distance>=run+2 && ground.distSqr(end)<nearby.distSqr(end)
                        && RoadEarthworkService.retainedPath(level,s,ground))return ground;
                // The turn uses a real horizontal interval. At a level
                // shore one step out and one step across is already a
                // three-row landing. Skipping this dry bank would send
                // the road across an entire second channel.
                int landingRun=distance+(run==0?Math.abs(across):0);
                if(landingRun<run+2){
                    if(across==0)tightLanding=ground;
                    continue;
                }
                int turn=Math.abs(across);
                if(turn<bestTurn || turn==bestTurn && turn==0) {
                    bestTurn=turn;
                    landing=ground;
                    stop=Math.min(stop,Math.max(distance,4));
                }
            }
        }
        if(nearby!=null && (landing==null || nearby.distSqr(end)<=Math.pow(Math.max(4,stop)+3,2)))return nearby;
        if(landing!=null)return landing;
        if(tightLanding!=null)return tightLanding;
        // A doorway or the core is eligible only as a real usable landing.
        var local=new ArrayList<BlockPos>();
        for(var b:s.buildings())if(AutoRoadService.roadEligible(b))local.addAll(AutoRoadService.entrances(level,s,b));
        var core=AutoRoadService.coreSurface(level,s);if(core!=null)local.add(core);
        return local.stream().filter(p->connectable(level,s,id,end,p))
                .min(Comparator.comparingDouble(p->p.distSqr(end))).orElse(null);
    }
    public static String blocker(ServerLevel level,SettlementRecord s,AutoRoadState.Route route){
        var p=bridge(s,route.building);var port=deck(s,route.building,route.entrance);
        if(p==null || port==null)return "桥梁端点不存在";
        if(!p.completed || !BridgeService.ready(level,s,port))return "等待桥面真实完工";
        if(!route.containsCell(route.entrance) || !level.hasChunkAt(route.entrance)
                || !RoadSurfaceProfile.usable(level,route.entrance))return "桥端道路尚未完成";
        var direction=Direction.fromDelta(port.getX()-route.entrance.getX(),0,port.getZ()-route.entrance.getZ());
        return RoadSurfaceProfile.joins(level,route.entrance,level.getBlockState(route.entrance),port,level.getBlockState(port),direction)
                ?"":"桥端道路与桥面高差未接通";
    }
}
