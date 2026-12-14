package org.mindcraftce.mindcraftUnleashed.voice.plasmo;

import su.plo.voice.api.client.audio.device.DeviceType;
import su.plo.voice.api.client.audio.device.InputDevice;
import su.plo.voice.api.client.audio.filter.AudioFilter;

import javax.sound.sampled.AudioFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Predicate;

final class VirtualInputDevice implements InputDevice {
    private static final int FRAME = 960;
    private final AudioFormat format = new AudioFormat(48000f, 16, 1, true, false);
    private final List<AudioFilter> filters = new ArrayList<>();
    private final ConcurrentLinkedQueue<short[]> frames = new ConcurrentLinkedQueue<>();
    private final Runnable onDrained;
    private volatile boolean ending;
    private boolean open = true;
    private boolean started;
    private long startNanos;
    private long samplesRead;

    VirtualInputDevice(Runnable onDrained) { this.onDrained = onDrained; }

    void push(short[] frame) {
        ending = false;
        frames.add(frame);
    }

    void end() { ending = true; }

    void clear() { frames.clear(); }

    @Override
    public void start() {
        if (started) return;
        started = true;
        startNanos = System.nanoTime();
        samplesRead = 0;
    }

    @Override public void stop() { started = false; }
    @Override public boolean isStarted() { return started; }

    @Override
    public int available() {
        if (!started) return 0;
        long due = (System.nanoTime() - startNanos) * 48 / 1_000_000L;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0, due - samplesRead));
    }

    // plasmo's capture loop relies on read() blocking for pacing, release ptt once drained after end()
    @Override
    public short[] read(int n) {
        long wait = startNanos + (samplesRead + n) * 1_000_000L / 48 - System.nanoTime();
        if (wait > 0) {
            try {
                Thread.sleep(wait / 1_000_000L, (int) (wait % 1_000_000L));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        samplesRead += n;
        short[] out = new short[n];
        short[] frame = frames.poll();
        if (frame != null) {
            System.arraycopy(frame, 0, out, 0, Math.min(n, frame.length));
        } else if (ending) {
            ending = false;
            onDrained.run();
        }
        return out;
    }

    @Override public DeviceType getType() { return DeviceType.INPUT; }
    @Override public String getName() { return "mindcraft-unleashed"; }
    @Override public AudioFormat getFormat() { return format; }
    @Override public int getFrameSize() { return FRAME; }
    @Override public void reload() {}

    @Override
    public void close() {
        open = false;
        started = false;
    }

    @Override public boolean isOpen() { return open; }
    @Override public void addFilter(AudioFilter filter, AudioFilter.Priority priority) { filters.add(filter); }
    @Override public void removeFilter(AudioFilter filter) { filters.remove(filter); }
    @Override public Collection<AudioFilter> getFilters() { return filters; }
    @Override public short[] processFilters(short[] samples, Predicate<AudioFilter> predicate) { return samples; }
}
