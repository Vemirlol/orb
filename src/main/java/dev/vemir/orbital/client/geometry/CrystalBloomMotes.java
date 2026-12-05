package dev.vemir.orbital.client.geometry;

import dev.vemir.orbital.CrystalBloomGeometry;

import java.util.ArrayList;
import java.util.List;

/**
 * Five rising sheets of residual geode motes from crystalbloom.wgsl.
 * The original draws tiny glowing points in screen space; this port turns each
 * deterministic mote into a tiny solid faceted crystal so it remains model geometry.
 */
public final class CrystalBloomMotes {
    public static final int LAYERS = 5;
    public static final double START_TIME = 23.0;
    public static final double END_TIME = 59.0;
    private static final double RADIUS = 125.0;
    private static final int GRID_RADIUS = 22;

    private CrystalBloomMotes() {}

    public record Mote(int layer, int cellX, int cellZ,
                       double baseX, double baseZ, double jitterX, double jitterZ,
                       double randomX, double randomY, double hue, double size) {}

    public static List<Mote> layout(int seed) {
        List<Mote> result = new ArrayList<>(900);
        for (int layer = 0; layer < LAYERS; layer++) {
            double offsetX = layer * 13.1;
            double offsetZ = layer * 7.7;
            for (int gx = (int)Math.floor(offsetX) - GRID_RADIUS; gx <= (int)Math.ceil(offsetX) + GRID_RADIUS; gx++) {
                for (int gz = (int)Math.floor(offsetZ) - GRID_RADIUS; gz <= (int)Math.ceil(offsetZ) + GRID_RADIUS; gz++) {
                    double baseX = (gx - offsetX) * 6.0;
                    double baseZ = (gz - offsetZ) * 6.0;
                    if (baseX * baseX + baseZ * baseZ > (RADIUS + 9.0) * (RADIUS + 9.0)) continue;
                    int cell = gx * 73_856_093 ^ gz * 19_349_663 ^ layer * 83_492_791;
                    double hx = CrystalBloomGeometry.terrainRandom(cell, seed ^ (layer * 0x45d9f3b), 901);
                    double hy = CrystalBloomGeometry.terrainRandom(cell, seed ^ (layer * 0x119de1f3), 902);
                    double hz = CrystalBloomGeometry.terrainRandom(cell, seed ^ (layer * 0x3449f5), 903);
                    if (hz > 0.16) continue;
                    double starX = gx + 0.2 + hx * 0.6;
                    double starZ = gz + 0.2 + hy * 0.6;
                    double x = (starX - offsetX) * 6.0;
                    double z = (starZ - offsetZ) * 6.0;
                    if (x * x + z * z > RADIUS * RADIUS) continue;
                    double size = 0.11 + 0.09 * hy;
                    result.add(new Mote(layer, gx, gz, x, z, hx, hy, hx, hy,
                        fract(hx + layer * 0.13), size));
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
        return mote.baseX() + 0.72 * Math.sin(time * 0.4 + mote.jitterX() * 20.0);
    }

    public static double z(Mote mote, double time) {
        return mote.baseZ() + 0.72 * Math.cos(time * 0.33 + mote.jitterZ() * 17.0);
    }

    public static double brightness(Mote mote, double time) {
        double phase = fract(time * 0.03 + mote.layer() * 0.2);
        double ramp = smoothstep(1.0, 5.0, time - 22.0);
        double fade = 1.0 - smoothstep(31.0, 59.0, time);
        double twinkle = 0.55 + 0.45 * Math.sin(time * (0.8 + 1.6 * mote.randomX()) + mote.randomY() * 30.0);
        return ramp * fade * Math.sin(phase * Math.PI) * twinkle;
    }

    private static double fract(double value) { return value - Math.floor(value); }
    private static double smoothstep(double a, double b, double x) {
        double t = Math.max(0.0, Math.min(1.0, (x - a) / (b - a)));
        return t * t * (3.0 - 2.0 * t);
    }
}
