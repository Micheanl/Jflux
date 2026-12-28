package io.jflux.benchmarks.edits;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import vendor.Combat;

@Mixin(value = Combat.class, remap = false)
abstract class CombatMixin {
    @Redirect(method = "attack(I)I", require = 1, allow = 1,
            at = @At(value = "INVOKE", target = "Lvendor/Combat;baseDamage(I)I"))
    private int boost(Combat self, int power) {
        return (self.baseDamage(power) + 5) * 2;
    }

    @ModifyVariable(method = "defend(I)I", at = @At("STORE"), index = 2, require = 1, allow = 1)
    private int scale(int value) {
        return value * 2;
    }

    @ModifyConstant(method = "reward(I)I", constant = @Constant(intValue = 10), require = 1, allow = 1)
    private int threshold(int value) {
        return 15;
    }
}
