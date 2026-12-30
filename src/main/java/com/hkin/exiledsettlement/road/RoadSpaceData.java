package com.hkin.exiledsettlement.road;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.Arrays;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/** Persistent invisible road coordinates. The save key intentionally reads legacy roadboost worlds. */
public final class RoadSpaceData extends SavedData {
    private static final String DATA_NAME = "roadboost_road_space";
    private static final String ROADS_TAG = "Roads";
    private static final String ROAD_LEVELS_TAG = "RoadLevels";
    private static final Factory<RoadSpaceData> FACTORY = new Factory<>(RoadSpaceData::new, RoadSpaceData::load);

    private java.util.List<BlockPos> decorationPositions;
    public java.util.List<BlockPos> decorationPositions() {
        if (decorationPositions == null) decorationPositions = roads.keySet().stream().sorted().map(BlockPos::of).toList();
        return decorationPositions;
    }

    private final Long2ByteOpenHashMap roads = new Long2ByteOpenHashMap();
    private final RoadDirections directions = new RoadDirections();

    /** Ephemeral ranking for one waypoint selection. An unconnected exit leaves all choices tied. */
    public java.util.function.ToIntFunction<BlockPos> distancesTo(BlockPos entry, BlockPos exit) {
        return directions.towards(roads.keySet(), entry, exit);
    }
    private final LongOpenHashSet manual = new LongOpenHashSet();
    private final Long2ObjectOpenHashMap<BlockPos> playerSurfaces = new Long2ObjectOpenHashMap<>();
    private static long column(BlockPos p){return BlockPos.asLong(p.getX(),0,p.getZ());}
    public BlockPos playerSurface(BlockPos p){return playerSurfaces.get(column(p));}
    public boolean playerSurfaceAt(BlockPos p){return p.equals(playerSurface(p));}
    public void rememberPlayerSurface(BlockPos p){playerSurfaces.put(column(p),p.immutable());setDirty();}
    public void forgetPlayerSurface(BlockPos p){if(playerSurfaces.remove(column(p))!=null)setDirty();}
    /** Move only the invisible registration; this never builds or removes a block. */
    public void adoptPlayerSurface(BlockPos old,BlockPos actual){
        var tier=tierAt(old);boolean wasManual=manual(old);remove(old);addAll(java.util.List.of(actual),tier);
        if(wasManual)pinManual(java.util.List.of(actual));rememberPlayerSurface(actual);
    }
    private Long2ObjectOpenHashMap<Integer> manualColumns;
    private Long2ObjectOpenHashMap<Integer> roadColumns;

    private static Long2ObjectOpenHashMap<Integer> highestInColumn(it.unimi.dsi.fastutil.longs.LongSet positions) {
        var heights = new Long2ObjectOpenHashMap<Integer>();
        for (var it = positions.iterator(); it.hasNext();) {
            long position = it.nextLong();
            long column = BlockPos.asLong(BlockPos.getX(position), 0, BlockPos.getZ(position));
            int y = BlockPos.getY(position);
            Integer previous = heights.get(column);
            if (previous == null || y > previous) heights.put(column, Integer.valueOf(y));
        }
        return heights;
    }

    public Integer columnHeight(BlockPos p){
        if (roadColumns == null) roadColumns = highestInColumn(roads.keySet());
        return roadColumns.get(column(p));
    }
    public boolean manual(BlockPos at){return manual.contains(at.asLong());}
    public void pinManual(Iterable<BlockPos> positions){for(var p:positions)manual.add(p.asLong());manualColumns=null;setDirty();}
    public Integer manualHeight(BlockPos p){
        if (manualColumns == null) manualColumns = highestInColumn(manual);
        return manualColumns.get(column(p));
    }

    public static RoadSpaceData get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
    }

    public static RoadSpaceData load(CompoundTag tag, HolderLookup.Provider registries) {
        RoadSpaceData data = new RoadSpaceData();
        for(long at:tag.getLongArray("PlayerSurfaces")){var p=BlockPos.of(at);data.playerSurfaces.put(column(p),p);}
        for(long at:tag.getLongArray("Manual"))data.manual.add(at);
        Arrays.stream(tag.getLongArray(ROADS_TAG)).forEach(value -> data.roads.put(value, (byte) 1));
        CompoundTag levels = tag.getCompound(ROAD_LEVELS_TAG);
        for (RoadTier tier : RoadTier.values()) {
            Arrays.stream(levels.getLongArray("Level" + tier.level()))
                    .forEach(value -> data.roads.put(value, (byte) tier.level()));
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putLongArray("Manual",manual.toLongArray());
        tag.putLongArray("PlayerSurfaces",playerSurfaces.values().stream().mapToLong(BlockPos::asLong).toArray());
        tag.putLongArray(ROADS_TAG, roads.keySet().toLongArray());
        CompoundTag levels = new CompoundTag();
        for (RoadTier tier : RoadTier.values()) {
            levels.putLongArray("Level" + tier.level(), roads.long2ByteEntrySet().stream()
                    .filter(entry -> entry.getByteValue() == tier.level())
                    .mapToLong(entry -> entry.getLongKey()).toArray());
        }
        tag.put(ROAD_LEVELS_TAG, levels);
        return tag;
    }

    public boolean contains(BlockPos position) {
        return roads.containsKey(position.asLong());
    }

    public RoadTier tierAt(BlockPos position) {
        return RoadTier.fromLevel(roads.getOrDefault(position.asLong(), (byte) 1));
    }

    public int levelAt(BlockPos position) {
        return roads.getOrDefault(position.asLong(), (byte) 0);
    }

    public int addAll(Iterable<BlockPos> positions) {
        return addAll(positions, RoadTier.LEVEL_1);
    }

    public int addAll(Iterable<BlockPos> positions, RoadTier tier) {
        int added = 0;
        for (BlockPos position : positions) {
            long key = position.asLong();
            int current = roads.getOrDefault(key, (byte) 0);
            if (tier.level() > current) {
                roads.put(key, (byte) tier.level());
                added++;
            }
        }
        if (added > 0) {
            roadColumns=null;
            directions.invalidate();
            decorationPositions = null;
            setDirty();
        }
        return added;
    }

    public void remove(BlockPos position) {
        roadColumns=null;
        manual.remove(position.asLong());
        manualColumns=null;
        if (roads.remove(position.asLong()) != 0) {
            directions.invalidate();
            decorationPositions = null;
            setDirty();
        }
    }

    public int size() {
        return roads.size();
    }
}
