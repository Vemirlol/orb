package dev.vemir.orbital.client.geometry;

/** Source timing and intensity curves for the Crystal Bloom detonation fronts. */
public final class CrystalBloomShockwave {
    public static final double START_TIME = 22.0;
    public static final double GROUND_SPEED = 170.0;
    public static final double GROUND_END_TIME = 31.0;
    public static final double DOME_END_TIME = 28.0;

    private CrystalBloomShockwave() {}

    /** Exact source WGSL ground-front radius, with its late speed falloff. */
    public static double groundRadius(double eventTime) {
        double dt = eventTime - START_TIME;
        if (dt <= 0.0) return 0.0;
        double falloff = clamp(dt / 2.5, 0.0, 1.0);
        return GROUND_SPEED * dt * (1.0 - 0.18 * falloff);
    }

    /** Exact Gaussian ground-front envelope, including the source's exponential fade. */
    public static double groundIntensity(double eventTime, double radius) {
        double dt = eventTime - START_TIME;
        if (dt <= 0.0) return 0.0;
        double front = groundRadius(eventTime);
        double gaussian = Math.exp(-square((radius - front) / 5.0));
        return gaussian * Math.exp(-dt * 1.4) * 1.3;
    }

    /** Radius of the original spherical shock dome around the elevated heart. */
    public static double domeRadius(double eventTime) {
        double dt = eventTime - START_TIME;
        if (dt <= 0.0) return 40.0;
        return 40.0 + 260.0 * (1.0 - Math.exp(-dt * 1.4));
    }

    /** Width in screen-space pixels/units used by the original dome limb. */
    public static double domeWidth(double eventTime, double rayDistance) {
        double dt = Math.max(0.0, eventTime - START_TIME);
        return Math.max(6.0 + 10.0 * dt, Math.max(rayDistance, 1.0) * 0.002);
    }

    public static double domeLimb(double eventTime, double rayDistance, double distanceToShell) {
        double width = domeWidth(eventTime, rayDistance);
        return Math.exp(-square((distanceToShell - domeRadius(eventTime)) / width));
    }

    private static double square(double value) { return value * value; }
    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
