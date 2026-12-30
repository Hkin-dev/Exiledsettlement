package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.blueprint.BlueprintTemplates;
import com.hkin.exiledsettlement.citizen.WorkTaskService;
import net.minecraft.core.BlockPos;

/** A village chooses a plot before the survey can know the depth of every footing.
 * The same horizontal space belongs to a paid site and the building it becomes. */
public record AutonomyPlot(BlockPos min, BlockPos max) {
    private static final int GAP = 3;

    boolean overlaps(BlockPos low, BlockPos high) {
        return min.getX()-GAP <= high.getX() && max.getX()+GAP >= low.getX()
                && min.getZ()-GAP <= high.getZ() && max.getZ()+GAP >= low.getZ();
    }

    public boolean available(SettlementRecord town) {
        for (var building : town.buildings()) {
            if (building.active() && overlaps(building.minCorner(), building.maxCorner())) return false;
        }
        for (var order : town.formalBlueprints()) {
            if (!WorkTaskService.building(town, order)) continue;
            var template = BlueprintTemplates.create(order);
            if (overlaps(template.minCorner(), template.maxCorner())) return false;
        }
        return true;
    }
}
