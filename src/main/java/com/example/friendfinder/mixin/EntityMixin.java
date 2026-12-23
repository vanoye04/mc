package com.example.friendfinder.mixin;

import com.example.friendfinder.FriendFinder;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Entity.class)
public class EntityMixin {
    @Inject(method = "isCurrentlyGlowing", at = @At("HEAD"), cancellable = true)
    private void friendfinder$glow(CallbackInfoReturnable<Boolean> cir) {
        if (FriendFinder.glowColorOf((Entity) (Object) this) != null) cir.setReturnValue(true);
    }

    @Inject(method = "getTeamColor", at = @At("HEAD"), cancellable = true)
    private void friendfinder$color(CallbackInfoReturnable<Integer> cir) {
        Integer color = FriendFinder.glowColorOf((Entity) (Object) this);
        if (color != null) cir.setReturnValue(color);
    }
}
