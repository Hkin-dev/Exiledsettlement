package com.hkin.exiledsettlement.citizen;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;

import java.util.Objects;
import java.util.UUID;

/**
 * One resident has one current job. A scheduler pulse is an opportunity to
 * confirm attendance, never a completed work cycle. Only consecutive samples
 * of the same eligible activity can add the intervening active entity ticks.
 * Fractional work survives a break, but no elapsed time is saved or replayed.
 */
public final class LabourClock {
    private static final int PULSE = CitizenWorkService.WORK_INTERVAL_TICKS;
    private long active, sampled, checked = Long.MIN_VALUE;
    private CitizenWorkState action = CitizenWorkState.IDLE;
    private UUID owner;
    private BlockPos cell;
    private ConstructionEffort.Action installation;
    private double work;
    private UUID mine;
    private int mining;
    private long completed;

    public void observe(boolean available) {
        if (available) active++;
        else pause();
    }

    public void pause() { checked = Long.MIN_VALUE; }

    /** Call only after physical arrival and validation of the action. */
    public boolean ready(long now, CitizenWorkState next, UUID site, BlockPos at,
                         int cost, double speed) {
        if (next == null || next == CitizenWorkState.IDLE || cost <= 0
                || !Double.isFinite(speed) || speed <= 0) {
            pause();
            return false;
        }
        int ticks=attendance(now,next,site,at,null);
        if (ticks==0) return false;
        work += ticks * speed / cost;
        if (work + 1.0e-9 < 1) return false;
        // At most one operation per verified opportunity. Excess from rounding
        // the visit interval can contribute only to the same ongoing job.
        work = Math.min(.999999, Math.max(0, work - 1));
        completed++;
        return true;
    }

    /** This is the only source of elapsed time for production and installation. */
    int attendance(long now, CitizenWorkState next, UUID site, BlockPos at, ConstructionEffort.Action phase) {
        if (action!=next || !Objects.equals(owner,site) || !Objects.equals(cell,at) || installation!=phase) {
            action=next;
            owner=site;
            cell=at==null?null:at.immutable();
            installation=phase;
            work=0;
            pause();
        }
        if (checked==now) return 0;
        long elapsed=checked==Long.MIN_VALUE ? 0 : now-checked;
        long ticks=active-sampled;
        sampled=active;
        checked=now;
        return elapsed>0 && elapsed<=PULSE && ticks==elapsed ? (int)elapsed : 0;
    }
    /** Kitchen batch progress already lives on the resident. Count
     * attendance here, without creating a second work order or timer. */
    public int kitchenAttendance(long now,UUID site,BlockPos station){
        return attendance(now,CitizenWorkState.IDLE,site,station,null);
    }
    void finishUnit() { completed++; pause(); }

    /** Mining and advancing a face are one shift. Issue ore once per full
     * extraction period, not from an independent wall-clock timer. */
    public boolean mined(UUID site, int cycle, int period) {
        if (!site.equals(mine)) { mine = site; mining = 0; }
        mining += cycle;
        if (mining < period) return false;
        mining -= period;
        return true;
    }

    public long completed() { return completed; }
    public double progress() { return work; }

    private static boolean productive(CitizenWorkState state) {
        return switch (state) {
            case TO_MINE, TO_TOOL_WORKSHOP, TO_FARM, TO_FOREST, TO_SAWMILL,
                 TO_FISH, TO_HUNT, TO_REPAIR, TO_GATHER -> true;
            default -> false;
        };
    }
    void saveInto(CompoundTag tag) {
        if (completed == 0 && work == 0 && mining == 0) return;
        var body = new CompoundTag();
        if (work > 0 && productive(action)) {
            body.putString("Action", action.serializedName());
            if (owner != null) body.putUUID("Owner", owner);
            if (cell != null) body.putLong("Cell", cell.asLong());
            body.putDouble("Fraction", work);
        }
        if (mining > 0 && mine != null) {
            body.putUUID("Mine", mine);
            body.putInt("Extraction", mining);
        }
        body.putLong("Completed", completed);
        tag.put("Labour", body);
    }
    void restore(CompoundTag tag) {
        var body = tag.getCompound("Labour");
        var state = CitizenWorkState.fromSerializedName(body.getString("Action"));
        double fraction = body.getDouble("Fraction");
        if (productive(state) && fraction > 0 && fraction < 1) {
            action = state;
            owner = body.hasUUID("Owner") ? body.getUUID("Owner") : null;
            cell = body.contains("Cell") ? BlockPos.of(body.getLong("Cell")) : null;
            work = fraction;
        }
        int value = body.getInt("Extraction");
        if (body.hasUUID("Mine") && value > 0 &&
                value < com.hkin.exiledsettlement.building.MineProductionService.PRODUCTION_INTERVAL_TICKS) {
            mine = body.getUUID("Mine");
            mining = value;
        }
        completed = Math.max(0, body.getLong("Completed"));
        pause();
    }
}
