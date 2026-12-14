package org.mindcraftce.mindcraftUnleashed.voice.svc;

import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.ClientReceiveSoundEvent;
import de.maxhenkel.voicechat.api.events.ClientVoicechatConnectionEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import net.minecraft.client.Minecraft;
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceStream;
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceTransports;

import java.util.UUID;

public class SvcPlugin implements VoicechatPlugin {
    private final SvcTransport transport = SvcTransport.INSTANCE;

    @Override public String getPluginId() { return "mindcraft_unleashed"; }

    @Override
    public void initialize(VoicechatApi api) {
        VoiceTransports.INSTANCE.register(transport);
    }

    @Override
    public void registerEvents(EventRegistration r) {
        r.registerEvent(ClientVoicechatConnectionEvent.class, e -> transport.connected = e.isConnected());
        // getDistance() is the audible range, not the distance to the source
        r.registerEvent(ClientReceiveSoundEvent.EntitySound.class, e -> {
            boolean player = e.getId().equals(e.getEntityId());
            transport.heard(new VoiceStream(e.getId(), player ? e.getId() : null, player ? VoiceStream.Kind.PLAYER : VoiceStream.Kind.OTHER,
                e.isWhispering() ? "whisper" : "proximity", distanceToEntity(e.getEntityId())), e.getRawAudio());
        });
        r.registerEvent(ClientReceiveSoundEvent.StaticSound.class, e -> {
            boolean player = isPlayer(e.getId());
            transport.heard(new VoiceStream(e.getId(), player ? e.getId() : null, player ? VoiceStream.Kind.PLAYER : VoiceStream.Kind.OTHER,
                "group", null), e.getRawAudio());
        });
        r.registerEvent(ClientReceiveSoundEvent.LocationalSound.class, e ->
            transport.heard(new VoiceStream(e.getId(), null, VoiceStream.Kind.OTHER, null,
                distanceTo(e.getPosition().getX(), e.getPosition().getY(), e.getPosition().getZ())), e.getRawAudio()));
    }

    // svc audio thread, concurrent world changes = unknown distance
    private static Double distanceToEntity(UUID id) {
        var level = Minecraft.getInstance().level;
        if (level == null) return null;
        try {
            var player = level.getPlayerByUUID(id);
            if (player != null) return distanceTo(player.getX(), player.getY(), player.getZ());
            for (var entity : level.entitiesForRendering()) {
                if (entity.getUUID().equals(id)) return distanceTo(entity.getX(), entity.getY(), entity.getZ());
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    private static Double distanceTo(double x, double y, double z) {
        var self = Minecraft.getInstance().player;
        return self == null ? null : Math.sqrt(self.distanceToSqr(x, y, z));
    }

    private static boolean isPlayer(UUID id) {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.getPlayerInfo(id) != null;
    }
}
