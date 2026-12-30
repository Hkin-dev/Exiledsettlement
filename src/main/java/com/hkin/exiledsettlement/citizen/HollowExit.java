package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.SiteClearance;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;

import java.util.*;

/** A traversable neighbour is only an edge. First classify the entire
 * connected floor. An incomplete search never authorises terrain changes. */
public final class HollowExit {
    private record Walk(BlockPos at, BlockPos first, int distance) {}
    private record Choice(Walk walk, BlockPos exit, int cost) {}
    private record Watch(BlockPos origin, long checkAt, long approachingUntil) {}
    private static final Map<CitizenRecord,Watch> waiting = new WeakHashMap<>();

    // A small enclosed pit can be classified synchronously. Larger or
    // multi-level escapes require a complete RescueJourney.
    private static final class Floor {
        final BlockPos origin;
        final int capacity, range;
        final List<Walk> open=new ArrayList<>();
        final Map<BlockPos,BlockPos> parents=new HashMap<>();
        int cursor;
        boolean rejected;

        Floor(BlockPos origin, int capacity, int range) {
            this.origin=origin.immutable();
            this.capacity=capacity;
            this.range=range;
            open.add(new Walk(this.origin,null,0));
            parents.put(this.origin,this.origin);
        }

        boolean visit(ServerLevel level,SettlementRecord town,SettlementCitizenEntity actor,int limit){
            if(cursor==0 && !PitEscapeService.dryStanding(level,town,actor,origin))rejected=true;
            for(int i=0; !rejected && cursor<open.size() && i<limit; i++){
                var w=open.get(cursor++);
                for(var dir:Direction.Plane.HORIZONTAL){
                    var side=w.at.relative(dir);
                    if(!level.hasChunkAt(side)){rejected=true;break;}
                    for(int dy=-1;dy<=1;dy++){
                        var next=side.above(dy);
                        if(parents.containsKey(next) || !actor.canStandAtPosition(next)
                                || !actor.canTraverseRecordedConstructionEdge(w.at,next))continue;
                        if(open.size()>=capacity || w.distance>=range || Math.abs(next.getY()-origin.getY())>3
                                || !PitEscapeService.dryStanding(level,town,actor,next)){
                            rejected=true;
                            break;
                        }
                        parents.put(next,w.at);
                        open.add(new Walk(next,w.first==null?next:w.first,w.distance+1));
                    }
                    if(rejected)break;
                }
            }
            return rejected || cursor==open.size();
        }

    }

    private static List<Walk> floor(ServerLevel l, SettlementRecord s, SettlementCitizenEntity e, BlockPos start) {
        var floor=new Floor(start,96,12);
        floor.visit(l,s,e,96);
        return floor.rejected ? List.of() : floor.open;
    }
    private static final Map<CitizenRecord,RescueJourney> basins=new WeakHashMap<>();

