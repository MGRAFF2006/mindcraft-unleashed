package org.mindcraftce.mindcraftUnleashed.voice.svc.mixin;

import de.maxhenkel.voicechat.voice.client.microphone.Microphone;
import de.maxhenkel.voicechat.voice.client.microphone.MicrophoneManager;
import org.mindcraftce.mindcraftUnleashed.voice.svc.SvcTransport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = MicrophoneManager.class, remap = false)
public class MicrophoneManagerMixin {
    @Inject(method = "createMicrophone", at = @At("HEAD"), cancellable = true)
    private static void mindcraft$virtual(CallbackInfoReturnable<Microphone> cir) {
        cir.setReturnValue(SvcTransport.INSTANCE.microphone());
    }
}
