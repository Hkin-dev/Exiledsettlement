package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.BlueprintRecord;
import com.hkin.exiledsettlement.blueprint.SiteStock;
import com.hkin.exiledsettlement.building.SettlementInventoryService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;

import java.util.*;
import java.util.function.BooleanSupplier;

/** The same support can be used many times. There is only one unit:
 * held in the order, attached to one live cell, or returned to stock. */
final class TemporarySupports {
    private TemporarySupports() {}

    static boolean mount(ServerLevel level, SettlementRecord town, BlueprintRecord site, LivingEntity worker,
                         BlockPos at, BlockState state, Item item, BlockPos parent, BooleanSupplier enter) {
        if(!level.hasChunkAt(at) || !level.getBlockState(at).isAir() || !town.contains(at)
                || site.hasTemporaryFooting(at) || town.blueprint(site.id())!=site
                || site.cancellationQueued() && !(worker instanceof SettlementCitizenEntity resident
                        && DescentScaffold.removalAccess(level,town,site,resident,at))
                || item==Items.AIR || !state.is(Block.byItem(item)))return false;
        try(var edit=town.construction.start(level,town,site.id(),"Support",at,state,item,1)){
            if(!edit.ready())return false;
            var stock=site.accessStock();
            var lot=stock.takeLots(level,item,1);
            if(lot.isEmpty() && !SettlementInventoryService.hasCreativeSupply(level,town))return false;
            var snapshot=BlockSnapshot.create(level.dimension(),level,at,Block.UPDATE_CLIENTS);
            boolean registered=false,finished=false;
            try{
                if(!level.setBlock(at,state,Block.UPDATE_ALL)
                        || EventHooks.onBlockPlace(worker,snapshot,Direction.UP)
                        || !level.getBlockState(at).is(Block.byItem(item)))return false;
                registered=site.addTemporaryFooting(at,item,parent);
                if(!registered || !enter.getAsBoolean())return false;
                var paid=new SiteStock().forSite(site.id());
                paid.restore(level,item,lot);
                site.bindSupport(at,paid);
                edit.commit();
                finished=true;
                return true;
            }finally{
                if(!finished){
                    if(registered)site.removeTemporaryFooting(at);
                    stock.restore(level,item,lot);
                    snapshot.restore(Block.UPDATE_ALL);
                }
            }
        }
    }

    /** The caller selects a reachable unit or a complete frame after exit.
     * Remove the selected cells together before physics can drop a second item.
     * A missing or promoted support gets no refund. */
    static boolean recover(ServerLevel level,BlueprintRecord site,Entity worker,Collection<BlockPos> selected){
        var data=SettlementSavedData.get(level);
        var town=data.settlements().stream().filter(s->s.blueprint(site.id())==site).findFirst().orElse(null);
        if(town==null || selected.isEmpty() || !town.construction.clear())return false;
        if(!WorksiteReturn.canRecover(level,town,site,selected))return false;
        var cells=new LinkedHashMap<BlockPos,BlockState>();
        var missing=new ArrayList<BlockPos>();
        for(var at:selected){
            if(!level.hasChunkAt(at) || !town.contains(at) || !site.hasTemporaryFooting(at))return false;
            var before=level.getBlockState(at);
            if(!before.is(Block.byItem(site.temporaryFootingItem(at)))){
                missing.add(at);continue;
            }
            if (com.hkin.exiledsettlement.fortification.WallJunctions.retained(level,site.id(),site.type(),at)
                    || com.hkin.exiledsettlement.terrain.TerrainService.protectedPublicColumn(town,site.terrainProject(),at)
                    || worker instanceof LivingEntity living && !CommonHooks.canEntityDestroy(level,at,living))return false;
            cells.put(at,before);
        }
        if(!missing.isEmpty()){
            missing.forEach(site::removeTemporaryFooting);
            data.touch();
        }
        if(cells.isEmpty())return !missing.isEmpty();
        try(var edit=town.construction.removal(level,town,site.id(),"AccessRecovery",cells.keySet())){
            if(!edit.ready())return false;
            int flags=Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE|Block.UPDATE_SUPPRESS_DROPS;
            var removed=new ArrayList<BlockSnapshot>();
            for(var e:cells.entrySet()){
                var at=e.getKey();
                var before=e.getValue();
                if(!level.getBlockState(at).equals(before)){
                    removed.reversed().forEach(s->s.restore(flags));return false;
                }
                var snapshot=BlockSnapshot.create(level.dimension(),level,at,flags);
                removed.add(snapshot);
                if(!level.setBlock(at,before.getFluidState().createLegacyBlock(),flags)
                        || EventHooks.onBlockPlace(worker,snapshot,Direction.UP)
                        || !level.getBlockState(at).equals(before.getFluidState().createLegacyBlock())){
                    removed.reversed().forEach(s->s.restore(flags));return false;
                }
            }
            for(var at:cells.keySet()){
                var paid=site.supportReceipt(at);
                if(paid==null){
                    var item=site.temporaryFootingItem(at);
                    site.accessStock().add(level,item,new ItemStack(item));
                }else paid.transfer(level,site.accessStock());
                site.removeTemporaryFooting(at);
            }
            edit.commit();
            for(var at:cells.keySet())level.updateNeighborsAt(at,Blocks.AIR);
            return true;
        }
    }
}
