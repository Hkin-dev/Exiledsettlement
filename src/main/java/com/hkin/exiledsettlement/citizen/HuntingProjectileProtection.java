package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.settlement.SettlementSavedData;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.phys.EntityHitResult;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;

@EventBusSubscriber(modid = "exiledsettlement")
public final class HuntingProjectileProtection {
    private static final String HUNTING_TOWN = "exiledsettlement.hunting_town";

    private HuntingProjectileProtection() {}

    static void mark(Arrow arrow, UUID settlement) {
        arrow.getPersistentData().putUUID(HUNTING_TOWN, settlement);
    }

    @SubscribeEvent
    public static void onImpact(ProjectileImpactEvent event) {
        if (!(event.getProjectile() instanceof Arrow arrow)
                || !(arrow.level() instanceof ServerLevel level)
                || !(event.getRayTraceResult() instanceof EntityHitResult hit)
                || !(hit.getEntity() instanceof Animal animal)
                || !arrow.getPersistentData().hasUUID(HUNTING_TOWN)) return;
        var owner = arrow.getOwner();
        if (owner != null && !(owner instanceof SettlementCitizenEntity)) return;
        var town = SettlementSavedData.get(level).findById(arrow.getPersistentData().getUUID(HUNTING_TOWN));
        if (town.isEmpty() || CitizenWorkService.protectedFromHunting(level, town.get(), animal)) {
            // Stop the spent hunting arrow at this animal before vanilla applies impact effects.
            arrow.discard();
            event.setCanceled(true);
        }
    }
}
