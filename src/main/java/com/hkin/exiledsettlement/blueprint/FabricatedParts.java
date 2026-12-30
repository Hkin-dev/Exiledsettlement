package com.hkin.exiledsettlement.blueprint;

import com.hkin.exiledsettlement.ExiledSettlementMod;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;
import net.neoforged.neoforge.common.util.INBTSerializable;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.PistonEvent;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

import java.util.*;

/**
 * Salvage belongs to the installed part, not to the plan or current land owner.
 * Keep its ceiling in the same chunk as the block. Never infer a receipt from
 * a matching template or attach one to a player's contribution. Quoting loot
 * has no side effects. The ordinary drop table decides whether anything drops.
 */
public final class FabricatedParts extends LootModifier {
    private static final String KEY="fabricated_parts";
    private static final MapCodec<FabricatedParts> CODEC=RecordCodecBuilder.mapCodec(
            instance->codecStart(instance).apply(instance,FabricatedParts::new));
    private static final AttachmentType<Receipts> RECEIPTS=AttachmentType.serializable(Receipts::new).build();

    public static void register(IEventBus modBus) {
        var data=DeferredRegister.create(NeoForgeRegistries.ATTACHMENT_TYPES,ExiledSettlementMod.MOD_ID);
        data.register(KEY,()->RECEIPTS);
        data.register(modBus);
        var modifiers=DeferredRegister.create(NeoForgeRegistries.GLOBAL_LOOT_MODIFIER_SERIALIZERS,ExiledSettlementMod.MOD_ID);
        modifiers.register(KEY,()->CODEC);
        modifiers.register(modBus);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST,FabricatedParts::placed);
        NeoForge.EVENT_BUS.addListener(FabricatedParts::piston);
    }

    private FabricatedParts(LootItemCondition[] conditions){super(conditions);}
    @Override public MapCodec<? extends IGlobalLootModifier> codec(){return CODEC;}

    // Salvage at most one ordinary unit per physical fitting, in the category
    // that was charged. AIR means its budget was allocated to another cell.
    private record Limit(Block block,Item input,int portions) {
        private ItemStack salvage(){return input==Items.AIR?ItemStack.EMPTY:new ItemStack(input);}
    }

    private static final Set<Item> INPUTS=Set.of(Items.AIR,Items.OAK_LOG,Items.OAK_PLANKS,
            Items.COBBLESTONE,Items.IRON_INGOT,Items.BRICKS);
    private static final class Receipts implements INBTSerializable<CompoundTag> {
        private final Map<Integer,Limit> positions=new HashMap<>();
        private int index(BlockPos at){return (at.getY()<<8) | ((at.getZ()&15)<<4) | (at.getX()&15);}
        @Override public CompoundTag serializeNBT(HolderLookup.Provider provider) {
            Map<Limit,List<Integer>> groups=new LinkedHashMap<>();
            positions.forEach((p,v)->groups.computeIfAbsent(v,ignore->new ArrayList<>()).add(p));
            var data=new CompoundTag();
            var rows=new ListTag();
            groups.forEach((limit,positions)->{
                var row=new CompoundTag();
                row.putString("Part",BuiltInRegistries.BLOCK.getKey(limit.block).toString());
                row.putString("Input",BuiltInRegistries.ITEM.getKey(limit.input).toString());
                row.putInt("Portions",limit.portions);
                row.putIntArray("Cells",positions);
                rows.add(row);
            });
            data.put("Limits",rows);
            return data;
        }
        @Override public void deserializeNBT(HolderLookup.Provider provider,CompoundTag data) {
            positions.clear();
            for (var raw:data.getList("Limits",Tag.TAG_COMPOUND)) {
                var row=(CompoundTag)raw;
                var part=ResourceLocation.tryParse(row.getString("Part"));
                var input=ResourceLocation.tryParse(row.getString("Input"));
                int n=row.getInt("Portions");
                if(part==null || input==null || n<1 || n>4)continue;
                var b=BuiltInRegistries.BLOCK.getOptional(part);
                var i=BuiltInRegistries.ITEM.getOptional(input);
                if(b.isEmpty() || b.get()==Blocks.AIR || i.isEmpty() || !INPUTS.contains(i.get()))continue;
                var limit=new Limit(b.get(),i.get(),n);
                for(int cell:row.getIntArray("Cells"))positions.put(cell,limit);
            }
        }
    }

    private static Limit read(ServerLevel level,BlockPos at,BlockState state) {
        var chunk=level.getChunkSource().getChunkNow(at.getX()>>4,at.getZ()>>4);
        if(chunk==null)return null;
        var book=chunk.getExistingDataOrNull(RECEIPTS);
        if(book==null)return null;
        var limit=book.positions.get(book.index(at));
        return limit!=null && state.is(limit.block)?limit:null;
    }

    private static void forget(ServerLevel level,BlockPos at) {
        var chunk=level.getChunkSource().getChunkNow(at.getX()>>4,at.getZ()>>4);
        if(chunk==null)return;
        var book=chunk.getExistingDataOrNull(RECEIPTS);
        if(book!=null && book.positions.remove(book.index(at))!=null) {
            if(book.positions.isEmpty())chunk.removeData(RECEIPTS);
            chunk.setUnsaved(true);
        }
    }

    public static void installed(ServerLevel level,BlueprintPlacement paid) {
        if(!paid.fabricated())return;
        record(level,paid.position(),paid.state(),paid.material(),paid.materialCount());
        if(BlueprintPlacementGroups.isPaired(paid.state()))
            record(level,BlueprintPlacementGroups.partnerPosition(paid),paid.state(),paid.material(),paid.materialCount());
    }

    public static void record(ServerLevel level,BlockPos at,BlockState target,Item input,int units) {
        if(target.isAir() || !level.hasChunkAt(at) || !level.getBlockState(at).is(target.getBlock()))return;
        var part=target.getBlock();
        int portions=com.hkin.exiledsettlement.building.MobRecoveryService.cost(target);
        var material=input==null || units<=0?Items.AIR:input;
        if(!INPUTS.contains(material) || part.asItem()==Items.AIR || part.asItem()==material && portions<=units) {
            forget(level,at);
            return;
        }
        var chunk=level.getChunkAt(at);
        var book=chunk.getData(RECEIPTS);
        book.positions.put(book.index(at),new Limit(part,material,portions));
        chunk.setUnsaved(true);
    }

    // A single salvage for the explicit paired removal path (doors, beds).
    static ItemStack recoverPair(ServerLevel level,List<BlueprintPlacement> parts) {
        for(var p:parts){
            var limit=read(level,p.position(),p.state());
            if(limit!=null)return limit.salvage();
        }
        return new ItemStack(parts.getFirst().state().getBlock().asItem());
    }

    @Override protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops,LootContext context) {
        if(drops.isEmpty())return drops;
        var state=context.getParamOrNull(LootContextParams.BLOCK_STATE);
        var origin=context.getParamOrNull(LootContextParams.ORIGIN);
        if(state==null || origin==null)return drops;
        var limit=read(context.getLevel(),BlockPos.containing(origin),state);
        if(limit==null)return drops;
        // Storage contents are ejected separately. Never turn their contents
        // or additional player-installed layers into construction salvage.
        Item normal=state.getBlock().asItem();
        int remaining=limit.portions;
        boolean matched=false;
        for(var iter=drops.iterator();iter.hasNext();) {
            var stack=iter.next();
            boolean alternate=state.is(Blocks.BOOKSHELF) && stack.is(Items.BOOK)
                    || state.is(Blocks.MELON) && stack.is(Items.MELON_SLICE)
                    || state.is(Blocks.CLAY) && stack.is(Items.CLAY_BALL);
            if(alternate){iter.remove();matched=true;}
            else if(remaining>0 && stack.is(normal)) {
                int n=Math.min(remaining,stack.getCount());
                matched|=n>0;
                if(n==stack.getCount())iter.remove();
                else iter.set(stack.copyWithCount(stack.getCount()-n));
                remaining-=n;
            }
        }
        if(matched && limit.input!=Items.AIR)drops.add(limit.salvage());
        return drops;
    }

    // EntityPlace fires after the tentative write. Same-block additions
    // (a second slab, more candles) keep the original paid portion only.
    private static void placed(BlockEvent.EntityPlaceEvent event) {
        if(event.isCanceled() || !(event.getLevel() instanceof ServerLevel level))return;
        var changes=event instanceof BlockEvent.EntityMultiPlaceEvent multi
                ?multi.getReplacedBlockSnapshots():List.of(event.getBlockSnapshot());
        for(var snapshot:changes)if(!level.getBlockState(snapshot.getPos()).is(snapshot.getState().getBlock()))
            forget(level,snapshot.getPos());
    }

    // An installed fitting must be dismantled. Movable player blocks and
    // ordinary pistons with no marked blocks in their push set are unaffected.
    private static void piston(PistonEvent.Pre event) {
        if(event.isCanceled() || !(event.getLevel() instanceof ServerLevel level))return;
        if(!event.getPistonMoveType().isExtend && !event.getState().is(Blocks.STICKY_PISTON))return;
        var resolver=event.getStructureHelper();
        if(resolver==null || !resolver.resolve())return;
        for(var at:resolver.getToPush())if(read(level,at,level.getBlockState(at))!=null) {
            event.setCanceled(true);
            return;
        }
    }
}
