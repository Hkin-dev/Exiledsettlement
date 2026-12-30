package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.citizen.TreeSurvey;
import com.hkin.exiledsettlement.road.RoadSpaceData;
import com.hkin.exiledsettlement.terrain.PlayerWorksService;
import com.hkin.exiledsettlement.terrain.TerrainService;
import com.hkin.exiledsettlement.terrain.TerrainSurface;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.*;

/**
 * Bounded evidence from untouched new chunks at founding. No discovery scans
 * in an old save. Recording a candidate grants neither goods nor a right to
 * harvest: work still requires a real shortfall and a live permission check.
 */
public final class PioneerResources {
    private static final int LIMIT=96, TIMBER=32, PARTS=192;
    public record Source(BlockPos root, Block block, Set<BlockPos> crown) {
        public boolean tree(){return !crown.isEmpty();}
        public boolean includes(BlockPos p){return p.equals(root) || crown.contains(p);}
    }
    private final Map<BlockPos,Source> sites=new LinkedHashMap<>();
    private int chunks;
    private CompoundTag unread;

    public int surveyed(){return chunks;}
    public Collection<Source> candidates(){return Collections.unmodifiableCollection(sites.values());}
    public Source at(BlockPos p){return sites.get(p);}
    public void release(BlockPos p){sites.remove(p);}
    public boolean edited(BlockPos p){
        if(sites.isEmpty())return false;
        // A wall, a bee nest or an adjoining floor can change ownership even
        // if the player has left the original root or stone untouched.
        return sites.values().removeIf(v->Math.abs(v.root.getX()-p.getX())<=(v.tree()?8:2)
                && Math.abs(v.root.getZ()-p.getZ())<=(v.tree()?8:2));
    }
    private static boolean stone(Block b){
        return b==Blocks.STONE || b==Blocks.ANDESITE || b==Blocks.GRANITE || b==Blocks.DIORITE;
    }
    private static boolean wood(Block b){
        return b==Blocks.BIRCH_LOG || b==Blocks.OAK_LOG || b==Blocks.SPRUCE_LOG;
    }
    private static boolean free(ServerLevel l,SettlementRecord town,BlockPos at){
        return l.hasChunkAt(at) && !l.isOutsideBuildHeight(at) && town.contains(at)
                && !PlayerWorksService.protectedAt(town,at)
                && !town.terrain().suppressed.contains(at.asLong())
                && !RoadSpaceData.get(l).contains(at)
                && town.terrain().projectsInColumn(at).stream().noneMatch(p->!p.cancelled)
                && town.buildings().stream().noneMatch(b->b.active() && b.containsColumn(at))
                && l.getBlockEntity(at)==null;
    }
    /** Remove a protruding shoulder, never start a shaft or deepen an existing pit.
     * The exposed face becomes a walkable tread at the neighbouring ground level. */
    private static boolean surface(ServerLevel l,SettlementRecord town,BlockPos root){
        if(!l.hasChunksAt(root.offset(-1,-2,-1),root.offset(1,2,1))
                || !l.getBlockState(root.above()).isAir() || !l.canSeeSky(root.above())
                || !l.getBlockState(root.below()).isFaceSturdy(l,root.below(),Direction.UP)
                || !TerrainSurface.ground(l,root.below()))return false;
        boolean edge=false;
        for(int x=-1;x<=1;x++)for(int z=-1;z<=1;z++){
            var p=root.offset(x,0,z);
            if(!free(l,town,p))return false;
            for(int dy=-1;dy<=1;dy++){
                var state=l.getBlockState(p.above(dy));
                if(!state.getFluidState().isEmpty() || !TerrainService.natural(state)
                        || state.hasBlockEntity() || dy>0 && state.getBlock() instanceof FallingBlock)return false;
            }
            if(Math.abs(x)+Math.abs(z)==1 && l.getBlockState(p).isAir()
                    && TerrainSurface.ground(l,p.below()) && l.getBlockState(p.above()).isAir())edge=true;
        }
        return edge;
    }
    public boolean valid(ServerLevel l,SettlementRecord town,Source source){
        if(source==null || !town.natural() || unread!=null || sites.get(source.root)!=source
                || !free(l,town,source.root) || !l.getBlockState(source.root).is(source.block))return false;
        if(!source.tree())return stone(source.block) && surface(l,town,source.root);
        if(source.crown.stream().anyMatch(p->!free(l,town,p)))return false;
        var tree=TreeSurvey.fresh(l,source.root);
        return source.root.equals(tree.root()) && tree.parts().keySet().equals(source.crown)
                && AutonomyWoodland.mayFell(l,town,tree);
    }

