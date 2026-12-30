package com.hkin.exiledsettlement.blueprint;

import com.hkin.exiledsettlement.building.WarehouseCrafting;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Civil price 1. A placement is a world state, a charge is a warehouse
 * commodity, and a receipt contains the actual stacks. Keep all three.
 * The family lists are also used by ConstructionOrder for finite allocation.
 */
public final class CivilMaterials {
    public static final int VERSION=1;
    private CivilMaterials(){}
    public static boolean stone(Item item){
        return item==Items.COBBLESTONE || WarehouseCrafting.interchangeableItems(Items.COBBLESTONE).contains(item);
    }
    public static Item charge(BlockState target,boolean bridge){
        var part=target.getBlock().asItem();
        if (part==Items.AIR)return part;
        if (stone(part))return Items.COBBLESTONE;
        if (bridge) {
            if (WarehouseCrafting.interchangeableItems(Items.OAK_LOG).contains(part))return Items.OAK_LOG;
            if (part==Items.POLISHED_ANDESITE_SLAB || part==Items.STONE_BRICK_STAIRS
                    || part==Items.STONE_BRICK_WALL || part==Items.COBBLESTONE_WALL)return Items.COBBLESTONE;
            // Deck boards, rails, underside braces and fittings are made on site.
            return Items.OAK_PLANKS;
        }
        if (part==Items.STONE_STAIRS || part==Items.COBBLESTONE_STAIRS || part==Items.STONE_BRICK_STAIRS
                || part==Items.ANDESITE_STAIRS || part==Items.POLISHED_ANDESITE_STAIRS || part==Items.STONE_SLAB
                || part==Items.COBBLESTONE_SLAB || part==Items.STONE_BRICK_SLAB)return Items.COBBLESTONE;
        return part;
    }
    public static String describe(java.util.Map<Item,Integer> bill){
        var text=new java.util.ArrayList<String>();
        PrimaryMaterials.display(bill,true).forEach((item,n)->{
            String label=item==Items.OAK_LOG?"任意原木":item==Items.COBBLESTONE?"圆石类":item.getDescription().getString();
            text.add(label+" × "+n);
        });
        return String.join("、",text);
    }
}
