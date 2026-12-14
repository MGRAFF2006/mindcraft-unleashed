package org.mindcraftce.mindcraftUnleashed.voice.svc.mixin;

import de.maxhenkel.voicechat.gui.onboarding.OnboardingManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// svc keeps voice off until its first-run setup screen is done, which a bot never sees
@Mixin(value = OnboardingManager.class, remap = false)
public class OnboardingManagerMixin {
    @Inject(method = "isOnboarding", at = @At("HEAD"), cancellable = true)
    private static void mindcraft$done(CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(false);
    }
}
