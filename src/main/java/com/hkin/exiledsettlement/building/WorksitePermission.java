package com.hkin.exiledsettlement.building;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A denial is an observation about a commission, not a property of a
 * worker. The next visit is a fresh permission check, never an override.
 * A mandatory blocked operation makes further speculative clearing of
 * that same site inappropriate. Different commissions stay independent.
 * Runtime only. Never used for custody, completion, or cancellation.
 */
public final class WorksitePermission {
    private record Refusal(BlockPos at, BlockState state, long retry, int delay) {}
    private Refusal refusal;

    static int delay(String reason, int previous) {
        int first = "PROTECTED_AREA".equals(reason) ? 400 : 100;
        return previous <= 0 ? first : Math.min(2400,previous * 2);
    }

    private Refusal current(ServerLevel level) {
        var last=refusal;
        if(last!=null && level.hasChunkAt(last.at) && level.getBlockState(last.at)!=last.state)
            refusal=null;
        return refusal;
    }

    public boolean waiting(ServerLevel level) {
        var last=current(level);
        return last!=null && level.getGameTime()<last.retry;
    }

    /** A scheduled recheck only permits a worker to visit. It does not
     * prove the owner has lifted the veto or preempt a different survey. */
    public String notice(ServerLevel level) {
        var last=current(level);
        return last==null ? "" : "等待施工许可 @ "+last.at.toShortString();
    }

    /** Called after the real world write and its event/rollback. Only
     * committed work clears a sequence of refusals. Lost tools, routes
     * or materials do not prove that a protection rule has changed. */
    public void observe(ServerLevel level,BlockPos at,String failure) {
        if(failure.isEmpty()) {
            refusal=null;
        } else if("PROTECTED_AREA".equals(failure) && at!=null && level.hasChunkAt(at)) {
            int next=delay(failure,refusal==null?0:refusal.delay);
            refusal=new Refusal(at.immutable(),level.getBlockState(at),level.getGameTime()+next,next);
        }
    }
}
