package com.autosentry.app.engine;

import java.util.ArrayDeque;
import java.util.Locale;

/**
 * Watches the battery voltage the adapter measures at the OBD port (ATRV) while the
 * truck is off, so key-on can be noticed without waking the truck's computer.
 *
 * On a 7.3L, key-on fires the glow plugs, which pull the voltage down; a running engine
 * lifts it to charging voltage. Each is reported once, when the voltage crosses into it.
 * The size of the key-on drop on a given truck isn't known yet: KEY_ON_DROP_V is a first
 * guess, and recent() lets the debug log show the real pattern so it can be set from data.
 * A wrong guess costs little: a false alarm is one extra question to the truck, and a
 * miss is caught by the regular timed check.
 */
public final class VoltageWatch {
    public enum Signal { QUIET, CHANGED, KEY_ON_LIKELY, CHARGING }

    // First guess; to be set from logged key-on drops.
    public static final double KEY_ON_DROP_V = 0.3;
    // A running alternator (or a charger) holds the battery above this; a resting battery can't.
    public static final double CHARGING_V = 13.2;
    // Log a reading when it has moved this far from the last one logged (ATRV steps by 0.1 V).
    public static final double LOG_STEP_V = 0.2;
    // The baseline follows slow changes (about 20 one-second readings), so a step shows as a drop.
    static final double BASELINE_WEIGHT = 0.05;
    static final int RECENT = 30;

    private double baseline = Double.NaN;
    private double lastLogged = Double.NaN;
    private double last = Double.NaN;
    private final ArrayDeque<Double> recent = new ArrayDeque<>();

    /** One reading in volts; 0 or less means the adapter gave no number. */
    public Signal add(double volts) {
        if (!(volts > 0)) return Signal.QUIET;
        recent.addLast(volts);
        while (recent.size() > RECENT) recent.removeFirst();
        if (Double.isNaN(baseline)) {
            baseline = volts;
            lastLogged = volts;
            last = volts;
            return Signal.CHANGED;
        }
        double prev = last;
        boolean wasDropped = baseline - prev >= KEY_ON_DROP_V;
        boolean isDropped = baseline - volts >= KEY_ON_DROP_V;
        Signal signal = Signal.QUIET;
        if (volts >= CHARGING_V && prev < CHARGING_V) {
            signal = Signal.CHARGING;
        } else if (isDropped && !wasDropped) {
            signal = Signal.KEY_ON_LIKELY;
        } else if (Math.abs(volts - lastLogged) >= LOG_STEP_V - 1e-9) {
            signal = Signal.CHANGED;
        }
        if (signal != Signal.QUIET) lastLogged = volts;
        baseline += (volts - baseline) * BASELINE_WEIGHT;
        last = volts;
        return signal;
    }

    public double baseline() {
        return baseline;
    }

    /** The last readings, oldest first, e.g. "12.5 12.5 11.6 11.7", for the debug log. */
    public String recent() {
        StringBuilder sb = new StringBuilder();
        for (double v : recent) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(String.format(Locale.US, "%.1f", v));
        }
        return sb.toString();
    }
}
