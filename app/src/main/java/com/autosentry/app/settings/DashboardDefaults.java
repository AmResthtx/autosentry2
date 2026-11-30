package com.autosentry.app.settings;

import com.autosentry.app.obd.PidCatalog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * The dashboard a new owner starts with. Before the truck has answered, it's a general
 * guess. Once the truck's list of readings is known, every tile on it has a source:
 * a tile that can only ever say "no answer" is left off, and on a 7.3L (J1850 PWM)
 * injection control pressure and IPR duty take the empty spots. An owner who picks
 * their own tiles keeps exactly what they picked.
 */
public final class DashboardDefaults {
    // Battery voltage comes from the adapter (ATRV) when the truck doesn't offer it.
    static final int MODULE_VOLTS = 0x42;
    private static final int MAP = 0x0B;
    private static final int INTAKE_AIR_TEMP = 0x0F;
    private static final int FUEL_LEVEL = 0x2F;

    private static final List<Integer> GENERAL = Collections.unmodifiableList(java.util.Arrays.asList(
            // The first two numeric readings get the large gauges.
            PidCatalog.ENGINE_OIL_TEMP,
            PidCatalog.RPM,
            MAP, // boost
            MODULE_VOLTS,
            INTAKE_AIR_TEMP,
            FUEL_LEVEL,
            PidCatalog.SPEED,
            PidCatalog.COMPUTED_INSTANT_MPG,
            PidCatalog.COMPUTED_TRIP_MPG,
            PidCatalog.COMPUTED_TRIP_MILES,
            PidCatalog.COMPUTED_TRIP_TIME));

    private DashboardDefaults() {
    }

    /** {@code offered}: readings the truck said it has (empty until it has answered once). */
    public static List<Integer> forTruck(Set<Integer> offered) {
        List<Integer> out = new ArrayList<>();
        if (offered == null || offered.isEmpty()) {
            out.addAll(GENERAL);
            return out;
        }
        boolean fuelFlow = offered.contains(PidCatalog.MAF) || offered.contains(PidCatalog.FUEL_RATE);
        for (int id : GENERAL) {
            if (hasSource(id, offered, fuelFlow)) out.add(id);
        }
        // Ford's own readings on the 7.3L: the ones behind P1211 and hard starts.
        int at = Math.min(out.size(), 3);
        if (offered.contains(PidCatalog.FORD_IPR)) out.add(at, PidCatalog.FORD_IPR);
        if (offered.contains(PidCatalog.FORD_ICP)) out.add(at, PidCatalog.FORD_ICP);
        return out;
    }

    private static boolean hasSource(int id, Set<Integer> offered, boolean fuelFlow) {
        if (id == MODULE_VOLTS) return true;
        // On a 7.3L (Ford readings offered) oil temp comes from Ford's 22 1310, retried until it answers.
        if (id == PidCatalog.ENGINE_OIL_TEMP && offered.contains(PidCatalog.FORD_ICP)) return true;
        if (id == PidCatalog.COMPUTED_INSTANT_MPG || id == PidCatalog.COMPUTED_TRIP_MPG) return fuelFlow;
        PidCatalog.Pid def = PidCatalog.get(id);
        if (def != null && def.computed) return true;
        return offered.contains(id);
    }
}
