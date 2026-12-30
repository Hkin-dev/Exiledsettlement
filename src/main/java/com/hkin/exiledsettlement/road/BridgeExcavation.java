package com.hkin.exiledsettlement.road;

import com.hkin.exiledsettlement.terrain.TerrainProject;
import com.hkin.exiledsettlement.terrain.TerrainService;
import java.util.BitSet;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A pier has an approved column of excavation and a fixed masonry target.
 * Vanilla gravity can move a surveyed layer down into the water before a
 * worker gets there. Empty space at its old position satisfies geometry,
 * but does not prove that somebody actually removed the sediment.
 */
public final class BridgeExcavation {
    private final BitSet removed=new BitSet();

    private static boolean loose(BlockState state) {
        return state.is(Blocks.SAND) || state.is(Blocks.RED_SAND) || state.is(Blocks.GRAVEL);
    }

    private static boolean space(BlockState state) {
        return state.isAir() || TerrainService.replaceableWater(state);
    }

    /** The permit belongs to one specific, unspent survey layer. No
     * expansion sideways, below the footing, through a solid object,
     * beyond the quoted quantity or into a finished part of the bridge. */
    public static int layer(ServerLevel level,TerrainProject project,TerrainProject.Step action,BlockState actual) {
        if(project==null || project.playerBridge==null || !project.playerBridge.buildingModel
                || !loose(actual))return -1;
        var plan=project.playerBridge;
        var at=action.position();
        if(!action.fill()){
            for(int i:project.indices(at))if(action.equals(project.steps.get(i))
                    && action.original().equals(actual) && !plan.excavation.removed.get(i))return i;
            return -1;
        }
        if(!project.bridgeAnchors.contains(at) || !space(action.original())
                || !level.hasChunkAt(at) || project.completed || project.cancelled)return -1;
        for(int i:project.indicesInColumn(at)){
            var source=project.steps.get(i);
            if(source.fill() || !source.original().equals(actual) || !project.finished.get(i)
                    || project.abandoned.get(i) || plan.excavation.removed.get(i)
                    || source.position().getY()<=at.getY() || !space(level.getBlockState(source.position())))continue;
            if(openColumn(level,at,source.position()))return i;
        }
        return -1;
    }

    private static boolean openColumn(ServerLevel level,BlockPos lower,BlockPos upper) {
        for(int y=lower.getY()+1;y<upper.getY();y++){
            var state=level.getBlockState(lower.atY(y));
            if(!loose(state) && !space(state))return false;
        }
        return true;
    }

    /** Only the worker's successful, protected block removal spends a layer. */
    public void cleared(int layer){if(layer>=0)removed.set(layer);}
    void save(CompoundTag tag){if(!removed.isEmpty())tag.putLongArray("ExcavatedStrata",removed.toLongArray());}
    void load(CompoundTag tag,int size){
        removed.or(BitSet.valueOf(tag.getLongArray("ExcavatedStrata")));
        removed.clear(size,Math.max(removed.length(),size));
    }
}
