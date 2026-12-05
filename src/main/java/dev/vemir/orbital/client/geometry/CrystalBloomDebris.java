package dev.vemir.orbital.client.geometry;

import dev.vemir.orbital.CrystalBloomGeometry;

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic CPU port of cb_chunks/cb_chunk in the original Crystal Bloom
 * plan. Each falling shard is a real convex mesh clipped from its parent spire.
 */
public final class CrystalBloomDebris {
    private static final double TAU = Math.PI * 2.0;
    private static final double GRAVITY = 22.0;
    private static final double LAND_SCALE = 0.5;
    private static final double IMPACT_TIME = 0.15;

    private CrystalBloomDebris() {}

    public record RestPose(double x, double y, double z,
                           List<CrystalSpireMesh.PlaneSpec> planes) {
        public RestPose { planes = List.copyOf(planes); }
    }

    /** All source values needed to evaluate CbChunk::rest_at(dy) exactly. */
    public record RestData(List<CrystalSpireMesh.PlaneSpec> sourcePlanes,
                           double cx, double cy, double cz, double footX, double footZ,
                           double vx, double vy, double vz, double flight, double rest,
                           double spinX, double spinY, double spinZ, double spinRate,
                           double axisX, double axisY, double axisZ,
                           double e1X, double e1Y, double e1Z,
                           double e2X, double e2Y, double e2Z,
                           double length, double width) {
        public RestData { sourcePlanes = List.copyOf(sourcePlanes); }
    }

    public record Piece(int id, CrystalSpireMesh.Mesh mesh,
                        double x, double y, double z,
                        double vx, double vy, double vz,
                        double flightTime, double restTime,
                        double spinX, double spinY, double spinZ, double spinRate,
                        double axisX, double axisY, double axisZ,
                        double length, double width, int family,
                        double landingX, double landingZ,
                        double restX, double restY, double restZ,
                        List<CrystalSpireMesh.PlaneSpec> restPlanes, RestData restData) {
        public Piece {
            restPlanes = List.copyOf(restPlanes);
        }
        public RestPose restPose(double dy) { return restGeometry(restData, dy); }
    }

    private record V(double x, double y, double z) {
        V add(V b) { return new V(x + b.x, y + b.y, z + b.z); }
        V subtract(V b) { return new V(x - b.x, y - b.y, z - b.z); }
        V multiply(double s) { return new V(x * s, y * s, z * s); }
        double dot(V b) { return x * b.x + y * b.y + z * b.z; }
        V cross(V b) { return new V(y * b.z - z * b.y, z * b.x - x * b.z, x * b.y - y * b.x); }
        double length() { return Math.sqrt(dot(this)); }
        V normalized() { double l = length(); return l < 1.0e-12 ? new V(0, 1, 0) : multiply(1.0 / l); }
    }

