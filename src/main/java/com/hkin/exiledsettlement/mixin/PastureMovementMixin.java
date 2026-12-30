package com.hkin.exiledsettlement.mixin;

import com.hkin.exiledsettlement.region.PastureResidentService;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Limit a proposed horizontal step before collision resolution, including an outward shove at an open gate. */
@Mixin(Entity.class)
public abstract class PastureMovementMixin {
    @ModifyVariable(method = "move", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private Vec3 exiledsettlement$pastureStep(Vec3 step) {
        if ((step.x != 0 || step.z != 0) && (Object)this instanceof Animal animal && !animal.level().isClientSide)
            return PastureResidentService.constrain(animal, step);
        return step;
    }
}
