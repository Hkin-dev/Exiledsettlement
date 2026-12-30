package com.hkin.exiledsettlement.blueprint;

import com.hkin.exiledsettlement.citizen.SettlementCitizenEntity;
import com.hkin.exiledsettlement.citizen.TerrainWorkSafety;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * A way from an unfinished wall to permanent standing room. Search the resident's
 * current course of masonry, including turns, then allow a safe step or drop.
 * Both the installer and the worker recovering an old site query this same path.
 * Each decision is local to one server tick. Nothing here moves a block.
 */
final class ExcavationRoute {
    static final int MAX_STEPS = 4;

    private final ServerLevel level;
    private final SettlementRecord town;
    private final BlueprintRecord site;
    private final BuildingBlueprintTemplate plan;
    private final SettlementCitizenEntity resident;
    private final BlockPos origin;

    private ExcavationRoute(ServerLevel level, SettlementRecord town, BlueprintRecord site,
                            BuildingBlueprintTemplate plan, SettlementCitizenEntity resident) {
        this.level=level;
        this.town=town;
        this.site=site;
        this.plan=plan;
        this.resident=resident;
        this.origin=resident.blockPosition();
    }

    /** A body crossing a drop still needs headroom at its original height. */
    private record Step(BlockPos feet, BlockPos entry, boolean landing, List<BlockPos> openings) {}

    record Path(List<Step> steps, int closed) {
        Path append(Step step, int cost) {
            var path=new ArrayList<>(steps);
            path.add(step);
            return new Path(path,closed+cost);
        }

        boolean uses(BlockPos p) {
            for (var step:steps) if (step.openings.contains(p)) return true;
            return false;
        }

        /** Open from the destination back. The resident never needs to walk
         * into a blind hole while work is pending at the other end. */
        @Nullable BlockPos obstacle(ServerLevel level) {
            for (var step:steps.reversed())
                for (var p:step.openings) if (!level.getBlockState(p).isAir()) return p;
            return null;
        }

        boolean walk(SettlementCitizenEntity resident) {
            var next=steps.getFirst().feet;
            if (closed!=0 || !resident.canStandAtPosition(next)) return false;
            return resident.blockPosition().getY()-next.getY()>1
                    ? resident.beginConstructionDropMovement(next,0.65)
                    : resident.beginAdjacentConstructionMovement(next,0.65);
        }
    }

    static @Nullable Path find(ServerLevel level, SettlementRecord town, BlueprintRecord site,
                               BuildingBlueprintTemplate plan, SettlementCitizenEntity resident) {
        return new ExcavationRoute(level,town,site,plan,resident).search();
    }

    /** Explore in whole steps. Any clear route beats removing a block. For
     * equal costs prefer the shorter route and keep horizontal direction order. */
    private @Nullable Path search() {
        Map<BlockPos,Path> layer=new LinkedHashMap<>();
        var cheapest=new HashMap<BlockPos,Integer>();
        var columns=new HashMap<BlockPos,Optional<Step>>();
        layer.put(origin,new Path(List.of(),0));
        cheapest.put(origin,0);
        Path best=null;
        for (int distance=1;distance<=MAX_STEPS && !layer.isEmpty();distance++) {
            var next=new LinkedHashMap<BlockPos,Path>();
            for (var entry:layer.entrySet()) {
                var path=entry.getValue();
                for (var side:Direction.Plane.HORIZONTAL) {
                    var p=entry.getKey().relative(side);
                    if (cheapest.getOrDefault(p,Integer.MAX_VALUE)<=path.closed) continue;
                    var step=columns.computeIfAbsent(p,k->Optional.ofNullable(column(k))).orElse(null);
                    if (step==null) continue;
                    int cost=0;
                    for (var gap:step.openings) if (!level.getBlockState(gap).isAir()) cost++;
                    int total=path.closed+cost;
                    if ((best!=null && total>=best.closed) || cheapest.getOrDefault(p,Integer.MAX_VALUE)<=total) continue;
                    cheapest.put(p,total);
                    var extended=path.append(step,cost);
                    if (step.landing) {
                        best=extended;
                        if (total==0) return best;
                    } else next.put(step.entry,extended);
                }
            }
            layer=next;
        }
        return best;
    }

    private boolean clear(BlockPos p) {
        var target=plan.placementAt(p);
        return target!=null && target.state().isAir() && ConstructionAccess.safe(level,town,p)
                && level.getBlockState(p).getCollisionShape(level,p).isEmpty();
    }

    /** Only the order's own reversible blocks can be part of a temporary gap. */
    private boolean passable(BlockPos p,List<BlockPos> openings) {
        if (clear(p)) return true;
        if (!TemporaryPassage.siteCell(level,town,site,plan,p)) return false;
        openings.add(p);
        return true;
    }

    private @Nullable Step column(BlockPos entry) {
        if (!level.areEntitiesLoaded(ChunkPos.asLong(entry)) || !TerrainWorkSafety.safeStation(level,entry))
            return null;
        var openings=new ArrayList<BlockPos>(2);
        if (!passable(entry.above(),openings) || !passable(entry,openings)) return null;
        for (int drop=0;drop<=2;drop++) {
            var feet=entry.below(drop);
            if (drop>0 && !clear(feet)) return null;
            var floor=feet.below();
            if (!level.getBlockState(floor).isFaceSturdy(level,floor,Direction.UP)) continue;
            // A drop is terminal. The full landing space must stay empty
            // after the opening has been paid back and the roof is restored.
            boolean permanent=clear(feet) && clear(feet.above());
            if ((drop>0 && !permanent) || !TerrainWorkSafety.safeStation(level,feet)) return null;
            if (permanent && !resident.canStandAtPosition(feet)) return null;
            var body=resident.getBoundingBox().move(feet.getX()+.5-resident.getX(),
                    feet.getY()-resident.getY(),feet.getZ()+.5-resident.getZ());
            if (permanent && !level.noCollision(resident,body)) return null;
            if (!level.getEntitiesOfClass(LivingEntity.class,body.expandTowards(0,drop,0),
                    e->e!=resident && e.isAlive() && !e.isSpectator()).isEmpty()) return null;
            return new Step(feet,entry,permanent,List.copyOf(openings));
        }
        return null;
    }
}
