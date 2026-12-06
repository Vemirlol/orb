/*
 * Ported from Orbital Laser (MIT License, Copyright (c) 2026 Stink-O).
 * Original source: mod/src/strike/crystal.rs (cb_place / cb_family).
 * This class preserves the deterministic spire layout used by the original event.
 */
package dev.vemir.orbital;

import java.util.ArrayList;
import java.util.List;

public final class CrystalBloomGeometry {
    public static final int SPIRE_COUNT = 46;
    public static final double FIELD_RADIUS = 150.0;
    public static final double BLOOM_START = 7.6;
    public static final double BLOOM_SPEED = 4.6;
    private static final double TAU = Math.PI * 2.0;

    // body, skin, bands, heart; order: violet, magenta, rose, ice, cyan, deep blue.
    public static final String[][] FAMILIES = {
        {"minecraft:amethyst_block", "minecraft:purple_stained_glass", "minecraft:magenta_stained_glass", "minecraft:pearlescent_froglight"},
        {"minecraft:amethyst_block", "minecraft:magenta_stained_glass", "minecraft:pink_stained_glass", "minecraft:pearlescent_froglight"},
        {"minecraft:calcite", "minecraft:pink_stained_glass", "minecraft:magenta_stained_glass", "minecraft:pearlescent_froglight"},
        {"minecraft:quartz_block", "minecraft:white_stained_glass", "minecraft:light_blue_stained_glass", "minecraft:sea_lantern"},
        {"minecraft:packed_ice", "minecraft:light_blue_stained_glass", "minecraft:cyan_stained_glass", "minecraft:sea_lantern"},
        {"minecraft:blue_ice", "minecraft:blue_stained_glass", "minecraft:light_blue_stained_glass", "minecraft:sea_lantern"}
    };

    private CrystalBloomGeometry() {}

    public record Spire(int index, double x, double z, double startsAt, double height) {
        public double radiusFromTarget() { return Math.hypot(x, z); }
    }

    public static List<Spire> layout(int seed) {
        List<Spire> out = new ArrayList<>(SPIRE_COUNT);
        for (int i = 0; i < SPIRE_COUNT; i++) out.add(place(i, seed));
        return List.copyOf(out);
    }

    public static Spire place(int i, int seed) {
        if (i < 0 || i >= SPIRE_COUNT) throw new IllegalArgumentException("spire index must be 0..45");
        if (i < 5) {
            double a = mh(0, seed, 1) * TAU + i * 2.39996 + (mh(i, seed, 2) - 0.5) * 0.5;
            double r = 20.0 + 24.0 * mh(i, seed, 3);
            double t = 3.5 + i * 0.62 + (mh(i, seed, 4) - 0.5) * 0.12;
            return new Spire(i, Math.cos(a) * r, Math.sin(a) * r, t,
                170.0 + 80.0 * mh(i, seed, 5));
        }
        if (i == 5) {
            return new Spire(i, (mh(i, seed, 3) - 0.5) * 4.0,
                (mh(i, seed, 4) - 0.5) * 4.0, 3.5 + 5.0 * 0.62 + 0.1, 330.0);
        }

        int c = (i - 6) / 4;
        int j = (i - 6) % 4;
        double fc = c;
        double ac = mh(7, seed, 6) * TAU + fc * 2.39996 + (mh(c, seed, 7) - 0.5) * 0.4;
        double baseRadius = c < 2
            ? 26.0 + 88.0 * Math.sqrt((fc + 0.5) / 10.0)
            : 34.0 + 108.0 * Math.sqrt((fc + 0.5) / 10.0);
        double rc = baseRadius + (mh(c, seed, 8) - 0.5) * 16.0;
        double x = Math.cos(ac) * rc;
        double z = Math.sin(ac) * rc;
        if (j > 0) {
            double aj = ac + (j - 2.0) * 1.9 + (mh(i, seed, 9) - 0.5) * 1.2;
            double dj = 7.0 + 11.0 * mh(i, seed, 10);
            x += Math.cos(aj) * dj;
            z += Math.sin(aj) * dj;
        }
        double r = Math.hypot(x, z);
        double big = j == 0 ? 0.75 + 0.25 * mh(i, seed, 11)
            : 0.25 + 0.45 * mh(i, seed, 11);
        double h = (36.0 + 230.0 * big * big)
            * (1.0 - 0.45 * clamp(r / FIELD_RADIUS, 0.0, 1.0));
        double t = BLOOM_START + BLOOM_SPEED * clamp(r / FIELD_RADIUS, 0.0, 1.0)
            + 0.35 * mh(i, seed, 12) + 0.12 * j;
        return new Spire(i, x, z, t, h);
    }

    /** Exact unsigned 32-bit PCG hash and mh random stream used by the source model. */
    private static int pcg(int x) {
        int s = x * 747796405 + (int) 2891336453L;
        int shift = (s >>> 28) + 4;
        int w = ((s >>> shift) ^ s) * 277803737;
        return (w >>> 22) ^ w;
    }

