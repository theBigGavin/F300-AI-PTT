package com.f300.aiptt.piperstream;

/**
 * Pure-Java thermal admission policy with configurable thresholds and hysteresis.
 *
 * <p>NORMAL/WARM keep the streaming candidate enabled. HOT routes new work to the
 * existing whole-sentence fallback. CRITICAL stops the candidate before the next
 * utterance or between decoder chunks. Sensor validity and actual heat-soak limits
 * still need device-specific validation before production use.
 */
public final class ThermalGovernor {
    public enum Level { NORMAL, WARM, HOT, CRITICAL }
    public enum Action { ALLOW, FALLBACK, ABORT }

    public static final class Reading {
        public final double cpuC;
        public final double batteryC;
        public final boolean valid;

        private Reading(double cpuC, double batteryC, boolean valid) {
            this.cpuC = cpuC;
            this.batteryC = batteryC;
            this.valid = valid;
        }

        public static Reading valid(double cpuC, double batteryC) {
            return new Reading(cpuC, batteryC, Double.isFinite(cpuC) && Double.isFinite(batteryC));
        }

        public static Reading invalid() {
            return new Reading(Double.NaN, Double.NaN, false);
        }
    }

    public static final class Thresholds {
        public final double warmCpuC;
        public final double hotCpuC;
        public final double criticalCpuC;
        public final double warmBatteryC;
        public final double hotBatteryC;
        public final double criticalBatteryC;
        public final double cpuHysteresisC;
        public final double batteryHysteresisC;

        public Thresholds(double warmCpuC, double hotCpuC, double criticalCpuC,
                          double warmBatteryC, double hotBatteryC, double criticalBatteryC,
                          double cpuHysteresisC, double batteryHysteresisC) {
            if (!(warmCpuC < hotCpuC && hotCpuC < criticalCpuC)) {
                throw new IllegalArgumentException("CPU thresholds must be strictly increasing");
            }
            if (!(warmBatteryC < hotBatteryC && hotBatteryC < criticalBatteryC)) {
                throw new IllegalArgumentException("battery thresholds must be strictly increasing");
            }
            if (cpuHysteresisC < 0 || batteryHysteresisC < 0) {
                throw new IllegalArgumentException("hysteresis must be non-negative");
            }
            this.warmCpuC = warmCpuC;
            this.hotCpuC = hotCpuC;
            this.criticalCpuC = criticalCpuC;
            this.warmBatteryC = warmBatteryC;
            this.hotBatteryC = hotBatteryC;
            this.criticalBatteryC = criticalBatteryC;
            this.cpuHysteresisC = cpuHysteresisC;
            this.batteryHysteresisC = batteryHysteresisC;
        }

        public static Thresholds defaults() {
            return new Thresholds(70.0, 78.0, 85.0, 40.0, 43.0, 46.0, 5.0, 2.0);
        }
    }

    private final Thresholds thresholds;
    private Level level = Level.NORMAL;

    public ThermalGovernor() {
        this(Thresholds.defaults());
    }

    public ThermalGovernor(Thresholds thresholds) {
        if (thresholds == null) throw new IllegalArgumentException("thresholds must not be null");
        this.thresholds = thresholds;
    }

    public synchronized Level observe(Reading reading) {
        if (reading == null || !reading.valid) return level;
        final Level raw = rawLevel(reading);
        if (raw.ordinal() > level.ordinal()) {
            level = raw;
        } else {
            while (level.ordinal() > raw.ordinal() && canDowngrade(level, reading)) {
                level = Level.values()[level.ordinal() - 1];
            }
        }
        return level;
    }

    public static Action actionFor(Level level) {
        switch (level) {
            case NORMAL:
            case WARM:
                return Action.ALLOW;
            case HOT:
                return Action.FALLBACK;
            case CRITICAL:
            default:
                return Action.ABORT;
        }
    }

    public synchronized Level current() {
        return level;
    }

    private Level rawLevel(Reading r) {
        if (r.cpuC >= thresholds.criticalCpuC || r.batteryC >= thresholds.criticalBatteryC) return Level.CRITICAL;
        if (r.cpuC >= thresholds.hotCpuC || r.batteryC >= thresholds.hotBatteryC) return Level.HOT;
        if (r.cpuC >= thresholds.warmCpuC || r.batteryC >= thresholds.warmBatteryC) return Level.WARM;
        return Level.NORMAL;
    }

    private boolean canDowngrade(Level current, Reading r) {
        switch (current) {
            case CRITICAL:
                return r.cpuC < thresholds.criticalCpuC - thresholds.cpuHysteresisC
                        && r.batteryC < thresholds.criticalBatteryC - thresholds.batteryHysteresisC;
            case HOT:
                return r.cpuC < thresholds.hotCpuC - thresholds.cpuHysteresisC
                        && r.batteryC < thresholds.hotBatteryC - thresholds.batteryHysteresisC;
            case WARM:
                return r.cpuC < thresholds.warmCpuC - thresholds.cpuHysteresisC
                        && r.batteryC < thresholds.warmBatteryC - thresholds.batteryHysteresisC;
            case NORMAL:
            default:
                return false;
        }
    }
}
