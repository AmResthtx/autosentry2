package com.autosentry.app.engine;

import java.util.Locale;

/**
 * Experimental cylinder balance check from engine sound, for a V8 four-stroke at a steady idle.
 *
 * Each cylinder fires once every two crank turns, so the engine's sound repeats once per
 * cycle at RPM / 120 Hz. The check keeps the sharp, high-pitched part of the sound (2-7 kHz:
 * combustion knock, injector and valve ticks, exhaust-leak ticks), folds it over one engine
 * cycle, and splits the cycle into 8 firing slots. Even slots mean even cylinders. A slot that
 * stays much quieter or louder than the rest, the same way in both halves of the recording,
 * points at one cylinder (or at a leak next to it).
 *
 * What it can't do: say which cylinder a slot is. The phone has no timing mark to line the
 * cycle up with cylinder 1. It also has no validated thresholds yet, so the result is a
 * pattern to compare against a known-good truck, not a diagnosis.
 *
 * Pure Java: mono 16-bit samples in, result out. Records nothing and sends nothing to the truck.
 */
public final class CylinderBalanceSound {

    /** 7.3L firing order. Odd cylinders are on the passenger bank, even on the driver bank. */
    static final int[] FIRING_ORDER = {1, 2, 7, 3, 4, 5, 6, 8};
    static final int SLOTS = 8;
    static final int BINS = 64;

    public static final class Result {
        public final boolean ok;
        public final String problem;
        public final double cycleHz, rpm;
        /** Loudness of each firing slot, 1.0 = the median slot. Slot 0 is arbitrary. */
        public final double[] slots;
        /** How alike the two halves of the recording are, -1 to 1. */
        public final double halvesAgree;
        /** How well the loud slots follow one bank in the firing order, 0 to 1. */
        public final double bankMatch;
        /** Loudest slot over quietest slot. */
        public final double spread;

        Result(String problem) {
            this.ok = false;
            this.problem = problem;
            this.cycleHz = this.rpm = this.halvesAgree = this.bankMatch = this.spread = Double.NaN;
            this.slots = new double[0];
        }

        Result(double cycleHz, double[] slots, double halvesAgree, double bankMatch, double spread) {
            this.ok = true;
            this.problem = null;
            this.cycleHz = cycleHz;
            this.rpm = cycleHz * 120.0;
            this.slots = slots;
            this.halvesAgree = halvesAgree;
            this.bankMatch = bankMatch;
            this.spread = spread;
        }

        /** True when one slot stands out the same way in both halves. */
        public boolean uneven() {
            return ok && halvesAgree >= 0.7 && spread >= 2.0;
        }

        public String report() {
            if (!ok) return problem;
            StringBuilder sb = new StringBuilder();
            sb.append(uneven() ? "Uneven: one or more firing slots stand out, the same way all the way through.\n\n"
                    : halvesAgree < 0.7 ? "No steady pattern: the recording didn't repeat cleanly. Record again at a steady idle, closer to the engine.\n\n"
                    : "Fairly even: no slot stands out much.\n\n");
            sb.append(String.format(Locale.US, "Engine cycle %.2f Hz (%.0f rpm)%n", cycleHz, rpm));
            for (int i = 0; i < slots.length; i++) {
                int bar = (int) Math.round(Math.min(slots[i], 3.0) * 10);
                sb.append(String.format(Locale.US, "Slot %d  %4.2f  ", i + 1, slots[i]));
                for (int b = 0; b < bar; b++) sb.append('█');
                sb.append('\n');
            }
            sb.append(String.format(Locale.US, "%nHalves agree: %.2f (1.00 = identical)%n", halvesAgree));
            sb.append(String.format(Locale.US, "Loudest / quietest: %.1fx%n", spread));
            sb.append(String.format(Locale.US, "One-bank pattern match: %.2f%n%n", bankMatch));
            if (uneven() && bankMatch >= 0.75) {
                sb.append("The loud slots follow one bank's turns in the firing order (1-2-7-3-4-5-6-8). "
                        + "That's what a leak on one side's exhaust (an up-pipe or manifold) sounds like. "
                        + "Record near each side to find which one.\n\n");
            } else if (uneven()) {
                sb.append("One slot stands out on its own. That can be a weak or noisy cylinder, an injector, "
                        + "or a leak right next to one cylinder. Run a cylinder contribution test to confirm.\n\n");
            }
            sb.append("Experimental. Slot numbers aren't cylinder numbers: the phone can't tell where the "
                    + "cycle starts. Compare with a recording of a known-good truck.");
            return sb.toString();
        }
    }

    private CylinderBalanceSound() {}

