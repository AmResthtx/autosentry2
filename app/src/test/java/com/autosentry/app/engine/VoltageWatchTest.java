package com.autosentry.app.engine;

import static org.junit.Assert.assertEquals;

import com.autosentry.app.engine.VoltageWatch.Signal;

import org.junit.Test;

public class VoltageWatchTest {
    private final VoltageWatch watch = new VoltageWatch();

    private void steady(double volts, int seconds) {
        for (int i = 0; i < seconds; i++) watch.add(volts);
    }

    @Test
    public void firstReadingIsLogged() {
        assertEquals(Signal.CHANGED, watch.add(12.4));
    }

    @Test
    public void steadyBatteryIsQuiet() {
        watch.add(12.4);
        assertEquals(Signal.QUIET, watch.add(12.4));
        assertEquals(Signal.QUIET, watch.add(12.5)); // ATRV flicker
        assertEquals(Signal.QUIET, watch.add(12.4));
    }

    @Test
    public void glowPlugDropIsReportedOnce() {
        steady(12.4, 30);
        assertEquals(Signal.KEY_ON_LIKELY, watch.add(11.6));
        assertEquals(Signal.QUIET, watch.add(11.6));  // still low: no repeat
        assertEquals(Signal.QUIET, watch.add(11.7));
    }

    @Test
    public void smallSagIsNotKeyOn() {
        steady(12.4, 30);
        assertEquals(Signal.CHANGED, watch.add(12.2)); // logged, but not a key-on
    }

    @Test
    public void slowDrainFollowsTheBaseline() {
        double v = 12.6;
        for (int i = 0; i < 600; i++) {
            v -= 0.001;
            Signal s = watch.add(Math.round(v * 10) / 10.0);
            if (s == Signal.KEY_ON_LIKELY) throw new AssertionError("slow drain looked like key-on at " + v);
        }
    }

    @Test
    public void engineRunningIsReportedOnce() {
        steady(12.4, 10);
        assertEquals(Signal.CHARGING, watch.add(14.1));
        assertEquals(Signal.QUIET, watch.add(14.2));
    }

    @Test
    public void noNumberIsIgnored() {
        assertEquals(Signal.QUIET, watch.add(0));
        assertEquals("", watch.recent());
    }

    @Test
    public void recentShowsTheLastReadings() {
        watch.add(12.4);
        watch.add(11.6);
        assertEquals("12.4 11.6", watch.recent());
    }
}
