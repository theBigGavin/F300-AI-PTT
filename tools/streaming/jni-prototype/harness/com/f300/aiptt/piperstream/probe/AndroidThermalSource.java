package com.f300.aiptt.piperstream.probe;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

import com.f300.aiptt.piperstream.PiperStreamingController;
import com.f300.aiptt.piperstream.ThermalGovernor;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/**
 * Reads the T2 cpu-thmzone and sticky battery temperature. This is a prototype
 * sensor adapter only; production should additionally use platform thermal APIs
 * where available and validate thresholds on the target hardware.
 */
public final class AndroidThermalSource implements PiperStreamingController.ThermalSource {
    private final Context context;

    public AndroidThermalSource(Context context) {
        this.context = context.getApplicationContext();
    }

    @Override
    public ThermalGovernor.Reading read() {
        final double cpuC = readCpuC();
        final double batteryC = readBatteryC();
        if (!Double.isFinite(cpuC) || !Double.isFinite(batteryC)) return ThermalGovernor.Reading.invalid();
        return ThermalGovernor.Reading.valid(cpuC, batteryC);
    }

    public String describe() {
        final ThermalGovernor.Reading r = read();
        if (!r.valid) return "invalid";
        return String.format(java.util.Locale.US, "cpuC=%.3f,batteryC=%.3f", r.cpuC, r.batteryC);
    }

    private double readCpuC() {
        final File thermal = new File("/sys/class/thermal");
        final File[] zones = thermal.listFiles();
        if (zones == null) return Double.NaN;
        for (File zone : zones) {
            if (!zone.getName().startsWith("thermal_zone")) continue;
            final String type = firstLine(new File(zone, "type"));
            if (type == null || !type.toLowerCase(java.util.Locale.US).contains("cpu")) continue;
            final String raw = firstLine(new File(zone, "temp"));
            if (raw == null) return Double.NaN;
            try {
                double value = Double.parseDouble(raw.trim());
                if (value > 1000.0) value /= 1000.0;
                return value;
            } catch (NumberFormatException ignored) {
                return Double.NaN;
            }
        }
        return Double.NaN;
    }

    private double readBatteryC() {
        final Intent battery = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery == null) return Double.NaN;
        final int tenths = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
        if (tenths == Integer.MIN_VALUE) return Double.NaN;
        return tenths / 10.0;
    }

    private static String firstLine(File file) {
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            return reader.readLine();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
