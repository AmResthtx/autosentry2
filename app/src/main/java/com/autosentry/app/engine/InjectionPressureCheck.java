package com.autosentry.app.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Injection pressure check for the 7.3L: injection control pressure (ICP) against the IPR
 * valve's duty cycle, sampled while the driver revs slowly in park.
 *
 * The truck doesn't give AutoSentry a "desired ICP" reading, so the check reads the pattern
 * instead: how hard the computer drives the IPR valve, and whether pressure follows. The
 * patterns are the ones in Full Force Diesel's public 7.3L IPR Valve Testing Guide:
 * healthy IPR is about 15-30% with ICP matching desired; a valve stuck open shows 40%+ with
 * low pressure; a valve stuck closed shows very low or 0% with pressure higher than expected.
 *
 * Read-only: it only looks at readings the app already polls. No Android here.
 */
public final class InjectionPressureCheck {

    public enum Verdict {
        NOT_ENOUGH_DATA("Not enough data"),
        NOT_RUNNING("Engine not running"),
        HEALTHY("Looks healthy"),
        IPR_WORKING_HARD("IPR working hard: pressure leak, weak pump, or IPR stuck open"),
        IPR_HIGH_SIDE("IPR on the high side: watch it"),
        PRESSURE_NOT_FOLLOWING("Pressure not keeping up with the IPR"),
        IPR_BARELY_DRIVEN("IPR barely driven: IPR stuck closed or ICP sensor reading high"),
        ICP_JUMPY("ICP reading jumpy: suspect the ICP sensor or its connector");

        public final String label;

        Verdict(String label) {
            this.label = label;
        }
    }

    /** One reading of all three values at the same moment. */
    public static final class Sample {
        final double rpm, icpPsi, iprPercent;

        public Sample(double rpm, double icpPsi, double iprPercent) {
            this.rpm = rpm;
            this.icpPsi = icpPsi;
            this.iprPercent = iprPercent;
        }
    }

    /** What the check found, with the numbers behind it. */
    public static final class Result {
        public final Verdict verdict;
        public final int samples;
        public final double idleRpm, topRpm, idleIcp, topIcp, idleIpr, topIpr, icpJitterPercent;

        Result(Verdict verdict, int samples, double idleRpm, double topRpm, double idleIcp,
               double topIcp, double idleIpr, double topIpr, double icpJitterPercent) {
            this.verdict = verdict;
            this.samples = samples;
            this.idleRpm = idleRpm;
            this.topRpm = topRpm;
            this.idleIcp = idleIcp;
            this.topIcp = topIcp;
            this.idleIpr = idleIpr;
            this.topIpr = topIpr;
            this.icpJitterPercent = icpJitterPercent;
        }

        /** Plain-English report for the screen. */
        public String report() {
            StringBuilder sb = new StringBuilder();
            sb.append(verdict.label).append("\n\n");
            if (verdict == Verdict.NOT_ENOUGH_DATA) {
                sb.append("Got ").append(samples).append(" good readings. The check needs the engine running, "
                        + "ICP and IPR answering, and a slow rev from idle to about 2,000 RPM and back. "
                        + "Run it again and rev slower.");
                return sb.toString();
            }
            if (verdict == Verdict.NOT_RUNNING) {
                sb.append("Start the engine, let it idle, then run the check and rev slowly in park.");
                return sb.toString();
            }
            sb.append(String.format(Locale.US, "Idle (%.0f rpm): ICP %.0f psi, IPR %.0f%%%n", idleRpm, idleIcp, idleIpr));
            sb.append(String.format(Locale.US, "Top (%.0f rpm): ICP %.0f psi, IPR %.0f%%%n", topRpm, topIcp, topIpr));
            sb.append(String.format(Locale.US, "ICP jitter: %.0f%% reading to reading%n%n", icpJitterPercent));
            sb.append(advice(verdict));
            sb.append("\n\nIf codes P1210 or P1211 are stored, this result points to the likely part.");
            sb.append("\n\nThis check reads a pattern; it isn't Ford's own test. The truck doesn't report "
                    + "desired ICP, so a borderline result needs a second check.");
            return sb.toString();
        }
    }

    /** Fewest running samples to call anything. About 10 s at the app's polling rate. */
    static final int MIN_SAMPLES = 20;
    /** The rev has to cover at least this much RPM for idle and top to mean anything. */
    static final double MIN_RPM_SPAN = 600;
    static final double RUNNING_RPM = 400;
    /** Full Force Diesel guide: stuck open is 40% and up. */
    static final double IPR_HARD = 40;
    /** Full Force Diesel guide: healthy is 15-30%. */
    static final double IPR_HEALTHY_TOP = 30;
    /** Full Force Diesel guide: stuck closed is very low or 0%. */
    static final double IPR_BARELY = 5;
    /** IPR rose by this many points over the rev... */
    static final double IPR_RISE = 10;
    /** ...but ICP rose by less than this share of its idle value. */
    static final double ICP_FOLLOW_FRACTION = 0.10;
    /** Median reading-to-reading ICP change above this share of median ICP, with steady IPR. */
    static final double ICP_JITTER_PERCENT = 15;
    static final double IPR_STEADY_POINTS = 5;

    private InjectionPressureCheck() {}