    void survey(ServerLevel l,SettlementRecord town,ChunkPos chunk){
        if(unread!=null || !town.natural() || !town.ownsChunk(chunk.x,chunk.z)
                || !NaturalSettlements.available(l,chunk.x,chunk.z))return;
        chunks++;
        int seen=0;
        int timber=(int)sites.values().stream().filter(Source::tree).count();
        for(int i=0;i<256 && sites.size()<LIMIT;i++){
            var top=l.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,new BlockPos(chunk.getMinBlockX()+i%16,0,chunk.getMinBlockZ()+i/16)).below();
            var block=l.getBlockState(top).getBlock();
            if(stone(block)){
                if(sites.size()-timber<LIMIT-TIMBER && surface(l,town,top))
                    sites.putIfAbsent(top,new Source(top,block,Set.of()));
            }else if(wood(block) && seen++<3 && timber<TIMBER){
                var root=AutonomyWoodland.surface(l,top).above();
                if(sites.containsKey(root) || !free(l,town,root))continue;
                var tree=TreeSurvey.fresh(l,root);
                if(!root.equals(tree.root()) || tree.parts().size()>PARTS || !AutonomyWoodland.mayFell(l,town,tree))continue;
                if(tree.parts().keySet().stream().map(ChunkPos::new).distinct()
                        .allMatch(c->NaturalSettlements.available(l,c.x,c.z) && town.ownsChunk(c.x,c.z))
                        && tree.parts().keySet().stream().allMatch(p->free(l,town,p))){
                    sites.put(root,new Source(root,l.getBlockState(root).getBlock(),Set.copyOf(tree.parts().keySet())));
                    timber++;
                }
            }
        }
        SettlementSavedData.get(l).touch();
    }

    void save(CompoundTag parent){
        if(unread!=null){parent.put("FoundingSurvey",unread.copy());return;}
        if(chunks==0)return;
        var t=new CompoundTag();t.putInt("Version",1);t.putInt("Chunks",chunks);
        var list=new ListTag();
        for(var v:sites.values()){
            var a=new CompoundTag();
            a.putLong("At",v.root.asLong());
            a.putString("Block",BuiltInRegistries.BLOCK.getKey(v.block).toString());
            if(v.tree())a.putLongArray("Tree",v.crown.stream().mapToLong(BlockPos::asLong).sorted().toArray());
            list.add(a);
        }
        t.put("Candidates",list);
        parent.put("FoundingSurvey",t);
    }
    void restore(CompoundTag parent,SettlementRecord town){
        if(!parent.contains("FoundingSurvey"))return;
        var t=parent.getCompound("FoundingSurvey");
        unread=t.copy();
        var list=t.getList("Candidates",Tag.TAG_COMPOUND);
        if(t.getInt("Version")!=1 || list.size()>LIMIT || t.getInt("Chunks")<1 || t.getInt("Chunks")>81
                || !town.natural() || !t.contains("Candidates",Tag.TAG_LIST))return;
        var trusted=new LinkedHashMap<BlockPos,Source>();
        for(int i=0;i<list.size();i++){
            var a=list.getCompound(i);
            var root=BlockPos.of(a.getLong("At"));
            var id=ResourceLocation.tryParse(a.getString("Block"));
            if(id==null || !a.contains("At",Tag.TAG_LONG) || !town.contains(root)
                    || trusted.containsKey(root) || !BuiltInRegistries.BLOCK.containsKey(id))return;
            var block=BuiltInRegistries.BLOCK.get(id);
            long[] cells=a.getLongArray("Tree");
            if(cells.length>PARTS || (cells.length>0?!wood(block):!stone(block)))return;
            var parts=new HashSet<BlockPos>();
            for(long pos:cells){
                var v=BlockPos.of(pos);
                if(!town.contains(v) || !parts.add(v) || v.distSqr(root)>24*24)return;
            }
            if(!parts.isEmpty() && !parts.contains(root))return;
            trusted.put(root,new Source(root,block,Set.copyOf(parts)));
        }
        chunks=t.getInt("Chunks");sites.putAll(trusted);unread=null;
    }
}
