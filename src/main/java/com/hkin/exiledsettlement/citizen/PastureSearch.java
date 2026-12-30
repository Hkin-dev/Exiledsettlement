package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.building.BuildingProductionService;
import com.hkin.exiledsettlement.building.BuildingRecord;
import com.hkin.exiledsettlement.region.PastureResidentService;
import com.hkin.exiledsettlement.region.ProductionRegionService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;

import java.util.*;

/** Only capture gets a one-chunk fringe. Never acquire tickets or retain entities across scans. */
final class PastureSearch {
    private PastureSearch() {}
    private static final Map<SettlementRecord, Survey> SURVEYS = new WeakHashMap<>();
    private static final Map<BuildingRecord, Map<UUID, Long>> FAILED_ROUTES = new WeakHashMap<>();
    private static final int REFRESH_TICKS = 40;
    private static final int PEN_CHECKS_PER_TICK = 4;

    static void deferRoute(BuildingRecord pasture, UUID animal, long until) {
        FAILED_ROUTES.computeIfAbsent(pasture, unused -> new HashMap<>()).put(animal, until);
    }

    static boolean inRange(SettlementRecord town, int x, int z) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++)
            if (town.ownsChunk(x + dx, z + dz)) return true;
        return false;
    }

    static boolean availableAt(ServerLevel level, SettlementRecord town, BlockPos at) {
        if (!level.isPositionEntityTicking(at) || !inRange(town, at.getX() >> 4, at.getZ() >> 4)) return false;
        for (var other : SettlementSavedData.get(level).settlements())
            if (other != town && other.contains(at)) return false;
        return true;
    }

    private static class Survey {
        private record ProtectedAt(BlockPos feet, long until) {}
        final Set<UUID> ids = new LinkedHashSet<>();
        final Map<UUID, ProtectedAt> enclosed = new HashMap<>();
        long refreshAt, checkedAt = -1;
        int checks;

        void collect(ServerLevel level, AABB bounds) {
            for (var animal : level.getEntitiesOfClass(Animal.class, bounds, Animal::isAlive))
                ids.add(animal.getUUID());
        }

        void refresh(ServerLevel level, SettlementRecord town) {
            if (level.getGameTime() < refreshAt) return;
            refreshAt = level.getGameTime() + REFRESH_TICKS;
            ids.clear();
            // Keep negative results across scans so a large pen cannot
            // monopolise every later work poll. Never cache permission.
            enclosed.values().removeIf(entry -> level.getGameTime() >= entry.until());
            var core = new ChunkPos(town.corePosition());
            int r = town.boundaryRadiusChunks() + 1;
            int bottom = level.getMinBuildHeight(), top = level.getMaxBuildHeight();
            collect(level, new AABB((core.x - r) * 16, bottom, (core.z - r) * 16,
                    (core.x + r + 1) * 16, top, (core.z + r + 1) * 16));
            // Query disjoint fringe chunks, not a rectangle enclosing a winding claim.
            Set<Long> visited = new HashSet<>();
            for (long key : town.claimedChunkKeys()) {
                var center = new ChunkPos(key);
                for (int x = center.x - 1; x <= center.x + 1; x++) {
                    for (int z = center.z - 1; z <= center.z + 1; z++) {
                        if (Math.abs(x - core.x) <= r && Math.abs(z - core.z) <= r) continue;
                        if (visited.add(ChunkPos.asLong(x, z)) && level.hasChunk(x, z))
                            collect(level, new AABB(x * 16, bottom, z * 16, x * 16 + 16, top, z * 16 + 16));
                    }
                }
            }
        }

        boolean canCheck(long now) {
            if (checkedAt != now) { checkedAt = now; checks = 0; }
            return checks++ < PEN_CHECKS_PER_TICK;
        }
    }

    static boolean assign(ServerLevel level, SettlementRecord town, BuildingRecord pasture, CitizenRecord citizen,
                          List<Animal> residents, Set<UUID> claimed) {
        int capacity = BuildingProductionService.animalCapacity(pasture);
        if (residents.size() >= capacity) return false;
        int occupied = residents.size();
        for (var other : town.citizens()) {
            if (other.workState() == CitizenWorkState.TO_CAPTURE && pasture.id().equals(other.targetBuildingId())
                    && residents.stream().noneMatch(a -> a.getUUID().equals(other.targetItemEntityId()))) occupied++;
        }
        if (occupied >= capacity) return false;
        var survey = SURVEYS.computeIfAbsent(town, unused -> new Survey());
        survey.refresh(level, town);
        var blocked = FAILED_ROUTES.get(pasture);
        if (blocked != null) blocked.values().removeIf(until -> until <= level.getGameTime());
        List<Animal> candidates = new ArrayList<>();
        for (var id : survey.ids) {
            if (claimed.contains(id) || blocked != null && blocked.containsKey(id)
                    || !(level.getEntity(id) instanceof Animal animal)
                    || !ProductionRegionService.matchesAnimal(pasture, animal)
                    || !PastureWorkService.manageable(town, pasture, animal) || !animal.canBeLeashed()
                    || animal.getPersistentData().contains(PastureCaptureService.LEAD_TAG)
                    || animal.isBaby() && !PastureResidentService.ownedBy(town, pasture, animal)
                    || PastureResidentService.inside(pasture, animal.blockPosition())
                    || !availableAt(level, town, animal.blockPosition())
                    || PastureCaptureService.deferred(level, citizen, id)) continue;
            candidates.add(animal);
        }
        candidates.sort(Comparator.<Animal, Boolean>comparing(a -> !PastureResidentService.ownedBy(town, pasture, a))
                .thenComparingDouble(a -> a.blockPosition().distSqr(citizen.lastPosition()))
                .thenComparing(Animal::getUUID));
        for (var animal : candidates) {
            UUID id = animal.getUUID();
            if (!town.contains(animal.blockPosition()) && claimedElsewhere(level, town, id)) continue;
            if (!PastureResidentService.ownedBy(town, pasture, animal)) {
                var rejected = survey.enclosed.get(id);
                if (rejected != null && animal.blockPosition().equals(rejected.feet())) continue;
                if (!survey.canCheck(level.getGameTime())) break;
                if (CitizenWorkService.protectedFromHunting(level, town, animal)) {
                    survey.enclosed.put(id, new Survey.ProtectedAt(animal.blockPosition(), level.getGameTime() + 400));
                    continue;
                }
            }
            var goal = PastureCaptureService.destination(level, pasture, animal.blockPosition());
            if (goal == null) {
                citizen.updateWorkFailure("PASTURE_NO_SAFE_ENTRANCE");
                return false;
            }
            if (!citizen.startCapture(pasture.id(), goal, id)) return false;
            claimed.add(id);
            return true;
        }
        return false;
    }

    private static boolean claimedElsewhere(ServerLevel level, SettlementRecord town, UUID id) {
        for (var other : SettlementSavedData.get(level).settlements()) {
            if (other == town || !other.active()) continue;
            for (var worker : other.citizens()) if (id.equals(worker.targetItemEntityId())) return true;
        }
        return false;
    }
}
