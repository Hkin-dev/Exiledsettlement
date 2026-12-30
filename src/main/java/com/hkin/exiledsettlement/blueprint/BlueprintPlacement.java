package com.hkin.exiledsettlement.blueprint;

import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

public record BlueprintPlacement(
        BlockPos position,
        BlockState state,
        @Nullable Item material,
        BlueprintPlacementMode mode,
        int materialCount,
        boolean fabricated
) {
    public BlueprintPlacement(BlockPos position, BlockState state, @Nullable Item material, BlueprintPlacementMode mode, int materialCount) {
        this(position, state, material, mode, materialCount, false);
    }
    public BlueprintPlacement(BlockPos position, BlockState state, @Nullable Item material, BlueprintPlacementMode mode) {
        this(position, state, material, mode, material == null ? 0 : 1);
    }
    public BlueprintPlacement withStateCost() {
        if (material == null || material != state.getBlock().asItem()) return this;
        int count = com.hkin.exiledsettlement.building.MobRecoveryService.cost(state);
        return count == materialCount ? this : new BlueprintPlacement(position, state, material, mode, count);
    }
    public boolean suppliedBy(net.minecraft.world.item.ItemStack stack) {
        return material == null || stack.is(material) && stack.getCount() >= materialCount;
    }
    /** Old templates charged one item for a compound block. Canceling them can only return the old price. */
    public void limitLegacyRefund(java.util.List<net.minecraft.world.item.ItemStack> drops) {
        if (fabricated) return; // Only an actual installation receipt can limit salvage.
        if (material == null || withStateCost().materialCount() <= materialCount) return;
        int remaining = materialCount;
        for (var stack : drops) if (stack.is(material)) {
            int keep = Math.min(remaining, stack.getCount());
            stack.setCount(keep);
            remaining -= keep;
        }
    }
    public BlueprintPlacement(BlockPos position, BlockState state, @Nullable Item material) {
        this(position, state, material, BlueprintPlacementMode.STRUCTURE);
    }
}
