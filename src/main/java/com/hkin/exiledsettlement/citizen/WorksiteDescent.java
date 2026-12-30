package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.BlueprintRecord;
import com.hkin.exiledsettlement.blueprint.BlueprintTemplates;
import com.hkin.exiledsettlement.blueprint.BuildingBlueprintTemplate;
import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import java.util.*;

/** A worker's route out is a sequence of executable moves, including the last
 * step off any temporary structure. A job claim is not a movement permit. */
final class WorksiteDescent {
    private WorksiteDescent() {}
    static boolean ordinary(BlueprintRecord site) {
        return site != null && !ConstructionSiteController.groundWork(site) && ordinary(site.type())
                && (site.customTemplate()!=null || BlueprintTemplates.supports(site.type()));
    }
    static boolean ordinary(BuildingType type) {
        return !type.isDynamicArea() && type!=BuildingType.CITY_GATE && type!=BuildingType.CITY_WALL;
    }
    record Place(UUID id, BuildingBlueprintTemplate shape, BlueprintRecord site) {
        Place(BlueprintRecord b) { this(b.id(), BlueprintTemplates.create(b), b); }
        boolean occupied(ServerLevel l,BlockPos at) {
            return site!=null && (ConstructionSiteController.recordedSupport(l,site,at)
                    || ConstructionSiteController.recordedSupport(l,site,at.below()));
        }
        boolean elevated(ServerLevel l, BlockPos at) {
            if (occupied(l,at)) return true;
            if(at.getY()<=shape.anchor().getY()+1 || at.getY()>shape.maxCorner().getY()+1) return false;
            for(var p:List.of(at.below(),at)) {
                var support=shape.placementAt(p);
                if(support!=null && support.mode().isFinalStructure() && !support.state().isAir()
                        && l.hasChunkAt(p) && !l.getBlockState(p).getCollisionShape(l,p).isEmpty())return true;
            }
            return false;
        }
        boolean roof(ServerLevel l,BlockPos at) {
            if(!elevated(l,at)) return false;
            for(int y=at.getY()+1;y<=shape.maxCorner().getY();y++) {
                var p=at.atY(y);
                if(!l.getBlockState(p).getCollisionShape(l,p).isEmpty())return false;
            }
            return true;
        }
        boolean ground(ServerLevel l,SettlementRecord town,SettlementCitizenEntity e,BlockPos at) {
            if(at.getY()>shape.anchor().getY()+1 || occupied(l,at)
                    || l.getBlockState(at).is(Blocks.SCAFFOLDING)
                    || l.getBlockState(at.below()).is(Blocks.SCAFFOLDING)
                    || !e.canStandAtPosition(at) || !TerrainWorkSafety.safeStation(l,at))return false;
            return PitEscapeService.walkOff(l,town,e,at,at);
        }
    }

    static boolean usable(ServerLevel l,SettlementRecord town,BlockPos p) {
        return l.hasChunkAt(p) && !l.isOutsideBuildHeight(p) && town.contains(p) && !town.community().danger(p)
                && l.getFluidState(p).isEmpty() && l.getFluidState(p.above()).isEmpty()
                && l.getFluidState(p.below()).isEmpty();
    }

