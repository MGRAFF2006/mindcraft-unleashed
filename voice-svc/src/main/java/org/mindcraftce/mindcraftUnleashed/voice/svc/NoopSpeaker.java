package org.mindcraftce.mindcraftUnleashed.voice.svc;

import de.maxhenkel.voicechat.voice.client.speaker.Speaker;
import net.minecraft.world.phys.Vec3;

// drops decoded audio so svc channels still run without an output device
final class NoopSpeaker implements Speaker {
    @Override public void open() {}
    @Override public void play(short[] data, float volume, Vec3 position, String category, float maxDistance) {}
    @Override public void close() {}
}
