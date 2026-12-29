package com.wajeeh.swifttts;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** The wake-up timer of "Keep all TTS engines awake". It exists only while the box is ticked. Plain Java. */
final class AwakeTimer {
    private final Runnable tick;
    private final long firstMs;
    private ScheduledExecutorService timer;    // null = nothing is running
    private long periodMs;

    AwakeTimer(Runnable tick, long firstMs) {
        this.tick = tick;
        this.firstMs = firstMs;
    }

    /** on = start (or keep) the timer with this period; off = stop it completely. */
    synchronized void set(boolean on, long period) {
        if (on && timer != null && period == periodMs) return;
        if (timer != null) {
            timer.shutdown();                  // a periodic task does not run again after this
            timer = null;
        }
        if (!on) return;
        periodMs = period;
        timer = Executors.newSingleThreadScheduledExecutor();
        timer.scheduleWithFixedDelay(new Runnable() {
            @Override public void run() {
                try { tick.run(); } catch (Throwable t) { DebugLog.add("keep awake: " + t); }
            }
        }, firstMs, period, TimeUnit.MILLISECONDS);
    }

    synchronized boolean running() { return timer != null; }
}
