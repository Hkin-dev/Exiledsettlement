package com.hkin.exiledsettlement.network;

import com.hkin.exiledsettlement.ExiledSettlementMod;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.Map;
import com.hkin.exiledsettlement.settlement.SettlementInventoryLedgerService.Place;
import java.util.List;
import java.util.UUID;
import com.hkin.exiledsettlement.citizen.CitizenProfession;

public record OpenBuildingManagementPayload(
        UUID settlementId, BlockPos corePosition, SettlementDetailsPayload.BuildingEntry building,
        int toolStockLimit, int equipmentStockLimit, List<InventoryEntry> inventory,
        List<PersonnelEntry> personnel, boolean refreshOnly, String fortificationSummary
) implements CustomPacketPayload {
    public OpenBuildingManagementPayload(UUID settlementId,BlockPos corePosition,SettlementDetailsPayload.BuildingEntry building,
            int toolStockLimit,int equipmentStockLimit,List<InventoryEntry> inventory,List<PersonnelEntry> personnel,boolean refreshOnly){
        this(settlementId,corePosition,building,toolStockLimit,equipmentStockLimit,inventory,personnel,refreshOnly,"");
    }
    public static final int MAX_ITEMS=8192;
    public static final Type<OpenBuildingManagementPayload> TYPE = new Type<>(
            ExiledSettlementMod.id("open_building_management"));
    public static final StreamCodec<RegistryFriendlyByteBuf, OpenBuildingManagementPayload> STREAM_CODEC = StreamCodec.of(
            (buffer, payload) -> {
                buffer.writeUUID(payload.settlementId());
                buffer.writeBlockPos(payload.corePosition());
                SettlementDetailsPayload.writeEntry(buffer, payload.building());
                buffer.writeVarInt(payload.toolStockLimit());
                buffer.writeVarInt(payload.equipmentStockLimit());
                buffer.writeVarInt(payload.inventory().size());
                for(var entry:payload.inventory())entry.write(buffer);
                buffer.writeVarInt(payload.personnel().size());
                for (PersonnelEntry entry : payload.personnel()) {
                    buffer.writeUUID(entry.citizenId());
                    buffer.writeUtf(entry.name(), 48);
                    buffer.writeVarInt(entry.profession().ordinal());
                    buffer.writeBoolean(entry.assignedHere());
                    buffer.writeBoolean(entry.lockedHere());
                    buffer.writeBoolean(entry.lockedElsewhere());
                    buffer.writeBoolean(entry.blocked());
                    buffer.writeBoolean(entry.releasePending());
                }
                buffer.writeBoolean(payload.refreshOnly());
                buffer.writeUtf(payload.fortificationSummary(),1024);
            },
            buffer -> {
                UUID settlementId = buffer.readUUID();
                BlockPos core = buffer.readBlockPos();
                SettlementDetailsPayload.BuildingEntry building = SettlementDetailsPayload.readEntry(buffer);
                int toolLimit = buffer.readVarInt();
                int equipmentLimit = buffer.readVarInt();
                int count=readSize(buffer,MAX_ITEMS);
                List<InventoryEntry> inventory=new ArrayList<>(count);
                for(int i=0;i<count;i++)inventory.add(InventoryEntry.read(buffer));
                int personnelCount=readSize(buffer,512);
                List<PersonnelEntry> personnel = new ArrayList<>(personnelCount);
                for (int i = 0; i < personnelCount; i++) {
                    UUID citizenId = buffer.readUUID();
                    String name = buffer.readUtf(48);
                    CitizenProfession profession = CitizenProfession.values()[Math.max(0,
                            Math.min(CitizenProfession.values().length - 1, buffer.readVarInt()))];
                    personnel.add(new PersonnelEntry(citizenId, name, profession,
                            buffer.readBoolean(), buffer.readBoolean(),
                            buffer.readBoolean(), buffer.readBoolean(), buffer.readBoolean()));
                }
                return new OpenBuildingManagementPayload(settlementId, core, building, toolLimit, equipmentLimit,
                        List.copyOf(inventory), List.copyOf(personnel), buffer.readBoolean(),buffer.readUtf(1024));
            });

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }

    public OpenBuildingManagementPayload {
        inventory=List.copyOf(inventory.subList(0,Math.min(inventory.size(),MAX_ITEMS)));
        personnel=List.copyOf(personnel.subList(0,Math.min(personnel.size(),512)));
    }

    private static int readSize(RegistryFriendlyByteBuf buffer,int max){
        int n=buffer.readVarInt();
        if(n<0 || n>max)throw new io.netty.handler.codec.DecoderException("Invalid inventory length");
        return n;
    }
    public record InventoryEntry(ResourceLocation itemId,int count,Map<Place,Integer> places) {
        public InventoryEntry { places=Map.copyOf(places); }
        public InventoryEntry(ResourceLocation itemId,int count){this(itemId,count,Map.of());}
        public InventoryEntry(ResourceLocation itemId,Map<Place,Integer> places){
            this(itemId,places.getOrDefault(Place.PUBLIC,0),places);
        }
        public int at(Place place){return places.getOrDefault(place,0);}
        public void write(RegistryFriendlyByteBuf out){
            out.writeResourceLocation(itemId);
            out.writeVarInt(count);
            out.writeVarInt(places.size());
            for(var p:Place.values())if(places.containsKey(p)){
                out.writeEnum(p);
                out.writeVarInt(at(p));
            }
        }
        public static InventoryEntry read(RegistryFriendlyByteBuf in){
            var id=in.readResourceLocation();
            int n=readSize(in,Integer.MAX_VALUE);
            var amounts=new java.util.EnumMap<Place,Integer>(Place.class);
            for(int i=readSize(in,Place.values().length);i>0;i--){
                var place=Place.values()[readSize(in,Place.values().length-1)];
                if(amounts.put(place,readSize(in,Integer.MAX_VALUE))!=null)
                    throw new io.netty.handler.codec.DecoderException("Duplicate inventory owner");
            }
            return new InventoryEntry(id,n,amounts);
        }
    }
    public record PersonnelEntry(UUID citizenId, String name, CitizenProfession profession,
                                 boolean assignedHere, boolean lockedHere,
                                 boolean lockedElsewhere, boolean blocked,
                                 boolean releasePending) {
    }
}
