package dev.vemir.orbital.client.geometry;

import dev.vemir.orbital.CrystalBloomGeometry;

import java.util.ArrayList;
import java.util.List;

/**
 * Five rising sheets of residual geode motes from crystalbloom.wgsl.
 * The shader's sparse cell placement, PCG3D hash, sheet offsets, drift,
 * rise curve, hue and twinkle are retained. Each point is represented by
 * a tiny solid faceted crystal model instead of a screen-space glow point.
 */
public final class CrystalBloomMotes {
    public static final int LAYERS = 5;
    public static final double START_TIME = 23.0;
    public static final double END_TIME = 59.0;
    private static final double RADIUS = 125.0;

    private CrystalBloomMotes() {}

    public record Mote(int layer, int cellX, int cellZ,
                       double baseX, double baseZ, double randomX, double randomY,
                       double randomZ, double edgeNoise, double hue, double size) {}

    public static List<Mote> layout(int seed) {
        List<Mote> result = new ArrayList<>(1100);
        for (int layer = 0; layer < LAYERS; layer++) {
            double offsetX = layer * 13.1;
            double offsetZ = layer * 7.7;
            int minX = (int)Math.floor(offsetX - 21.0);
            int maxX = (int)Math.ceil(offsetX + 21.0);
            int minZ = (int)Math.floor(offsetZ - 21.0);
            int maxZ = (int)Math.ceil(offsetZ + 21.0);
            for (int gx = minX; gx <= maxX; gx++) {
                for (int gz = minZ; gz <= maxZ; gz++) {
                    double[] hv = pcg3d(gx, gz, layer + seed * 5 + 900);
                    if (hv[2] > 0.16) continue;
                    // Source: star = cid + 0.2 + hv.xy * 0.6; drift is 0.12 cells.
                    double starX = gx + 0.2 + hv[0] * 0.6;
                    double starZ = gz + 0.2 + hv[1] * 0.6;
                    double x = (starX - offsetX) * 6.0;
                    double z = (starZ - offsetZ) * 6.0;
                    if (x * x + z * z > RADIUS * RADIUS) continue;
                    double size = 0.11 + 0.09 * hv[1];
                    double edgeNoise = CrystalBloomGeometry.terrainNoise(
                        x + seed * 50.0, z + seed * 50.0, 50.0, seed);
                    result.add(new Mote(layer, gx, gz, x, z, hv[0], hv[1], hv[2], edgeNoise,
                        fract(hv[0] + layer * 0.13), size));
                }
            }
        }
        return List.copyOf(result);
    }

    public static double height(Mote mote, double time) {
        double phase = fract(time * 0.03 + mote.layer() * 0.2);
        return -28.0 + phase * 80.0;
    }

    public static double x(Mote mote, double time) {
        return mote.baseX() + 0.72 * Math.sin(time * 0.4 + mote.randomX() * 20.0);
    }

    public static double z(Mote mote, double time) {
        return mote.baseZ() + 0.72 * Math.cos(time * 0.33 + mote.randomY() * 17.0);
    }

    public static double brightness(Mote mote, double time) {
        double phase = fract(time * 0.03 + mote.layer() * 0.2);
        double ramp = smoothstep(1.0, 5.0, time - 22.0);
        double fade = 1.0 - smoothstep(31.0, 59.0, time);
        double twinkle = 0.55 + 0.45 * Math.sin(time * (0.8 + 1.6 * mote.randomX()) + mote.randomY() * 30.0);
        double x = x(mote, time), z = z(mote, time);
        double edge = 1.0 - smoothstep(50.0, 125.0,
            Math.hypot(x, z) + 25.0 * (mote.edgeNoise() - 0.5));
        return ramp * fade * Math.sin(phase * Math.PI) * twinkle * edge;
    }

    /** Exact unsigned PCG3D sequence used by the original WGSL mote cells. */
    private static double[] pcg3d(int x, int y, int z) {
        int vx = x * 1_664_525 + 1_013_904_223;
        int vy = y * 1_664_525 + 1_013_904_223;
        int vz = z * 1_664_525 + 1_013_904_223;
        vx += vy * vz;
        vy += vz * vx;
        vz += vx * vy;
        vx ^= vx >>> 16;
        vy ^= vy >>> 16;
        vz ^= vz >>> 16;
        vx += vy * vz;
        vy += vz * vx;
        vz += vx * vy;
        return new double[] {
            Integer.toUnsignedLong(vx) / 4_294_967_295.0,
            Integer.toUnsignedLong(vy) / 4_294_967_295.0,
            Integer.toUnsignedLong(vz) / 4_294_967_295.0
        };
    }

    private static double fract(double value) { return value - Math.floor(value); }
    private static double smoothstep(double a, double b, double x) {
        double t = Math.max(0.0, Math.min(1.0, (x - a) / (b - a)));
        return t * t * (3.0 - 2.0 * t);
    }
}
