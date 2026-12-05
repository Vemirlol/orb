package dev.vemir.orbital.client.geometry;

import dev.vemir.orbital.CrystalBloomGeometry;

import java.util.ArrayList;
import java.util.List;

/** The original 32 octahedral shards which orbit the lead and cluster crystals during resonance. */
public final class CrystalBloomOrbiters {
    public static final double START_TIME = 15.6;
    public static final int COUNT = 32;
    private static final double TAU = Math.PI * 2.0;
    private static final int[] PARENTS = {0, 1, 2, 3, 4, 5, 6, 10, 14, 18, 22, 26, 30, 34, 38, 42};
    private static final CrystalSpireMesh.Mesh MESH = buildMesh();

    private CrystalBloomOrbiters() {}

    public record Orbiter(double x, double y, double z, double size,
                          double axisX, double axisY, double axisZ, double angle,
                          int family, int index) {}

    public static List<Orbiter> at(int seed, double time) {
        if (time <= START_TIME || time >= 22.0) return List.of();
        double resonance = smoothstep(14.0, 21.6, time);
        List<Orbiter> result = new ArrayList<>(COUNT);
        for (int j = 0; j < COUNT; j++) {
            double[] h = CrystalBloomDebris.random3(j, 911, seed);
            int parent = PARENTS[j % PARENTS.length];
            double born = START_TIME + 4.0 * h[0];
            double elapsed = time - born;
            if (elapsed < 0.0) continue;

            CrystalBloomGeometry.Spire place = CrystalBloomGeometry.place(parent, seed);
            CrystalBloomGeometry.SpireForm form = CrystalBloomGeometry.form(parent, seed);
            V axis = new V(Math.sin(form.lean()) * Math.cos(form.heading()),
                Math.cos(form.lean()), Math.sin(form.lean()) * Math.sin(form.heading())).normalized();
            V u = axis.cross(new V(0, 0, 1)).normalized();
            V w = u.cross(axis);
            double cos = Math.cos(form.rotation()), sin = Math.sin(form.rotation());
            V e1 = u.multiply(cos).add(w.multiply(sin));
            V e2 = u.multiply(-sin).add(w.multiply(cos));

            double orbitRadius = form.radius() * (1.4 + 1.6 * h[2])
                + 4.0 * clamp(elapsed * 0.7, 0.0, 1.0);
            double y0 = place.height() * (0.25 + 0.6 * h[1]);
            double angularSpeed = (0.5 + 0.8 * h[2]) * (1.0 + 3.0 * resonance * resonance)
                * (h[0] > 0.5 ? 1.0 : -1.0);
            double phase = h[1] * TAU + angularSpeed * elapsed
                + 0.6 * resonance * resonance * elapsed * elapsed;
            double bob = 3.0 * Math.sin(time * 1.3 + h[0] * 9.0);
            V center = new V(place.x(), 0.0, place.z())
                .add(axis.multiply(y0 + bob))
                .add(e1.multiply(Math.cos(phase) * orbitRadius))
                .add(e2.multiply(Math.sin(phase) * orbitRadius));

            double size = (0.6 + 1.2 * h[2]) * smoothstep(0.0, 0.4, elapsed)
                * (1.0 + 0.15 * form.radius() / 10.0);
            V spin = new V(h[0] - 0.5, h[1] - 0.5 + 0.01, h[2] - 0.5).normalized();
            result.add(new Orbiter(center.x(), center.y(), center.z(), size,
                spin.x(), spin.y(), spin.z(), time * (2.0 + 4.0 * h[0]),
                CrystalBloomGeometry.family(form.hue()), j));
        }
        return List.copyOf(result);
    }

    public static CrystalSpireMesh.Mesh mesh() { return MESH; }

    private static CrystalSpireMesh.Mesh buildMesh() {
        List<CrystalSpireMesh.PlaneSpec> planes = new ArrayList<>(8);
        for (int k = 0; k < 8; k++) {
            double nx = ((k & 1) == 0 ? 1.0 : -1.0);
            double ny = ((k & 2) == 0 ? 1.0 : -1.0) / 2.4;
            double nz = ((k & 4) == 0 ? 1.0 : -1.0);
            planes.add(new CrystalSpireMesh.PlaneSpec(nx, ny, nz, 1.0));
        }
        return CrystalSpireMesh.buildPiece(planes,
            1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0);
    }

    private record V(double x, double y, double z) {
        V add(V b) { return new V(x + b.x, y + b.y, z + b.z); }
        V multiply(double s) { return new V(x * s, y * s, z * s); }
        double dot(V b) { return x * b.x + y * b.y + z * b.z; }
        V cross(V b) { return new V(y * b.z - z * b.y, z * b.x - x * b.z, x * b.y - y * b.x); }
        double length() { return Math.sqrt(dot(this)); }
        V normalized() { double l = length(); return l < 1.0e-12 ? new V(0, 1, 0) : multiply(1.0 / l); }
    }

    private static double smoothstep(double a, double b, double x) {
        double t = clamp((x - a) / (b - a), 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }
    private static double clamp(double x, double min, double max) { return Math.max(min, Math.min(max, x)); }
}
