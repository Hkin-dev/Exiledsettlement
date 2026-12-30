package com.hkin.exiledsettlement.network;

import com.hkin.exiledsettlement.ExiledSettlementMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.inventory.ClickType;

public record WarehouseClickPayload(int menuId, int displayRevision, int slot, int button, ClickType action)
        implements CustomPacketPayload {
    public static final Type<WarehouseClickPayload> TYPE = new Type<>(ExiledSettlementMod.id("warehouse_click"));
    public static final StreamCodec<RegistryFriendlyByteBuf, WarehouseClickPayload> STREAM_CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeVarInt(p.menuId());
                buf.writeVarInt(p.displayRevision());
                buf.writeVarInt(p.slot());
                buf.writeVarInt(p.button());
                buf.writeEnum(p.action());
            },
            buf -> new WarehouseClickPayload(buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                    buf.readVarInt(), buf.readEnum(ClickType.class)));

    @Override
    public Type<WarehouseClickPayload> type() {
        return TYPE;
    }
}
