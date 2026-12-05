/*
 * Source timing port from Orbital Laser (MIT, Copyright (c) 2026 Stink-O).
 * Original source: mod/src/strike.rs (MS_* and ms_sweep/ms_when/ms_axis).
 */
package dev.vemir.orbital;

public final class MothershipTimeline {
    public static final double SHIP_HEIGHT = 420.0;
    public static final double ARRIVAL = 3.0;
    public static final double BEAM_HIT = 8.2;
    public static final double SWEEP_START = 10.0;
    public static final double SWEEP_END = 19.0;
    public static final double BEAM_CUTOFF = 20.0;
    public static final double DEPARTURE = 23.0;
    public static final double END = 32.0;
    public static final double TRENCH_LENGTH = 100.0;

    private MothershipTimeline() {}

    public static double sweepFraction(double time) {
        double s = clamp((time - SWEEP_START) / (SWEEP_END - SWEEP_START), 0.0, 1.0);
        return s * s * (3.0 - 2.0 * s);
    }

    /** Inverse of the smoothstep sweep: when the beam reaches a fraction of the trench. */
    public static double timeAtSweepFraction(double fraction) {
        double u = clamp(fraction, 0.0, 1.0);
        double s = 0.5 - Math.sin(Math.asin(1.0 - 2.0 * u) / 3.0);
        return SWEEP_START + (SWEEP_END - SWEEP_START) * s;
    }

    /** Direction of the trench: exactly opposite the player's bearing from the target. */
    public static double[] beamAxis(double targetX, double targetZ, double playerX, double playerZ) {
        double wing = Math.atan2(playerZ - targetZ, playerX - targetX);
        return new double[] {-Math.cos(wing), -Math.sin(wing)};
    }

    public static double[] beamPoint(double targetX, double targetZ,
                                     double playerX, double playerZ, double time) {
        double[] axis = beamAxis(targetX, targetZ, playerX, playerZ);
        double distance = sweepFraction(time) * TRENCH_LENGTH;
        return new double[] {targetX + axis[0] * distance, targetZ + axis[1] * distance};
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