    public static List<Piece> layout(int seed) {
        List<Piece> out = new ArrayList<>(240);
        for (int i = 0; i < CrystalBloomGeometry.SPIRE_COUNT; i++) {
            CrystalBloomGeometry.Spire place = CrystalBloomGeometry.place(i, seed);
            CrystalBloomGeometry.SpireForm form = CrystalBloomGeometry.form(i, seed);
            double h = place.height();
            double breakHeight = breakHeight(i, seed, h);
            double breakTiltX = breakTiltX(i, seed);
            double breakTiltZ = breakTiltZ(i, seed);
            double span = h - (breakHeight > 0.5 ? breakHeight : 0.0);
            int segments = Math.max(2, Math.min(6,
                (int)(span / (10.0 + form.radius() * 1.1))));

            V axis = new V(Math.sin(form.lean()) * Math.cos(form.heading()),
                Math.cos(form.lean()), Math.sin(form.lean()) * Math.sin(form.heading())).normalized();
            V u = axis.cross(new V(0, 0, 1)).normalized();
            V w = u.cross(axis);
            double cos = Math.cos(form.rotation());
            double sin = Math.sin(form.rotation());
            V e1 = u.multiply(cos).add(w.multiply(sin));
            V e2 = u.multiply(-sin).add(w.multiply(cos));

            List<CrystalSpireMesh.PlaneSpec> faces = sourceFaces(i, seed, place, form);
            for (int k = 0; k < segments; k++) {
                boolean split = form.radius() > 11.0 && k < segments - 1;
                int halves = split ? 2 : 1;
                double ylo = cutHeight(i, k, segments, breakHeight > 0.5 ? breakHeight : 0.0, span, seed);
                double yhi = cutHeight(i, k + 1, segments, breakHeight > 0.5 ? breakHeight : 0.0, span, seed);
                double ym = k == segments - 1 ? ylo + (yhi - ylo) * 0.4 : (ylo + yhi) * 0.5;
                double len = yhi - ylo;

                for (int half = 0; half < halves; half++) {
                    double cx = 0.0, cz = 0.0, width = form.radius();
                    double splitNx = 0.0, splitNz = 0.0, splitDistance = 1.0e7;
                    if (split) {
                        double[] hs = h3(i * 16 + k, 503, seed);
                        double ph = hs[0] * TAU;
                        double offset = (hs[1] - 0.5) * form.radius() * 0.5;
                        double side = half == 1 ? 1.0 : -1.0;
                        cx = Math.cos(ph) * (offset + side * form.radius() * 0.45);
                        cz = Math.sin(ph) * (offset + side * form.radius() * 0.45);
                        width = form.radius() * 0.6;
                        if (half == 1) {
                            splitNx = -Math.cos(ph); splitNz = -Math.sin(ph); splitDistance = -offset;
                        } else {
                            splitNx = Math.cos(ph); splitNz = Math.sin(ph); splitDistance = offset;
                        }
                    }

                    List<CrystalSpireMesh.PlaneSpec> planes = new ArrayList<>(faces);
                    if (k == 0 && breakHeight > 0.5) {
                        planes.add(new CrystalSpireMesh.PlaneSpec(-breakTiltX, -1.0, -breakTiltZ, -breakHeight));
                    } else {
                        double[] lo = cutAt(i, k, segments, breakHeight > 0.5 ? breakHeight : 0.0, span, form.radius(), seed);
                        planes.add(new CrystalSpireMesh.PlaneSpec(-lo[0], -lo[1], -lo[2], -lo[3]));
                    }
                    if (k == segments - 1) {
                        planes.add(new CrystalSpireMesh.PlaneSpec(0.0, 1.0, 0.0, 1.0e7));
                    } else {
                        double[] hi = cutAt(i, k + 1, segments, breakHeight > 0.5 ? breakHeight : 0.0, span, form.radius(), seed);
                        planes.add(new CrystalSpireMesh.PlaneSpec(hi[0], hi[1], hi[2], hi[3]));
                    }
                    planes.add(new CrystalSpireMesh.PlaneSpec(splitNx, 0.0, splitNz, splitDistance));

                    double centerX = place.x() + e1.x() * cx + axis.x() * ym + e2.x() * cz;
                    double centerY = e1.y() * cx + axis.y() * ym + e2.y() * cz;
                    double centerZ = place.z() + e1.z() * cx + axis.z() * ym + e2.z() * cz;

                    int pieceIndex = i * 16 + k * 2 + half;
                    double[] hm = h3(pieceIndex, 504, seed);
                    double ol = Math.hypot(centerX + 0.01, centerZ);
                    double ox = (centerX + 0.01) / ol;
                    double oz = centerZ / ol;
                    double az = (hm[1] - 0.5) * 0.9;
                    double outX = ox * Math.cos(az) - oz * Math.sin(az);
                    double outZ = ox * Math.sin(az) + oz * Math.cos(az);
                    double vy = 6.0 + 17.0 * hm[2];
                    double mass = 1.4 - 0.5 * clamp(width * len / 600.0, 0.0, 1.0);
                    double y0 = Math.max(centerY, 0.0);
                    double tl0 = (vy + Math.sqrt(vy * vy + 2.0 * GRAVITY * y0)) / GRAVITY;
                    double vh = Math.min((11.0 + 26.0 * hm[0] + y0 * 0.08) * mass,
                        Math.max(225.0 - Math.hypot(centerX, centerZ), 10.0) / tl0);
                    double r1 = Math.hypot(centerX + outX * vh * tl0, centerZ + outZ * vh * tl0);
                    double flight = (vy + Math.sqrt(vy * vy + 2.0 * GRAVITY * (y0 + bowlDepth(r1)))) / GRAVITY;
                    double landingX = centerX + outX * vh * flight;
                    double landingZ = centerZ + outZ * vh * flight;
                    double landingRadius = Math.hypot(landingX, landingZ);
                    double rest = flight;
                    if (landingRadius < 150.0) {
                        rest = Math.max(rest, 22.1 + (landingRadius + 20.0) / 70.0 + 0.15 - 22.0);
                    }
                    rest = Math.max(rest, flight + 0.16);

                    double[] hsn = h3(i * 16 + k * 2 + half, 505, seed);
                    double rate = (0.8 + 2.6 * hsn[0]) * 14.0 / (14.0 + len * 0.35 + width * 0.25)
                        * (hsn[1] > 0.5 ? 1.0 : -1.0);
                    V spin = new V(hsn[0] - 0.5, hsn[1] - 0.5 + 0.01, hsn[2] - 0.5).normalized();
                    CrystalSpireMesh.Mesh mesh = CrystalSpireMesh.buildPiece(planes,
                        e1.x(), e1.y(), e1.z(), axis.x(), axis.y(), axis.z(),
                        e2.x(), e2.y(), e2.z(), cx, ym, cz);
                    if (mesh.triangleCount() == 0) continue;
                    RestData restData = new RestData(planes, centerX, centerY, centerZ,
                        place.x(), place.z(), outX * vh, vy, outZ * vh, flight, rest,
                        spin.x(), spin.y(), spin.z(), rate,
                        axis.x(), axis.y(), axis.z(), e1.x(), e1.y(), e1.z(),
                        e2.x(), e2.y(), e2.z(), len, width);
                    RestPose landed = restGeometry(restData, 0.0);
                    out.add(new Piece(pieceIndex, mesh, centerX, centerY, centerZ,
                        outX * vh, vy, outZ * vh, flight, rest,
                        spin.x(), spin.y(), spin.z(), rate, axis.x(), axis.y(), axis.z(), len, width,
                        CrystalBloomGeometry.family(form.hue()), landingX, landingZ,
                        landed.x(), landed.y(), landed.z(), landed.planes(), restData));
                }
            }
        }
        out.sort((a, b) -> Integer.compare(a.id(), b.id()));
        return List.copyOf(out);
    }

