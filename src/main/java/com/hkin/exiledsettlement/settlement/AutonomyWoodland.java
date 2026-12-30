package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.blueprint.BlueprintRecord;
import com.hkin.exiledsettlement.blueprint.FoundationFootprint;
import com.hkin.exiledsettlement.citizen.ResidentTreeFelling;
import com.hkin.exiledsettlement.citizen.TreeSurvey;
import com.hkin.exiledsettlement.region.FarmVegetation;
import com.hkin.exiledsettlement.terrain.TerrainService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashSet;
import java.util.Set;

/** Read-only eligibility of standing timber on a proposed site. The height map
 * includes trunks. Timber comes out of the measured grade only if workers could
 * identify the whole tree and clear it, including overhanging parts. */
public final class AutonomyWoodland {
    private final ServerLevel level;
    private final SettlementRecord town;
    private final Set<BlockPos> inspected = new HashSet<>();

    AutonomyWoodland(ServerLevel level, SettlementRecord town) {
        this.level=level;
        this.town=town;
    }

    /** A provisional height, never permission to clear. The complete live
     * work volume must still pass eligible() after all cheaper checks. */
    static BlockPos surface(ServerLevel level,BlockPos top) {
        while (top.getY()>level.getMinBuildHeight() && trunk(level.getBlockState(top)))
            top=top.below();
        return top;
    }

    /** Survey and live excavation use identical ownership and natural-tree rules. */
    public static boolean mayFell(ServerLevel level, SettlementRecord town, TreeSurvey.Result tree) {
        return mayFellAtSite(level,town,null,tree);
    }

    public static boolean mayFellAtSite(ServerLevel level, SettlementRecord town, BlueprintRecord site, TreeSurvey.Result tree) {
        return naturalAtSite(level,town,site,tree) && ResidentTreeFelling.plannable(level,town,tree);
    }

    boolean eligible(BlockPos at) {
        if (inspected.contains(at)) return true;
        var block=level.getBlockState(at);
        if (!trunk(block) && !FarmVegetation.leaf(block)) return false;
        var tree=TreeSurvey.inspect(level,at);
        if (trimmable(tree,block))
            return ResidentTreeFelling.plannableLeaf(level,town,at,tree);
        if (!mayFell(level,town,tree)) return false;
        inspected.addAll(tree.parts().keySet());
        return true;
    }

    /** A shared, living leaf may occupy a construction cell without authorising
     * either tree. Keep this criterion identical for survey and installation. */
    public static boolean trimmable(TreeSurvey.Result survey, BlockState state) {
        return survey.sharedLeaf() && FarmVegetation.leaf(state)
                && state.getFluidState().isEmpty() && !state.hasBlockEntity();
    }

    private static boolean trunk(BlockState state) {
        return (state.is(Blocks.OAK_LOG) || state.is(Blocks.BIRCH_LOG) || state.is(Blocks.SPRUCE_LOG))
                && state.getValue(RotatedPillarBlock.AXIS)==Direction.Axis.Y;
    }

    /** Restrict unattended clearing to single, unmodified stems with matching
     * naturally grown crowns. A timber column, siding or hedge is insufficient.
     * Reject uncertain cases even when a manual order could remove them. */
    public static boolean natural(ServerLevel level, TreeSurvey.Result tree) {
        return naturalAtSite(level,null,null,tree);
    }

    /** An uncommitted survey has no evidence for artificial neighbours.
     * During clearance, take account of this site's own verified fill only. */
    public static boolean naturalAtSite(ServerLevel level, SettlementRecord town, BlueprintRecord site, TreeSurvey.Result tree) {
        if (!tree.tree()) return false;
        var root=tree.root();
        var stem=tree.parts().get(root);
        if (stem==null || !trunk(stem) || !level.getBlockState(root.below()).is(BlockTags.DIRT)) return false;
        var leaves=stem.is(Blocks.OAK_LOG) ? Blocks.OAK_LEAVES :
                stem.is(Blocks.BIRCH_LOG) ? Blocks.BIRCH_LEAVES : Blocks.SPRUCE_LEAVES;
        int length=0, crown=0;
        for (var entry:tree.parts().entrySet()) {
            var at=entry.getKey();
            var block=entry.getValue();
            if (FarmVegetation.leaf(block)) {
                if (block.is(leaves)) crown++;
                continue;
            }
            if (!block.equals(stem) || at.getX()!=root.getX() || at.getZ()!=root.getZ()
                    || at.getY()<root.getY()) return false;
            length++;
        }
        if (length<3 || crown<5) return false;
        // Check the seams as well. The tree survey excludes persistent leaves
        // and other materials from its drops, but a post next to them may be
        // load bearing, part of a structure or supporting a bee nest.
        for (int h=0;h<=length;h++) {
            var at=root.above(h);
            if (h<length && !stem.equals(tree.parts().get(at))) return false;
            if (h==length && !tree.parts().containsKey(at)) return false;
            for (int x=-1;x<=1;x++) for (int z=-1;z<=1;z++) {
                var neighbour=at.offset(x,0,z);
                if (tree.parts().containsKey(neighbour)) continue;
                if (!level.hasChunkAt(neighbour)) return false;
                var state=level.getBlockState(neighbour);
                if (state.hasBlockEntity() || !state.getFluidState().isEmpty()
                        || !TerrainService.natural(state) && !FarmVegetation.leaf(state)
                            && !FoundationFootprint.registeredFill(level,town,site,neighbour,state)) return false;
            }
        }
        return true;
    }
}
