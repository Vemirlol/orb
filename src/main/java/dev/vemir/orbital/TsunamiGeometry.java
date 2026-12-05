/*
 * Ported from Orbital Laser (MIT License, Copyright (c) 2026 Stink-O).
 * Original source: mod/src/strike/tsunami.rs
 * This class preserves the source wave model; it does not itself render or edit terrain.
 */
package dev.vemir.orbital;

public final class TsunamiGeometry {
    public static final double LENGTH = 42.0;
    public static final double TARGET_TIME = 9.0;
    public static final double SPEED = 100.0;
    public static final double CURVE = 1.07e-5;
    public static final double SEA_LEVEL = 100.0;
    public static final double AMPLITUDE = 420.0;
    public static final double FACE_WIDTH = 105.0;
    public static final double HOLD = 6.5;
    public static final double DRAIN = 14.0;
    public static final double LOW = 0.15;
    public static final double HALF_WIDTH = 345.0;
    public static final double UPSTREAM = 300.0;

    private final double tx, ty, tz;
    private final double mx, mz, nx, nz;
    private final double playerDistance;
    private final double sendDistance;
    private final double seedOffset;

    public TsunamiGeometry(double targetX, double targetY, double targetZ,
                           double playerX, double playerZ, float shaderSeed) {
        this(targetX, targetY, targetZ, targetX + 0.5, targetZ + 0.5, playerX, playerZ, shaderSeed);
    }

    public TsunamiGeometry(double targetX, double targetY, double targetZ,
                           double aimX, double aimZ, double playerX, double playerZ, float shaderSeed) {
        this.tx = targetX + 0.5;
        this.ty = targetY + 1.0;
        this.tz = targetZ + 0.5;
        double angle = Math.atan2(playerZ - aimZ, playerX - aimX);
        this.mx = Math.cos(angle);
        this.mz = Math.sin(angle);
        this.nx = -mz;
        this.nz = mx;
        this.playerDistance = Math.hypot(playerX - tx, playerZ - tz);
        this.sendDistance = Math.min(playerDistance + 160.0, 720.0);
        double v = shaderSeed * 0.618034;
        this.seedOffset = (v - Math.floor(v)) * 40.0;
    }

    public static double smooth(double a, double b, double x) {
        double u = clamp((x - a) / (b - a), 0.0, 1.0);
        return u * u * (3.0 - 2.0 * u);
    }

    public static double tau(double s) {
        double sp = Math.max(s, 0.0);
        return s / SPEED + CURVE * sp * sp;
    }

    public static double velocity(double s) {
        return 1.0 / (1.0 / SPEED + 2.0 * CURVE * Math.max(s, 0.0));
    }

    public double[] localCoordinates(double x, double z) {
        double dx = x - tx, dz = z - tz;
        return new double[] { dx * mx + dz * mz, dx * nx + dz * nz };
    }

    private double lag(double s, double u) {
        return 3.0e-7 * u * u
            + (0.34 * Math.sin(u * 0.0043 + seedOffset + s * 0.0011)
            + 0.13 * Math.sin(u * 0.0127 + seedOffset * 1.7 - s * 0.0023)
            + 0.05 * Math.sin(u * 0.0331 + seedOffset * 0.6 + s * 0.0041))
            * smooth(-650.0, -150.0, s);
    }

    public double arrival(double s, double u) {
        return TARGET_TIME + tau(s) + lag(s, u);
    }

    public double envelope(double s, double u) {
        double up = 0.22 + 0.78 * (s > -380.0 ? 1.0
            : smooth(-950.0, -600.0, s
                + 20.0 * Math.sin(u * 0.0031 + seedOffset * 2.1)
                + 12.0 * Math.sin(u * 0.0083 + seedOffset * 0.7)));
        double decay = 1.0 - 0.345 * smooth(-640.0, -40.0, s);
        double run = 1.0 - 0.13 * smooth(0.0, sendDistance, s);
        double end = 1.0 - smooth(sendDistance - 80.0, sendDistance + 30.0, s);
        double lateral = 1.0 - smooth(1900.0, 3300.0, Math.abs(u));
        double lump = 1.0
            + 0.028 * Math.sin(u * 0.0063 + seedOffset * 1.7 + s * 0.0016)
            + 0.024 * Math.sin(u * 0.0171 + seedOffset * 0.9 - s * 0.0031)
            + 0.016 * Math.sin(u * 0.0419 + seedOffset * 2.3 + s * 0.0047);
        return up * decay * run * end * lateral * lump;
    }

    public double drained(double time, double s) {
        double t0 = TARGET_TIME + tau(playerDistance)
            + FACE_WIDTH / velocity(playerDistance) + HOLD
            + 0.0016 * (s - playerDistance);
        return clamp((time - t0) / DRAIN, 0.0, 1.0);
    }

    public static double fall(double level, double x) {
        if (x <= 0.0) return level;
        double e = smooth(0.0, 0.42, x);
        return level + (12.0 - 118.0 * x * x - level) * e;
    }

    public static double profile(double elapsed, double s) {
        if (elapsed <= 0.0) return 0.0;
        double riseTime = FACE_WIDTH / velocity(s);
        double ratio = clamp(elapsed / riseTime, 0.0, 1.0);
        return Math.pow(ratio, 1.7) * (1.0 - LOW * smooth(riseTime, riseTime * 3.0, elapsed));
    }

    public double peak(double s, double u) {
        return AMPLITUDE * envelope(s, u) - SEA_LEVEL;
    }

    /** Returns surface height above target ground, or NaN when no water is present. */
    public double surfaceLevel(double s, double u, double time) {
        double env = envelope(s, u);
        if (env < 0.03) return Double.NaN;
        double p = profile(time - arrival(s, u), s);
        double drain = drained(time, s);
        if (p <= 0.0 || drain >= 1.0) return Double.NaN;
        return fall(AMPLITUDE * env * p - SEA_LEVEL, drain);
    }

    public static double front(double time) {
        double tt = time - TARGET_TIME;
        if (tt < 0.0) return tt * SPEED;
        double b = 1.0 / SPEED;
        return (-b + Math.sqrt(b * b + 4.0 * CURVE * tt)) / (2.0 * CURVE);
    }

    public double playerArrival() {
        return arrival(playerDistance, 0.0);
    }

    /** Time when the wave first reaches the player's eye; NaN if the crest never rises that high. */
    public double playerEyeImpactTime(double playerFeetY) {
        double s = playerDistance, u = 0.0;
        double a = arrival(s, u);
        double want = playerFeetY + 1.62 - ty;
        double lo = a;
        double hi = a + FACE_WIDTH / velocity(s) + HOLD;
        double atHi = surfaceLevel(s, u, hi);
        if (Double.isNaN(atHi) || atHi < want) return Double.NaN;
        for (int i = 0; i < 24; i++) {
            double mid = 0.5 * (lo + hi);
            double lv = surfaceLevel(s, u, mid);
            if (!Double.isNaN(lv) && lv >= want) hi = mid;
            else lo = mid;
        }
        return hi;
    }

    public double worldX(double s, double u) { return tx + mx * s + nx * u; }
    public double worldZ(double s, double u) { return tz + mz * s + nz * u; }

    public double getPlayerDistance() { return playerDistance; }
    public double getSendDistance() { return sendDistance; }
    public double targetX() { return tx; }
    public double targetY() { return ty; }
    public double targetZ() { return tz; }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
