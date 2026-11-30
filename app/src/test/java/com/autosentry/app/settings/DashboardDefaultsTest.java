package com.autosentry.app.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.autosentry.app.obd.PidCatalog;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;

public class DashboardDefaultsTest {
    @Test
    public void beforeTheTruckAnswersUseTheGeneralSet() {
        List<Integer> tiles = DashboardDefaults.forTruck(Collections.emptySet());
        assertEquals(11, tiles.size());
        assertTrue(tiles.contains(0x0F));
    }

    @Test
    public void the73GetsOnlyReadingsItCanFill() {
        // What a 2000 7.3L offered in the debug log: 01 0B 0C 0D, plus Ford EOT, ICP, IPR.
        Set<Integer> offered = new HashSet<>(Arrays.asList(0x01, 0x0B, 0x0C, 0x0D,
                PidCatalog.ENGINE_OIL_TEMP, PidCatalog.FORD_ICP, PidCatalog.FORD_IPR));
        List<Integer> tiles = DashboardDefaults.forTruck(offered);
        assertEquals(Arrays.asList(PidCatalog.ENGINE_OIL_TEMP, PidCatalog.RPM, 0x0B,
                PidCatalog.FORD_ICP, PidCatalog.FORD_IPR, 0x42, PidCatalog.SPEED,
                PidCatalog.COMPUTED_TRIP_MILES, PidCatalog.COMPUTED_TRIP_TIME), tiles);
        assertFalse(tiles.contains(0x0F));                        // intake air temp: not offered
        assertFalse(tiles.contains(0x2F));                        // fuel level: not offered
        assertFalse(tiles.contains(PidCatalog.COMPUTED_INSTANT_MPG)); // no MAF or fuel rate
    }

    @Test
    public void aTruckWithFuelFlowKeepsMpg() {
        Set<Integer> offered = new HashSet<>(Arrays.asList(0x0B, 0x0C, 0x0D, 0x0F, 0x2F, PidCatalog.MAF));
        List<Integer> tiles = DashboardDefaults.forTruck(offered);
        assertTrue(tiles.contains(PidCatalog.COMPUTED_INSTANT_MPG));
        assertTrue(tiles.contains(0x0F));
        assertFalse(tiles.contains(PidCatalog.FORD_ICP));
    }
}