    static boolean contained(ServerLevel l, SettlementRecord s, SettlementCitizenEntity e, BlockPos feet) {
        return !floor(l,s,e,feet).isEmpty();
    }
    /** A hunger trip may happen at night, between jobs or after a shift
     * change. It must not depend on the existence of a building assignment. */
    public static boolean personal(ServerLevel l, SettlementSavedData data, SettlementRecord s,
                                   CitizenRecord c, SettlementCitizenEntity e) {
        var work=c.pitEscape;
        if(!s.autonomous() || !c.canWork() || e.isSleeping() || e.isPassenger() || e.isDefending()
                || s.community().evacuation || s.community().danger(e.blockPosition()) || e.isInWater()
                || c.workerAccess.block!=null || c.workerAccess.fillSite!=null || c.workerAccess.advance!=null
                || e.isConstructionAccessRetreating()){
            waiting.remove(c);
            basins.remove(c);
            if(work.rescue){work.clear();data.touch();}
            return false;
        }
        if(work.rescue && PitEscapeService.tick(l,data,s,c,e))return true;
        var basin=basins.get(c);
        if(basin!=null){
            if(work.exit==null && basin.next(l,data,s,c,e))return true;
            basins.remove(c);
            waiting.put(c,new Watch(e.navigationFeetPosition().immutable(),l.getGameTime()+600,0));
            return false;
        }
        if(work.exit!=null)return false;
        var last=waiting.get(c);
        long now=l.getGameTime();
        boolean moving=last!=null && now<last.approachingUntil;
        if(e.hasActiveConstructionMovement())return moving;
        if(!e.onGround() || c.nutrition()>70 || !moving && c.nutrition()>45 && c.activity()!=CitizenActivity.BLOCKED
                || !s.terrain().enabled && !PitEscapeService.ordinary(c.pitReserve()) && !c.hasInventoryItem(PitEscapeService::ordinary)) {
            waiting.remove(c);
            return false;
        }
        var here=e.navigationFeetPosition();
        if(!moving && (last==null || !last.origin.equals(here) || now-last.checkAt>600)){
            waiting.put(c,new Watch(here.immutable(),now+100,0));
            return false;
        }
        if(!moving && now<last.checkAt)return false;
        waiting.put(c,new Watch(here.immutable(),now+200,0));
        if(PitEscapeService.onBuilding(l,s,here))return false;
        var choice=choose(l,s,c,e,here);
        if(choice==null){
            if(c.nutrition()>45 || s.corePosition().getY()-here.getY()<3 || !e.getNavigation().isDone())return false;
            e.stopSettlementNavigation();
            basins.put(c,new RescueJourney(here,now));
            return true;
        }
        e.stopSettlementNavigation();
        if(choice.walk.first!=null) {
            if(!e.beginAdjacentConstructionMovement(choice.walk.first,.65))return false;
            waiting.put(c,new Watch(here.immutable(),now+200,moving?last.approachingUntil:now+300));
            return true;
        }
        return PitEscapeService.rescue(l,data,s,c,e,choice.exit);
    }
    /** Rank by real edits first, then walking. Only a single column of
     * air, grass and naturally grown foliage is eligible. Never cut a
     * trunk, root, wall or ceiling to force an exit. */
    private static Choice choose(ServerLevel l, SettlementRecord s, CitizenRecord c,
                                 SettlementCitizenEntity e, BlockPos start) {
        var area=floor(l,s,e,start);
        if(area.isEmpty())return null;
        int stock=PitEscapeService.rescueStock(l,s,c);
        int highest=area.stream().mapToInt(w->w.at.getY()).max().orElse(start.getY());
        var options=new ArrayList<Choice>();
        for(var w:area)columns(l,s,c,e,w,highest,stock,options);
        if(options.isEmpty() && c.nutrition()<=45 && s.corePosition().getY()-start.getY()>=3)
            RescueAccess.request(l,s,c,e,area.stream().map(Walk::at).toList());
        return options.stream().min(Comparator.comparingInt(Choice::cost)).orElse(null);
    }
    private static void columns(ServerLevel l, SettlementRecord s,CitizenRecord c,SettlementCitizenEntity e,
                                Walk w,int highest,int stock,List<Choice> options){
        if(PitEscapeService.onBuilding(l,s,w.at))return;
        int cuts=0;
        for(int y=0;y<=(s.terrain().enabled?PitEscapeService.RESERVE:Math.min(stock,PitEscapeService.RESERVE))+2;y++){
            var p=w.at.above(y);
            if(l.isOutsideBuildHeight(p))break;
            var state=l.getBlockState(p);
            if(!state.isAir()){
                if(!trimmable(l,s,c,p) && !PublicRescueLift.clearable(state))break;
                ++cuts;
            }
            if(y<2)continue;
            var top=w.at.above(y-1);
            // A single natural leaf can obstruct the upward sweep of
            // an otherwise ordinary one-block exit. Such a route needs
            // a timed, protected pruning action and zero construction.
            if(y==2) {
                if(w.at.getY()!=highest || !SiteClearance.wildLeaf(state))continue;
            } else if(top.getY()<=highest+1)continue;
            int cost=(y-2+cuts)*16+w.distance;
            for(var dir:Direction.Plane.HORIZONTAL){
                var exit=top.relative(dir);
                if(!PitEscapeService.landing(l,exit)
                        || !PitEscapeService.groundExit(l,s,e,w.at,exit))continue;
                if(!(y-2<=stock && clearColumn(l,s,c,w.at,top.getY()))
                        && PublicRescueLift.find(l,s,c,e,w.at,top.getY())==null)continue;
                options.add(new Choice(w,exit,cost));
            }
        }
    }
    static boolean trimmable(ServerLevel l, SettlementRecord s, CitizenRecord c, BlockPos p){
        var state=l.getBlockState(p);
        return (SiteClearance.wildLeaf(state) || state.is(Blocks.SHORT_GRASS) || state.is(Blocks.FERN)
                || state.is(Blocks.SNOW) && state.getValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS)==1)
                && !PitEscapeService.onBuilding(l,s,p) && WorkerAccessService.allowed(l,s,p,c,true);
    }
    static boolean canRaise(ServerLevel l, SettlementRecord s, CitizenRecord c, SettlementCitizenEntity e,
                            BlockPos feet, int exitY){
        return clearColumn(l,s,c,feet,exitY) || PublicRescueLift.find(l,s,c,e,feet,exitY)!=null;
    }
    static boolean clearColumn(ServerLevel l, SettlementRecord s, CitizenRecord c, BlockPos feet, int exitY){
        if(com.hkin.exiledsettlement.terrain.TerrainSurface.temporary(l.getBlockState(feet.below())))return false;
        if(exitY<=feet.getY() || exitY-feet.getY()>PitEscapeService.RESERVE+1)return false;
        for(int y=feet.getY();y<=exitY+1;y++){
            var p=feet.atY(y);
            if(!l.hasChunkAt(p) || l.isOutsideBuildHeight(p) || !s.contains(p) || s.community().danger(p))return false;
            if(!l.getBlockState(p).isAir() && !trimmable(l,s,c,p))return false;
            if(y<exitY-1 && !PitEscapeService.supportSite(l,s,p))return false;
        }
        return true;
    }
    private HollowExit(){}
}
