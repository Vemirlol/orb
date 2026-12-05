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
    public record Cluster(CrystalSpireMesh.Mesh mesh, double x, double y, double z,
                          double visibleFrom, int family, int parent, int index) {}

    /** Source CbSolid data used by the server's permanent block aftermath. */
    public record Solid(double x, double y, double z,
                        double e1x, double e1y, double e1z,
                        double ax, double ay, double az,
                        double e2x, double e2y, double e2z,
                        List<CrystalSpireMesh.PlaneSpec> planes,
                        double reach, double radius, int family,
                        double jag, int seed, boolean rests,
                        int parent, int index) {
        public Solid { planes = List.copyOf(planes); }
    }

    /** Builds the original cb_stump and cb_cluster convex solids, before voxelizing them. */
    public static List<Solid> solids(int seed) {
        List<Solid> result = new ArrayList<>();
        for (int i = 0; i < CrystalBloomGeometry.SPIRE_COUNT; i++) {
            CrystalBloomGeometry.Spire place = CrystalBloomGeometry.place(i, seed);
            CrystalBloomGeometry.SpireForm form = CrystalBloomGeometry.form(i, seed);
            double breakHeight = CrystalBloomDebris.breakHeight(i, seed, place.height());
            if (breakHeight < 0.5) continue;

            double radius = form.radius() * 0.5;
            double topRadius = radius * 0.8;
            double tip = Math.min(form.radius() * 0.8 * (1.3 + 1.5 * form.tipVariation()),
                place.height() + SINK * 0.5);
            double bodyHeight = place.height() - tip;
            double slope = (radius - topRadius) / Math.max(bodyHeight + SINK, 1.0);
            List<CrystalSpireMesh.PlaneSpec> stumpPlanes = new ArrayList<>(14);
            for (int face = 0; face < 6; face++) {
                double angle = face * Math.PI / 3.0;
                double nx = Math.cos(angle), nz = Math.sin(angle);
                double skew = 1.0 + 0.35 * (fract(form.hue() * 91.7 + face * 0.618) - 0.5);
                stumpPlanes.add(new CrystalSpireMesh.PlaneSpec(nx, slope, nz,
                    (radius - slope * SINK) * skew));
            }
            for (int face = 0; face < 6; face++) {
                double angle = face * Math.PI / 3.0;
                double nx = Math.cos(angle), nz = Math.sin(angle);
                double m = (topRadius - (nx * form.apexX() + nz * form.apexZ()) * topRadius)
                    / Math.max(tip, 0.5);
                stumpPlanes.add(new CrystalSpireMesh.PlaneSpec(nx, m, nz, topRadius + m * bodyHeight));
            }
            stumpPlanes.add(new CrystalSpireMesh.PlaneSpec(0.0, -1.0, 0.0, SINK));
            stumpPlanes.add(new CrystalSpireMesh.PlaneSpec(
                CrystalBloomDebris.breakTiltX(i, seed), 1.0,
                CrystalBloomDebris.breakTiltZ(i, seed), breakHeight));

            V stumpAxis = new V(Math.sin(form.lean()) * Math.cos(form.heading()), Math.cos(form.lean()),
                Math.sin(form.lean()) * Math.sin(form.heading())).normalized();
            V stumpU = stumpAxis.cross(new V(0, 0, 1)).normalized();
            V stumpW = stumpU.cross(stumpAxis);
            double stumpCos = Math.cos(form.rotation()), stumpSin = Math.sin(form.rotation());
            V stumpE1 = stumpU.multiply(stumpCos).add(stumpW.multiply(stumpSin));
            V stumpE2 = stumpU.multiply(-stumpSin).add(stumpW.multiply(stumpCos));
            double stumpReach = radius * 1.3 + (breakHeight + SINK) * Math.sin(form.lean()) + 2.0 + radius * 0.9;
            result.add(new Solid(place.x(), 0.0, place.z(),
                stumpE1.x(), stumpE1.y(), stumpE1.z(),
                stumpAxis.x(), stumpAxis.y(), stumpAxis.z(),
                stumpE2.x(), stumpE2.y(), stumpE2.z(),
                stumpPlanes, stumpReach, radius, CrystalBloomGeometry.family(form.hue()),
                Math.max(3.0, Math.min(12.0, radius * 0.9)), seed ^ i, false, i, -1));

            int count = 4 + (int)(CrystalBloomGeometry.terrainRandom(i, seed, 40) * 5.0);
            for (int k = 0; k < count; k++) {
                double[] h = CrystalBloomDebris.random3(i * 16 + k, 540, seed);
                double angle = h[0] * Math.PI * 2.0;
                double distance = radius * (1.05 + 0.5 * h[1]) + 1.0;
                double x = place.x() + Math.cos(angle) * distance;
                double z = place.z() + Math.sin(angle) * distance;
                double depth = Math.min(CrystalBloomGeometry.depth(x, z, seed, 200), 30.0);
                double lean = 0.3 + 0.6 * h[2];
                double heading = angle + (h[1] - 0.5) * 0.8;
                V axis = new V(Math.sin(lean) * Math.cos(heading), Math.cos(lean),
                    Math.sin(lean) * Math.sin(heading)).normalized();
                double r = 1.0 + 2.2 * h[1] * h[1];
                double height = 3.0;
                double sink = 4.0 + r * 3.0 + 6.0 * h[0];
                double pointTip = r * 1.7;
                double body = height - pointTip;
                List<CrystalSpireMesh.PlaneSpec> planes = new ArrayList<>(13);
                for (int face = 0; face < 6; face++) {
                    double a = face * Math.PI / 3.0;
                    planes.add(new CrystalSpireMesh.PlaneSpec(Math.cos(a), 0.0, Math.sin(a), r));
                }
                for (int face = 0; face < 6; face++) {
                    double a = face * Math.PI / 3.0;
                    double m = r / pointTip;
                    planes.add(new CrystalSpireMesh.PlaneSpec(Math.cos(a), m, Math.sin(a), r + m * body));
                }
                planes.add(new CrystalSpireMesh.PlaneSpec(0.0, -1.0, 0.0, sink));
                V u = axis.cross(new V(0, 0, 1)).normalized();
                V w = u.cross(axis);
                double rotation = h[0] * 9.0;
                double cosine = Math.cos(rotation), sine = Math.sin(rotation);
                V e1 = u.multiply(cosine).add(w.multiply(sine));
                V e2 = u.multiply(-sine).add(w.multiply(cosine));
                int family = h[2] > 0.8
                    ? (CrystalBloomGeometry.family(form.hue()) + 1) % 6
                    : CrystalBloomGeometry.family(form.hue());
                double reach = r * 1.3 + (height + sink) * Math.sin(lean) + 2.0;
                result.add(new Solid(x, -depth, z,
                    e1.x(), e1.y(), e1.z(), axis.x(), axis.y(), axis.z(),
                    e2.x(), e2.y(), e2.z(), planes, reach, r, family,
                    0.0, seed ^ k, true, i, k));
            }
        }
        return List.copyOf(result);
    }

    public static List<Stump> layout(int seed) {
        List<Stump> result = new ArrayList<>();
        for (int i = 0; i < CrystalBloomGeometry.SPIRE_COUNT; i++) {
            CrystalBloomGeometry.Spire place = CrystalBloomGeometry.place(i, seed);
            CrystalBloomGeometry.SpireForm form = CrystalBloomGeometry.form(i, seed);
            double breakHeight = CrystalBloomDebris.breakHeight(i, seed, place.height());
            if (breakHeight < 0.5) continue;

            double radius = form.radius() * 0.5;
            double topRadius = radius * 0.8;
            double tip = Math.min(form.radius() * 0.8 * (1.3 + 1.5 * form.tipVariation()), place.height() + SINK * 0.5);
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

    /** Original cb_cluster: small leaning crystals built round each surviving stump's foot. */
    public static List<Cluster> clusters(int seed) {
        List<Cluster> result = new ArrayList<>();
        for (int i = 0; i < CrystalBloomGeometry.SPIRE_COUNT; i++) {
            if (CrystalBloomDebris.breakHeight(i, seed,
                CrystalBloomGeometry.place(i, seed).height()) < 0.5) continue;
            CrystalBloomGeometry.Spire place = CrystalBloomGeometry.place(i, seed);
            CrystalBloomGeometry.SpireForm form = CrystalBloomGeometry.form(i, seed);
            int stumpFamily = CrystalBloomGeometry.family(form.hue());
            int count = 4 + (int)(CrystalBloomGeometry.terrainRandom(i, seed, 40) * 5.0);
            double stumpRadius = form.radius() * 0.5;
            for (int k = 0; k < count; k++) {
                double[] h = CrystalBloomDebris.random3(i * 16 + k, 540, seed);
                double angle = h[0] * Math.PI * 2.0;
                double distance = stumpRadius * (1.05 + 0.5 * h[1]) + 1.0;
                double x = place.x() + Math.cos(angle) * distance;
                double z = place.z() + Math.sin(angle) * distance;
                double depth = Math.min(CrystalBloomGeometry.depth(x, z, seed, 200), 30.0);
                double lean = 0.3 + 0.6 * h[2];
                double heading = angle + (h[1] - 0.5) * 0.8;
                V axis = new V(Math.sin(lean) * Math.cos(heading), Math.cos(lean),
                    Math.sin(lean) * Math.sin(heading)).normalized();
                double radius = 1.0 + 2.2 * h[1] * h[1];
                double height = 3.0;
                double sink = 4.0 + radius * 3.0 + 6.0 * h[0];
                double tip = radius * 1.7;
                double bodyHeight = height - tip;
                List<CrystalSpireMesh.PlaneSpec> planes = new ArrayList<>(13);
                for (int face = 0; face < 6; face++) {
                    double a = face * Math.PI / 3.0;
                    planes.add(new CrystalSpireMesh.PlaneSpec(Math.cos(a), 0.0, Math.sin(a), radius));
                }
                for (int face = 0; face < 6; face++) {
                    double a = face * Math.PI / 3.0;
                    double slope = radius / tip;
                    planes.add(new CrystalSpireMesh.PlaneSpec(Math.cos(a), slope, Math.sin(a),
                        radius + slope * bodyHeight));
                }
                planes.add(new CrystalSpireMesh.PlaneSpec(0.0, -1.0, 0.0, sink));

                V u = axis.cross(new V(0, 0, 1)).normalized();
                V w = u.cross(axis);
                double rotation = h[0] * 9.0;
                double cosine = Math.cos(rotation), sine = Math.sin(rotation);
                V e1 = u.multiply(cosine).add(w.multiply(sine));
                V e2 = u.multiply(-sine).add(w.multiply(cosine));
                CrystalSpireMesh.Mesh mesh = CrystalSpireMesh.buildPiece(planes,
                    e1.x(), e1.y(), e1.z(), axis.x(), axis.y(), axis.z(),
                    e2.x(), e2.y(), e2.z(), 0.0, 0.0, 0.0);
                int family = h[2] > 0.8 ? (stumpFamily + 1) % 6 : stumpFamily;
                double visibleFrom = 22.1 + Math.hypot(x, z) / 70.0;
                result.add(new Cluster(mesh, x, -depth, z, visibleFrom, family, i, k));
            }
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
