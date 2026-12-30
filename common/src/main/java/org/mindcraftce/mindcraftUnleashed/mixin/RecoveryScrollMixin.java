package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.MouseHandler;
import org.mindcraftce.mindcraftUnleashed.client.agent.RecoveryScroll;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
public abstract class RecoveryScrollMixin {
    // Observe only a vanilla hotbar scroll. Menu scrolling and Baritone swaps do not take control.
    @Inject(method = "onScroll(JDD)V", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/player/Inventory;setSelectedSlot(I)V"), require = 0)
    private void mindcraftUnleashed$hotbarScroll(long window, double x, double y, CallbackInfo ci) {
        RecoveryScroll.changed();
    }
}
