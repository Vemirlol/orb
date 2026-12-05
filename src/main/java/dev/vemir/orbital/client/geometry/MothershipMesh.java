package dev.vemir.orbital.client.geometry;

import java.util.ArrayList;
import java.util.List;

/**
 * Converts the original Mothership tier SDF into a real, closed triangle mesh.
 * The hull outline, keel, sponsons, recessed bays, trenches, eye and hangar
 * follow ms_outline/ms_tier/ms_eye/ms_hangar from strike.wgsl.
 */
public final class MothershipMesh {
    private static final double HL = 560.0;
    private static final double HW = 250.0;
    private static final double CHAMFER = 50.0;
    private static final double TAPER = 220.0;
    private static final double TIP = 70.0;
    private static final double EYE_X = 70.0;
    private static final double EYE_R = 46.0;
    private static final double HANGAR_X = -290.0;
    private static final double HANGAR_Z = 0.0;
    private static final double HANGAR_HALF_X = 90.0;
    private static final double HANGAR_HALF_Z = 100.0;
    private static final double STEP = 8.0;
    private static final int NX = (int)(HL * 2.0 / STEP);
    private static final int NZ = (int)(HW * 2.0 + 80.0) / (int)STEP;
    private static final double Z_MIN = -320.0;

    private MothershipMesh() {}

    public static CrystalSpireMesh.Mesh build() {
        boolean[][][] inside = new boolean[4][NX][NZ];
        int[][] topY = new int[NX][NZ];
        for (int x = 0; x < NX; x++) {
            for (int z = 0; z < NZ; z++) {
                double qx = -HL + (x + 0.5) * STEP;
                double qz = Z_MIN + (z + 0.5) * STEP;
                inside[0][x][z] = tier(qx, qz, 0) < 0.0 && eye(qx, qz) >= 0.0;
                inside[1][x][z] = tier(qx, qz, 0) < 0.0;
                inside[2][x][z] = tier(qx, qz, 1) < 0.0;
                inside[3][x][z] = tier(qx, qz, 2) < 0.0;
                topY[x][z] = hangar(qx, qz) < 0.0 ? 115 : 150;
            }
        }

        List<CrystalSpireMesh.Vertex> vertices = new ArrayList<>(90_000);
        List<Integer> indices = new ArrayList<>(135_000);
        int[] bottom = {0, 18, 28, 56};
        int[] top = {18, 28, 56, 150};

        for (int layer = 0; layer < 4; layer++) {
            for (int x = 0; x < NX; x++) {
                for (int z = 0; z < NZ; z++) {
                    if (!inside[layer][x][z]) continue;
                    double x0 = -HL + x * STEP, x1 = x0 + STEP;
                    double z0 = Z_MIN + z * STEP, z1 = z0 + STEP;
                    int y0 = bottom[layer];
                    int y1 = layer == 3 ? topY[x][z] : top[layer];
                    float[] color = material(layer, x, z);

                    boolean lower = layer == 0 || !inside[layer - 1][x][z];
                    boolean upper = layer == 3 || !inside[layer + 1][x][z];
                    if (lower) {
                        float[] c = layer == 1 && eye((x0 + x1) * 0.5, (z0 + z1) * 0.5) < 0.0
                            ? new float[] {0.16f, 1.0f, 0.42f} : shade(color, 0.58f);
                        quad(vertices, indices, x0, y0, z0, x0, y0, z1,
                            x1, y0, z1, x1, y0, z0, 0, -1, 0, c);
                    }
                    if (upper) {
                        quad(vertices, indices, x0, y1, z0, x1, y1, z0,
                            x1, y1, z1, x0, y1, z1, 0, 1, 0, shade(color, 1.12f));
                    }

                    // Four hull walls, plus the raised hangar ceiling's step at its perimeter.
                    if (x == 0 || !inside[layer][x - 1][z]) {
                        side(vertices, indices, x0, y0, y1, z0, z1, true, true, color);
                    }
                    if (x == NX - 1 || !inside[layer][x + 1][z]) {
                        side(vertices, indices, x1, y0, y1, z0, z1, true, false, color);
                    }
                    if (z == 0 || !inside[layer][x][z - 1]) {
                        side(vertices, indices, x0, y0, y1, z0, z1, false, true, color);
                    }
                    if (z == NZ - 1 || !inside[layer][x][z + 1]) {
                        side(vertices, indices, x0, y0, y1, z0, z1, false, false, color);
                    }
                    if (layer == 3) {
                        if (x > 0 && inside[layer][x - 1][z] && topY[x - 1][z] != y1) {
                            verticalStep(vertices, indices, x0, z0, z1, y1, topY[x - 1][z], true, color);
                        }
                        if (x + 1 < NX && inside[layer][x + 1][z] && topY[x + 1][z] != y1) {
                            verticalStep(vertices, indices, x1, z0, z1, y1, topY[x + 1][z], true, color);
                        }
                        if (z > 0 && inside[layer][x][z - 1] && topY[x][z - 1] != y1) {
                            verticalStep(vertices, indices, z0, x0, x1, y1, topY[x][z - 1], false, color);
                        }
                        if (z + 1 < NZ && inside[layer][x][z + 1] && topY[x][z + 1] != y1) {
                            verticalStep(vertices, indices, z1, x0, x1, y1, topY[x][z + 1], false, color);
                        }
                    }
                }
            }
        }

        int[] out = new int[indices.size()];
        for (int i = 0; i < out.length; i++) out[i] = indices.get(i);
        return new CrystalSpireMesh.Mesh(vertices, out);
    }