    /**
     * Direct port of CbChunk::rest_at/rest_planes_at/rest_planes_world from
     * mod/src/strike/crystal.rs, including the source's dy adjustment for the
     * actual ground beneath a fragment.
     */
    private static RestPose restGeometry(RestData data, double dy) {
        V spin = new V(data.spinX(), data.spinY(), data.spinZ());
        V axis = new V(data.axisX(), data.axisY(), data.axisZ());
        V e1 = new V(data.e1X(), data.e1Y(), data.e1Z());
        V e2 = new V(data.e2X(), data.e2Y(), data.e2Z());
        double angle = data.spinRate() * data.flight();
        V position = new V(data.cx() + data.vx() * data.flight(),
            data.cy() + data.vy() * data.flight()
                - 0.5 * GRAVITY * data.flight() * data.flight() + dy,
            data.cz() + data.vz() * data.flight());
        V velocity = new V(data.vx(), data.vy() + dy / data.flight()
            - GRAVITY * data.flight(), data.vz()).normalized();
        V landedAxis = rotate(axis, spin, angle);
        double ay = landedAxis.y();
        double halfHeight = 0.5 * LAND_SCALE
            * (data.length() * Math.abs(ay)
            + 2.0 * data.width() * Math.sqrt(Math.max(0.0, 1.0 - ay * ay)));
        double wedge = Math.min(0.5 + 0.003 * Math.pow(data.length() + data.width(), 2.0),
            0.4 * halfHeight / Math.max(Math.abs(velocity.y()), 0.3));
        double impactU = clamp((data.rest() - data.flight()) / IMPACT_TIME, 0.0, 1.0);
        double driven = wedge * (1.0 - Math.pow(1.0 - impactU, 3.0));
        position = position.add(velocity.multiply(driven));

        V relative = new V(data.cx() - data.footX(), data.cy(), data.cz() - data.footZ());
        List<CrystalSpireMesh.PlaneSpec> result = new ArrayList<>(data.sourcePlanes().size());
        for (CrystalSpireMesh.PlaneSpec plane : data.sourcePlanes()) {
            if (plane.distance() >= 1.0e6) continue;
            V localNormal = new V(plane.nx(), plane.ny(), plane.nz());
            V worldNormal = e1.multiply(localNormal.x())
                .add(axis.multiply(localNormal.y())).add(e2.multiply(localNormal.z()));
            V rotated = rotate(worldNormal, spin, angle);
            double distance = LAND_SCALE * (plane.distance() - worldNormal.dot(relative))
                + rotated.dot(position);
            double normalLength = Math.max(rotated.length(), 1.0e-12);
            result.add(new CrystalSpireMesh.PlaneSpec(rotated.x() / normalLength,
                rotated.y() / normalLength, rotated.z() / normalLength,
                distance / normalLength));
        }
        return new RestPose(position.x(), position.y(), position.z(), result);
    }

