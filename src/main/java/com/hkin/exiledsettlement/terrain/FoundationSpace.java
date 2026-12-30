package com.hkin.exiledsettlement.terrain;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.BuildingRecord;
import com.hkin.exiledsettlement.citizen.WorkTaskService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.UUID;

/** Space under a plot belongs to the permanent structure first. A derived
 * foundation may rest on a completed ceiling, but must leave the rooms clear. */
final class FoundationSpace {
    private record Claim(BuildingPlacementRules.Layout volume, BuildingRecord building) {}
    private final List<Claim> claims = new ArrayList<>();

    FoundationSpace(SettlementRecord town, UUID owner, BuildingBlueprintTemplate plot) {
        for (var site : town.formalBlueprints()) {
            if (owner.equals(site.id()) || !WorkTaskService.building(town, site)) continue;
            var other = BlueprintTemplates.create(site);
            if (intersects(plot, other.minCorner(), other.maxCorner()))
                claims.add(new Claim(other.placementLayout(), null));
        }
        for (var building : town.buildings()) {
            if (building.active() && intersects(plot, building.minCorner(), building.maxCorner()))
                claims.add(new Claim(BlueprintService.buildingLayout(building), building));
        }
    }

    private static boolean intersects(BuildingBlueprintTemplate plot, BlockPos low, BlockPos high) {
        return low.getX() <= plot.maxCorner().getX() && high.getX() >= plot.minCorner().getX()
                && low.getZ() <= plot.maxCorner().getZ() && high.getZ() >= plot.minCorner().getZ();
    }

    boolean reserved(BlockPos pos) {
        for (var claim : claims) if (claim.volume.reserves(pos)) return true;
        return false;
    }

    boolean supports(ServerLevel level, BlockPos at) {
        var actual = level.getBlockState(at);
        if (!FoundationFootprint.usableSurface(level, at, actual) || !actual.isFaceSturdy(level, at, Direction.UP))
            return false;
        boolean found = false;
        for (var claim : claims) {
            if (!claim.volume.reserves(at)) continue;
            var owner = claim.building;
            if (owner == null || !owner.operational() || owner.demolitionQueued() || !BlueprintTemplates.hasTemplate(owner))
                return false;
            var part = BlueprintTemplates.createForBuilding(owner).placementAt(at);
            if (part == null || !part.mode().isFinalStructure() || part.state().isAir()
                    || !BlueprintService.matchesPlacedState(actual, part.state())) return false;
            found = true;
        }
        return found;
    }

    BlockPos firstConflict(List<TerrainProject.Step> steps, BitSet abandoned) {
        if (claims.isEmpty()) return null;
        for (int i = 0; i < steps.size(); i++) {
            if (abandoned != null && abandoned.get(i)) continue;
            var pos = steps.get(i).position();
            if (reserved(pos)) return pos;
        }
        return null;
    }

    static boolean derived(TerrainProject project) {
        return project != null && project.layoutVersion > 0 && !project.explicit
                && !project.heightSuperseded && !project.cancelled && !project.completed
                && !project.publicGround && !project.road && !project.roadReclaim
                && !project.bridge && project.playerBridge == null && !project.areaClearance
                && !project.entranceAccess && !project.pitFill && project.regionOwner == null
                && project.escapeFor == null && !project.dependencies.isEmpty();
    }

    /** Only a generated, private foundation can be resurveyed here.
     * Its parent order, actual placed blocks and payments are preserved. */
    static BlueprintRecord supersededSurvey(SettlementRecord town, TerrainProject project) {
        if (!derived(project) || project.dependencies.size() != 1) return null;
        var parent = town.blueprint(project.dependencies.iterator().next());
        if (parent == null || parent.cancellationQueued() || !TerrainService.needsFoundation(town, parent)) return null;
        var space = new FoundationSpace(town, parent.id(), BlueprintTemplates.create(parent));
        return space.firstConflict(project.steps, project.abandoned) == null ? null : parent;
    }
}
