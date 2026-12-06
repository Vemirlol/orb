package dev.vemir.orbital.client.geometry;

import dev.vemir.orbital.CrystalBloomGeometry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * CPU-side triangle mesh builder for the original Crystal Bloom convex crystal.
 *
 * The source shader describes each crystal as thirteen half-spaces. The client mesh
 * refines that silhouette into twelve tapered body facets and twelve tip facets,
 * retaining the same axial proportions while making the visible crystals richer.
 */
public final class CrystalSpireMesh {
    private static final double SINK = 40.0;
    private static final double TAU = Math.PI * 2.0;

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

    private record V(double x, double y, double z) {
        V add(V b) { return new V(x + b.x, y + b.y, z + b.z); }
        V subtract(V b) { return new V(x - b.x, y - b.y, z - b.z); }
        V multiply(double s) { return new V(x * s, y * s, z * s); }
        double dot(V b) { return x * b.x + y * b.y + z * b.z; }
        V cross(V b) { return new V(y * b.z - z * b.y, z * b.x - x * b.z, x * b.y - y * b.x); }
        double length() { return Math.sqrt(dot(this)); }
        V normalized() { double l = length(); return l < 1.0e-10 ? new V(0, 1, 0) : multiply(1.0 / l); }
    }

    private record Plane(V normal, double distance) {}

    /**
     * Builds the source shader's 13-plane convex crystal and transforms its local
     * axial frame into world-relative coordinates. height is the grown height above
     * the target; the solid continues 40 blocks below the target as in CB_SINK.
     */
    public static Mesh buildSource(double height, double growth, CrystalBloomGeometry.SpireForm form,
                                   double dynamicLean) {
        if (!(height > 0.0) || !(growth > 0.0)) throw new IllegalArgumentException("height and growth must be positive");

        // A high-resolution radial shell replaces the old 12-sided convex silhouette.
        // The source shape remains tapered and pointed, but 48 perimeter segments make
        // the outline read as polished crystal instead of a visibly polygonal prism.
        final int segments = 48;
        double radius = form.radius() * (0.38 + 0.62 * clamp(growth * 1.15, 0.0, 1.0));
        double topRadius = radius * 0.8;
        double tip = Math.min(topRadius * (1.3 + 1.5 * form.tipVariation()), height + SINK * 0.5);
        double bodyHeight = Math.max(-SINK + 0.25, height - tip);

        V axis = new V(Math.sin(dynamicLean) * Math.cos(form.heading()),
            Math.cos(dynamicLean), Math.sin(dynamicLean) * Math.sin(form.heading())).normalized();
        V u = axis.cross(new V(0, 0, 1)).normalized();
        V w = u.cross(axis);
        double cosine = Math.cos(form.rotation());
        double sine = Math.sin(form.rotation());
        V e1 = u.multiply(cosine).add(w.multiply(sine));
        V e2 = u.multiply(-sine).add(w.multiply(cosine));
        V apex = new V(form.apexX() * topRadius, height, form.apexZ() * topRadius);

        List<Vertex> vertices = new ArrayList<>(segments * 3 + 1);
        List<Integer> indices = new ArrayList<>(segments * 12);
        int apexIndex = segments * 2;
        for (int i = 0; i < segments; i++) {
            double angle = TAU * i / segments;
            double nx = Math.cos(angle), nz = Math.sin(angle);
            // Do not bake alternating brightness into the ring: it reads as hard facets.
            // Smooth normals and the renderer's continuous lighting provide the shading.
            double facet = 1.0;
            V bottom = new V(nx * radius, -SINK, nz * radius);
            V top = new V(nx * topRadius, bodyHeight, nz * topRadius);
            V bottomNormal = new V(nx, 0.08, nz).normalized();
            V tipNormal = new V(nx, topRadius / Math.max(0.5, tip), nz).normalized();
            V wb = transform(bottom, e1, axis, e2);
            V wt = transform(top, e1, axis, e2);
            V wnb = transform(bottomNormal, e1, axis, e2).normalized();
            V wnt = transform(tipNormal, e1, axis, e2).normalized();
            vertices.add(new Vertex((float)wb.x(), (float)wb.y(), (float)wb.z(),
                (float)wnb.x(), (float)wnb.y(), (float)wnb.z(),
                (float)facet, (float)facet, (float)facet, 1.0f));
            vertices.add(new Vertex((float)wt.x(), (float)wt.y(), (float)wt.z(),
                (float)wnt.x(), (float)wnt.y(), (float)wnt.z(),
                (float)facet, (float)facet, (float)facet, 1.0f));
        }
        V worldApex = transform(apex, e1, axis, e2);
        vertices.add(new Vertex((float)worldApex.x(), (float)worldApex.y(), (float)worldApex.z(),
            (float)axis.x(), (float)axis.y(), (float)axis.z(), 1.0f, 1.0f, 1.0f, 1.0f));

        for (int i = 0; i < segments; i++) {
            int next = (i + 1) % segments;
            int b0 = i * 2;
            int t0 = i * 2 + 1;
            int b1 = next * 2;
            int t1 = next * 2 + 1;
            // Two smooth body triangles and one narrow tip triangle per segment.
            indices.add(b0); indices.add(t1); indices.add(b1);
            indices.add(b0); indices.add(t0); indices.add(t1);
            indices.add(t0); indices.add(apexIndex); indices.add(t1);
        }
        int[] indexArray = new int[indices.size()];
        for (int i = 0; i < indexArray.length; i++) indexArray[i] = indices.get(i);
        return new Mesh(vertices, indexArray);
    }

