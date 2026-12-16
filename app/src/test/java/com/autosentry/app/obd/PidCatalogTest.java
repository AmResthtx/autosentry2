package com.autosentry.app.obd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PidCatalogTest {
    private static double decode(int id, int... data) {
        PidCatalog.Pid pid = PidCatalog.get(id);
        assertNotNull("missing pid " + Integer.toHexString(id), pid);
        return pid.decode(data);
    }

    @Test
    public void coolantTempConvertsCelsiusToFahrenheit() {
        assertEquals(194.0, decode(0x05, 130), 1e-9); // 90 C
    }

    @Test
    public void loadAndPedalReadingsAreScaledToPercent() {
        assertEquals(100.0, decode(0x43, 0x00, 0xFF), 1e-9);
        assertEquals(100.0, decode(0x45, 255), 1e-9);
        assertEquals(0.0, decode(0x2C, 0), 1e-9);
    }

    @Test
    public void signedAndOffsetReadingsUseTheStandardFormulas() {
        assertEquals(-100.0, decode(0x2D, 0), 1e-9);
        assertEquals(0.0, decode(0x2D, 128), 1e-9);
        assertEquals(0.0, decode(0x62, 125), 1e-9);
        assertEquals(-210.0, decode(0x5D, 0, 0), 1e-9);
        assertEquals(0.0, decode(0x5D, 0x69, 0x00), 1e-9); // 26880 / 128 - 210
    }

    @Test
    public void troubleCodeCountIgnoresTheCheckEngineBit() {
        assertEquals(3.0, decode(0x01, 0x83, 0, 0, 0), 1e-9);
    }

    @Test
    public void distancesConvertKilometersToMiles() {
        assertEquals(62.1371, decode(0x31, 0x00, 100), 1e-4);
    }

    @Test
    public void fordEnhancedReadingsAreNotMode01AndHaveARange() {
        PidCatalog.Pid icp = PidCatalog.get(PidCatalog.FORD_ICP);
        assertTrue(icp.isEnhanced());
        assertEquals(4000, icp.displayMax, 0);
        assertEquals(258 * 0.56, icp.decode(new int[]{1, 2}), 1e-9);
    }

    @Test
    public void experimentalFordReadingsDecodeTwoBytes() {
        PidCatalog.Pid map = PidCatalog.get(PidCatalog.FORD_MAP);
        assertTrue(map.isEnhanced());
        assertEquals("1440", map.fordCode);
        assertEquals(14.5, map.decode(new int[]{0x01, 0x90}), 0.01);
        assertEquals(10.0, PidCatalog.get(PidCatalog.FORD_MFDES).decode(new int[]{0x00, 0xA0}), 1e-9);
        assertTrue(Double.isNaN(map.decode(null)));
    }

    @Test
    public void standardReadingsThe73DoesntOfferAskThePcmInFordTerms() {
        PidCatalog.Pid map = PidCatalog.get(0x0B);
        assertEquals("1440", map.pcmFallbackCode);
        assertEquals(14.5, map.decodePcmFallback(new int[]{0x01, 0x90}), 0.01); // 400 counts
        assertEquals("1442", PidCatalog.get(0x33).pcmFallbackCode);
        assertEquals(14.5, PidCatalog.get(0x33).decodePcmFallback(new int[]{0x01, 0x90}), 0.01);

        PidCatalog.Pid iat = PidCatalog.get(0x0F);
        assertEquals("16E0", iat.pcmFallbackCode);
        assertEquals(70.0, iat.decodePcmFallback(new int[]{60}), 1e-9); // 60 x 9/5 - 38
        assertEquals(-38.0, iat.decodePcmFallback(new int[]{0}), 1e-9);
    }

    @Test
    public void aPcmFallbackStaysAStandardReadingAndSaysWhereItComesFrom() {
        PidCatalog.Pid iat = PidCatalog.get(0x0F);
        assertTrue(!iat.isEnhanced());
        assertEquals("01 0F", iat.request());
        assertTrue(iat.formula, iat.formula.contains("22 16 E0") && iat.formula.contains("unverified"));
        assertTrue(iat.source, iat.source.contains("1322163"));
        // The standard answer still decodes the standard way.
        assertEquals(cToF(20), iat.decode(new int[]{60}), 1e-9);
    }

    @Test
    public void aMissingOrShortPcmAnswerIsNoReading() {
        assertTrue(Double.isNaN(PidCatalog.get(0x0B).decodePcmFallback(null)));
        assertTrue(Double.isNaN(PidCatalog.get(0x0B).decodePcmFallback(new int[]{0x01})));
        assertTrue(Double.isNaN(PidCatalog.get(0x0F).decodePcmFallback(new int[0])));
        assertTrue(Double.isNaN(PidCatalog.get(0x05).decodePcmFallback(new int[]{60})));
    }

    @Test
    public void onlyReadingsWithAPublishedFordCodeGetAFallback() {
        java.util.Set<Integer> withFallback = new java.util.TreeSet<>();
        for (PidCatalog.Pid pid : PidCatalog.all()) {
            if (pid.pcmFallbackCode != null) withFallback.add(pid.id);
        }
        // Coolant (22 1139) stays out: the 7.3L PCM has no real coolant sensor (docs/FORD_73_PIDS_AND_KOEO.md).
        assertEquals(new java.util.TreeSet<>(java.util.Arrays.asList(0x0B, 0x0F, 0x33)), withFallback);
    }

    private static double cToF(double c) {
        return c * 9.0 / 5.0 + 32.0;
    }
}
