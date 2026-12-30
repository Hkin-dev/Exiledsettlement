package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.ExiledSettlementMod;
import com.hkin.exiledsettlement.blueprint.BlueprintPlacement;
import com.hkin.exiledsettlement.blueprint.BlueprintPlacementGroups;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.INBTSerializable;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import java.util.*;

/**
 * The town's payments and a dimension's chunks are saved independently.
 * Keep one common write witness per touched chunk, not an ever-growing
 * block history. A different head means an unknown stretch of work may
 * be missing. Neither side is sufficient to replay or to issue a refund.
 */
public final class ConstructionJournal {
    private static final AttachmentType<ChunkBook> BOOKS=AttachmentType.serializable(ChunkBook::new).build();
    private static final Map<ServerLevel,Set<Long>> LOADED=new WeakHashMap<>();
    private static final class ChunkBook implements INBTSerializable<CompoundTag> {
        CompoundTag towns=new CompoundTag();
        @Override public CompoundTag serializeNBT(HolderLookup.Provider p){return towns.copy();}
        @Override public void deserializeNBT(HolderLookup.Provider p, CompoundTag tag){towns=tag.copy();}
    }
    public static void register(IEventBus modBus) {
        var types=DeferredRegister.create(NeoForgeRegistries.ATTACHMENT_TYPES,ExiledSettlementMod.MOD_ID);
        types.register("construction_checkpoint",()->BOOKS);
        types.register(modBus);
        NeoForge.EVENT_BUS.addListener(ConstructionJournal::loaded);
    }
    private static void loaded(ChunkEvent.Load event){
        if(event.getLevel() instanceof ServerLevel level && level.getServer().isSameThread())
            LOADED.computeIfAbsent(level,key->new LinkedHashSet<>()).add(event.getChunk().getPos().toLong());
    }
    /** Do not load a neighbour or inspect a half-initialized world in a chunk event. */
    public static void inspectLoaded(ServerLevel level){
        var keys=LOADED.remove(level);
        if(keys==null || keys.isEmpty())return;
        var data=SettlementSavedData.get(level);
        for(long key:keys){
            var chunk=level.getChunkSource().getChunkNow(ChunkPos.getX(key),ChunkPos.getZ(key));
            if(chunk==null)continue;
            for(var s:data.settlements())if(s.active())s.construction.verify(level,s,chunk);
        }
    }

    private CompoundTag heads=new CompoundTag(),review=new CompoundTag();
    private Edit active;
    public boolean clear(){return review.isEmpty();}
    public String issue(){
        return clear()?"":"工程暂停 · 区块 "+new ChunkPos(review.getLong("Chunk"))
                +" 与聚落施工记录不一致，请核对同次保存的世界和聚落数据，材料保留待查";
    }
    public void save(CompoundTag tag){
        if(heads.isEmpty() && clear())return;
        var journal=new CompoundTag();
        journal.putInt("Version",1);
        journal.put("Chunks",heads.copy());
        if(!clear())journal.put("Review",review.copy());
        tag.put("ConstructionJournal",journal);
    }
    public void load(CompoundTag tag){
        if(!tag.contains("ConstructionJournal"))return;
        var journal=tag.getCompound("ConstructionJournal");
        if(journal.getInt("Version")!=1 || !journal.contains("Chunks",10))
            throw new IllegalArgumentException("Unrecognized construction journal");
        heads=journal.getCompound("Chunks").copy();
        review=journal.getCompound("Review").copy();
        for(String key:heads.getAllKeys()){
            var stamp=heads.getCompound(key);
            if(!stamp.hasUUID("Id") || !key.equals(Long.toString(ChunkPos.asLong(BlockPos.of(stamp.getLong("At"))))))
                throw new IllegalArgumentException("Invalid construction witness");
            if(stamp.getBoolean("Open") && clear()){
                review.putLong("Chunk",Long.parseLong(key));
                review.put("Town",stamp.copy());
            }
        }
    }
    private boolean verify(ServerLevel l, SettlementRecord s, LevelChunk chunk){
        if(!clear())return false;
        if(active!=null && active.changes.containsKey(chunk))return true;
        long key=chunk.getPos().toLong();
        var townKey=s.id().toString();
        var book=chunk.getExistingDataOrNull(BOOKS);
        var local=heads.get(Long.toString(key));
        var saved=book==null?null:book.towns.get(townKey);
        if(Objects.equals(local,saved))return true;
        review.putLong("Chunk",key);
        if(local!=null)review.put("Town",local.copy());
        if(saved!=null)review.put("World",saved.copy());
        SettlementSavedData.get(l).touch();
        ExiledSettlementMod.LOGGER.error("Construction checkpoint mismatch for town {} in {}. Retaining both receipts and pausing construction: {}",s.id(),chunk.getPos(),review);
        return false;
    }

