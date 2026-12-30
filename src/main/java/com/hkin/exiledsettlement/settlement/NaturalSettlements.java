package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.blueprint.BlueprintTemplates;
import com.hkin.exiledsettlement.building.BuildingType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.event.level.ChunkEvent;

import java.util.*;

/** Only collect positions during load. Never run a survey inside generation or request a missing neighbour. */
public final class NaturalSettlements {
    private static final Map<ServerLevel, NaturalSettlements> WORLDS = new WeakHashMap<>();
    private final LinkedHashMap<Long, Long> fresh = new LinkedHashMap<>();
    private final LinkedHashSet<Long> candidates = new LinkedHashSet<>();
    private record Plot(UUID town, ChunkPos pos) {}
    // Intentionally not persisted. A missing survey in an older or restarted
    // world cannot be re-created by claiming the terrain is still new.
    private final ArrayDeque<Plot> plots=new ArrayDeque<>();
    private void inspectNext(ServerLevel level){
        if(plots.isEmpty())return;
        var plot=plots.removeFirst();
        SettlementSavedData.get(level).findById(plot.town).filter(SettlementRecord::active)
                .ifPresent(town->town.resources.survey(level,town,plot.pos));
    }
    private void capture(ServerLevel level,SettlementRecord town){
        var at=new ChunkPos(town.corePosition());
        ChunkPos.rangeClosed(at,4).filter(p->town.ownsChunk(p.x,p.z) && available(level,p.x,p.z))
                .sorted(Comparator.comparingInt(p->p.getChessboardDistance(at)))
                .forEach(p->plots.addLast(new Plot(town.id(),p)));
    }
    private final Map<String,Long> counts=new TreeMap<>();
    private void observe(String key){counts.merge(key,1L,Long::sum);}
    public static Map<String,Long> counts(ServerLevel level) {
        var state=WORLDS.get(level);
        return state==null?Map.of():Map.copyOf(state.counts);
    }
    public static void changed(ServerLevel level, BlockPos at){
        var state=WORLDS.get(level);
        if(state!=null)state.fresh.remove(ChunkPos.asLong(at));
        if(level.dimension()!=Level.OVERWORLD || !level.getServer().isSameThread())return;
        var data=SettlementSavedData.get(level);
        data.findContaining(at).filter(SettlementRecord::natural).ifPresent(town->{
            if(town.resources.edited(at))data.touch();
        });
    }


    public static void loaded(ChunkEvent.Load event) {
        if (!event.isNewChunk() || !(event.getLevel() instanceof ServerLevel level)
                || level.dimension() != Level.OVERWORLD || !level.getServer().isSameThread()) return;
        if (!AutonomyConfig.GENERATE.get()) return;
        int cell = AutonomyConfig.SPACING.get();
        var state = WORLDS.computeIfAbsent(level, k -> new NaturalSettlements());
        var pos = event.getChunk().getPos();
        long now = level.getGameTime();
        state.observe("new");
        state.fresh.put(pos.toLong(), now);
        if (state.fresh.size() > 8192) state.fresh.remove(state.fresh.keySet().iterator().next());
        int x = pos.x + (int)Math.floorMod(level.getSeed(), cell);
        int z = pos.z + (int)Math.floorMod(level.getSeed() >> 16, cell);
        if (Math.floorMod(x, cell) < 7 && Math.floorMod(z, cell) < 7 && state.candidates.size() < 1024)
            if (state.candidates.add(pos.toLong())) state.observe("candidate");
    }

    public static void piston(net.neoforged.neoforge.event.level.PistonEvent.Pre event){
        if(event.isCanceled() || !(event.getLevel() instanceof ServerLevel level)
                || level.dimension()!=Level.OVERWORLD)return;
        var resolver=event.getStructureHelper();
        if(resolver==null || !resolver.resolve())return;
        for(var at:resolver.getToPush())changed(level,at);
        for(var at:resolver.getToDestroy())changed(level,at);
    }
    public static void playerPlaced(net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent event) {
        if (event.getEntity() instanceof net.minecraft.world.entity.player.Player p
                && !FoundingCampService.ownSurvey(p)
                && event.getLevel() instanceof ServerLevel level) {
            changed(level,event.getPos());
            if(event instanceof net.neoforged.neoforge.event.level.BlockEvent.EntityMultiPlaceEvent multi)
                for(var snapshot:multi.getReplacedBlockSnapshots())changed(level,snapshot.getPos());
        }
    }

