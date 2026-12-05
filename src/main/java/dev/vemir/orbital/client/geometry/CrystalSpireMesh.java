package dev.vemir.orbital.client.geometry;

import java.util.ArrayList;
import java.util.List;

/**
 * CPU-side triangle mesh for faceted Crystal Bloom spires.
 * Produces actual 3D triangle geometry; it is not a particle or billboard.
 */
public final class CrystalSpireMesh {
    private CrystalSpireMesh() {}

    public record Vertex(float x, float y, float z, float nx, float ny, float nz,
                         float r, float g, float b, float a) {}

    public record Mesh(List<Vertex> vertices, int[] indices) {
        public Mesh {
            vertices = List.copyOf(vertices);
            indices = indices.clone();
            if (indices.length % 3 != 0) throw new IllegalArgumentException("Mesh indices must be triangles");
            for (int index : indices) {
                if (index < 0 || index >= vertices.size()) throw new IllegalArgumentException("Mesh index out of range");
            }
        }
        @Override public int[] indices() { return indices.clone(); }
        public int triangleCount() { return indices.length / 3; }
    }

    /** Builds a six-sided crystal with an irregular shoulder and offset needle tip. */
    public static Mesh build(float height, float radius, float leanX, float leanZ, int seed) {
        double rotation = ((seed & 0xffff) / 65535.0) * Math.PI * 2.0;
        return build(height, radius, leanX, leanZ, rotation, seed);
    }

    /** Builds the same faceted mesh using the source event's exact axial rotation. */
    public static Mesh build(float height, float radius, float leanX, float leanZ, double rotation, int seed) {
        if (!(height > 0) || !(radius > 0)) throw new IllegalArgumentException("height and radius must be positive");
        List<Vertex> vertices = new ArrayList<>();
        List<Integer> indices = new ArrayList<>();
        float shoulderY = height * (0.68f + ((seed >>> 16) & 7) * 0.0125f);
        float shoulderScale = 0.62f + ((seed >>> 20) & 3) * 0.045f;
        int sides = 6;

        int lower = addRing(vertices, 0, radius, 0, 0, rotation, sides, 0.92f, 0.72f, 1.0f);
        int shoulder = addRing(vertices, leanX * shoulderY, radius * shoulderScale,
            shoulderY, leanZ * shoulderY, rotation + 0.13, sides, 0.72f, 0.48f, 0.95f);
        addRingFaces(indices, lower, shoulder, sides);
        // Close the bottom so the crystal is a solid mesh.
        int baseCenter = vertices.size();
        vertices.add(vertex(0, 0, 0, 0.55f, 0.65f, 0.9f));
        for (int i = 0; i < sides; i++) addTriangle(indices, baseCenter, lower + (i + 1) % sides, lower + i);

        int crown = vertices.size();
        for (int i = 0; i < sides; i++) {
            double angle = rotation + i * Math.PI * 2.0 / sides;
            float y = shoulderY + height * ((i & 1) == 0 ? 0.13f : 0.045f);
            float rr = radius * shoulderScale * ((i & 1) == 0 ? 0.72f : 0.88f);
            float x = leanX * y + (float)Math.cos(angle) * rr;
            float z = leanZ * y + (float)Math.sin(angle) * rr;
            vertices.add(vertex(x, y, z, 0.48f, 0.76f, 1.0f));
        }
        addRingFaces(indices, shoulder, crown, sides);

        int tip = vertices.size();
        vertices.add(vertex(leanX * height + radius * 0.11f, height,
            leanZ * height - radius * 0.08f, 0.82f, 0.91f, 1.0f));
        for (int i = 0; i < sides; i++) addTriangle(indices, crown + i, crown + (i + 1) % sides, tip);

        int[] indexArray = toArray(indices);
        return new Mesh(withNormals(vertices, indexArray), indexArray);
    }

    private static int addRing(List<Vertex> vertices, float centerX, float radius,
                               float y, float centerZ, double rotation, int sides,
                               float r, float g, float b) {
        int first = vertices.size();
        for (int i = 0; i < sides; i++) {
            double angle = rotation + i * Math.PI * 2.0 / sides;
            float irregularity = 0.91f + ((i * 17 + sides) % 5) * 0.035f;
            vertices.add(vertex(centerX + (float)Math.cos(angle) * radius * irregularity,
                y, centerZ + (float)Math.sin(angle) * radius * irregularity, r, g, b));
        }
        return first;
    }

    private static void addRingFaces(List<Integer> indices, int lower, int upper, int sides) {
        for (int i = 0; i < sides; i++) {
            int next = (i + 1) % sides;
            addTriangle(indices, lower + i, lower + next, upper + next);
            addTriangle(indices, lower + i, upper + next, upper + i);
        }
    }

    private static List<Vertex> withNormals(List<Vertex> source, int[] indices) {
        float[][] normals = new float[source.size()][3];
        for (int i = 0; i < indices.length; i += 3) {
            Vertex a = source.get(indices[i]), b = source.get(indices[i + 1]), c = source.get(indices[i + 2]);
            float abx = b.x() - a.x(), aby = b.y() - a.y(), abz = b.z() - a.z();
            float acx = c.x() - a.x(), acy = c.y() - a.y(), acz = c.z() - a.z();
            float nx = aby * acz - abz * acy;
            float ny = abz * acx - abx * acz;
            float nz = abx * acy - aby * acx;
            for (int j = 0; j < 3; j++) {
                int index = indices[i + j];
                normals[index][0] += nx; normals[index][1] += ny; normals[index][2] += nz;
            }
        }
        List<Vertex> result = new ArrayList<>(source.size());
        for (int i = 0; i < source.size(); i++) {
            Vertex v = source.get(i);
            float nx = normals[i][0], ny = normals[i][1], nz = normals[i][2];
            float length = (float)Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (length > 1.0e-7f) { nx /= length; ny /= length; nz /= length; }
            result.add(new Vertex(v.x(), v.y(), v.z(), nx, ny, nz, v.r(), v.g(), v.b(), v.a()));
        }
        return result;
    }

    private static void addTriangle(List<Integer> indices, int a, int b, int c) {
        indices.add(a); indices.add(b); indices.add(c);
    }

    private static Vertex vertex(float x, float y, float z, float r, float g, float b) {
        return new Vertex(x, y, z, 0, 0, 0, r, g, b, 1);
    }

    private static int[] toArray(List<Integer> values) {
        int[] result = new int[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = values.get(i);
        return result;
    }
}
