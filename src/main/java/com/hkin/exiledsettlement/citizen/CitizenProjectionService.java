package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import com.hkin.exiledsettlement.registry.ModEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.HashMap;

public final class CitizenProjectionService {
    public static final String SETTLEMENT_ID_TAG = "exiledsettlement.settlement_id";
    public static final String CITIZEN_ID_TAG = "exiledsettlement.citizen_id";
    private record Loaded(int tick,Map<String,List<SettlementCitizenEntity>> byCitizen) { }
    private static final Map<ServerLevel,Loaded> LOADED=new WeakHashMap<>();

    private static final Map<ServerLevel, Integer> FIRST_TOWN = new WeakHashMap<>();

    private CitizenProjectionService() {
    }

    public static void ensureSettlementCitizens(ServerLevel level, SettlementRecord settlement) {
        if (!settlement.active() || !level.hasChunkAt(settlement.corePosition())) {
            return;
        }
        SettlementSavedData data = SettlementSavedData.get(level);
        for (CitizenRecord citizen : settlement.citizens()) {
            ensureCitizen(level, data, settlement, citizen);
        }
    }

    public static void tickLevel(ServerLevel level) {
        var towns = SettlementSavedData.get(level).settlements();
        if (towns.size() <= CitizenArrivalService.TOWNS_PER_TICK) {
            for (var settlement : towns) ensureSettlementCitizens(level, settlement);
            return;
        }
        // Initial arrivals share a bounded search budget. When several
        // settlements have no safe landing, all the others still get a turn.
        var loaded = towns.stream().filter(s -> s.active() && level.hasChunkAt(s.corePosition())).toList();
        if (loaded.isEmpty()) return;
        int first = FIRST_TOWN.getOrDefault(level, 0) % loaded.size();
        for (int i = 0; i < loaded.size(); ++i)
            ensureSettlementCitizens(level, loaded.get((first + i) % loaded.size()));
        FIRST_TOWN.put(level, (first + 1) % loaded.size());
    }

    private static void ensureCitizen(
            ServerLevel level,
            SettlementSavedData data,
            SettlementRecord settlement,
            CitizenRecord citizen
    ) {
        if (!citizen.alive() || (!citizen.arrivalPositionPending() && !level.hasChunkAt(citizen.lastPosition()))) {
            return;
        }

        SettlementCitizenEntity projection = findProjection(level, citizen);
        if (projection == null) {
            // Block chunks may be ready before their persisted entities arrive.
            // Wait for entity IO instead of creating a replacement at the surface.
            if(!citizen.arrivalPositionPending()
                    && !level.areEntitiesLoaded(net.minecraft.world.level.ChunkPos.asLong(citizen.lastPosition())))return;
            projection = spawnProjection(level, settlement, citizen);
        }
        if (projection != null) {
            syncName(citizen, projection);
            projection.setSkinVariant(citizen.id());
            projection.setYsmModelSelection(citizen.ysmModelId(), citizen.ysmTextureName());
            CitizenEquipmentService.syncVisibleEquipment(citizen, projection);
            projection.setActivity(citizen.activity());
            discardDuplicateProjections(level, settlement, citizen, projection);
            data.updateProjection(settlement, citizen, projection.getUUID(), projection.blockPosition());
        }
    }

    @Nullable
    public static SettlementCitizenEntity findTickingProjection(ServerLevel level, CitizenRecord citizen) {
        var entity = findProjection(level, citizen);
        return entity != null && level.isPositionEntityTicking(entity.blockPosition()) ? entity : null;
    }

    @Nullable
    public static SettlementCitizenEntity findProjection(ServerLevel level, CitizenRecord citizen) {
        UUID entityId = citizen.entityId();
        if (entityId != null) {
            Entity entity = level.getEntity(entityId);
            if (entity instanceof SettlementCitizenEntity projection && matches(projection, citizen.id())) {
                return projection;
            }
        }

        // Claimed land and long construction routes can extend beyond the old
        // core radius. Reuse a loaded identity there instead of spawning another
        // resident when the persisted entity UUID has not yet been rebound.
        SettlementCitizenEntity nearest = null;
        double distance = Double.POSITIVE_INFINITY;
        for(var projection:loadedCitizens(level,citizen.id()))if(projection.isAlive()) {
            double candidate = projection.blockPosition().distSqr(citizen.lastPosition());
            if(nearest==null || candidate<distance) {nearest=projection;distance=candidate;}
        }
        return nearest;
    }

