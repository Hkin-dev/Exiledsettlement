package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.building.PublicStores;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import com.hkin.exiledsettlement.terrain.TerrainSurface;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;

import java.util.*;

/**
 * Find a complete route from a stranded resident to public supplies before
 * buying the first support. Edges are ordinary, physically walkable steps or
 * a column of paid supports and one step onto an existing bank. No dry
 * route, no charge. The search owns no stock and never changes the world.
 */
final class RescueJourney {
    private record Node(BlockPos at, Node parent, int blocks, int distance) {
        int effort() { return blocks * 16 + distance; }
        boolean lift() { return parent != null && blocks > parent.blocks; }
    }

    private final BlockPos start;
    private final PriorityQueue<Node> queue=new PriorityQueue<>(Comparator.comparingInt(Node::effort)
            .thenComparingInt(Node::blocks).thenComparing(Node::at));
    private final Map<BlockPos,List<Node>> best=new HashMap<>();
    private final Deque<Node> steps=new ArrayDeque<>();
    private final long started;
    private long last;
    private int available=-1, visited;
    private BlockPos from;
    private boolean lifting;

    RescueJourney(BlockPos feet,long now){
        from=start=feet.immutable();
        last=started=now;
        offer(new Node(start,null,0,0));
    }

    private void offer(Node node){
        var known=best.computeIfAbsent(node.at,k->new ArrayList<>(1));
        for(var old:known)if(old.blocks<=node.blocks && old.distance<=node.distance)return;
        known.removeIf(old->node.blocks<=old.blocks && node.distance<=old.distance);
        known.add(node);
        queue.add(node);
    }

    private static boolean firm(ServerLevel level,BlockPos feet){
        if(!level.hasChunkAt(feet))return false;
        for(int depth=1;depth<=2;depth++)if(!TerrainSurface.bearing(level,feet.below(depth)))return false;
        return true;
    }

    static SupplyPassage.Result escape(ServerLevel level,SettlementRecord town,
                                                SettlementCitizenEntity actor,BlockPos at){
        var survey=new SupplyPassage(level,town,2048);
        var result=SupplyPassage.Result.BLOCKED;
        boolean found=false;
        for(var b:town.buildings())if(PublicStores.eligible(level,town,b)){
            found=true;
            var path=survey.evacuation(actor,at,b);
            if(path==SupplyPassage.Result.REACHED)return path;
            if(path==SupplyPassage.Result.UNKNOWN)result=path;
        }
        return found?result:SupplyPassage.Result.UNKNOWN;
    }

    private static boolean walking(ServerLevel level,SettlementRecord town,SettlementCitizenEntity actor,
                                   BlockPos p,BlockPos q){
        return PitEscapeService.dryStanding(level,town,actor,q)
                && actor.canTraverseRecordedConstructionEdge(p,q);
    }

    private static boolean climb(ServerLevel l,SettlementRecord town,CitizenRecord c,SettlementCitizenEntity e,
                                 BlockPos p,BlockPos q){
        return !PitEscapeService.onBuilding(l,town,p) && firm(l,p)
                && PitEscapeService.dryStanding(l,town,e,q)
                && HollowExit.clearColumn(l,town,c,p,q.getY())
                && PitEscapeService.rescueBank(l,town,e,p,q);
    }

    private void expand(ServerLevel l,SettlementRecord town,CitizenRecord c,SettlementCitizenEntity e,Node node){
        if(node.distance>=96)return;
        int left=available-node.blocks;
        var p=node.at;
        for(var direction:Direction.Plane.HORIZONTAL){
            var side=p.relative(direction);
            if(!l.hasChunkAt(side))continue;
            for(int dy=-1;dy<=1;dy++){
                var next=side.above(dy);
                if(walking(l,town,e,p,next))offer(new Node(next,node,node.blocks,node.distance+1));
            }
        }
        if(left<=0 || !firm(l,p) || PitEscapeService.onBuilding(l,town,p))return;
        // Never excavate a ceiling. Stop the entire column at the first
        // obstruction rather than looking for clear air above a barrier.
        for(int dy=2;dy<=left+1;dy++){
            var ceiling=p.above(dy+1);
            if(l.isOutsideBuildHeight(ceiling))break;
            if(!l.getBlockState(ceiling).isAir() && !HollowExit.trimmable(l,town,c,ceiling))break;
            for(var direction:Direction.Plane.HORIZONTAL){
                var next=p.relative(direction).above(dy);
                if(!PitEscapeService.landing(l,next))continue;
                if(climb(l,town,c,e,p,next))offer(new Node(next,node,node.blocks+dy-1,node.distance+1));
            }
        }
    }

