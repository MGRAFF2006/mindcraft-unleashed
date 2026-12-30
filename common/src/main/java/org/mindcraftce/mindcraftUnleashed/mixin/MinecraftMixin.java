package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.Minecraft;
import org.mindcraftce.mindcraftUnleashed.client.skills.ObsidianHold;
import org.mindcraftce.mindcraftUnleashed.client.agent.RecoveryScroll;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    // A hotbar key can be pressed and released between two recovery checks.
    @Inject(method = "handleKeybinds()V", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/entity/player/Inventory;setSelectedSlot(I)V"), require = 0)
    private void mindcraftUnleashed$hotbarKey(CallbackInfo ci) {
        RecoveryScroll.changed();
    }

    // Let vanilla own both break speed and release. Never press a key or initiate an entity attack.
    @ModifyVariable(method = "continueAttack(Z)V", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private boolean mindcraftUnleashed$continueObsidian(boolean attacking) {
        return ObsidianHold.attack(attacking);
    }
}
