package com.autosentry.app.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Random;

public class CylinderBalanceSoundTest {
    private static final int RATE = 16000;

    /** 12 s of a V8 at {@code rpm}: a 3 kHz tick per firing, with the given level per firing slot, plus hiss. */
    private static short[] engine(double rpm, double[] levels) {
        short[] pcm = new short[RATE * 12];
        double firingHz = rpm / 120.0 * 8;
        Random noise = new Random(7);
        for (int i = 0; i < pcm.length; i++) {
            double t = (double) i / RATE;
            double firings = t * firingHz;
            int slot = (int) Math.floor(firings) % 8;
            double since = (firings - Math.floor(firings)) / firingHz;
            double tick = since < 0.004 ? levels[slot] * Math.sin(2 * Math.PI * 3000 * t) * (1 - since / 0.004) : 0;
            pcm[i] = (short) Math.max(-32767, Math.min(32767, (tick * 0.5 + noise.nextGaussian() * 0.01) * 32767));
        }
        return pcm;
    }

    @Test
    public void evenEngineIsNotUneven() {
        CylinderBalanceSound.Result r = CylinderBalanceSound.analyze(engine(700, new double[]{1, 1, 1, 1, 1, 1, 1, 1}), RATE, 700);
        assertTrue(r.ok);
        assertEquals(700, r.rpm, 5);
        assertFalse(r.report(), r.uneven());
    }

    @Test
    public void oneDeadCylinderIsUneven() {
        CylinderBalanceSound.Result r = CylinderBalanceSound.analyze(engine(700, new double[]{1, 1, 1, 0.1, 1, 1, 1, 1}), RATE, 700);
        assertTrue(r.report(), r.uneven());
    }

    @Test
    public void oneLoudBankMatchesTheBankPattern() {
        // Firing order 1-2-7-3-4-5-6-8: passenger bank (odd) fires in slots 0, 2, 3, 5.
        CylinderBalanceSound.Result r = CylinderBalanceSound.analyze(engine(700, new double[]{2, 1, 2, 2, 1, 2, 1, 1}), RATE, 700);
        assertTrue(r.report(), r.uneven());
        assertTrue("bank match " + r.bankMatch, r.bankMatch > 0.9);
    }

    @Test
    public void rpmFromTheTruckIsRequired() {
        assertFalse(CylinderBalanceSound.analyze(engine(700, new double[]{1, 1, 1, 1, 1, 1, 1, 1}), RATE, Double.NaN).ok);
        assertFalse(CylinderBalanceSound.analyze(engine(700, new double[]{1, 1, 1, 1, 1, 1, 1, 1}), RATE, 2500).ok);
    }

    @Test
    public void tooShortIsRefused() {
        assertFalse(CylinderBalanceSound.analyze(new short[RATE * 3], RATE, 700).ok);
    }
}
