package com.autosentry.app.engine;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class KeyOnKnockTest {
    @Test
    public void fastRightAfterEngineStops() {
        assertEquals(KeyOnKnock.FAST_MS, KeyOnKnock.delayMs(0));
        assertEquals(KeyOnKnock.FAST_MS, KeyOnKnock.delayMs(KeyOnKnock.RECENT_ENGINE_MS - 1));
    }

    @Test
    public void slowOnceTheTruckIsJustOff() {
        assertEquals(KeyOnKnock.SLOW_MS, KeyOnKnock.delayMs(KeyOnKnock.RECENT_ENGINE_MS));
        assertEquals(KeyOnKnock.SLOW_MS, KeyOnKnock.delayMs(5 * 60 * 60_000L));
    }
}
