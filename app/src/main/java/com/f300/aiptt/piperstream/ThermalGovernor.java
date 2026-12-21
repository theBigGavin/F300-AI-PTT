package com.f300.aiptt.piperstream;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java thermal admission policy with configurable thresholds and hysteresis.
 *
 * <p>NORMAL/WARM keep the candidate enabled. HOT routes new work to the existing
 * whole-sentence fallback. CRITICAL stops the candidate before the next utterance or at
 * the next cooperative boundary.
 *
 * <p>P3 defaults are calibrated for the DOSMONO T2 (API 24) real sensor scale. Although
 * cpu/gpu-thmzone advertise kernel passive trips at 70/85 C and critical at 110 C, the
 * readable cpu-thmzone never approached them. Real 104-reply TTS soaks rejected two lower
 * ladders (47/48/49 and 50.0/50.5/50.9 C). A third ladder at 50.5/51.0/51.5 C was also
 * rejected as a global "never interrupt normal TTS" limit: once the watchdog observed the
 * whole soak, normal production OfflineTts fallback for long digit strings drove raw CPU to
 * 54.272 C and the 4 Hz EWMA to 54.006 C, far above every earlier cold-start estimate.
 * The calibrated ladder is therefore kept at WARM 50.5 / HOT 51.0 / CRITICAL 51.5 C with
 * 0.3 C CPU hysteresis, but its contract is explicitly candidate admission protection:
 *   - WARM allows candidate work and only records the transition;
 *   - HOT routes new requests to the existing production fallback without aborting audio;
 *   - CRITICAL aborts an active experimental candidate synthesis and routes new requests to
 *     the production fallback. If no candidate PCM reached the consumer yet, the same
 *     utterance is seamlessly served by the production fallback instead of surfacing a
 *     thermal error. The baseline OfflineTts fallback is never aborted by the governor,
 *     because it is the hottest normal workload and is not experimental streaming.
 * PiperStreamingHost feeds a 4 Hz asymmetric EWMA so the quantized sensor's single-sample
 * jumps do not cause admission chatter. The battery ladder stays at generic 40/43/46 C;
 * T2's battery sensor read a constant 20 C even under stress and is not treated as evidence
 * for CPU thermal state.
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
            return new Thresholds(50.5, 51.0, 51.5, 40.0, 43.0, 46.0, 0.3, 2.0);
        }
    }

    /** One real state transition, retained for thermal calibration evidence. */
    public static final class Transition {
        public final long atMs;
        public final Level from;
        public final Level to;
        public final double cpuC;
        public final double batteryC;

        Transition(long atMs, Level from, Level to, double cpuC, double batteryC) {
            this.atMs = atMs;
            this.from = from;
            this.to = to;
            this.cpuC = cpuC;
            this.batteryC = batteryC;
        }
    }

    private final Thresholds thresholds;
    private final ArrayDeque<Transition> transitions = new ArrayDeque<>();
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
        final Level previous = level;
        final Level raw = rawLevel(reading);
        if (raw.ordinal() > level.ordinal()) {
            level = raw;
        } else {
            while (level.ordinal() > raw.ordinal() && canDowngrade(level, reading)) {
                level = Level.values()[level.ordinal() - 1];
            }
        }
        if (level != previous) {
            if (transitions.size() >= 256) transitions.removeFirst();
            transitions.addLast(new Transition(System.nanoTime() / 1_000_000L, previous, level,
                    reading.cpuC, reading.batteryC));
        }
        return level;
    }

    public synchronized List<Transition> transitions() {
        return new ArrayList<>(transitions);
    }

    public synchronized void clearTransitions() {
        transitions.clear();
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