    public static Result analyze(List<Sample> all) {
        List<Sample> running = new ArrayList<>();
        int anyRpm = 0, runningRpm = 0;
        for (Sample s : all) {
            if (Double.isNaN(s.rpm)) continue;
            anyRpm++;
            if (s.rpm < RUNNING_RPM) continue;
            runningRpm++;
            if (!Double.isNaN(s.icpPsi) && !Double.isNaN(s.iprPercent)) running.add(s);
        }
        if (anyRpm >= MIN_SAMPLES && runningRpm == 0) {
            return new Result(Verdict.NOT_RUNNING, 0, NaN, NaN, NaN, NaN, NaN, NaN, NaN);
        }
        if (running.size() < MIN_SAMPLES) {
            return new Result(Verdict.NOT_ENOUGH_DATA, running.size(), NaN, NaN, NaN, NaN, NaN, NaN, NaN);
        }

        List<Sample> byRpm = new ArrayList<>(running);
        Collections.sort(byRpm, (a, b) -> Double.compare(a.rpm, b.rpm));
        int quarter = Math.max(3, byRpm.size() / 4);
        List<Sample> idle = byRpm.subList(0, quarter);
        List<Sample> top = byRpm.subList(byRpm.size() - quarter, byRpm.size());

        double idleRpm = median(idle, 0), topRpm = median(top, 0);
        double idleIcp = median(idle, 1), topIcp = median(top, 1);
        double idleIpr = median(idle, 2), topIpr = median(top, 2);
        double jitter = icpJitterPercent(running);
        double iprSpread = iprStepMedian(running);

        if (topRpm - idleRpm < MIN_RPM_SPAN) {
            return new Result(Verdict.NOT_ENOUGH_DATA, running.size(), idleRpm, topRpm, idleIcp, topIcp,
                    idleIpr, topIpr, jitter);
        }

        Verdict v;
        if (jitter > ICP_JITTER_PERCENT && iprSpread < IPR_STEADY_POINTS) {
            v = Verdict.ICP_JUMPY;
        } else if (idleIpr <= IPR_BARELY && topIpr <= IPR_BARELY) {
            v = Verdict.IPR_BARELY_DRIVEN;
        } else if (idleIpr >= IPR_HARD) {
            v = Verdict.IPR_WORKING_HARD;
        } else if (topIpr - idleIpr >= IPR_RISE && topIcp - idleIcp < idleIcp * ICP_FOLLOW_FRACTION) {
            v = Verdict.PRESSURE_NOT_FOLLOWING;
        } else if (idleIpr > IPR_HEALTHY_TOP) {
            v = Verdict.IPR_HIGH_SIDE;
        } else {
            v = Verdict.HEALTHY;
        }
        return new Result(v, running.size(), idleRpm, topRpm, idleIcp, topIcp, idleIpr, topIpr, jitter);
    }

    static String advice(Verdict v) {
        switch (v) {
            case HEALTHY:
                return "The IPR sits in the normal range at idle and pressure follows RPM. The high-pressure "
                        + "oil system looks healthy. If the truck still runs rough, look at injectors, the "
                        + "under-valve-cover harness, or fuel pressure.";
            case IPR_WORKING_HARD:
                return "The computer is driving the IPR hard to hold pressure. Usual causes: a high-pressure "
                        + "oil leak, a worn pump, low engine oil, or an IPR stuck open. Check the oil level "
                        + "first, then the IPR, then have the high-pressure oil system air-tested.";
            case IPR_HIGH_SIDE:
                return "IPR is above the usual 15-30% at idle. Not a failure on its own, but it often comes "
                        + "before a leak or a weak pump. Check the oil level and run this check again warm.";
            case PRESSURE_NOT_FOLLOWING:
                return "The IPR asked for more as RPM rose, but pressure barely moved. That points to a "
                        + "high-pressure oil leak or a weak pump. Low oil can do it too.";
            case IPR_BARELY_DRIVEN:
                return "The IPR is barely driven while the engine runs. Either the valve is stuck closed "
                        + "(pressure higher than expected, like code P1210) or the ICP sensor reads high and "
                        + "the computer backs off. Do the ICP unplug test: key off, unplug the ICP sensor, "
                        + "start and rev. Runs better unplugged = bad sensor or wiring. No change = suspect the IPR.";
            case ICP_JUMPY:
                return "Pressure jumps around while the IPR stays steady. Real pressure can't swing that fast, "
                        + "so suspect the ICP sensor or its connector. Look for oil inside the connector, then "
                        + "do the ICP unplug test.";
            default:
                return "";
        }
    }

    private static final double NaN = Double.NaN;

    private static double median(List<Sample> list, int field) {
        List<Double> v = new ArrayList<>();
        for (Sample s : list) v.add(field == 0 ? s.rpm : field == 1 ? s.icpPsi : s.iprPercent);
        return medianOf(v);
    }

    static double medianOf(List<Double> v) {
        if (v.isEmpty()) return NaN;
        List<Double> c = new ArrayList<>(v);
        Collections.sort(c);
        int n = c.size();
        return n % 2 == 1 ? c.get(n / 2) : (c.get(n / 2 - 1) + c.get(n / 2)) / 2.0;
    }

    /** Median step-to-step ICP change, as a percent of median ICP. Real pressure moves smoothly. */
    private static double icpJitterPercent(List<Sample> inOrder) {
        List<Double> steps = new ArrayList<>(), icp = new ArrayList<>();
        for (int i = 0; i < inOrder.size(); i++) {
            icp.add(inOrder.get(i).icpPsi);
            if (i > 0) steps.add(Math.abs(inOrder.get(i).icpPsi - inOrder.get(i - 1).icpPsi));
        }
        double mid = medianOf(icp);
        if (!(mid > 0)) return 0;
        return medianOf(steps) / mid * 100.0;
    }

    /** Median step-to-step IPR change in points. */
    private static double iprStepMedian(List<Sample> inOrder) {
        List<Double> steps = new ArrayList<>();
        for (int i = 1; i < inOrder.size(); i++) {
            steps.add(Math.abs(inOrder.get(i).iprPercent - inOrder.get(i - 1).iprPercent));
        }
        return steps.isEmpty() ? 0 : medianOf(steps);
    }
}