    public Edit start(ServerLevel level, SettlementRecord town, UUID order, String kind,
                      BlueprintPlacement p) {
        var partner=BlueprintPlacementGroups.isPaired(p.state())?BlueprintPlacementGroups.partnerPosition(p):null;
        return open(level,town,order,kind,partner==null?List.of(p.position()):List.of(p.position(),partner),
                p.state(),p.material(),p.materialCount());
    }
    public Edit start(ServerLevel level, SettlementRecord town, UUID order,String kind,BlockPos pos,
                      BlockState target, Item material, int count){
        return open(level,town,order,kind,List.of(pos),target,material,count);
    }
    /** One action may span a whole tree, a frame or a pair of blocks. */
    public Edit removal(ServerLevel level,SettlementRecord town,UUID order,String kind,Collection<BlockPos> cells) {
        return open(level,town,order,kind,cells,net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(),null,0);
    }
    private Edit open(ServerLevel level, SettlementRecord town, UUID order,String kind,Collection<BlockPos> cells,
                      BlockState target,Item material,int count) {
        var edit=new Edit(level,town.id().toString());
        if(active!=null || cells.isEmpty() || !stage(edit,level,town,order,kind,cells,target,material,count))return edit;
        active=edit;
        edit.open=true;
        return edit;
    }
    /** Legacy physical boxes are written in chunk storage. Join them to a
     * running placement when there is one. Bulk stores live in town data. */
    public StorageEdit storage(ServerLevel l,SettlementRecord town,UUID order,List<BlockPos> cells) {
        if(cells.isEmpty())return new StorageEdit(null,false,clear(),Set.of());
        boolean own=active==null;
        var edit=own?new Edit(l,town.id().toString()):active;
        if(!stage(edit,l,town,order,"Store",cells,null,null,0))
            return new StorageEdit(null,false,false,Set.of());
        if(own){active=edit;edit.open=true;}
        var touched=new HashSet<Long>();
        for(var p:cells)touched.add(ChunkPos.asLong(p));
        return new StorageEdit(edit,own,true,touched);
    }
    public static final class StorageEdit implements AutoCloseable {
        private final Edit edit;
        private final boolean own,ready;
        private final Set<Long> touched;
        private StorageEdit(Edit edit,boolean own,boolean ready,Set<Long> touched){
            this.edit=edit;this.own=own;this.ready=ready;this.touched=touched;
        }
        public boolean ready(){return ready;}
        public void commit(){if(edit!=null)edit.boxes.addAll(touched);}
        @Override public void close(){if(own)edit.close();}
    }
    private boolean stage(Edit edit,ServerLevel level,SettlementRecord town,UUID order,String kind,
                          Collection<BlockPos> cells,BlockState target,Item material,int count) {
        if(!clear() || this!=town.construction || level!=edit.level)return false;
        Map<LevelChunk,Change> next=new LinkedHashMap<>();
        for(var cell:cells){
            var chunk=level.getChunkSource().getChunkNow(cell.getX()>>4,cell.getZ()>>4);
            if(chunk==null)return false;
            if(edit.changes.containsKey(chunk) || next.containsKey(chunk))continue;
            if(!verify(level,town,chunk))return false;
            var key=Long.toString(chunk.getPos().toLong());
            var stamp=new CompoundTag();
            stamp.putUUID("Id",edit.id);
            stamp.putLong("Tick",level.getGameTime());
            if(order!=null)stamp.putUUID("Order",order);
            stamp.putString("Action",kind);
            stamp.putLong("At",cell.asLong());
            stamp.putString("Previous",level.getBlockState(cell).toString());
            if(target!=null)stamp.putString("Target",target.toString());
            if(material!=null && count>0) {
                stamp.putString("Input",BuiltInRegistries.ITEM.getKey(material).toString());
                stamp.putInt("Count",count);
            }
            stamp.putBoolean("Open",true);
            var old=heads.contains(key)?heads.getCompound(key):null;
            next.put(chunk,new Change(key,old,stamp));
        }
        edit.changes.putAll(next);
        next.forEach((chunk,c)->edit.put(chunk,c.key,c.stamp));
        SettlementSavedData.get(level).touch();
        return true;
    }

    private record Change(String key, CompoundTag old, CompoundTag stamp) {}

    public final class Edit implements AutoCloseable {
        private final ServerLevel level;
        private final String town;
        private final UUID id=UUID.randomUUID();
        private final Map<LevelChunk,Change> changes=new LinkedHashMap<>();
        private final Set<Long> boxes=new HashSet<>();
        private boolean open,committed;
        private Edit(ServerLevel level,String town){this.level=level;this.town=town;}
        public boolean ready(){return open;}
        public void commit(){
            if(!open)throw new IllegalStateException("No active construction intent");
            committed=true;
        }
        private void put(LevelChunk chunk,String key,CompoundTag value){
            var book=chunk.getData(BOOKS);
            if(value==null){
                heads.remove(key);
                book.towns.remove(town);
                if(book.towns.isEmpty())chunk.removeData(BOOKS);
            }else{
                heads.put(key,value);
                book.towns.put(town,value);
            }
            chunk.setUnsaved(true);
        }
        @Override public void close(){
            if(!open)return;
            open=false;
            try {
                for(var entry:changes.entrySet()){
                    var c=entry.getValue();
                    if(!committed && !boxes.contains(entry.getKey().getPos().toLong()))put(entry.getKey(),c.key,c.old);
                    else {
                        var receipt=c.stamp.copy();
                        receipt.remove("Open");
                        if(!committed)receipt.putString("Action","Store");
                        receipt.putString("Result",level.getBlockState(BlockPos.of(receipt.getLong("At"))).toString());
                        put(entry.getKey(),c.key,receipt);
                    }
                }
                SettlementSavedData.get(level).touch();
            }finally{active=null;}
        }
    }
}