    private static V rotate(V value, V axis, double angle) {
        double cosine = Math.cos(angle), sine = Math.sin(angle);
        V cross = axis.cross(value);
        double projection = axis.dot(value) * (1.0 - cosine);
        return value.multiply(cosine).add(cross.multiply(sine)).add(axis.multiply(projection));
    }

    @FunctionalInterface
    public interface GroundSampler {
        /** First air block above the ground, or Integer.MIN_VALUE if unavailable. */
        int firstAirY(int x, int z);
    }

    /**
     * Source cb_rest_on: samples the ground under the convex fragment, rests it
     * on the low quarter of its contact area, and enforces the source's minimum
     * exposed height on slopes and ledges.
     */
    public static double restOffset(Piece piece, double targetX, double targetY,
                                    double targetZ, GroundSampler groundSampler) {
        RestPose base = piece.restPose(0.0);
        double levelAtLanding = piece.y() + piece.vy() * piece.flightTime()
            - 0.5 * GRAVITY * piece.flightTime() * piece.flightTime()
            - Math.min(piece.y(), 0.0);
        double reach = (0.62 * piece.length() + 1.1 * piece.width() + 2.0) * LAND_SCALE + 1.0;
        int x0 = (int)Math.floor(targetX + base.x() - reach);
        int x1 = (int)Math.ceil(targetX + base.x() + reach);
        int z0 = (int)Math.floor(targetZ + base.z() - reach);
        int z1 = (int)Math.ceil(targetZ + base.z() + reach);

        record Column(double low, double high, double ground) {}
        List<Column> columns = new ArrayList<>();
        int all = 0;
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                double fx = x + 0.5 - targetX;
                double fz = z + 0.5 - targetZ;
                double[] span = verticalSpan(base.planes(), fx, fz);
                if (span == null) continue;
                all++;
                int firstAir = groundSampler.firstAirY(x, z);
                if (firstAir == Integer.MIN_VALUE) continue;
                columns.add(new Column(span[0], span[1], firstAir - targetY));
            }
        }
        if (columns.isEmpty() || columns.size() * 10 < all * 7) return 0.0;

        List<Column> contact = columns.stream()
            .filter(column -> column.low() - levelAtLanding <= 0.5).toList();
        if (contact.isEmpty()) contact = columns;
        List<Double> heights = contact.stream().map(Column::ground).sorted().toList();
        double dy = heights.get(heights.size() / 4) - levelAtLanding;
        for (Column column : contact) {
            dy = Math.min(dy, column.ground() + 0.5 - column.low());
        }
        double out = columns.stream().mapToDouble(column -> column.high() - levelAtLanding)
            .max().orElse(0.0);
        double over = columns.stream().mapToDouble(column -> column.high() - column.ground())
            .max().orElse(0.0);
        if (out > 0.0) dy = Math.max(dy, 0.5 * out - over);
        return clamp(dy, -60.0, 60.0);
    }

    private static double[] verticalSpan(List<CrystalSpireMesh.PlaneSpec> planes, double x, double z) {
        double low = -1.0e9, high = 1.0e9;
        for (CrystalSpireMesh.PlaneSpec plane : planes) {
            double numerator = plane.distance() - plane.nx() * x - plane.nz() * z;
            if (Math.abs(plane.ny()) < 1.0e-9) {
                if (numerator < 0.0) return null;
                continue;
            }
            double y = numerator / plane.ny();
            if (plane.ny() < 0.0) low = Math.max(low, y);
            else high = Math.min(high, y);
        }
        return low <= high ? new double[]{low, high} : null;
    }

    private static List<CrystalSpireMesh.PlaneSpec> sourceFaces(int i, int seed,
            CrystalBloomGeometry.Spire place, CrystalBloomGeometry.SpireForm form) {
        double radius = form.radius();
        double topRadius = radius * 0.8;
        double tip = Math.min(topRadius * (1.3 + 1.5 * form.tipVariation()), place.height() + 20.0);
        double bodyHeight = place.height() - tip;
        double slope = (radius - topRadius) / Math.max(bodyHeight + 40.0, 1.0);
        List<CrystalSpireMesh.PlaneSpec> faces = new ArrayList<>(13);
        for (int k = 0; k < 6; k++) {
            double angle = k * Math.PI / 3.0;
            double nx = Math.cos(angle), nz = Math.sin(angle);
            double skew = 1.0 + 0.35 * (fract(form.hue() * 91.7 + k * 0.618) - 0.5);
            faces.add(new CrystalSpireMesh.PlaneSpec(nx, slope, nz, (radius - slope * 40.0) * skew));
        }
        for (int k = 0; k < 6; k++) {
            double angle = k * Math.PI / 3.0;
            double nx = Math.cos(angle), nz = Math.sin(angle);
            double m = (topRadius - (nx * form.apexX() + nz * form.apexZ()) * topRadius) / Math.max(tip, 0.5);
            faces.add(new CrystalSpireMesh.PlaneSpec(nx, m, nz, topRadius + m * bodyHeight));
        }
        faces.add(new CrystalSpireMesh.PlaneSpec(0.0, -1.0, 0.0, 40.0));
        return faces;
    }

    public static double breakHeight(int i, int seed, double height) {
        if (i == 5) return 0.0;
        if (!(i < 6 || (i - 6) % 4 == 0 || mh(i, seed, 26) < 0.3)) return 0.0;
        return clamp(height * (0.06 + 0.14 * mh(i, seed, 18)), 6.0, 34.0);
    }
    public static double breakTiltX(int i, int seed) { return Math.cos(mh(i, seed, 19) * TAU) * (0.25 + 0.55 * mh(i, seed, 20)); }
    public static double breakTiltZ(int i, int seed) { return Math.sin(mh(i, seed, 19) * TAU) * (0.25 + 0.55 * mh(i, seed, 20)); }

    private static double[] cutAt(int i, int k, int segments, double h0, double span, double radius, int seed) {
        double total = 0.0, at = 0.0;
        for (int j = 0; j < segments; j++) {
            double weight = 0.45 + h3(i * 16 + j, 501, seed)[0];
            if (j < k) at += weight;
            total += weight;
        }
        double h = h0 + span * at / total;
        double[] hc = h3(i * 16 + k, 502, seed);
        double m = Math.min(0.4 * span / segments / radius, 1.1);
        return new double[] {(hc[0] - 0.5) * m, 1.0, (hc[1] - 0.5) * m, h};
    }

    private static double cutHeight(int i, int k, int segments, double h0, double span, int seed) {
        double total = 0.0, at = 0.0;
        for (int j = 0; j < segments; j++) {
            double weight = 0.45 + h3(i * 16 + j, 501, seed)[0];
            if (j < k) at += weight;
            total += weight;
        }
        return h0 + span * at / total;
    }

    public static double[] random3(int f, int k, int seed) {
        return h3(f, k, seed);
    }

    private static double[] h3(int f, int k, int seed) {
        int[] v = pcg3d(new int[] {f, k, seed});
        return new double[] {
            Integer.toUnsignedLong(v[0]) / 4294967295.0,
            Integer.toUnsignedLong(v[1]) / 4294967295.0,
            Integer.toUnsignedLong(v[2]) / 4294967295.0
        };
    }

    private static int[] pcg3d(int[] input) {
        int[] v = new int[3];
        for (int i = 0; i < 3; i++) v[i] = input[i] * 1_664_525 + 1_013_904_223;
        v[0] += v[1] * v[2];
        v[1] += v[2] * v[0];
        v[2] += v[0] * v[1];
        for (int i = 0; i < 3; i++) v[i] ^= v[i] >>> 16;
        v[0] += v[1] * v[2];
        v[1] += v[2] * v[0];
        v[2] += v[0] * v[1];
        return v;
    }

    private static double mh(int i, int seed, int k) {
        int inner = pcg(k);
        int seeded = pcg(seed ^ inner);
        return Integer.toUnsignedLong(pcg(i ^ seeded)) / 4294967296.0;
    }

    private static int pcg(int value) {
        int state = value * 747_796_405 + (int)2_891_336_453L;
        int shift = (state >>> 28) + 4;
        int word = ((state >>> shift) ^ state) * 277_803_737;
        return (word >>> 22) ^ word;
    }

    private static double bowlDepth(double radius) {
        return radius < 88.0 ? 28.0 * Math.pow(1.0 - (radius / 88.0) * (radius / 88.0), 0.75) : 0.0;
    }
    private static double fract(double x) { return x - Math.floor(x); }
    private static double clamp(double x, double min, double max) { return Math.max(min, Math.min(max, x)); }
}
