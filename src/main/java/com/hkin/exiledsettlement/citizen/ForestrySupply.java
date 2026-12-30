package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Map;

/** A built field is not a source of wood until a living tree or a usable seed is present.
 * The survey can replace a missing seed only in an existing, workable plantation. */
public final class ForestrySupply {
    private ForestrySupply() {}

    static boolean open(BlockState state) {
        return state.isAir() || state.is(Blocks.SNOW) && state.getValue(SnowLayerBlock.LAYERS)<8;
    }

    public static boolean needsSeed(ServerLevel level,SettlementRecord town,Map<Item,Integer> available) {
        if (!town.natural() || !town.autonomous() || town.creativeCoreInstalled()
                || !town.construction.clear() || town.community().evacuation
                || town.community().emergencySupply()) return false;
        for (var item:available.keySet())
            if (CitizenEquipmentService.isForestrySeed(item)
                    && available.get(item)>=CitizenEquipmentService.plantingSeedMinimum(item)) return false;
        for (var c:town.citizens()) {
            if (!c.alive()) continue;
            if ((c.profession()==CitizenProfession.LUMBERJACK || c.cargo().pendingDelivery())
                    && CitizenEquipmentService.hasPlantingStock(c)) return false;
        }
        boolean hasPlot=false;
        for (var farm:town.buildings()) {
            if (!farm.active() || farm.type()!=BuildingType.TREE_FARM
                    || farm.demolitionQueued() || !farm.operational()) continue;
            if (town.community().danger(farm.position()) || !level.hasChunkAt(farm.position())) return false;
            var cells=CitizenWorkService.plantingGrid(farm);
            for (var at:cells)
                if (!level.hasChunkAt(at) || level.getBlockState(at).is(BlockTags.SAPLINGS)) return false;
            for (var at:CitizenWorkService.forestryTargets(level,farm))
                if (!level.hasChunkAt(at) || CitizenWorkService.forestrySeed(level,farm,at)!=null) return false;
            if (!hasPlot && farm.workerTarget()>0 && farm.repairPositions().isEmpty()) {
                for (var at:cells) if (CitizenWorkService.canSowTree(level,farm,at,Items.SPRUCE_SAPLING)) {
                    hasPlot=true;
                    break;
                }
            }
        }
        return hasPlot;
    }

    public static boolean needsSeed(ServerLevel level,SettlementRecord town) {
        return needsSeed(level,town,PublicStores.totals(PublicStores.open(level,town),true));
    }
}