    public record PlaneSpec(double nx, double ny, double nz, double distance) {}

    /**
     * Builds one of the original broken spire chunks from the thirteen crystal
     * planes plus its lower, upper and optional radial split planes.
     * The returned vertices are relative to the chunk centre, in world axes.
     */
    public static Mesh buildPiece(List<PlaneSpec> sourcePlanes,
                                  double e1x, double e1y, double e1z,
                                  double ax, double ay, double az,
                                  double e2x, double e2y, double e2z,
                                  double centerX, double centerY, double centerZ) {
        List<Plane> planes = new ArrayList<>(sourcePlanes.size());
        for (PlaneSpec spec : sourcePlanes) {
            if (spec.distance() < 1.0e6) {
                planes.add(new Plane(new V(spec.nx(), spec.ny(), spec.nz()), spec.distance()));
            }
        }
        List<V> localVertices = intersectHalfSpaces(planes);
        if (localVertices.size() < 4) return new Mesh(List.of(), new int[0]);

        V e1 = new V(e1x, e1y, e1z);
        V axis = new V(ax, ay, az);
        V e2 = new V(e2x, e2y, e2z);
        List<Vertex> vertices = new ArrayList<>();
        List<Integer> indices = new ArrayList<>();
        for (Plane plane : planes) {
            List<V> polygon = new ArrayList<>();
            for (V point : localVertices) {
                if (Math.abs(plane.normal().dot(point) - plane.distance()) < 2.0e-4) polygon.add(point);
            }
            if (polygon.size() < 3) continue;
            V center = new V(0, 0, 0);
            for (V point : polygon) center = center.add(point);
            center = center.multiply(1.0 / polygon.size());
            V normal = plane.normal().normalized();
            V helper = Math.abs(normal.y()) > 0.9 ? new V(1, 0, 0) : new V(0, 1, 0);
            V faceU = normal.cross(helper).normalized();
            V faceV = normal.cross(faceU);
            V finalCenter = center;
            polygon.sort(Comparator.comparingDouble(point -> {
                V delta = point.subtract(finalCenter);
                return Math.atan2(delta.dot(faceV), delta.dot(faceU));
            }));
            V worldNormal = transform(normal, e1, axis, e2).normalized();
            int first = vertices.size();
            for (V point : polygon) {
                V world = e1.multiply(point.x() - centerX)
                    .add(axis.multiply(point.y() - centerY))
                    .add(e2.multiply(point.z() - centerZ));
                vertices.add(new Vertex((float)world.x(), (float)world.y(), (float)world.z(),
                    (float)worldNormal.x(), (float)worldNormal.y(), (float)worldNormal.z(),
                    0.94f, 0.94f, 0.94f, 1.0f));
            }
            for (int j = 1; j < polygon.size() - 1; j++) {
                indices.add(first);
                indices.add(first + j);
                indices.add(first + j + 1);
            }
        }
        int[] indexArray = new int[indices.size()];
        for (int i = 0; i < indexArray.length; i++) indexArray[i] = indices.get(i);
        return new Mesh(vertices, indexArray);
    }

