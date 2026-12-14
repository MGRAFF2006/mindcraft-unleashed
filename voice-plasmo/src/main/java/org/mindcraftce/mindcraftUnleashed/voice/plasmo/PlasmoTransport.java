package org.mindcraftce.mindcraftUnleashed.voice.plasmo;

import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceSink;
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceStream;
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceTransport;
import su.plo.voice.api.client.PlasmoVoiceClient;
import su.plo.voice.api.client.audio.capture.ClientActivation;
import su.plo.voice.api.client.config.hotkey.Hotkey;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

public final class PlasmoTransport implements VoiceTransport {
    public static final PlasmoTransport INSTANCE = new PlasmoTransport();

    final VirtualInputDevice input = new VirtualInputDevice(this::releasePtt);
    volatile PlasmoVoiceClient voice;
    volatile boolean connected;
    private volatile VoiceSink sink;
    private ClientActivation held;

    private PlasmoTransport() {}

    @Override public String getId() { return "plasmo"; }
    @Override public Set<Capability> getCapabilities() { return EnumSet.of(Capability.PER_SPEAKER, Capability.SEND); }
    @Override public boolean getConnected() { return connected; }

    @Override
    public List<String> getLines() {
        List<String> lines = new ArrayList<>();
        PlasmoVoiceClient client = voice;
        if (client != null) {
            for (ClientActivation activation : client.getActivationManager().getActivations()) {
                lines.add(activation.getName());
            }
        }
        lines.sort((a, b) -> Boolean.compare(!"proximity".equals(a), !"proximity".equals(b)));
        return lines.isEmpty() ? List.of("proximity") : lines;
    }

    @Override public void start(VoiceSink sink) { this.sink = sink; }

    @Override
    public void send(short[] frame, String line) {
        holdPtt(line == null ? "proximity" : line);
        input.push(frame);
    }

    @Override public void endOfSpeech(String line) { input.end(); }

    @Override
    public void stop() {
        sink = null;
        input.clear();
        releasePtt();
    }

    void heard(VoiceStream stream, short[] pcm) {
        VoiceSink current = sink;
        if (current != null && pcm != null) {
            current.onFrame(stream, pcm.clone());
        }
    }

    void closed(VoiceStream stream) {
        VoiceSink current = sink;
        if (current != null) {
            current.onStreamClosed(stream);
        }
    }

    // plasmo only treats a hotkey as held while its keys are in the pressed set
    private synchronized void holdPtt(String line) {
        PlasmoVoiceClient client = voice;
        if (client == null) return;
        ClientActivation activation = client.getActivationManager().getActivationByName(line)
            .or(() -> client.getActivationManager().getActivationByName("proximity")).orElse(null);
        if (activation == null || activation == held) return;
        releasePtt();
        Hotkey ptt = activation.getPttKey();
        client.getHotkeys().getPressedKeys().addAll(ptt.getKeys());
        ptt.updateState(Hotkey.Action.DOWN);
        held = activation;
    }

    synchronized void releasePtt() {
        PlasmoVoiceClient client = voice;
        ClientActivation activation = held;
        held = null;
        if (client == null || activation == null) return;
        Hotkey ptt = activation.getPttKey();
        client.getHotkeys().getPressedKeys().removeAll(ptt.getKeys());
        ptt.updateState(Hotkey.Action.UP);
    }
}
