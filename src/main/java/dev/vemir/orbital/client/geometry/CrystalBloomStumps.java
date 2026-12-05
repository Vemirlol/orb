package dev.vemir.orbital.client.geometry;

import dev.vemir.orbital.CrystalBloomGeometry;

import java.util.ArrayList;
import java.util.List;

/** The surviving lower halves of spires which the original plan cuts at CB_BREAK. */
public final class CrystalBloomStumps {
    private static final double SINK = 40.0;
    private CrystalBloomStumps() {}

    public record Stump(CrystalSpireMesh.Mesh mesh, double x, double z,
                        double visibleUntil, int family, int index) {}

    public static List<Stump> layout(int seed) {
        List<Stump> result = new ArrayList<>();
        for (int i = 0; i < CrystalBloomGeometry.SPIRE_COUNT; i++) {
            CrystalBloomGeometry.Spire place = CrystalBloomGeometry.place(i, seed);
            CrystalBloomGeometry.SpireForm form = CrystalBloomGeometry.form(i, seed);
            double breakHeight = CrystalBloomDebris.breakHeight(i, seed, place.height());
            if (breakHeight < 0.5) continue;

            double radius = form.radius() * 0.5;
            double topRadius = radius * 0.8;
            double tip = Math.min(topRadius * (1.3 + 1.5 * form.tipVariation()), place.height() + SINK * 0.5);
            double bodyHeight = place.height() - tip;
            double slope = (radius - topRadius) / Math.max(bodyHeight + SINK, 1.0);
            List<CrystalSpireMesh.PlaneSpec> planes = new ArrayList<>(14);
            for (int k = 0; k < 6; k++) {
                double angle = k * Math.PI / 3.0;
                double nx = Math.cos(angle), nz = Math.sin(angle);
                double skew = 1.0 + 0.35 * (fract(form.hue() * 91.7 + k * 0.618) - 0.5);
                planes.add(new CrystalSpireMesh.PlaneSpec(nx, slope, nz,
                    (radius - slope * SINK) * skew));
            }
            for (int k = 0; k < 6; k++) {
                double angle = k * Math.PI / 3.0;
                double nx = Math.cos(angle), nz = Math.sin(angle);
                double m = (topRadius - (nx * form.apexX() + nz * form.apexZ()) * topRadius)
                    / Math.max(tip, 0.5);
                planes.add(new CrystalSpireMesh.PlaneSpec(nx, m, nz, topRadius + m * bodyHeight));
            }
            planes.add(new CrystalSpireMesh.PlaneSpec(0.0, -1.0, 0.0, SINK));
            planes.add(new CrystalSpireMesh.PlaneSpec(
                CrystalBloomDebris.breakTiltX(i, seed), 1.0,
                CrystalBloomDebris.breakTiltZ(i, seed), breakHeight));

            double lean = form.lean();
            V axis = new V(Math.sin(lean) * Math.cos(form.heading()), Math.cos(lean),
                Math.sin(lean) * Math.sin(form.heading())).normalized();
            V u = axis.cross(new V(0, 0, 1)).normalized();
            V w = u.cross(axis);
            double cosine = Math.cos(form.rotation()), sine = Math.sin(form.rotation());
            V e1 = u.multiply(cosine).add(w.multiply(sine));
            V e2 = u.multiply(-sine).add(w.multiply(cosine));

            CrystalSpireMesh.Mesh mesh = CrystalSpireMesh.buildPiece(planes,
                e1.x(), e1.y(), e1.z(), axis.x(), axis.y(), axis.z(),
                e2.x(), e2.y(), e2.z(), 0.0, 0.0, 0.0);
            double radiusFromTarget = Math.hypot(place.x(), place.z());
            double visibleUntil = 22.1 + (radiusFromTarget + form.radius() * 1.3
                + breakHeight * 0.8 + 20.0) / 70.0 + 0.15;
            result.add(new Stump(mesh, place.x(), place.z(), visibleUntil,
                CrystalBloomGeometry.family(form.hue()), i));
        }
        return List.copyOf(result);
    }

    private record V(double x, double y, double z) {
        V add(V b) { return new V(x + b.x, y + b.y, z + b.z); }
        V multiply(double s) { return new V(x * s, y * s, z * s); }
        V cross(V b) { return new V(y * b.z - z * b.y, z * b.x - x * b.z, x * b.y - y * b.x); }
        double length() { return Math.sqrt(x * x + y * y + z * z); }
        V normalized() { double l = length(); return l < 1.0e-12 ? new V(0, 1, 0) : multiply(1.0 / l); }
    }
    private static double fract(double x) { return x - Math.floor(x); }
}
