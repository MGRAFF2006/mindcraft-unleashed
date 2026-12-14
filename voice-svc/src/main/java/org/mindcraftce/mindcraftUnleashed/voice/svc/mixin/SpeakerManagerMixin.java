package org.mindcraftce.mindcraftUnleashed.voice.svc.mixin;

import de.maxhenkel.voicechat.voice.client.SoundManager;
import de.maxhenkel.voicechat.voice.client.speaker.Speaker;
import de.maxhenkel.voicechat.voice.client.speaker.SpeakerManager;
import org.mindcraftce.mindcraftUnleashed.voice.svc.SvcTransport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.UUID;

@Mixin(value = SpeakerManager.class, remap = false)
public class SpeakerManagerMixin {
    @Inject(method = "createSpeaker", at = @At("HEAD"), cancellable = true)
    private static void mindcraft$noop(SoundManager manager, UUID id, CallbackInfoReturnable<Speaker> cir) {
        if (SvcTransport.INSTANCE.fakeOutput()) cir.setReturnValue(SvcTransport.INSTANCE.noopSpeaker());
    }
}