    private boolean search(ServerLevel l,SettlementRecord town,CitizenRecord c,SettlementCitizenEntity e){
        if(available<0){
            if(escape(l,town,e,start)!=SupplyPassage.Result.BLOCKED)return false;
            available=Math.min(PitEscapeService.RESERVE,PitEscapeService.rescueStock(l,town,c));
            return available>0;
        }
        long until=System.nanoTime()+1_500_000;
        for(int i=0;i<24 && !queue.isEmpty() && (i==0 || System.nanoTime()<until);i++){
            var node=queue.remove();
            if(!best.get(node.at).contains(node))continue;
            if(++visited>2048)return false;
            if(node.lift() && escape(l,town,e,node.at)==SupplyPassage.Result.REACHED){
                for(var at=node;at.parent!=null;at=at.parent)steps.addFirst(at);
                queue.clear();best.clear();
                return true;
            }
            expand(l,town,c,e,node);
        }
        return !queue.isEmpty();
    }

    /** Revalidate the remaining journey at each departure. A planned
     * support may not obstruct the route used after it has been placed. */
    private boolean departure(ServerLevel level,SettlementRecord town,CitizenRecord c,SettlementCitizenEntity e){
        var blocked=new HashSet<BlockPos>();
        int count=0;
        for(var step:steps){
            var p=step.parent.at;
            if(blocked.contains(step.at) || blocked.contains(step.at.above()))return false;
            if(step.lift()){
                if(!climb(level,town,c,e,p,step.at))return false;
                for(int y=p.getY();y<step.at.getY()-1;y++)if(!blocked.add(p.atY(y)))return false;
                count+=step.at.getY()-p.getY()-1;
            }else if(!walking(level,town,e,p,step.at))return false;
        }
        return count<=PitEscapeService.rescueStock(level,town,c)
                && escape(level,town,e,from)==SupplyPassage.Result.BLOCKED
                && escape(level,town,e,steps.getLast().at)==SupplyPassage.Result.REACHED;
    }

    boolean next(ServerLevel l,SettlementSavedData data,SettlementRecord town,CitizenRecord c,SettlementCitizenEntity actor){
        if(actor.hasActiveConstructionMovement())return true;
        if(!actor.onGround())return false;
        long now=l.getGameTime();
        var feet=actor.navigationFeetPosition();
        if(now-last>100 && !lifting || now-started>2400 || c.nutrition()>45
                || PitEscapeService.onBuilding(l,town,feet))return false;
        last=now;
        if(!steps.isEmpty()){
            if(feet.equals(steps.getFirst().at)){
                from=steps.removeFirst().at;
                lifting=false;
            }
            if(steps.isEmpty() || lifting || !feet.equals(from))return false;
            var step=steps.getFirst();
            if(!step.lift())return walking(l,town,actor,from,step.at)
                    && actor.beginAdjacentConstructionMovement(step.at,.65);
            if(!NavigationSearchBudget.acquire(actor))return true;
            if(!NavigationSearchBudget.search(l,()->departure(l,town,c,actor)))return false;
            lifting=PitEscapeService.rescue(l,data,town,c,actor,step.at);
            return lifting;
        }
        if(!feet.equals(start))return false;
        if(!NavigationSearchBudget.acquire(actor))return true;
        return NavigationSearchBudget.search(l,()->search(l,town,c,actor));
    }

    @Override public String toString(){
        return "visited="+visited+" open="+queue.size()+" stock="+available+" steps="+steps.size()
                +" from="+from.toShortString()+" next="+(steps.isEmpty()?"-":steps.getFirst().at.toShortString())
                +" destination="+(steps.isEmpty()?"-":steps.getLast().at.toShortString());
    }
}