    /**
     * @param pcm        mono 16-bit samples
     * @param sampleRate samples per second (16,000 or more; the band goes up to 7 kHz)
     * @param rpm        steady engine speed from the truck, used to find the cycle
     */
    public static Result analyze(short[] pcm, int sampleRate, double rpm) {
        if (Double.isNaN(rpm) || rpm < 400 || rpm > 1500) {
            return new Result("Needs a steady idle (400-1,500 RPM) read from the truck. Connect the adapter, "
                    + "let the engine idle, and record again.");
        }
        if (sampleRate < 16000) return new Result("The recording's sample rate is too low.");
        if (pcm.length < sampleRate * 8) return new Result("Record at least 8 seconds.");

        double[] env = envelope(bandPass(pcm, sampleRate, 2000, 7000), sampleRate);
        double envRate = 1000.0;
        double guess = rpm / 120.0;

        double bestScore = -1, bestHz = guess;
        double[] bestProfile = null;
        for (double hz = guess * 0.95; hz <= guess * 1.05; hz += guess * 0.0005) {
            double[] p = fold(env, 0, env.length, envRate, hz);
            double s = std(p);
            if (s > bestScore) {
                bestScore = s;
                bestHz = hz;
                bestProfile = p;
            }
        }
        if (bestProfile == null || bestScore <= 0) return new Result("The recording was silent or too steady to read.");

        double[] slots = slotLevels(bestProfile);
        double[] a = slotLevels(fold(env, 0, env.length / 2, envRate, bestHz));
        double[] b = slotLevels(fold(env, env.length / 2, env.length, envRate, bestHz));
        double agree = correlation(a, b);

        double max = 0, min = Double.MAX_VALUE;
        for (double s : slots) {
            max = Math.max(max, s);
            min = Math.min(min, s);
        }
        double spread = min > 0 ? max / min : Double.POSITIVE_INFINITY;
        return new Result(bestHz, slots, agree, bankMatch(slots), spread);
    }

    /** Loudness per firing slot, scaled so the median slot is 1.0. */
    static double[] slotLevels(double[] profile) {
        int per = BINS / SLOTS;
        double[] out = new double[SLOTS];
        double floor = Double.MAX_VALUE;
        for (double v : profile) floor = Math.min(floor, v);
        for (int s = 0; s < SLOTS; s++) {
            double peak = 0;
            for (int i = 0; i < per; i++) peak = Math.max(peak, profile[s * per + i] - floor);
            out[s] = peak;
        }
        double[] sorted = out.clone();
        java.util.Arrays.sort(sorted);
        double median = (sorted[3] + sorted[4]) / 2.0;
        if (median > 0) for (int s = 0; s < SLOTS; s++) out[s] /= median;
        return out;
    }

    /**
     * Best correlation, over the 8 possible starting slots, between the slot levels and one
     * bank's turns in the firing order. The pattern repeats with its mirror after 4 slots,
     * so either bank gives the same score: the check can't say which side.
     */
    static double bankMatch(double[] slots) {
        double[] bank = new double[SLOTS];
        for (int i = 0; i < SLOTS; i++) bank[i] = FIRING_ORDER[i] % 2;
        double best = 0;
        for (int shift = 0; shift < SLOTS; shift++) {
            double[] rolled = new double[SLOTS];
            for (int i = 0; i < SLOTS; i++) rolled[(i + shift) % SLOTS] = bank[i];
            best = Math.max(best, Math.abs(correlation(slots, rolled)));
        }
        return best;
    }

    /** RBJ band-pass biquad, run twice for a steeper skirt. */
    static double[] bandPass(short[] pcm, int rate, double lowHz, double highHz) {
        double centre = Math.sqrt(lowHz * highHz);
        double q = centre / (highHz - lowHz);
        double w0 = 2 * Math.PI * centre / rate, alpha = Math.sin(w0) / (2 * q), cos = Math.cos(w0);
        double b0 = alpha, b2 = -alpha, a0 = 1 + alpha, a1 = -2 * cos, a2 = 1 - alpha;
        double[] x = new double[pcm.length];
        for (int i = 0; i < pcm.length; i++) x[i] = pcm[i] / 32768.0;
        for (int pass = 0; pass < 2; pass++) {
            double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
            for (int i = 0; i < x.length; i++) {
                double y = (b0 * x[i] + b2 * x2 - a1 * y1 - a2 * y2) / a0;
                x2 = x1;
                x1 = x[i];
                y2 = y1;
                y1 = y;
                x[i] = y;
            }
        }
        return x;
    }

    /** Rectify and average into 1 ms blocks. */
    static double[] envelope(double[] x, int rate) {
        int block = rate / 1000;
        double[] out = new double[x.length / block];
        for (int i = 0; i < out.length; i++) {
            double sum = 0;
            for (int j = 0; j < block; j++) sum += Math.abs(x[i * block + j]);
            out[i] = sum / block;
        }
        return out;
    }

    /** Average the envelope over one cycle at {@code hz}, in BINS bins. */
    static double[] fold(double[] env, int from, int to, double envRate, double hz) {
        double[] sum = new double[BINS];
        int[] count = new int[BINS];
        double mean = 0;
        for (int i = from; i < to; i++) mean += env[i];
        mean /= Math.max(1, to - from);
        for (int i = from; i < to; i++) {
            double phase = (i / envRate * hz) % 1.0;
            int bin = Math.min(BINS - 1, (int) (phase * BINS));
            sum[bin] += env[i] - mean;
            count[bin]++;
        }
        for (int i = 0; i < BINS; i++) sum[i] = count[i] > 0 ? sum[i] / count[i] : 0;
        return sum;
    }

    static double std(double[] v) {
        double m = 0, s = 0;
        for (double x : v) m += x;
        m /= v.length;
        for (double x : v) s += (x - m) * (x - m);
        return Math.sqrt(s / v.length);
    }

    static double correlation(double[] a, double[] b) {
        double ma = 0, mb = 0;
        for (int i = 0; i < a.length; i++) {
            ma += a[i];
            mb += b[i];
        }
        ma /= a.length;
        mb /= b.length;
        double num = 0, da = 0, db = 0;
        for (int i = 0; i < a.length; i++) {
            num += (a[i] - ma) * (b[i] - mb);
            da += (a[i] - ma) * (a[i] - ma);
            db += (b[i] - mb) * (b[i] - mb);
        }
        return da > 0 && db > 0 ? num / Math.sqrt(da * db) : 0;
    }
}
