package com.autosentry.app.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.autosentry.app.engine.InjectionPressureCheck.Sample;
import com.autosentry.app.engine.InjectionPressureCheck.Verdict;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class InjectionPressureCheckTest {
    private static final double NA = Double.NaN;

    /** A slow rev from 700 to 2,000 rpm and back, 60 samples; icp and ipr given as functions of rpm. */
    private interface F { double at(double rpm, int i); }

    private static List<Sample> rev(F icp, F ipr) {
        List<Sample> out = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            double phase = i < 30 ? i / 29.0 : (59 - i) / 29.0;
            double rpm = 700 + phase * 1300;
            out.add(new Sample(rpm, icp.at(rpm, i), ipr.at(rpm, i)));
        }
        return out;
    }

    @Test
    public void healthyWhenIprNormalAndPressureFollowsRpm() {
        InjectionPressureCheck.Result r = InjectionPressureCheck.analyze(
                rev((rpm, i) -> 500 + (rpm - 700) * 0.6, (rpm, i) -> 18 + (rpm - 700) * 0.005));
        assertEquals(Verdict.HEALTHY, r.verdict);
        assertTrue(r.report().contains("Idle"));
    }

    @Test
    public void iprAt45PercentAtIdleIsWorkingHard() {
        assertEquals(Verdict.IPR_WORKING_HARD, InjectionPressureCheck.analyze(
                rev((rpm, i) -> 450 + (rpm - 700) * 0.3, (rpm, i) -> 45 + (rpm - 700) * 0.01)).verdict);
    }

    @Test
    public void iprRisingButPressureFlatIsNotFollowing() {
        assertEquals(Verdict.PRESSURE_NOT_FOLLOWING, InjectionPressureCheck.analyze(
                rev((rpm, i) -> 500 + (rpm - 700) * 0.01, (rpm, i) -> 20 + (rpm - 700) * 0.02)).verdict);
    }

    @Test
    public void iprNearZeroIsBarelyDriven() {
        assertEquals(Verdict.IPR_BARELY_DRIVEN, InjectionPressureCheck.analyze(
                rev((rpm, i) -> 900 + (rpm - 700) * 0.4, (rpm, i) -> 2)).verdict);
    }

    @Test
    public void jumpyIcpWithSteadyIprPointsAtSensor() {
        assertEquals(Verdict.ICP_JUMPY, InjectionPressureCheck.analyze(
                rev((rpm, i) -> (i % 2 == 0 ? 400 : 750) + (rpm - 700) * 0.2, (rpm, i) -> 20)).verdict);
    }

    @Test
    public void iprAt35PercentIsHighSide() {
        assertEquals(Verdict.IPR_HIGH_SIDE, InjectionPressureCheck.analyze(
                rev((rpm, i) -> 500 + (rpm - 700) * 0.6, (rpm, i) -> 35)).verdict);
    }

    @Test
    public void noRevIsNotEnoughData() {
        List<Sample> idleOnly = new ArrayList<>();
        for (int i = 0; i < 60; i++) idleOnly.add(new Sample(700, 500, 20));
        assertEquals(Verdict.NOT_ENOUGH_DATA, InjectionPressureCheck.analyze(idleOnly).verdict);
    }

    @Test
    public void missingIcpIsNotEnoughData() {
        assertEquals(Verdict.NOT_ENOUGH_DATA, InjectionPressureCheck.analyze(
                rev((rpm, i) -> NA, (rpm, i) -> 20)).verdict);
    }

    @Test
    public void engineOffIsNotRunning() {
        List<Sample> off = new ArrayList<>();
        for (int i = 0; i < 40; i++) off.add(new Sample(0, 0, 0));
        assertEquals(Verdict.NOT_RUNNING, InjectionPressureCheck.analyze(off).verdict);
    }
}
