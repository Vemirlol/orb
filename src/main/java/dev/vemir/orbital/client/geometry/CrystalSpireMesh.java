package dev.vemir.orbital.client.geometry;

import java.util.ArrayList;
import java.util.List;

/**
 * CPU-side triangle mesh for the faceted Crystal Bloom spires.
 *
 * This is real indexed 3D geometry, not a particle representation. The mesh is
 * intentionally independent of Minecraft rendering classes so the exact same
 * vertex data can be uploaded by the client renderer and checked in unit tests.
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

    /**
     * Builds a tapered, six-sided crystal with a fractured shoulder and an
     * offset needle tip. Coordinates are local to the spire base.
     */
    public static Mesh build(float height, float radius, float leanX, float leanZ, int seed) {
        if (!(height > 0) || !(radius > 0)) throw new IllegalArgumentException("height and radius must be positive");
        List<Vertex> vertices = new ArrayList<>();
        List<Integer> indices = new ArrayList<>();
        double rotation = ((seed & 0xffff) / 65535.0) * Math.PI * 2.0;
        float shoulderY = height * (0.68f + ((seed >>> 16) & 7) * 0.0125f);
        float shoulderScale = 0.62f + ((seed >>> 20) & 3) * 0.045f;
        int sides = 6;

        // Lower crystal body: two deliberately irregular hexagonal rings.
        int lower = addRing(vertices, 0, radius, 0, 0, rotation, sides, 0.92f, 0.72f, 1.0f);
        int shoulder = addRing(vertices, leanX * shoulderY, radius * shoulderScale,
            shoulderY, leanZ * shoulderY, rotation + 0.13, sides, 0.72f, 0.48f, 0.95f);
        addRingFaces(vertices, indices, lower, shoulder, sides, 0.68f, 0.86f, 1.0f);

        // Faceted broken shoulder, with alternating high and low points.
        int crown = vertices.size();
        for (int i = 0; i < sides; i++) {
            double angle = rotation + i * Math.PI * 2.0 / sides;
            float y = shoulderY + height * ((i & 1) == 0 ? 0.13f : 0.045f);
            float rr = radius * shoulderScale * ((i & 1) == 0 ? 0.72f : 0.88f);
            float x = leanX * y + (float)Math.cos(angle) * rr;
            float z = leanZ * y + (float)Math.sin(angle) * rr;
            vertices.add(vertex(x, y, z, 0.48f, 0.76f, 1.0f));
        }
        addRingFaces(vertices, indices, shoulder, crown, sides, 0.42f, 0.72f, 0.96f);

        // Needle tip, slightly displaced from the base axis like a natural shard.
        int tip = vertices.size();
        vertices.add(vertex(leanX * height + radius * 0.11f, height,
            leanZ * height - radius * 0.08f, 0.82f, 0.91f, 1.0f));
        for (int i = 0; i < sides; i++) {
            int a = crown + i;
            int b = crown + (i + 1) % sides;
            addTriangle(indices, a, b, tip);
        }

        return new Mesh(vertices, toArray(indices));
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

    private static void addRingFaces(List<Vertex> vertices, List<Integer> indices,
                                     int lower, int upper, int sides,
                                     float r, float g, float b) {
        for (int i = 0; i < sides; i++) {
            int next = (i + 1) % sides;
            addTriangle(indices, lower + i, lower + next, upper + next);
            addTriangle(indices, lower + i, upper + next, upper + i);
        }
    }

    private static void addTriangle(List<Integer> indices, int a, int b, int c) {
        indices.add(a); indices.add(b); indices.add(c);
    }

    private static Vertex vertex(float x, float y, float z, float r, float g, float b) {
        return new Vertex(x, y, z, 0, 1, 0, r, g, b, 1);
    }

    private static int[] toArray(List<Integer> values) {
        int[] result = new int[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = values.get(i);
        return result;
    }
}