    public static void tick(ServerLevel level) {
        var state = WORLDS.get(level);
        if (state == null || !AutonomyConfig.GENERATE.get()) return;
        state.inspectNext(level);
        if(state.candidates.isEmpty())return;
        var it = state.candidates.iterator();
        long key = it.next();
        it.remove();
        long age = level.getGameTime() - state.fresh.getOrDefault(key, -10000L);
        if (age > 600) {state.observe("expired_or_protected");return;}
        var pos = new ChunkPos(key);
        if (age < 10 || !state.ready(level, pos)) {
            state.candidates.add(key);
            return;
        }
        state.observe("fresh_neighbours");
        var middle=pos.getMiddleBlockPosition(0);
        // A valid core is at most 24 blocks away from this center, including
        // the alternate offsets. Test exact spacing at the prospective core.
        if(level.getSharedSpawnPos().atY(0).distSqr(middle)<72*72){state.observe("near_spawn");return;}
        for(var s:SettlementSavedData.get(level).settlements())
            if(s.corePosition().atY(0).distSqr(middle)<232*232){state.observe("near_town");return;}
        var area=state.survey(level,middle);
        if(area==null)return;
        var base = BlueprintTemplates.create(BuildingType.STARTER_CAMP, BlockPos.ZERO, Direction.SOUTH);
        var anchor=area.offset(-(base.minCorner().getX()+base.maxCorner().getX())/2,
                -base.minCorner().getY(),-(base.minCorner().getZ()+base.maxCorner().getZ())/2);
        if (base.minCorner().offset(anchor).getX() < pos.getMinBlockX()-16
                || base.maxCorner().offset(anchor).getX() > pos.getMaxBlockX()+16
                || base.minCorner().offset(anchor).getZ() < pos.getMinBlockZ()-16
                || base.maxCorner().offset(anchor).getZ() > pos.getMaxBlockZ()+16){state.observe("outside_survey");return;}
        state.observe("terrain");
        var result = FoundingCampService.natural(level, anchor, Direction.SOUTH);
        state.observe(result.success()?"founded":result.reason());
        if(result.success())state.capture(level,result.value());
        if (result.success()) com.hkin.exiledsettlement.ExiledSettlementMod.LOGGER.info(
                "Natural settlement {} founded at {}", result.value().id(), result.value().corePosition());
    }

    /** Try the center first. Reuse the sampled columns across the four
     * offset candidates. At most one full camp and farming survey per tick.
     * This filter neither grants land nor permits clearing a tree. */
    private BlockPos survey(ServerLevel level,BlockPos center){
        var samples=new HashMap<BlockPos,Sample>();
        var initial=attempt(level,center,samples);
        if(initial.problem.isEmpty())return center.atY(initial.floor);
        observe("center_"+initial.problem);
        for(int x:new int[]{4,-4})for(int z:new int[]{4,-4}){
            var offset=center.offset(x,0,z);
            var next=attempt(level,offset,samples);
            if(next.problem.isEmpty()){observe("offset");return offset.atY(next.floor);}
        }
        observe("terrain_"+initial.problem);
        return null;
    }
    private record Sample(int floor,String problem){}
    private Sample attempt(ServerLevel level,BlockPos at,Map<BlockPos,Sample> samples){
        int low=Integer.MAX_VALUE,high=Integer.MIN_VALUE;
        for(int x=-12;x<=12;x+=4)for(int z=-12;z<=12;z+=4){
            var point=at.offset(x,0,z);
            var sample=samples.computeIfAbsent(point,p->{
                var ground=level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,p).below();
                var block=level.getBlockState(ground);
                if(block.is(Blocks.SNOW)){ground=ground.below();block=level.getBlockState(ground);}
                if(!block.getFluidState().isEmpty())return new Sample(0,"water");
                if(block.is(BlockTags.LOGS))return new Sample(0,"tree");
                if(!block.is(BlockTags.DIRT) && !block.is(Blocks.SAND) && !block.is(Blocks.GRAVEL)
                        && !block.is(Blocks.STONE))return new Sample(0,"surface");
                return new Sample(ground.getY(),"");
            });
            if(!sample.problem.isEmpty())return sample;
            low=Math.min(low,sample.floor);high=Math.max(high,sample.floor);
            if(high-low>4)return new Sample(0,"slope");
            if(low<level.getSeaLevel()-2)return new Sample(0,"low");
        }
        return new Sample(Math.floorDiv(low+high+1,2),"");
    }

    static boolean openArea(ServerLevel level,BlockPos min,BlockPos max){
        if(level.dimension()!=Level.OVERWORLD)return false;
        for(int x=min.getX()>>4;x<=max.getX()>>4;x++)for(int z=min.getZ()>>4;z<=max.getZ()>>4;z++)
            if(!available(level,x,z))return false;
        return true;
    }
    private boolean ready(ServerLevel level, ChunkPos pos) {
        for (int x = pos.x-1; x <= pos.x+1; x++) for (int z = pos.z-1; z <= pos.z+1; z++) {
            if(!available(level,x,z))return false;
        }
        return true;
    }

    static boolean available(ServerLevel level,int x,int z) {
        var world=WORLDS.get(level);
        if(world==null || level.getGameTime()-world.fresh.getOrDefault(ChunkPos.asLong(x,z),-10000L)>600)return false;
        var chunk = level.getChunkSource().getChunkNow(x,z);
        if (chunk == null) return false;
        for (var reference : chunk.getAllReferences().entrySet()) {
            if (reference.getValue().isEmpty()) continue;
            var key = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.STRUCTURE)
                    .getKey(reference.getKey());
            if (key == null || !key.getNamespace().equals("minecraft")
                    || !Set.of("mineshaft", "ancient_city", "trial_chambers", "stronghold").contains(key.getPath()))
                return false;
        }
        for (var start : chunk.getAllStarts().values())
            if (start.isValid() && start.getBoundingBox().maxY() >= level.getSeaLevel()-5) return false;
        for (var at : chunk.getBlockEntitiesPos()) if (at.getY() >= level.getSeaLevel()-5) return false;
        return true;
    }
}