    private static List<SettlementCitizenEntity> loadedCitizens(ServerLevel level, UUID citizenId) {
        int tick=level.getServer().getTickCount();var cached=LOADED.get(level);
        if(cached==null || cached.tick()!=tick) {
            var identities=new HashMap<String,List<SettlementCitizenEntity>>();
            for(var entity:level.getAllEntities())if(entity instanceof SettlementCitizenEntity citizen && isManaged(entity))
                identities.computeIfAbsent(entity.getPersistentData().getString(CITIZEN_ID_TAG),key->new ArrayList<>()).add(citizen);
            cached=new Loaded(tick,identities);LOADED.put(level,cached);
        }
        return cached.byCitizen().getOrDefault(citizenId.toString(),List.of());
    }

    @Nullable
    private static SettlementCitizenEntity spawnProjection(
            ServerLevel level,
            SettlementRecord settlement,
            CitizenRecord citizen
    ) {
        SettlementCitizenEntity projection = createProjection(level, settlement, citizen);
        if (projection == null) {
            return null;
        }

        BlockPos spawnPosition = citizen.arrivalPositionPending()
                ? CitizenArrivalService.choose(level, settlement, projection)
                : CitizenArrivalService.restore(level,settlement,projection,citizen.lastPosition());
        if(spawnPosition==null)return null;
        projection.moveTo(
                spawnPosition.getX() + 0.5D,
                spawnPosition.getY(),
                spawnPosition.getZ() + 0.5D,
                level.random.nextFloat() * 360.0F,
                0.0F
        );
        if(!level.addFreshEntity(projection))return null;
        LOADED.remove(level);return projection;
    }

    @Nullable
    private static SettlementCitizenEntity createProjection(
            ServerLevel level,
            SettlementRecord settlement,
            CitizenRecord citizen
    ) {
        SettlementCitizenEntity projection = ModEntities.SETTLEMENT_CITIZEN.get().create(level);
        if (projection == null) {
            return null;
        }
        projection.setPersistenceRequired();
        projection.setCanPickUpLoot(false);
        projection.restrictTo(settlement.corePosition(), settlement.boundaryRadiusChunks() * 16);
        syncName(citizen, projection);
        projection.setSkinVariant(citizen.id());
        projection.setYsmModelSelection(citizen.ysmModelId(), citizen.ysmTextureName());
        projection.setCustomNameVisible(true);
        projection.getPersistentData().putString(SETTLEMENT_ID_TAG, settlement.id().toString());
        projection.getPersistentData().putString(CITIZEN_ID_TAG, citizen.id().toString());
        CitizenEquipmentService.syncVisibleEquipment(citizen, projection);
        projection.setActivity(citizen.activity());
        return projection;
    }

    public static void syncName(CitizenRecord citizen, SettlementCitizenEntity projection) {
        projection.setVisibleNutrition(citizen.nutrition());
        Component label = Component.literal("[")
                .append(Component.translatable(citizen.canWork() ? citizen.profession().translationKey()
                        : "citizen_activity.exiledsettlement.growing"))
                .append("] ").append(Component.literal(citizen.name()));
        if (!label.equals(projection.getCustomName())) {
            projection.setCustomName(label);
        }
    }

    private static void discardDuplicateProjections(
            ServerLevel level,
            SettlementRecord settlement,
            CitizenRecord citizen,
            SettlementCitizenEntity retained
    ) {
        for(var projection:loadedCitizens(level,citizen.id()))
            if(projection!=retained && projection.isAlive() && settlement.id().equals(settlementId(projection)))
                projection.discard();
    }

    public static boolean isManaged(Entity entity) {
        return entity.getPersistentData().contains(CITIZEN_ID_TAG)
                && entity.getPersistentData().contains(SETTLEMENT_ID_TAG);
    }

    public static boolean matches(Entity entity, UUID citizenId) {
        return citizenId.toString().equals(entity.getPersistentData().getString(CITIZEN_ID_TAG));
    }

    @Nullable
    public static UUID settlementId(Entity entity) {
        return readUuid(entity, SETTLEMENT_ID_TAG);
    }

    @Nullable
    public static UUID citizenId(Entity entity) {
        return readUuid(entity, CITIZEN_ID_TAG);
    }

    @Nullable
    private static UUID readUuid(Entity entity, String key) {
        String value = entity.getPersistentData().getString(key);
        if (value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
