package org.mindcraftce.mindcraftUnleashed.voice.svc.mixin;

import de.maxhenkel.voicechat.voice.client.MicrophoneProcessor;
import org.mindcraftce.mindcraftUnleashed.voice.svc.SvcTransport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = MicrophoneProcessor.class, remap = false)
public class MicrophoneProcessorMixin {
    @Inject(method = "shouldTransmitAudio", at = @At("HEAD"), cancellable = true)
    private void mindcraft$transmit(CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(SvcTransport.INSTANCE.transmitting());
    }

    @Inject(method = "isWhispering", at = @At("HEAD"), cancellable = true)
    private void mindcraft$whisper(CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(SvcTransport.INSTANCE.transmitting() && SvcTransport.INSTANCE.whispering());
    }
}