    private static double mh(int i, int seed, int k) {
        return Integer.toUnsignedLong(pcg(i ^ pcg(seed ^ pcg(k)))) / 4294967296.0;
    }

    /** Exact shape and hue parameters from the original cb_form / cb_hue functions. */
    public record SpireForm(double radius, double lean, double heading, double rotation, double hue, double apexX, double apexZ, double tipVariation) {}

    public record Growth(double heightFraction, double shudder) {}

    public static SpireForm form(int i, int seed) {
        if (i < 0 || i >= SPIRE_COUNT) throw new IllegalArgumentException("spire index must be 0..45");
        Spire p = place(i, seed);
        double out = Math.atan2(p.z(), p.x());
        double radius;
        double lean;
        double heading;
        if (i == 5) {
            radius = 30.0;
            lean = 0.035;
            heading = mh(i, seed, 13) * TAU;
        } else {
            radius = 5.0 + p.height() * 0.08 + 3.0 * mh(i, seed, 15);
            lean = 0.14 + 0.36 * mh(i, seed, 16);
            heading = out + (mh(i, seed, 17) - 0.5) * 1.3;
            if (i < 5) {
                radius = 19.0 + 6.0 * mh(i, seed, 15);
                lean = 0.08 + 0.14 * mh(i, seed, 16);
            } else if ((i - 6) % 4 > 0) {
                Spire cluster = place(6 + ((i - 6) / 4) * 4, seed);
                heading = Math.atan2(p.z() - cluster.z(), p.x() - cluster.x())
                    + (mh(i, seed, 17) - 0.5) * 0.7;
                lean = 0.3 + 0.45 * mh(i, seed, 16);
            }
        }
        double hue = (0.13 * i + mh(i, seed, 23) * 0.18 + out / TAU * 0.6);
        hue -= Math.floor(hue);
        return new SpireForm(radius, lean, heading, mh(i, seed, 14) * TAU, hue,
            (mh(i, seed, 21) - 0.5) * 0.7, (mh(i, seed, 22) - 0.5) * 0.7, mh(i, seed, 24));
    }

    /** Source-equivalent cb_grow: the first six shards catch/strain/surge; the rest bloom in three pushes. */
    public static Growth growth(int i, double elapsed, double height) {
        if (elapsed <= 0.0) return new Growth(0.0, 0.0);
        if (i < 6) {
            double g;
            if (elapsed < 0.1) g = 0.06 * ease(elapsed / 0.1);
            else if (elapsed < 0.34) g = mix(0.06, 0.068, (elapsed - 0.1) / 0.24);
            else if (elapsed < 0.42) g = mix(0.068, 0.1, ease((elapsed - 0.34) / 0.08));
            else if (elapsed < 0.66) g = mix(0.1, 0.108, (elapsed - 0.42) / 0.24);
            else if (elapsed < 0.74) g = mix(0.108, 0.14, ease((elapsed - 0.66) / 0.08));
            else if (elapsed < 0.9) g = 0.14 - 0.006 * smoothstep(0.74, 0.9, elapsed);
            else {
                double x = (elapsed - 0.9) / 1.5;
                if (x < 1.0) g = mix(0.134, 1.03, 1.0 - Math.pow(1.0 - x, 2.6));
                else {
                    double y = clamp((x - 1.0) * 1.5, 0.0, 1.0);
                    g = mix(1.03, 1.0, y * y * (3.0 - 2.0 * y));
                }
            }
            double strain = smoothstep(0.75, 0.9, elapsed) * (elapsed < 0.9 ? 1.0 : 0.0);
            double shudder = (elapsed < 0.9 ? 0.25 : 0.0)
                + jolt(elapsed, 0.0, 9.0) * 1.6
                + jolt(elapsed, 0.34, 10.0) * 1.2
                + jolt(elapsed, 0.66, 10.0) * 1.3
                + strain * 1.4 + jolt(elapsed, 0.9, 3.0) * 2.4;
            return new Growth(g, shudder);
        }
        double d = 1.3 + 2.2 * clamp(height / 260.0, 0.0, 1.0);
        double x = elapsed / d;
        double g = 0.3 * ease(x / 0.12)
            + 0.4 * ease((x - 0.18) / 0.3)
            + 0.3 * ease((x - 0.55) / 0.45);
        double shudder = (0.5 * jolt(elapsed, 0.0, 8.0)
            + 0.3 * jolt(elapsed, 0.18 * d, 9.0)
            + 0.2 * jolt(elapsed, 0.55 * d, 9.0)) * (0.5 + height / 120.0);
        return new Growth(g, shudder);
    }

    private static double ease(double x) {
        double y = 1.0 - clamp(x, 0.0, 1.0);
        return 1.0 - y * y * y;
    }

    private static double jolt(double time, double at, double rate) {
        return time > at ? Math.exp(-(time - at) * rate) : 0.0;
    }

