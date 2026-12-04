package com.autosentry.app.engine;

/**
 * How long to wait between checks for key-on while the truck is off.
 *
 * Right after the engine stops, keep checking fast in case another crank
 * attempt follows (a stall, a no-start, cycling the glow plugs). Once RPM has
 * sat at 0 that long with no new crank, the truck is just off: check rarely,
 * so the adapter (on the truck battery) and the phone can rest. Unlocking the
 * phone or plugging it into the truck still checks at once.
 */
public final class KeyOnKnock {
    // Long enough for a restart after a stall or a second try after the 7.3L's glow-plug wait.
    public static final long RECENT_ENGINE_MS = 2 * 60_000L;
    public static final long FAST_MS = 15_000L;
    public static final long SLOW_MS = 5 * 60_000L;

    private KeyOnKnock() {
    }

    /** {@code sinceEngineTurned}: time since RPM was last above 0 (or since tracking started). */
    public static long delayMs(long sinceEngineTurned) {
        return sinceEngineTurned < RECENT_ENGINE_MS ? FAST_MS : SLOW_MS;
    }
}