    /** Four triangles per source triangle, retaining the silhouette and planar facets. */
    private static Mesh subdivideOnce(List<Vertex> source, int[] sourceIndices) {
        List<Vertex> vertices = new ArrayList<>(sourceIndices.length * 2);
        List<Integer> indices = new ArrayList<>(sourceIndices.length * 4);
        for (int i = 0; i < sourceIndices.length; i += 3) {
            Vertex a=source.get(sourceIndices[i]), b=source.get(sourceIndices[i+1]), c=source.get(sourceIndices[i+2]);
            Vertex ab=midpoint(a,b), bc=midpoint(b,c), ca=midpoint(c,a);
            int n=vertices.size();
            vertices.add(a); vertices.add(b); vertices.add(c); vertices.add(ab); vertices.add(bc); vertices.add(ca);
            int[][] tris={{n,n+3,n+5},{n+3,n+1,n+4},{n+5,n+4,n+2},{n+3,n+4,n+5}};
            for(int[] tri:tris) for(int index:tri) indices.add(index);
        }
        int[] result=new int[indices.size()];
        for(int i=0;i<result.length;i++) result[i]=indices.get(i);
        return new Mesh(vertices,result);
    }

    private static Vertex midpoint(Vertex a, Vertex b) {
        float nx=a.nx()+b.nx(), ny=a.ny()+b.ny(), nz=a.nz()+b.nz();
        float len=(float)Math.sqrt(nx*nx+ny*ny+nz*nz);
        if(len>1.0e-6f){nx/=len;ny/=len;nz/=len;}
        return new Vertex((a.x()+b.x())*.5f,(a.y()+b.y())*.5f,(a.z()+b.z())*.5f,nx,ny,nz,
            (a.r()+b.r())*.5f,(a.g()+b.g())*.5f,(a.b()+b.b())*.5f,(a.a()+b.a())*.5f);
    }

    private static List<V> intersectHalfSpaces(List<Plane> planes) {
        List<V> result = new ArrayList<>();
        for (int i = 0; i < planes.size(); i++) {
            for (int j = i + 1; j < planes.size(); j++) {
                for (int k = j + 1; k < planes.size(); k++) {
                    Plane a = planes.get(i), b = planes.get(j), c = planes.get(k);
                    V bc = b.normal().cross(c.normal());
                    double denominator = a.normal().dot(bc);
                    if (Math.abs(denominator) < 1.0e-9) continue;
                    V point = bc.multiply(a.distance())
                        .add(c.normal().cross(a.normal()).multiply(b.distance()))
                        .add(a.normal().cross(b.normal()).multiply(c.distance()))
                        .multiply(1.0 / denominator);
                    boolean inside = true;
                    for (Plane plane : planes) {
                        if (plane.normal().dot(point) > plane.distance() + 1.0e-4) {
                            inside = false;
                            break;
                        }
                    }
                    if (!inside) continue;
                    boolean duplicate = false;
                    for (V old : result) {
                        if (old.subtract(point).length() < 1.0e-4) {
                            duplicate = true;
                            break;
                        }
                    }
                    if (!duplicate) result.add(point);
                }
            }
        }
        return result;
    }

    private static V transform(V point, V e1, V axis, V e2) {
        return e1.multiply(point.x()).add(axis.multiply(point.y())).add(e2.multiply(point.z()));
    }

    private static double fract(double value) { return value - Math.floor(value); }
    private static double clamp(double value, double min, double max) { return Math.max(min, Math.min(max, value)); }
}
