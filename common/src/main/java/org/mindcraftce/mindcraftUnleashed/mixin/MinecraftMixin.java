package org.mindcraftce.mindcraftUnleashed.mixin;

import net.minecraft.client.Minecraft;
import org.mindcraftce.mindcraftUnleashed.client.skills.ObsidianHold;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    // Let vanilla own both break speed and release. Never press a key or initiate an entity attack.
    @ModifyVariable(method = "continueAttack(Z)V", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private boolean mindcraftUnleashed$continueObsidian(boolean attacking) {
        return ObsidianHold.attack(attacking);
    }
}
