package com.autosentry.app.obd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BatteryVoltsTest {
    private final BatteryVolts volts = new BatteryVolts();
    private int adapterReads = 0;

    private double adapter(double atrv) throws Exception {
        return volts.pick(Double.NaN, () -> {
            adapterReads++;
            return atrv;
        });
    }

    @Test
    public void pcmReplyIsFirstByteOverSixteen() {
        // 62 11 72 C9 -> 201 / 16 = 12.5625 V
        int[] data = ELM327Adapter.parseReply("62 11 72 C9\r\r>", "621172");
        assertEquals(12.5625, BatteryVolts.decodePcm(data), 1e-9);
        assertEquals(14.0, BatteryVolts.decodePcm(new int[]{0xE0}), 1e-9);
        assertEquals(255 / 16.0, BatteryVolts.decodePcm(new int[]{0xFF}), 1e-9); // the top of the scale
    }

    @Test
    public void twoByteReplyStillUsesTheFirstByte() {
        assertEquals(12.5625, BatteryVolts.decodePcm(new int[]{0xC9, 0x80}), 1e-9);
    }

    @Test
    public void noReplyOrZeroIsNoReading() {
        assertTrue(Double.isNaN(BatteryVolts.decodePcm(null)));
        assertTrue(Double.isNaN(BatteryVolts.decodePcm(new int[0])));
        assertTrue(Double.isNaN(BatteryVolts.decodePcm(new int[]{0})));
        assertTrue(Double.isNaN(BatteryVolts.decodePcm(ELM327Adapter.parseReply("NO DATA\r>", "621172"))));
        assertTrue(Double.isNaN(BatteryVolts.decodePcm(ELM327Adapter.parseReply("7F 22 11 72 00 12\r>", "621172"))));
    }

    @Test
    public void onlyAsksThePcmOnAPwmBus() {
        assertFalse(volts.askPcm(false, 0));
        assertTrue(volts.askPcm(true, 0));
    }

    @Test
    public void pcmValueIsUsedAndTheAdapterIsNotAsked() throws Exception {
        double v = volts.pick(12.5, () -> {
            adapterReads++;
            return 12.6;
        });
        assertEquals(12.5, v, 1e-9);
        assertEquals(BatteryVolts.Source.PCM, volts.source());
        assertEquals(0, adapterReads);
    }

    @Test
    public void fallsBackToTheAdapterWhenThePcmIsSilent() throws Exception {
        assertEquals(12.6, adapter(12.6), 1e-9);
        assertEquals(BatteryVolts.Source.ADAPTER, volts.source());
        assertEquals(1, adapterReads);
    }

    @Test
    public void noNumberFromEitherIsNoReading() throws Exception {
        assertTrue(Double.isNaN(adapter(0)));
        assertEquals(BatteryVolts.Source.NONE, volts.source());
    }

    @Test
    public void silentPcmIsAskedAgainEveryThirtySeconds() {
        long t = 1_000_000L;
        assertTrue(volts.askPcm(true, t));
        assertFalse(volts.pcmResult(Double.NaN, t)); // never answered, so nothing changed
        assertFalse(volts.askPcm(true, t + 1_000));
        assertFalse(volts.askPcm(true, t + BatteryVolts.PCM_RETRY_MS - 1));
        assertTrue(volts.askPcm(true, t + BatteryVolts.PCM_RETRY_MS));
    }

    @Test
    public void answeringPcmIsAskedEveryPassAndReportsChanges() {
        long t = 5_000L;
        assertTrue(volts.pcmResult(12.4, t)); // started answering
        assertTrue(volts.pcmAnswers());
        assertTrue(volts.askPcm(true, t + 1));
        assertFalse(volts.pcmResult(12.5, t + 1_000)); // still answering
        assertTrue(volts.pcmResult(Double.NaN, t + 2_000)); // stopped
        assertFalse(volts.pcmAnswers());
        assertFalse(volts.askPcm(true, t + 3_000));
        assertTrue(volts.askPcm(true, t + 2_000 + BatteryVolts.PCM_RETRY_MS));
    }

    @Test
    public void resetForgetsTheLastConnection() throws Exception {
        volts.pcmResult(Double.NaN, 1_000);
        adapter(12.6);
        volts.reset();
        assertTrue(volts.askPcm(true, 1_001));
        assertEquals(BatteryVolts.Source.NONE, volts.source());
    }
}