    private static double smoothstep(double a, double b, double x) {
        double t = clamp((x - a) / (b - a), 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    private static double mix(double a, double b, double t) {
        return a + (b - a) * t;
    }

    /** Public source hash/noise helpers used by the server-side crater builder. */
    public static double terrainNoise(double x, double z, double scale, int seed) {
        return noise(x, z, scale, seed);
    }

    public static double terrainRandom(int i, int seed, int stream) {
        return mh(i, seed, stream);
    }

    public static double wellRadius(double directionX, double directionZ, int seed) {
        return 10.0 * (1.0 + 0.2
            * (noise(directionX * 60.0 + 1000.0, directionZ * 60.0 + 1000.0, 9.0, seed ^ 0x504) * 2.0 - 1.0));
    }

    /**
     * Source-equivalent Crystal Bloom crater depth (mod/src/strike/crystal.rs: cb_depth/cb_well_r).
     * Returns blocks below the target's ground; the central well reaches the supplied bedrock depth.
     */
    public static int depth(double dx, double dz, int seed, int bottom) {
        double r = Math.hypot(dx, dz);
        if (r > 88.0 * 1.12) return 0;

        double ca = dx / Math.max(r, 1.0e-6);
        double sa = dz / Math.max(r, 1.0e-6);
        if (r < wellRadius(ca, sa, seed)) return Math.max(0, bottom);

        double edge = 88.0 * (1.0
            + 0.08 * (noise(ca * 300.0 + 1000.0, sa * 300.0 + 1000.0, 70.0, seed ^ 0x501) * 2.0 - 1.0)
            + 0.03 * (noise(ca * 300.0 + 1000.0, sa * 300.0 + 1000.0, 20.0, seed ^ 0x502) * 2.0 - 1.0));
        if (r >= edge) return 0;

        double u = r / edge;
        double d = 28.0 * Math.pow(1.0 - u * u, 0.75)
            + 2.5 * (noise(dx, dz, 14.0, seed ^ 0x503) - 0.5);
        return Math.max(0, Math.min(Math.max(0, bottom), (int) Math.round(d)));
    }

    public static final int CRACK_COUNT = 9;
    public static final double CRACK_START_RADIUS = 88.0 * 0.85;
    public static final double CRACK_MAX_RADIUS = 205.0;

    /** Original cb_crack: deterministic heading and end radius for one of nine fissures. */
    public record Fissure(double heading, double length) {}

    public static Fissure fissure(int index, int seed) {
        if (index < 0 || index >= CRACK_COUNT) throw new IllegalArgumentException("fissure index must be 0..8");
        double heading = (index + 0.7 * mh(index, seed, 31)) * TAU / CRACK_COUNT
            + mh(99, seed, 32) * TAU;
        double length = 88.0 + 50.0 + (CRACK_MAX_RADIUS - 88.0 - 50.0) * mh(index, seed, 33);
        return new Fissure(heading, length);
    }

    /** Original cb_crack_a: the fissure wanders in two superimposed sine waves. */
    public static double fissureAngle(int index, double radius, int seed) {
        double fi = index;
        return fissure(index, seed).heading()
            + 0.08 * Math.sin(radius * 0.05 + fi * 3.0)
            + 0.04 * Math.sin(radius * 0.13 + fi);
    }

    /** Original cb_dig_t with the planner's per-column ordering and eight-block slack. */
    public static double craterDigTime(double radius, double previousTime) {
        double earliest = 22.1 + radius / 70.0;
        double latest = 22.1 + (radius + 8.0) / 70.0;
        return Math.min(Math.max(earliest, previousTime + 0.01), latest);
    }

    /** Original cb_crack_t: fissures wait for both the shock and crater excavation. */
    public static double fissureOpenTime(double radius) {
        double dig = 22.1 + (radius + 20.0) / 70.0 + 0.05;
        double shock = 22.2 + radius / 170.0;
        return Math.max(dig, shock);
    }

    /** Smooth value noise used by the original terrain planner. */
    private static double noise(double x, double z, double scale, int seed) {
        double fx = x / scale, fz = z / scale;
        double ix = Math.floor(fx), iz = Math.floor(fz);
        double tx = fx - ix, tz = fz - iz;
        double sx = tx * tx * (3.0 - 2.0 * tx);
        double sz = tz * tz * (3.0 - 2.0 * tz);
        int gx = (int) ix, gz = (int) iz;
        double a = noiseHash(gx, gz, seed);
        double b = noiseHash(gx + 1, gz, seed);
        double c = noiseHash(gx, gz + 1, seed);
        double d = noiseHash(gx + 1, gz + 1, seed);
        return a + (b - a) * sx + (c - a) * sz + (a - b - c + d) * sx * sz;
    }

    private static double noiseHash(int x, int z, int seed) {
        int cell = x * 73_856_093 ^ z * 19_349_663;
        return mh(cell, seed, 77);
    }

    /** The exact unsigned PCG hash value used by the original cb_table's mh(). */
    public static double shaderRandom(int i, int seed, int stream) {
        return mh(i, seed, stream);
    }

    public static int family(double hue) {
        double wrapped = hue + 0.45;
        wrapped -= Math.floor(wrapped);
        return ((int) (wrapped * 6.0)) % 6;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
