package com.hkin.exiledsettlement.building;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Test one affected cell. Structure references and start bounds include empty gaps. */
final class MineContact {
    private MineContact() {}

    static String excavation(ServerLevel level, BlockPos pos, BlockState target) {
        String contact = at(level,pos);
        if (!contact.isEmpty() || !target.isAir() || !level.hasChunkAt(pos)) return contact;
        // Only the uninterrupted column that would actually lose support.
        for (var p=pos.above(); level.getBlockState(p).is(Blocks.GRAVEL); p=p.above()) {
            contact=at(level,p);
            if (!contact.isEmpty()) return contact;
        }
        return "";
    }

    static String at(ServerLevel level, BlockPos pos) {
        if (level.isOutsideBuildHeight(pos) || !level.hasChunkAt(pos)) return "";
        var block = level.getBlockState(pos);
        if (block.is(Blocks.SPAWNER)) return stop("刷怪笼", pos);
        if (block.is(Blocks.TRIAL_SPAWNER)) return stop("试炼刷怪笼", pos);
        var start = level.structureManager().getStructureWithPieceAt(pos,
                holder -> holder.unwrapKey().map(k -> k.location().getNamespace().equals("minecraft")).orElse(false));
        if (start.isValid()) {
            var key = level.registryAccess().registryOrThrow(Registries.STRUCTURE).getKey(start.getStructure());
            String name = switch (key.getPath()) {
                case "trial_chambers" -> "试炼大厅";
                case "mineshaft", "mineshaft_mesa" -> "废弃矿井";
                case "end_city" -> "末地城";
                case "stronghold" -> "要塞";
                case "ancient_city" -> "远古城市";
                default -> "原版建筑（" + key.getPath() + "）";
            };
            return stop(name, pos);
        }
        if (masonry(block) && dungeonShell(level, pos)) return stop("刷怪笼地牢墙体或地板", pos);
        return "";
    }

    private static String stop(String name, BlockPos pos) {
        return "遇到" + name + "，停止扩建，原矿位继续生产：" + pos.toShortString();
    }

    private static boolean masonry(BlockState state) {
        return state.is(Blocks.COBBLESTONE) || state.is(Blocks.MOSSY_COBBLESTONE);
    }

    // Monster rooms are features without a StructureStart. Require actual masonry
    // on the room floor or a continuous wall rising from that floor. The cage
    // alone never reserves any of the surrounding natural rock.
    private static boolean dungeonShell(ServerLevel level, BlockPos pos) {
        int x = pos.getX(), z = pos.getZ();
        for (int cx = (x-4)>>4; cx <= (x+4)>>4; cx++)
            for (int cz = (z-4)>>4; cz <= (z+4)>>4; cz++) {
                var chunk = level.getChunkSource().getChunkNow(cx,cz);
                if (chunk == null) continue;
                for (var cage : chunk.getBlockEntitiesPos()) {
                    int dx = Math.abs(x-cage.getX()), dz = Math.abs(z-cage.getZ());
                    int dy = pos.getY()-cage.getY();
                    if (dx>4 || dz>4 || dy < -1 || dy>3 || dy>=0 && Math.max(dx,dz)<3
                            || !level.getBlockState(cage).is(Blocks.SPAWNER)) continue;
                    var floor = cage.below();
                    if (!masonry(level.getBlockState(floor))) continue;
                    boolean connected = true;
                    for (int i=1; i<=Math.max(dx,dz); i++) {
                        var tile = floor.offset(Math.clamp(x-cage.getX(),-i,i),0,Math.clamp(z-cage.getZ(),-i,i));
                        if (!level.hasChunkAt(tile) || !masonry(level.getBlockState(tile))) { connected=false; break; }
                    }
                    for (int i=1; connected && i<=dy; i++) connected=masonry(level.getBlockState(pos.below(i)));
                    if (connected) return true;
                }
            }
        return false;
    }
}