    private static void side(List<CrystalSpireMesh.Vertex> v, List<Integer> idx,
                             double fixed, double y0, double y1, double a0, double a1,
                             boolean xSide, boolean negative, float[] color) {
        float nx = xSide ? (negative ? -1 : 1) : 0;
        float nz = xSide ? 0 : (negative ? -1 : 1);
        if (xSide) {
            if (negative) quad(v, idx, fixed, y0, a0, fixed, y1, a0, fixed, y1, a1, fixed, y0, a1, nx, 0, nz, shade(color, 0.68f));
            else quad(v, idx, fixed, y0, a1, fixed, y1, a1, fixed, y1, a0, fixed, y0, a0, nx, 0, nz, shade(color, 0.68f));
        } else {
            if (negative) quad(v, idx, a1, y0, fixed, a1, y1, fixed, a0, y1, fixed, a0, y0, fixed, nx, 0, nz, shade(color, 0.68f));
            else quad(v, idx, a0, y0, fixed, a0, y1, fixed, a1, y1, fixed, a1, y0, fixed, nx, 0, nz, shade(color, 0.68f));
        }
    }

    private static void verticalStep(List<CrystalSpireMesh.Vertex> v, List<Integer> idx,
                                     double fixed, double a0, double a1, int yA, int yB,
                                     boolean xSide, float[] color) {
        int low = Math.min(yA, yB), high = Math.max(yA, yB);
        if (high - low < 1) return;
        if (xSide) {
            quad(v, idx, fixed, low, a0, fixed, high, a0, fixed, high, a1, fixed, low, a1,
                yA > yB ? 1 : -1, 0, 0, shade(color, 0.72f));
        } else {
            quad(v, idx, a0, low, fixed, a0, high, fixed, a1, high, fixed, a1, low, fixed,
                0, 0, yA > yB ? 1 : -1, shade(color, 0.72f));
        }
    }

    private static void quad(List<CrystalSpireMesh.Vertex> v, List<Integer> idx,
                             double ax, double ay, double az, double bx, double by, double bz,
                             double cx, double cy, double cz, double dx, double dy, double dz,
                             float nx, float ny, float nz, float[] color) {
        int start = v.size();
        add(v, ax, ay, az, nx, ny, nz, color);
        add(v, bx, by, bz, nx, ny, nz, color);
        add(v, cx, cy, cz, nx, ny, nz, color);
        add(v, dx, dy, dz, nx, ny, nz, color);
        idx.add(start); idx.add(start + 1); idx.add(start + 2);
        idx.add(start); idx.add(start + 2); idx.add(start + 3);
    }

