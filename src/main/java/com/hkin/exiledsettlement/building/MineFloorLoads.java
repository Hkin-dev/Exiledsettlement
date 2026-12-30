package com.hkin.exiledsettlement.building;

import com.hkin.exiledsettlement.blueprint.MineBlueprint;
import net.minecraft.core.BlockPos;

import java.util.HashMap;
import java.util.Map;

import static com.hkin.exiledsettlement.building.MineWaterproofingService.FOUNDATION_DEPTH;

/**
 * An excavated passage requires its floor even though that block is often
 * natural terrain and is not a placement in the mine template. Record when a
 * floor first carries a passage and when its ground will first be opened.
 * Everything in the index is in blueprint coordinates, shared by all mines.
 */
final class MineFloorLoads {
    private MineFloorLoads() {}

    private static final Map<BlockPos,Integer> FLOORS = new HashMap<>();
    private static final Map<BlockPos,Integer> OPENINGS = new HashMap<>();
    static {
        var steps = MineExpansionService.steps();
        for (int i = 0; i < steps.size(); i++) {
            var step = steps.get(i);
            FLOORS.putIfAbsent(step.floor(), i);
            if (step.state().isAir()) OPENINGS.putIfAbsent(step.local(), i);
        }
    }

    /** A column of falling blocks transmits a loss of support all the way up.
     * A single intervening rock breaks the dependency. The survey limits the
     * depth of any loose column it accepts as a floor in the first place. */
    private static boolean loose(MineWaterproofingService.Survey ground, BlockPos pos) {
        return ground.loaded(pos) && MineWaterproofingService.granular(ground.state(pos));
    }

    /** Check at both ends of the same dependency. A new landing can be
     * reinforced while the miner is beside it. When the lower opening is
     * reached, recompute from the world, including mines built in old saves. */
    static BlockPos reinforcement(BuildingRecord mine, MineExpansionService.Step step,
                                  MineWaterproofingService.Survey ground) {
        int cursor = mine.mineExpansion().cursor;
        if (step.state().isAir()) {
            var exposed = carriedFloor(mine, step, ground);
            if (exposed != null) return exposed;
        }
        var floor = step.floor();
        if (!step.local().equals(floor.above())) return null;
        var actual = MineExpansionService.world(mine, floor);
        for (int depth = 1; depth <= FOUNDATION_DEPTH; depth++) {
            if (!loose(ground, actual.below(depth-1))) break;
            var future = OPENINGS.get(floor.below(depth));
            if (future != null && future > cursor) return actual;
        }
        return null;
    }

    static BlockPos carriedFloor(BuildingRecord mine, MineExpansionService.Step step,
                                 MineWaterproofingService.Survey ground) {
        if (!step.state().isAir()) return null;
        var cut = MineExpansionService.world(mine, step.local());
        for (int height = 1; height <= FOUNDATION_DEPTH; height++) {
            var cell = cut.above(height);
            if (!loose(ground, cell)) break;
            if (FLOORS.getOrDefault(step.local().above(height), Integer.MAX_VALUE) < mine.mineExpansion().cursor)
                return cell;
        }
        return null;
    }

    /** Geometry alone only sets the boundary of a possible operation.
     * Payment always requires a fresh survey of the entire column. */
    static boolean upperFloor(BuildingRecord mine, MineExpansionService.Step step, BlockPos cell) {
        var cut = MineExpansionService.world(mine, step.local());
        int height = cell.getY() - cut.getY();
        return step.state().isAir() && height > 0 && height <= FOUNDATION_DEPTH
                && cell.getX() == cut.getX() && cell.getZ() == cut.getZ()
                && FLOORS.getOrDefault(step.local().above(height), Integer.MAX_VALUE) < mine.mineExpansion().cursor;
    }

    static boolean permanentSide(BuildingRecord mine, BlockPos cell) {
        var local = MineBlueprint.local(mine.position(),mine.facing(),cell);
        return OPENINGS.getOrDefault(local,-1) < mine.mineExpansion().cursor;
    }
}
