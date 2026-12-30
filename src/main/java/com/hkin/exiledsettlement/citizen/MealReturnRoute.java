package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;

import java.util.List;

/** Walk only during a real food trip. Existing emergency construction limits apply independently. */
final class MealReturnRoute extends GroundReturnRoute {
    MealReturnRoute(BlockPos origin, BlockPos goal, List<BlockPos> stations, long now) {
        super(origin, goal, stations, now);
    }

    static boolean eligible(SettlementCitizenEntity actor, CitizenRecord citizen, BlockPos store) {
        return citizen.profession() == CitizenProfession.WORKER && citizen.canWork()
                && citizen.nutrition() <= 20 && actor.onGround() && !actor.isInWater()
                && store.getY() - actor.getY() >= 5
                && (PitEscapeService.ordinary(citizen.pitReserve()) || citizen.hasInventoryItem(PitEscapeService::ordinary));
    }

    @Override
    boolean authorized(ServerLevel level, SettlementRecord town, CitizenRecord citizen, SettlementCitizenEntity actor) {
        return SurfaceHaulRoute.checkingPickup(level,citizen) && citizen.canWork()
                && (town.autonomous() && citizen.nutrition()<=50 || canPayForRise(level,town,citizen,actor));
    }

    @Override
    boolean canPayForRise(ServerLevel level, SettlementRecord town, CitizenRecord citizen, SettlementCitizenEntity actor) {
        // Only the complete, prevalidated path can request a paid rise.
        // The store may be lower than the resident on the opposite bank.
        return citizen.profession()==CitizenProfession.WORKER && citizen.nutrition() <= 20
                && SurfaceHaulRoute.mayMakeHaulStep(level,citizen);
    }
}
