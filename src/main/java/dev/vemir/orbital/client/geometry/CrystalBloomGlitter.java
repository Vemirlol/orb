package dev.vemir.orbital.client.geometry;

import java.util.ArrayList;
import java.util.List;

/**
 * Five expanding spherical glitter shells from crystalbloom.wgsl.
 * Each source screen-space star is promoted to a tiny solid octahedral model.
 */
public final class CrystalBloomGlitter {
    public static final double START_TIME = 22.0;
    public static final double END_TIME = 32.0;
    public static final int SHELLS = 5;

    private CrystalBloomGlitter() {}

    public record Shard(int shell, double cosLatitude, double sinLatitude,
                        double cosLongitude, double sinLongitude,
                        double randomX, double randomY, double size) {}

    public static List<Shard> layout(int seed) {
        List<Shard> result = new ArrayList<>(11_000);
        for (int shell = 0; shell < SHELLS; shell++) {
            int cells = 55 + 14 * shell;
            int minCell = (int)Math.floor(-cells * 0.5);
            int maxCell = (int)Math.floor(cells * 0.5);
            for (int lonCell = minCell; lonCell <= maxCell; lonCell++) {
                for (int latCell = minCell; latCell <= maxCell; latCell++) {
                    double[] hv = CrystalBloomMotes.pcg3d(
                        lonCell, latCell, shell + seed * 7);
                    if (hv[2] > 0.3) continue;
                    double longitude = (lonCell + 0.2 + hv[0] * 0.6)
                        * Math.PI * 2.0 / cells;
                    double latitude = (latCell + 0.2 + hv[1] * 0.6)
                        * Math.PI / cells;
                    result.add(new Shard(shell,
                        Math.cos(latitude), Math.sin(latitude),
                        Math.cos(longitude), Math.sin(longitude),
                        hv[0], hv[1], 0.16 + 0.18 * hv[0]));
                }
            }
        }
        return List.copyOf(result);
    }

    public static double radius(int shell, double elapsed) {
        double fs = shell;
        return (35.0 + 48.0 * fs)
            * (0.25 + (1.0 - Math.exp(-elapsed * (1.6 - 0.15 * fs))) * (1.1 + 0.3 * fs));
    }

    public static double centerY(int shell, double elapsed) {
        double fs = shell;
        double fall = -1.575 * elapsed * elapsed;
        return 90.0 - 10.0 * fs + fall * (1.0 + 0.2 * fs);
    }

    public static double rotation(int shell, double elapsed) {
        double direction = shell % 2 == 0 ? 1.0 : -1.0;
        return elapsed * (0.1 + 0.05 * shell) * direction;
    }

    public static double density(Shard shard, double elapsed) {
        double fadeBottom = smoothstep(-1.0, -0.3,
            shard.sinLatitude() + 0.25 * elapsed / 3.0);
        return fadeBottom * Math.exp(-elapsed / (2.5 + 0.4 * shard.shell()))
            * smoothstep(0.0, 0.2, elapsed);
    }

    public static double twinkle(Shard shard, double time) {
        double wave = 0.5 + 0.5 * Math.sin(time * (9.0 + 14.0 * shard.randomX())
            + shard.randomY() * 40.0);
        return wave * wave * wave;
    }

    private static double smoothstep(double a, double b, double x) {
        double t = Math.max(0.0, Math.min(1.0, (x - a) / (b - a)));
        return t * t * (3.0 - 2.0 * t);
    }
}
