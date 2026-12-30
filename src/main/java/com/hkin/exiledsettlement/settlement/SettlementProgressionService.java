package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.citizen.CitizenProjectionService;
import com.hkin.exiledsettlement.citizen.CitizenRecord;
import com.hkin.exiledsettlement.citizen.ProfessionAssignmentService;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;


public final class SettlementProgressionService {
    private SettlementProgressionService() {
    }

    public static OperationResult<SettlementLevel> upgrade(
            SettlementSavedData data, SettlementRecord settlement, ServerPlayer player
    ) {
        if (!settlement.isMember(player.getUUID())) return OperationResult.failure("NO_PERMISSION");
        return upgradeChecked(data, settlement);
    }

    static OperationResult<SettlementLevel> upgradeChecked(SettlementSavedData data, SettlementRecord settlement) {
        SettlementLevel next = settlement.level().next();
        if (next == null) return OperationResult.failure("SETTLEMENT_MAX_LEVEL");
        if (settlement.operationalBuildingCount() < settlement.level().buildingsForNextLevel()) {
            return OperationResult.failure("SETTLEMENT_UPGRADE_BUILDINGS_MISSING");
        }
        if(!data.canExpandBoundary(settlement,next.boundaryRadiusChunks()))return OperationResult.failure("TERRITORY_EXPANSION_BLOCKED");
        settlement.upgradeLevel();
        data.touch();
        return OperationResult.success(next);
    }

    public static OperationResult<CitizenRecord> recruit(
            ServerLevel level, SettlementSavedData data, SettlementRecord settlement, ServerPlayer player
    ) {
        if (!settlement.isMember(player.getUUID())) return OperationResult.failure("NO_PERMISSION");
        return recruitChecked(level, data, settlement);
    }

    static OperationResult<CitizenRecord> recruitChecked(ServerLevel level, SettlementSavedData data, SettlementRecord settlement) {
        return admit(level,data,settlement,false);
    }
    static OperationResult<CitizenRecord> admit(ServerLevel level, SettlementSavedData data, SettlementRecord settlement, boolean automatic) {
        if (settlement.aliveCitizenCount() >= settlement.level().populationCap()) {
            return OperationResult.failure("POPULATION_CAP_REACHED");
        }
        if (settlement.housingCapacity() <= settlement.aliveCitizenCount()) {
            return OperationResult.failure("NO_HOUSING_CAPACITY");
        }
        FoodSupply offer=FoodSupply.read(level,settlement).quote(level,automatic);
        if(automatic && !offer.canGrow())return OperationResult.failure(offer.restriction());
        if (!offer.commit()) return OperationResult.failure("NOT_ENOUGH_FOOD");
        CitizenRecord citizen = settlement.addMigrant();
        if (automatic) settlement.ledger().hired(Math.toIntExact(settlement.aliveCitizenCount()));
        citizen.setRationLimit(settlement.autonomous()?2:Integer.MAX_VALUE);
        settlement.refreshHousingAssignments();
        ProfessionAssignmentService.refresh(data, settlement);
        data.touch();
        CitizenProjectionService.tickLevel(level);
        return OperationResult.success(citizen);
    }

    public static int availableFood(ServerLevel level, SettlementRecord settlement) {
        return FoodSupply.read(level,settlement).units();
    }
}
