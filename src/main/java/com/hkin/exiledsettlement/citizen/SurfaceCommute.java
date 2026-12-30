package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/** A commute to a working field needs a route home as well as a way in.
 * Recovery starts only after a failed approach from far below the field and
 * the town. It ends at a real core station, never at the roof over a cave. */
final class SurfaceCommute extends GroundReturnRoute {
    private static final int MIN_RISE = 5;
    private static final int RETRY_TICKS = 600;
    private static final Map<SettlementCitizenEntity, SurfaceCommute> ACTIVE = new WeakHashMap<>();
    private static final Map<SettlementCitizenEntity, Long> RETRY = new WeakHashMap<>();
    private final UUID job;
    private final CitizenWorkState purpose;
    private long lastAdvance;

    static boolean fieldTrip(CitizenRecord citizen) {
        return switch (citizen.workState()) {
            case TO_FARM, TO_FOREST, TO_HERD, TO_PASTURE_FEED -> citizen.workBuildingId() != null;
            default -> false;
        };
    }

    private SurfaceCommute(ServerLevel level, SettlementRecord town, CitizenRecord citizen,
                           SettlementCitizenEntity actor) {
        super(actor.navigationFeetPosition(), town.corePosition(),
                SettlementCoreInteractionService.interactionCandidates(level, town.corePosition(), actor),
                level.getGameTime());
        job = citizen.workBuildingId();
        purpose = citizen.workState();
        lastAdvance = level.getGameTime();
    }

    static boolean request(ServerLevel level, SettlementRecord town, CitizenRecord citizen,
                           SettlementCitizenEntity actor, BlockPos destination) {
        if (citizen == null || destination == null || !town.autonomous() || !fieldTrip(citizen)
                || !actor.onGround() || actor.isInWater() || actor.hasActiveConstructionMovement()
                || RETRY.getOrDefault(actor, 0L) > level.getGameTime()) return false;
        var feet = actor.navigationFeetPosition();
        if (Math.min(destination.getY(), town.corePosition().getY()) - feet.getY() < MIN_RISE
                || !town.contains(feet) || town.community().danger(feet)
                || !level.hasChunkAt(town.corePosition())
                || town.buildings().stream().anyMatch(b -> b.active() && b.contains(feet))) return false;
        var trip = new SurfaceCommute(level, town, citizen, actor);
        if (!trip.authorized(level, town, citizen, actor)) return false;
        actor.stopSettlementNavigation();
        citizen.surfaceReturn = trip.job;
        SettlementSavedData.get(level).touch();
        ACTIVE.put(actor, trip);
        return true;
    }

    @Override
    boolean authorized(ServerLevel level, SettlementRecord town, CitizenRecord citizen, SettlementCitizenEntity actor) {
        var work = town.building(job);
        return town.autonomous() && job.equals(citizen.workBuildingId()) && citizen.workState() == purpose
                && citizen.canWork() && citizen.pitEscape.exit == null && citizen.workerAccess.block == null
                && citizen.workerAccess.fillSite == null && !actor.isPassenger() && !actor.isConstructionAccessRetreating()
                && !CitizenInteractionService.held(actor) && work != null && work.active() && work.operational()
                && work.type().isDynamicArea() && !town.community().danger(town.corePosition());
    }

    static boolean resume(ServerLevel level, SettlementRecord town, CitizenRecord citizen, SettlementCitizenEntity actor) {
        if (citizen.surfaceReturn == null) {
            if (!ACTIVE.isEmpty()) ACTIVE.remove(actor);
            return false;
        }
        var trip = ACTIVE.get(actor);
        long now = level.getGameTime();
        if (town.autonomous() && fieldTrip(citizen) && citizen.surfaceReturn.equals(citizen.workBuildingId())) {
            // A shift change can retire the entity without cancelling the job.
            // Replan from the actual landing, including previous paid treads.
            if (trip == null || now - trip.lastAdvance > 40) {
                if (actor.hasActiveConstructionMovement()) return true;
                if (actor.onGround() && !actor.isInWater() && level.hasChunkAt(town.corePosition())) {
                    trip = new SurfaceCommute(level, town, citizen, actor);
                    actor.stopSettlementNavigation();
                    ACTIVE.put(actor, trip);
                } else if (actor.tickCount < 40 && !actor.isInWater() && !actor.isPassenger()) {
                    return true;
                } else {
                    trip = null;
                }
            }
            if (trip != null) {
                trip.lastAdvance = now;
                if (trip.advance(level, town, citizen, actor)) return true;
            }
        }
        ACTIVE.remove(actor);
        citizen.surfaceReturn = null;
        SettlementSavedData.get(level).touch();
        RETRY.put(actor, now + RETRY_TICKS);
        return false;
    }
}