    private static boolean edge(ServerLevel l,SettlementRecord town,SettlementCitizenEntity e,BlockPos from,BlockPos to) {
        if(!usable(l,town,to))return false;
        if(from.getY()-to.getY()>1)return DryEgress.descent(l,town,e,from,to);
        return e.canTraverseRecordedConstructionEdge(from,to);
    }
    enum Result { WALKING, LANDED, CHANGED }
    static final class Path {
        private final List<BlockPos> cells;
        private int cursor;
        Path(List<BlockPos> cells){this.cells=List.copyOf(cells);}
        boolean from(BlockPos feet) {return cells.get(cursor).equals(feet);}
        BlockPos landing(){return cells.getLast();}
        boolean affected(Collection<BlockPos> edits) {
            for(int i=cursor;i<cells.size();i++){
                if(touches(cells.get(i),edits))return true;
                if(i>cursor&&crosses(cells.get(i-1),cells.get(i),edits))return true;
            }
            return false;
        }
        boolean valid(ServerLevel l, SettlementRecord s, SettlementCitizenEntity e, Place place){
            for(int i=cursor+1;i<cells.size();i++)
                if(!edge(l,s,e,cells.get(i-1),cells.get(i)))return false;
            return place.ground(l,s,e,landing());
        }
        Result follow(ServerLevel l,SettlementRecord s,SettlementCitizenEntity e,Place place) {
            if(e.hasActiveConstructionMovement())return Result.WALKING;
            var feet=e.navigationFeetPosition();
            if(!e.onGround() && !e.onClimbable())return Result.WALKING;
            if(cursor+1<cells.size()&&cells.get(cursor+1).equals(feet)) cursor++;
            if(!from(feet))return Result.CHANGED;
            if(cursor+1==cells.size())
                return place.ground(l,s,e,feet)?Result.LANDED:Result.CHANGED;
            var next=cells.get(cursor+1);
            if(!edge(l,s,e,feet,next))return Result.CHANGED;
            boolean drop=feet.getY()-next.getY()>1;
            boolean moving=drop?e.beginReturnDescent(s,next,.68):e.beginRecordedConstructionRoute(List.of(next),.68);
            if(!moving && !e.isCenteredOnConstructionBlock(feet) && e.canStandAtPosition(feet))
                moving=e.beginConstructionCentering(feet,.68);
            return moving?Result.WALKING:Result.CHANGED;
        }
    }
    // Include the supporting block, headroom on a rise and the vertical part of a descent.
    private static boolean touches(BlockPos feet,Collection<BlockPos> edits){
        for(var p:edits)if(p.getX()==feet.getX() && p.getZ()==feet.getZ()
                && p.getY()>=feet.getY()-1 && p.getY()<=feet.getY()+1)return true;
        return false;
    }

    private static boolean crosses(BlockPos from,BlockPos to,Collection<BlockPos> edits){
        if(edits.isEmpty()||from.getY()==to.getY())return false;
        var low=from.getY()<to.getY()?from:to;
        int extra=Math.abs(from.getY()-to.getY());
        for(int i=1;i<=extra;i++)if(edits.contains(low.above(1+i)))return true;
        return false;
    }

    private static final int[] RISES={0,-1,1,-2,-3};
    private static final Direction[] SIDES={Direction.NORTH,Direction.SOUTH,Direction.WEST,Direction.EAST};
    /** Incremental flood fill. Only a real transition can enter the frontier. */
    static final class Search {
        final BlockPos from;
        final Set<BlockPos> edits;
        private final Map<BlockPos,BlockPos> prior=new LinkedHashMap<>();
        private final ArrayDeque<BlockPos> open=new ArrayDeque<>();
        private final Set<BlockPos> triedGround=new HashSet<>();
        private Path path;
        Search(BlockPos from,Set<BlockPos> edits) {
            this.from=from.immutable();this.edits=edits;
            if(!touches(from,edits)){prior.put(this.from,this.from);open.add(this.from);}
        }
        boolean advance(ServerLevel l, SettlementRecord s, SettlementCitizenEntity e,Place place) {
            long start=System.nanoTime();
            for(int work=0;!open.isEmpty() && prior.size()<=2048;work++) {
                if(work>0&&(work>=32 || System.nanoTime()-start>950_000L))return false;
                BlockPos at=open.removeFirst();
                if(at.getY()<=place.shape().anchor().getY()+1 && triedGround.add(at) && place.ground(l,s,e,at)) {
                    var legs=new LinkedList<BlockPos>();
                    for(var p=at;!p.equals(from);p=prior.get(p))legs.addFirst(p);
                    legs.addFirst(from);
                    path=new Path(legs);return true;
                }
                if(l.getBlockState(at).is(Blocks.SCAFFOLDING)||l.getBlockState(at.below()).is(Blocks.SCAFFOLDING)
                        || l.getBlockState(at).is(net.minecraft.tags.BlockTags.CLIMBABLE)
                        || l.getBlockState(at.below()).is(net.minecraft.tags.BlockTags.CLIMBABLE)){
                    tryEdge(l,s,e,at,at.below());
                    tryEdge(l,s,e,at,at.above());
                }
                for(int dy:RISES)for(var side:SIDES)tryEdge(l,s,e,at,at.relative(side).above(dy));
            }
            return true;
        }
        private void tryEdge(ServerLevel l, SettlementRecord s, SettlementCitizenEntity e,BlockPos at,BlockPos next){
            if(prior.containsKey(next)|| touches(next,edits) || crosses(at,next,edits) || !edge(l,s,e,at,next))return;
            prior.put(next,at);open.addLast(next);
        }
        Path path(){return path;}
        Collection<BlockPos> reached(){return prior.keySet();}
    }
}
