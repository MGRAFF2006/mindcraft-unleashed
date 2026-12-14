package org.mindcraftce.mindcraftUnleashed.voice.plasmo;

import su.plo.voice.api.client.audio.device.AlContextOutputDevice;
import su.plo.voice.api.client.audio.device.AlContextAudioDevice;
import su.plo.voice.api.client.audio.device.DeviceType;
import su.plo.voice.api.client.audio.device.source.AlSource;
import su.plo.voice.api.client.audio.device.source.DeviceSourceParams;
import su.plo.voice.api.client.audio.filter.AudioFilter;
import su.plo.voice.libs.kotlin.Unit;
import su.plo.voice.libs.kotlin.coroutines.Continuation;
import su.plo.voice.libs.kotlin.jvm.functions.Function1;

import javax.sound.sampled.AudioFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

// plasmo's kotlin suspend methods are synthetic and can't use @Override
final class FakeOutputDevice implements AlContextOutputDevice {
    private final AudioFormat format = new AudioFormat(48000f, 16, 1, true, false);
    private final List<AudioFilter> filters = new ArrayList<>();
    private boolean open = true;

    @Override
    public AlSource createSource(boolean stereo, DeviceSourceParams params) {
        return new FakeAlSource(this, stereo);
    }

    public Object closeSources(Continuation c) {
        return Unit.INSTANCE;
    }

    @Override
    public CompletableFuture<Void> closeSourcesAsync() {
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public DeviceType getType() {
        return DeviceType.OUTPUT;
    }

    @Override
    public long getDevicePointer() {
        return 1L;
    }

    @Override
    public long getContextPointer() {
        return 1L;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public Object runInContext(Function1 block, Continuation c) {
        return block.invoke(c);
    }

    @Override
    public CompletableFuture<Void> runInContextAsync(Runnable runnable) {
        runnable.run();
        return CompletableFuture.completedFuture(null);
    }

    @Override public boolean isHrtfSupported() { return false; }
    @Override public boolean isHrtfEnabled() { return false; }
    @Override public void enableHrtf() {}
    @Override public void disableHrtf() {}
    @Override public String getName() { return "mindcraft-unleashed"; }
    @Override public AudioFormat getFormat() { return format; }
    @Override public int getFrameSize() { return 960; }
    @Override public void reload() {}
    @Override public void close() { open = false; }
    @Override public boolean isOpen() { return open; }
    @Override public void addFilter(AudioFilter filter, AudioFilter.Priority priority) { filters.add(filter); }
    @Override public void removeFilter(AudioFilter filter) { filters.remove(filter); }
    @Override public Collection<AudioFilter> getFilters() { return filters; }
    @Override public short[] processFilters(short[] samples, Predicate<AudioFilter> predicate) { return samples; }

    static final class FakeAlSource implements AlSource {
        private final AlContextAudioDevice device;
        private final boolean stereo;
        private State state = State.INITIAL;
        private boolean closed;
        private float volume = 1f;
        private float pitch = 1f;
        private boolean relative;

        FakeAlSource(AlContextAudioDevice device, boolean stereo) {
            this.device = device;
            this.stereo = stereo;
        }

        @Override public AlContextAudioDevice getDevice() { return device; }
        @Override public long getPointer() { return 1L; }
        @Override public void play() { state = State.PLAYING; }
        @Override public void stop() { state = State.STOPPED; }
        @Override public void pause() { state = State.PAUSED; }
        @Override public State getState() { return state; }
        @Override public float getPitch() { return pitch; }
        @Override public void setPitch(float pitch) { this.pitch = pitch; }
        @Override public float getVolume() { return volume; }
        @Override public void setVolume(float volume) { this.volume = volume; }
        @Override public boolean isRelative() { return relative; }
        @Override public void setRelative(boolean relative) { this.relative = relative; }
        @Override public int getInt(int param) { return 0; }
        @Override public void setInt(int param, int value) {}
        @Override public void getIntArray(int param, int[] values) {}
        @Override public void setIntArray(int param, int[] values) {}
        @Override public float getFloat(int param) { return 0f; }
        @Override public void setFloat(int param, float value) {}
        @Override public void getFloatArray(int param, float[] values) {}
        @Override public void setFloatArray(int param, float[] values) {}
        @Override public void setCloseTimeoutMs(long ms) {}
        @Override public void updateLastBufferTime() {}
        @Override public int getFormat() { return 0; }
        @Override public int getChannels() { return stereo ? 2 : 1; }
        @Override public void write(short[] samples, boolean applyFilters) {}
        @Override public void write(byte[] samples) {}
        @Override public void clearBuffer() {}

        public Object close(Continuation c) {
            closed = true;
            return Unit.INSTANCE;
        }

        @Override
        public CompletableFuture<Void> closeAsync() {
            closed = true;
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public boolean isClosed() {
            return closed;
        }
    }
}
