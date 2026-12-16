package com.autosentry.app.obd;

/**
 * Where the battery tile's voltage comes from on a truck that doesn't offer the standard
 * module-voltage PID (01 42), like the 1999-2003 7.3L.
 *
 * First choice is the PCM's own battery reading, Ford Mode 22 PID 1172 (VPWR), the same
 * number the engine computer works from. When the PCM doesn't answer it, the tile uses the
 * adapter's reading at the OBD port (ATRV), and the PCM is asked again every 30 seconds.
 *
 * Sources (facts only, see docs/PROVENANCE.md): PID 1172 = VPWR "Vehicle Power", volts, in a
 * 1995 Ford (EEC-V) shop manual as transcribed at github.com/twhitehead/notes-obd2elm327edb;
 * request 22 11 72 with formula A/16 (0 to 16 V) in public ford-trucks.com posts, one of
 * them from a 2001 7.3L owner. Unverified on this truck.
 *
 * No Android here: time is passed in, and the tracking service does the reading.
 */
public final class BatteryVolts {
    /** Ford Mode 22 PID for VPWR, sent to the PCM (header C4 10 F1). */
    public static final String FORD_CODE = "1172";
    /** After the PCM stops answering, ask it again this often. */
    public static final long PCM_RETRY_MS = 30_000L;

    public enum Source {
        PCM("the truck's computer (PCM), Ford PID 22 11 72, VPWR. Unverified on this truck"),
        ADAPTER("the OBD adapter, measured at the OBD port (ATRV)"),
        NONE("nothing answered");

        public final String label;

        Source(String label) {
            this.label = label;
        }
    }

    private boolean pcmAnswers = false;
    private long lastPcmMiss = Long.MIN_VALUE / 2;
    private Source source = Source.NONE;

    /**
     * Volts from the PCM's reply data bytes: A/16, which tops out just under 16 V. NaN when
     * there's no reply, and for a zero, since a PCM that answers is running on battery power.
     */
    public static double decodePcm(int[] data) {
        if (data == null || data.length < 1 || data[0] == 0) return Double.NaN;
        return data[0] / 16.0;
    }

    /** Volts from the adapter's ATRV reading, where 0 or less means no number came back. */
    static double fromAdapter(double atrv) {
        return atrv > 0 ? atrv : Double.NaN;
    }

    /** True when this pass should ask the PCM for 22 1172: always on a PWM bus while it answers, else every 30 s. */
    public boolean askPcm(boolean pwmBus, long now) {
        return pwmBus && (pcmAnswers || now - lastPcmMiss >= PCM_RETRY_MS);
    }

    /** Records how the PCM ask went (NaN = no usable answer). Returns true when the PCM just started or stopped answering. */
    public boolean pcmResult(double volts, long now) {
        boolean answers = !Double.isNaN(volts);
        if (!answers) lastPcmMiss = now;
        boolean changed = answers != pcmAnswers;
        pcmAnswers = answers;
        return changed;
    }

    /** True while the PCM is the source of the reading. */
    public boolean pcmAnswers() {
        return pcmAnswers;
    }

    /**
     * The value for the tile this pass: the PCM's when it answered, otherwise the adapter's.
     * {@code readAdapter} is only called when the PCM gave nothing, so ATRV isn't sent for nothing.
     */
    public double pick(double pcmVolts, AdapterRead readAdapter) throws java.io.IOException {
        if (!Double.isNaN(pcmVolts)) {
            source = Source.PCM;
            return pcmVolts;
        }
        double volts = fromAdapter(readAdapter.volts());
        source = Double.isNaN(volts) ? Source.NONE : Source.ADAPTER;
        return volts;
    }

    /** Where the last value came from. */
    public Source source() {
        return source;
    }

    /** Forget everything, for a new connection to the truck. */
    public void reset() {
        pcmAnswers = false;
        lastPcmMiss = Long.MIN_VALUE / 2;
        source = Source.NONE;
    }

    /** The adapter's ATRV read, passed in so this class needs no adapter. */
    public interface AdapterRead {
        double volts() throws java.io.IOException;
    }
}
