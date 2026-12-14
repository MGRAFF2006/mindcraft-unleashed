package org.mindcraftce.mindcraftUnleashed.voice.plasmo;

import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceStream;
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceTransports;
import su.plo.voice.api.addon.AddonInitializer;
import su.plo.voice.api.addon.AddonLoaderScope;
import su.plo.voice.api.addon.InjectPlasmoVoice;
import su.plo.voice.api.addon.annotation.Addon;
import su.plo.voice.api.client.PlasmoVoiceClient;
import su.plo.voice.api.client.audio.source.ClientAudioSource;
import su.plo.voice.api.client.event.audio.source.AudioSourceClosedEvent;
import su.plo.voice.api.client.event.audio.source.AudioSourceResetEvent;
import su.plo.voice.api.client.event.audio.source.AudioSourceWriteEvent;
import su.plo.voice.api.client.event.connection.ServerInfoInitializedEvent;
import su.plo.voice.api.client.event.socket.UdpClientClosedEvent;
import su.plo.voice.api.event.EventSubscribe;
import su.plo.voice.proto.data.audio.source.PlayerSourceInfo;
import su.plo.voice.proto.data.audio.source.SourceInfo;

@Addon(id = "mindcraftunleashed", name = "Mindcraft Unleashed", scope = AddonLoaderScope.CLIENT, version = "1.0", authors = {"mindcraft-ce"})
public class PlasmoAddon implements AddonInitializer {
    private final PlasmoTransport transport = PlasmoTransport.INSTANCE;

    @InjectPlasmoVoice
    private PlasmoVoiceClient voice;

    static void load() {
        PlasmoVoiceClient.getAddonsLoader().load(new PlasmoAddon());
    }

    @Override
    public void onAddonInitialize() {
        transport.voice = voice;
        VoiceTransports.INSTANCE.register(transport);
    }

    @EventSubscribe
    public void onServerInfo(ServerInfoInitializedEvent e) {
        var devices = voice.getDeviceManager();
        // headless clients have no output device so use a stub to let sources init
        if (devices.getOutputDevice().isEmpty()) {
            devices.setOutputDevice(new FakeOutputDevice());
        }
        devices.setInputDevice(transport.input);
        transport.connected = true;
    }

    @EventSubscribe
    public void onClosed(UdpClientClosedEvent e) {
        transport.connected = false;
        transport.releasePtt();
    }

    @EventSubscribe
    public void onWrite(AudioSourceWriteEvent e) {
        transport.heard(stream(e.getSource()), e.getSamples());
    }

    @EventSubscribe
    public void onReset(AudioSourceResetEvent e) {
        transport.closed(stream(e.getSource()));
    }

    @EventSubscribe
    public void onSourceClosed(AudioSourceClosedEvent e) {
        transport.closed(stream(e.getSource()));
    }

    private static VoiceStream stream(ClientAudioSource<?> source) {
        SourceInfo info = source.getSourceInfo();
        String line;
        try {
            line = source.getSourceLine().getName();
        } catch (RuntimeException ex) {
            line = null;
        }
        if (info instanceof PlayerSourceInfo p) {
            return new VoiceStream(info.getId(), p.getPlayerInfo().getPlayerId(), VoiceStream.Kind.PLAYER, line, null);
        }
        return new VoiceStream(info.getId(), null, VoiceStream.Kind.OTHER, line, null);
    }
}