    private static void add(List<CrystalSpireMesh.Vertex> v, double x, double y, double z,
                            float nx, float ny, float nz, float[] color) {
        v.add(new CrystalSpireMesh.Vertex((float)x, (float)y, (float)z, nx, ny, nz,
            color[0], color[1], color[2], 1.0f));
    }

    private static float[] material(int layer, int x, int z) {
        double n = hash(x * 31 + z * 17 + layer * 101);
        float base = (float)(0.92 + n * 0.13);
        return switch (layer) {
            case 0 -> new float[] {0.105f * base, 0.13f * base, 0.15f * base};
            case 1 -> new float[] {0.17f * base, 0.205f * base, 0.23f * base};
            case 2 -> new float[] {0.205f * base, 0.245f * base, 0.27f * base};
            default -> new float[] {0.235f * base, 0.28f * base, 0.31f * base};
        };
    }
    private static float[] shade(float[] c, float f) { return new float[] {c[0] * f, c[1] * f, c[2] * f}; }

    private static double outline(double x, double z, double inset) {
        double ax = Math.abs(x), az = Math.abs(z);
        double sponson = 32.0 * (step(Math.abs(x + 150.0), 70.0) + step(Math.abs(x - 130.0), 70.0));
        double d = Math.max(ax - HL + inset, az - HW - sponson + inset);
        d = Math.max(d, (ax + az - (HL + HW - CHAMFER) + inset * 1.4142) * 0.7071);
        double slope = (HW - TIP) / TAPER;
        return Math.max(d, (az + slope * (x - (HL - TAPER)) - HW) / Math.sqrt(1.0 + slope * slope) + inset);
    }

    private static double hangar(double x, double z) {
        return Math.max(Math.abs(x - HANGAR_X) - HANGAR_HALF_X,
            Math.abs(z - HANGAR_Z) - HANGAR_HALF_Z);
    }
    private static double eye(double x, double z) { return Math.hypot(x - EYE_X, z) - EYE_R; }

    private static double tier(double x, double z, int k) {
        if (k == 0) {
            double ridge = Math.max(Math.abs(z) - 70.0, outline(x, z, 30.0));
            double engines = Math.max(Math.max(Math.abs(z) - 170.0, x + 430.0), outline(x, z, 42.0));
            return Math.max(Math.min(ridge, engines), -hangar(x, z));
        }
        if (k == 1) {
            double d = outline(x, z, 40.0);
            double cell = Math.floor(x / 140.0);
            double bay = Math.max(Math.abs(x - (cell + 0.5) * 140.0) - 36.0, HW - 74.0 - Math.abs(z));
            double bayCut = hash(cell, Math.signum(z) * 3.0 + 11.0) > 0.35 ? -bay : -1.0e9;
            d = Math.max(d, bayCut);
            double trench = Math.max(Math.abs(Math.abs(z) - 119.0) - 7.0, Math.abs(x + 60.0) - 360.0);
            return Math.max(Math.max(d, -trench), -hangar(x, z));
        }
        double stepIn = step(0.5, hash(Math.floor(x / 100.0), Math.signum(z) + 3.0))
            * step(Math.abs(x), HL - 60.0);
        return outline(x, z, 0.0) + 8.0 * stepIn;
    }

    private static double hash(double x, double z) {
        int ix = (int)Math.floor(x), iz = (int)Math.floor(z);
        return Integer.toUnsignedLong(pcg(ix ^ pcg(iz))) / 4294967295.0;
    }
    private static double hash(int v) { return Integer.toUnsignedLong(pcg(v)) / 4294967295.0; }
    private static int pcg(int x) {
        int state = x * 747_796_405 + (int)2_891_336_453L;
        int shift = (state >>> 28) + 4;
        int word = ((state >>> shift) ^ state) * 277_803_737;
        return (word >>> 22) ^ word;
    }
    private static double step(double edge, double x) { return x >= edge ? 1.0 : 0.0; }
}
