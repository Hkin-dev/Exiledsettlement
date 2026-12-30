package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Partial work belongs to a contract and a physical operation, not the worker.
 * Arrival, departure, reassignment and reload never create elapsed labour.
 * This records labour only. The existing live checks and payment transaction
 * still have to succeed immediately before the world can change.
 */
public final class ConstructionEffort {
    public enum Action { INSTALL, DIG, FILL, PAVE, REPAIR, COVER, SCAFFOLD }
    private record Slice(Action action,BlockState from,BlockState to,double fraction) {
        boolean matches(Action kind,BlockState initial,BlockState goal) {
            return action==kind && from==initial && to==goal;
        }
    }
    private final Map<BlockPos,Slice> cells=new HashMap<>();

    public boolean ready(ServerLevel level,CitizenRecord worker,UUID job,BlockPos pos,Action action,
                         BlockState goal,int cost,double speed) {
        int elapsed=worker.labour().attendance(level.getGameTime(),worker.workState(),job,pos,action);
        var existing=cells.get(pos);
        var state=level.getBlockState(pos);
        if (existing!=null && !existing.matches(action,state,goal)) {
            cells.remove(pos);
            SettlementSavedData.get(level).touch();
            // The old block changed during the shift. Start afresh here.
            return false;
        }
        if (elapsed==0 || cost<=0 || !Double.isFinite(speed) || speed<=0) return false;
        double part=(existing==null?0:existing.fraction)+elapsed*speed/cost;
        SettlementSavedData.get(level).touch();
        if (part+1e-9>=1) {
            cells.remove(pos);
            worker.labour().finishUnit();
            return true;
        }
        cells.put(pos.immutable(),new Slice(action,state,goal,part));
        return false;
    }

    public double fraction(BlockPos at) {
        var slice=cells.get(at);
        return slice==null?0:slice.fraction;
    }
    public void forget(BlockPos at) { cells.remove(at); }
    public void saveInto(CompoundTag owner) {
        if (cells.isEmpty()) return;
        var list=new ListTag();
        cells.forEach((pos,entry)->{
            var row=new CompoundTag();
            row.putLong("At",pos.asLong());
            row.putString("Action",entry.action.name());
            row.put("From",NbtUtils.writeBlockState(entry.from));
            row.put("To",NbtUtils.writeBlockState(entry.to));
            row.putDouble("Fraction",entry.fraction);
            list.add(row);
        });
        owner.put("ConstructionEffort",list);
    }
    public void load(CompoundTag owner) {
        cells.clear();
        var list=owner.getList("ConstructionEffort",Tag.TAG_COMPOUND);
        for(int i=0;i<list.size();i++){
            var row=list.getCompound(i);
            double part=row.getDouble("Fraction");
            if (!(part>0 && part<1) || !row.contains("At",Tag.TAG_LONG) || !row.contains("From",Tag.TAG_COMPOUND)
                    || !row.contains("To",Tag.TAG_COMPOUND)) continue;
            Action action;
            try { action=Action.valueOf(row.getString("Action")); } catch (IllegalArgumentException unknown) { continue; }
            var source=NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(),row.getCompound("From"));
            var goal=NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(),row.getCompound("To"));
            cells.put(BlockPos.of(row.getLong("At")),new Slice(action,source,goal,part));
        }
    }
}
