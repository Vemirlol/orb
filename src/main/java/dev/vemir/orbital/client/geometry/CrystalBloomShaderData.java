package dev.vemir.orbital.client.geometry;

import dev.vemir.orbital.CrystalBloomGeometry;

import java.util.List;

/**
 * Byte-for-byte layout port of crystal.rs::cb_table. Floats are stored as raw
 * f32 bit patterns because the original WGSL reads this storage buffer as u32
 * and bitcasts each word back to f32.
 */
public final class CrystalBloomShaderData {
    public static final int CB_TAB = 1024;
    public static final int CB_ORB = 1056;
    public static final int CB_SPB = 1152;
    public static final int CB_SPW = 96;
    public static final int CB_PCB = 5568;
    public static final int CB_PCW = 32;
    public static final int CRACK_COUNT = 9;
    public static final int ORBITER_COUNT = 32;

    private static final double LAND_SCALE = 0.5;
    private static final double WEDGE = 0.5;
    private static final double WEDGE_K = 0.003;

    private CrystalBloomShaderData() {}

    public static int[] build(int seed) {
        List<CrystalBloomDebris.Piece> pieces = CrystalBloomDebris.layout(seed);
        int[] words = new int[CB_PCB + pieces.size() * CB_PCW];
        words[CB_TAB] = pieces.size();

        for (int i = 0; i < CRACK_COUNT; i++) {
            CrystalBloomGeometry.Fissure fissure = CrystalBloomGeometry.fissure(i, seed);
            putFloat(words, CB_TAB + 1 + i * 2, fissure.heading());
            putFloat(words, CB_TAB + 2 + i * 2, fissure.length());
        }

        for (int i = 0; i < ORBITER_COUNT; i++) {
            double[] h = CrystalBloomDebris.random3(i, 911, seed);
            putFloat(words, CB_ORB + i * 3, h[0]);
            putFloat(words, CB_ORB + i * 3 + 1, h[1]);
            putFloat(words, CB_ORB + i * 3 + 2, h[2]);
        }

        int cursor = 0;
        for (int i = 0; i < CrystalBloomGeometry.SPIRE_COUNT; i++) {
            CrystalBloomGeometry.Spire place = CrystalBloomGeometry.place(i, seed);
            CrystalBloomGeometry.SpireForm form = CrystalBloomGeometry.form(i, seed);
            int base = CB_SPB + i * CB_SPW;

            putFloat(words, base, place.x());
            putFloat(words, base + 1, place.z());
            putFloat(words, base + 2, place.startsAt());
            putFloat(words, base + 3, place.height());

            putFloat(words, base + 4, form.radius());
            putFloat(words, base + 5, form.lean());
            putFloat(words, base + 6, form.heading());
            putFloat(words, base + 7, form.rotation());

            putFloat(words, base + 8, CrystalBloomDebris.breakHeight(i, seed, place.height()));
            putFloat(words, base + 9, 0.0);
            putFloat(words, base + 10, CrystalBloomDebris.breakTiltX(i, seed));
            putFloat(words, base + 11, CrystalBloomDebris.breakTiltZ(i, seed));

            putFloat(words, base + 12, form.hue());
            putFloat(words, base + 13, form.tipVariation());
            putFloat(words, base + 14, form.apexX());
            putFloat(words, base + 15, form.apexZ());

            V axis = axis(form);
            V u = axis.cross(new V(0.0, 0.0, 1.0)).normalized();
            V w = u.cross(axis);
            double cosine = Math.cos(form.rotation()), sine = Math.sin(form.rotation());
            V e1 = u.multiply(cosine).add(w.multiply(sine));
            V e2 = u.multiply(-sine).add(w.multiply(cosine));
            put3(words, base + 22, axis);
            put3(words, base + 25, e1);
            put3(words, base + 28, e2);

            int first = cursor;
            while (cursor < pieces.size() && pieces.get(cursor).id() / 16 == i) cursor++;
            int count = cursor - first;
            words[base + 31] = count == 0 ? 0 : first;
            words[base + 32] = count;

            for (int k = 0; k < 2; k++) {
                double[] h = CrystalBloomDebris.random3(i * 2 + k, 601, seed);
                putFloat(words, base + 33 + k * 3, h[0]);
                putFloat(words, base + 34 + k * 3, h[1]);
                putFloat(words, base + 35 + k * 3, h[2]);
            }

            List<CrystalSpireMesh.PlaneSpec> faces =
                CrystalBloomDebris.sourceFaces(i, seed, place, form);
            if (faces.size() != 13) throw new IllegalStateException("Crystal Bloom source face count changed");
            for (int k = 0; k < 13; k++) {
                CrystalSpireMesh.PlaneSpec plane = faces.get(k);
                int at = base + 40 + k * 4;
                putFloat(words, at, plane.nx());
                putFloat(words, at + 1, plane.ny());
                putFloat(words, at + 2, plane.nz());
                putFloat(words, at + 3, plane.distance());
            }
        }

        if (cursor != pieces.size()) throw new IllegalStateException("Crystal Bloom pieces are not grouped by source spire");
        for (int i = 0; i < pieces.size(); i++) {
            CrystalBloomDebris.Piece piece = pieces.get(i);
            CrystalBloomDebris.RestData rest = piece.restData();
            List<CrystalSpireMesh.PlaneSpec> planes = rest.sourcePlanes();
            if (planes.size() != 16) throw new IllegalStateException("Crystal Bloom piece must retain 13 faces and 3 cuts");
            int base = CB_PCB + i * CB_PCW;

            putFloat(words, base, rest.cx());
            putFloat(words, base + 1, rest.cy());
            putFloat(words, base + 2, rest.cz());
            words[base + 3] = piece.id();

            putFloat(words, base + 4, rest.vx());
            putFloat(words, base + 5, rest.vy());
            putFloat(words, base + 6, rest.vz());
            putFloat(words, base + 7, rest.flight());

            putFloat(words, base + 8, rest.spinX());
            putFloat(words, base + 9, rest.spinY());
            putFloat(words, base + 10, rest.spinZ());
            putFloat(words, base + 11, rest.spinRate());

            for (int k = 0; k < 3; k++) {
                CrystalSpireMesh.PlaneSpec plane = planes.get(13 + k);
                int at = base + 12 + k * 4;
                putFloat(words, at, plane.nx());
                putFloat(words, at + 1, plane.ny());
                putFloat(words, at + 2, plane.nz());
                putFloat(words, at + 3, plane.distance());
            }

            putFloat(words, base + 24, rest.rest());
            putFloat(words, base + 25, rest.length());
            putFloat(words, base + 26, rest.width());
            putFloat(words, base + 27, 0.62 * rest.length() + 1.1 * rest.width() + 2.0);

            V spin = new V(rest.spinX(), rest.spinY(), rest.spinZ());
            V axis = new V(rest.axisX(), rest.axisY(), rest.axisZ());
            double axisY = rotate(axis, spin, rest.spinRate() * rest.flight()).y();
            double hv = 0.5 * LAND_SCALE * (rest.length() * Math.abs(axisY)
                + 2.0 * rest.width() * Math.sqrt(Math.max(0.0, 1.0 - axisY * axisY)));
            putFloat(words, base + 28, hv);
            putFloat(words, base + 29, WEDGE + WEDGE_K * Math.pow(rest.length() + rest.width(), 2.0));
            words[base + 31] = piece.id() / 16;
        }
        return words;
    }

