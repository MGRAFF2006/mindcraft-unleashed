package org.mindcraftce.mindcraftUnleashed.voice.svc;

import de.maxhenkel.voicechat.voice.client.microphone.Microphone;
import de.maxhenkel.voicechat.voice.client.speaker.Speaker;
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceSink;
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceStream;
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceTransport;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

public final class SvcTransport implements VoiceTransport {
    public static final SvcTransport INSTANCE = new SvcTransport();
    static final String ID = "svc";

    private final VirtualMicrophone mic = new VirtualMicrophone();
    private final NoopSpeaker noop = new NoopSpeaker();
    private volatile boolean fakeOutput;
    volatile boolean connected;
    private volatile VoiceSink sink;

    private SvcTransport() {}

    @Override public String getId() { return ID; }
    @Override public Set<Capability> getCapabilities() { return EnumSet.of(Capability.PER_SPEAKER, Capability.SEND, Capability.DISTANCE); }
    @Override public boolean getConnected() { return connected; }
    @Override public List<String> getLines() { return List.of("proximity", "whisper"); }
    @Override public void start(VoiceSink sink) { this.sink = sink; }
    @Override public void send(short[] frame, String line) { mic.push(frame, "whisper".equals(line)); }
    @Override public void endOfSpeech(String line) { mic.end(); }

    @Override
    public void stop() {
        sink = null;
        mic.clear();
    }

    public Microphone microphone() { return mic; }
    public Speaker noopSpeaker() { return noop; }
    public boolean fakeOutput() { return fakeOutput; }
    public void markFakeOutput(boolean fake) { fakeOutput = fake; }
    public boolean transmitting() { return mic.transmitting(); }
    public boolean whispering() { return mic.whispering(); }

    void heard(VoiceStream stream, short[] pcm) {
        VoiceSink current = sink;
        if (current != null && pcm != null) {
            current.onFrame(stream, pcm.clone());
        }
    }
}
