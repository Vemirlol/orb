/*
 * Source timeline port from Orbital Laser (MIT, Copyright (c) 2026 Stink-O).
 * Original source: mod/src/strike.rs (DF_* constants and df_reach).
 */
package dev.vemir.orbital;

public final class DownfallTimeline {
    public static final double MOTHERSHIP_ARRIVE = 3.0;
    public static final double CHARGE_CUT = 6.8;
    public static final double TURN_START = 7.2;
    public static final double TURN_END = 13.2;
    public static final double BATTERY_FIRE_START = 8.4;
    public static final double BATTERY_FIRE_END = 10.8;
    public static final double METEOR_SPLIT = 11.0;
    public static final double SHIP_ROCKED = 15.4;
    public static final double FALL_START = 17.0;
    public static final double STERN_IMPACT = 30.0;
    public static final double SLIDE_DURATION = 2.6;
    public static final double BLACK_HOLE_OPEN = 40.0;
    public static final double BLACK_HOLE_LIFE = 15.0;
    public static final double STERN_PIVOT = -480.0;
    public static final double METEOR_SPEED = 260.0;
    public static final double METEOR_APPROACH = 1150.0;
    public static final double MIN_REST_AHEAD_OF_TARGET = 40.0;
    public static final double MIN_REST_AWAY_FROM_PLAYER = 360.0;

    private DownfallTimeline() {}

    /** The wreck's stern rests far enough beyond the target and away from the player. */
    public static double sternRestDistance(double playerDistanceFromTarget) {
        return Math.max(MIN_REST_AHEAD_OF_TARGET,
            MIN_REST_AWAY_FROM_PLAYER - playerDistanceFromTarget);
    }

    public static double turnFraction(double time) {
        double t = clamp((time - TURN_START) / (TURN_END - TURN_START), 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    public static boolean isFalling(double time) {
        return time >= FALL_START && time <= STERN_IMPACT;
    }

    public static boolean blackHoleIsOpen(double time) {
        return time >= BLACK_HOLE_OPEN && time < BLACK_HOLE_OPEN + BLACK_HOLE_LIFE;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