    private static void put3(int[] out, int at, V v) {
        putFloat(out, at, v.x());
        putFloat(out, at + 1, v.y());
        putFloat(out, at + 2, v.z());
    }

    private static void putFloat(int[] out, int at, double value) {
        out[at] = Float.floatToRawIntBits((float)value);
    }

    private static V axis(CrystalBloomGeometry.SpireForm form) {
        return new V(Math.sin(form.lean()) * Math.cos(form.heading()),
            Math.cos(form.lean()), Math.sin(form.lean()) * Math.sin(form.heading())).normalized();
    }

    private static V rotate(V v, V axis, double angle) {
        double c = Math.cos(angle), s = Math.sin(angle);
        V cross = axis.cross(v);
        double d = axis.dot(v) * (1.0 - c);
        return new V(v.x() * c + cross.x() * s + axis.x() * d,
            v.y() * c + cross.y() * s + axis.y() * d,
            v.z() * c + cross.z() * s + axis.z() * d);
    }

    private record V(double x, double y, double z) {
        V add(V b) { return new V(x + b.x, y + b.y, z + b.z); }
        V multiply(double s) { return new V(x * s, y * s, z * s); }
        double dot(V b) { return x * b.x + y * b.y + z * b.z; }
        V cross(V b) { return new V(y * b.z - z * b.y, z * b.x - x * b.z, x * b.y - y * b.x); }
        double length() { return Math.sqrt(dot(this)); }
        V normalized() { double length = length(); return length < 1.0e-12 ? new V(0, 1, 0) : multiply(1.0 / length); }
    }
}
