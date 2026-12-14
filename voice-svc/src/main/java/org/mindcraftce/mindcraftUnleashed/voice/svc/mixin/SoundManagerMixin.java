package org.mindcraftce.mindcraftUnleashed.voice.svc.mixin;

import de.maxhenkel.voicechat.voice.client.SoundManager;
import de.maxhenkel.voicechat.voice.client.speaker.SpeakerException;
import org.mindcraftce.mindcraftUnleashed.voice.svc.SvcTransport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = SoundManager.class, remap = false)
public class SoundManagerMixin {
    private static final ThreadLocal<Boolean> mindcraft$inner = ThreadLocal.withInitial(() -> false);

    @Inject(method = "create(Ljava/lang/String;)Lde/maxhenkel/voicechat/voice/client/SoundManager;", at = @At("HEAD"), cancellable = true)
    private static void mindcraft$create(String name, CallbackInfoReturnable<SoundManager> cir) {
        if (mindcraft$inner.get()) return;
        mindcraft$inner.set(true);
        try {
            cir.setReturnValue(SoundManager.create(name));
            SvcTransport.INSTANCE.markFakeOutput(false);
        } catch (SpeakerException e) {
            SvcTransport.INSTANCE.markFakeOutput(true);
            cir.setReturnValue(new SoundManager("mindcraft-unleashed", 1L, 1L, null, 1f));
        } finally {
            mindcraft$inner.set(false);
        }
    }
}
