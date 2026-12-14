package org.mindcraftce.mindcraftUnleashed.voice.svc;

import de.maxhenkel.voicechat.voice.client.microphone.Microphone;

import java.util.concurrent.ConcurrentLinkedQueue;

// available() advances one frame every 20ms to pace svc's polling thread
final class VirtualMicrophone implements Microphone {
    private static final int FRAME = 960;
    private final ConcurrentLinkedQueue<short[]> frames = new ConcurrentLinkedQueue<>();
    private volatile boolean transmitting;
    private volatile boolean whisper;
    private volatile boolean ending;
    private boolean open;
    private boolean started;
    private long startNanos;
    private long read;

    void push(short[] frame, boolean whispering) {
        whisper = whispering;
        ending = false;
        frames.add(frame);
        transmitting = true;
    }

    void end() { ending = true; }

    void clear() {
        frames.clear();
        transmitting = false;
    }

    boolean transmitting() { return transmitting; }

    boolean whispering() { return whisper; }

    @Override
    public void open() {
        open = true;
    }

    @Override
    public void start() {
        if (!started) {
            started = true;
            startNanos = System.nanoTime();
            read = 0;
        }
    }

    @Override
    public void stop() {
        started = false;
    }

    @Override
    public void close() {
        open = false;
        started = false;
    }
    @Override public boolean isOpen() { return open; }
    @Override public boolean isStarted() { return started; }

    @Override
    public int available() {
        if (!started) return 0;
        long due = (System.nanoTime() - startNanos) / 20_000_000L;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0, (due - read) * FRAME));
    }

    @Override
    public short[] read() {
        read++;
        short[] f = frames.poll();
        if (f != null) return f;
        if (ending) transmitting = false;
        return new short[FRAME];
    }
}
