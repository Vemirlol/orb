package dev.vemir.orbital;

import java.util.List;
import dev.vemir.orbital.client.geometry.CrystalSpireMesh;
import dev.vemir.orbital.client.geometry.CrystalBloomDebris;
import dev.vemir.orbital.client.geometry.CrystalBloomShaderData;
import dev.vemir.orbital.client.geometry.CrystalBloomOrbiters;
import dev.vemir.orbital.client.geometry.CrystalBloomMotes;
import dev.vemir.orbital.client.geometry.CrystalBloomGlitter;
import dev.vemir.orbital.client.geometry.CrystalBloomStumps;
import dev.vemir.orbital.client.geometry.CrystalBloomShockwave;
import dev.vemir.orbital.client.geometry.MothershipMesh;

/** Dependency-free regression checks for the source-derived event geometry. */
public final class EventGeometrySelfTest {
    private EventGeometrySelfTest() {}

    public static void main(String[] args) {
        tsunamiReferencePoints();
        crystalBloomLayoutIsStable();
        crystalBloomTerrainDepthMatchesSourceShape();
        crystalBloomFissuresMatchSourceSchedule();
        crystalSpireMeshIsClosedAndLit();
        crystalBloomSourceFormAndGrowthAreStable();
        everyCrystalBloomSpireProducesAValidSolidMesh();
        crystalBloomDebrisMatchesSourceChunkPlan();
        crystalBloomShaderTableMatchesOriginalLayout();
        crystalBloomOrbitersMatchSourceTimingAndGeometry();
        crystalBloomMotesAreDeterministicFiveLayerModels();
        crystalBloomGlitterUsesFiveExpandingSourceShells();
        crystalBloomShockwaveMatchesSourceCurves();
        crystalBloomStumpsFollowOriginalBreakPlanes();
        mothershipSdfProducesFullScaleSolidHull();
        mothershipAndDownfallReferencePoints();
        System.out.println("Orbital event geometry checks passed.");
    }

    private static void tsunamiReferencePoints() {
        checkClose(9.0, TsunamiGeometry.TARGET_TIME, 1.0e-9, "target crossing time");
        checkClose(0.0, TsunamiGeometry.front(9.0), 1.0e-6, "front reaches target at 9s");
        checkClose(-900.0, TsunamiGeometry.front(0.0), 1.0e-6, "front starts 900 blocks offshore");
        TsunamiGeometry g = new TsunamiGeometry(0, 64, 0, 400.5, 0.5, 17.25f);
        check(g.surfaceLevel(0.0, 0.0, 10.2) > 0.0, "wave rises above target ground");
        check(Double.isFinite(g.playerEyeImpactTime(65.0)), "wave reaches player eye");
        double[] local = g.localCoordinates(g.worldX(123.0, -40.0), g.worldZ(123.0, -40.0));
        checkClose(123.0, local[0], 1.0e-6, "world/local along-wave transform");
        checkClose(-40.0, local[1], 1.0e-6, "world/local cross-wave transform");
    }

    private static void crystalBloomLayoutIsStable() {
        List<CrystalBloomGeometry.Spire> a = CrystalBloomGeometry.layout(0x12345678);
        List<CrystalBloomGeometry.Spire> b = CrystalBloomGeometry.layout(0x12345678);
        check(a.size() == 46, "original event has 46 spires");
        check(a.equals(b), "same seed produces identical spire positions");
        CrystalBloomGeometry.Spire heart = a.get(5);
        check(heart.radiusFromTarget() < 3.0, "central heart sits over the target");
        for (CrystalBloomGeometry.Spire spire : a) {
            check(spire.radiusFromTarget() < 180.0, "spires fit the original bloom field");
            check(spire.height() > 0.0, "spire height is positive");
        }
    }

    private static void crystalBloomTerrainDepthMatchesSourceShape() {
        int seed = 0x12345678;
        int bottom = 58;
        check(CrystalBloomGeometry.depth(0.0, 0.0, seed, bottom) == bottom,
            "central well reaches the supplied bedrock depth");
        check(CrystalBloomGeometry.depth(4.0, 3.0, seed, bottom) == bottom,
            "irregular well contains its central area");
        int innerBowl = CrystalBloomGeometry.depth(42.0, 0.0, seed, bottom);
        check(innerBowl > 0 && innerBowl < bottom,
            "bowl has a finite depth outside the well");
        check(CrystalBloomGeometry.depth(110.0, 0.0, seed, bottom) == 0,
            "terrain outside the source crater edge is untouched");
        check(innerBowl == CrystalBloomGeometry.depth(42.0, 0.0, seed, bottom),
            "crater noise is deterministic for the same seed");
        check(CrystalBloomGeometry.depth(0.0, 0.0, seed, 0) == 0,
            "well depth respects the dimension bedrock limit");
    }

    private static void crystalBloomFissuresMatchSourceSchedule() {
        double previous = 0.0;
        double previousRadius = 0.0;
        for (double radius : new double[] {0.0, 3.0, 16.0, 32.0, 48.0, 80.0, 112.0, 144.0}) {
            double scheduled = CrystalBloomGeometry.craterDigTime(radius, previous);
            check(scheduled >= previous + 0.01 - 1.0e-9,
                "crater columns retain the source planner's minimum stage spacing");
            check(scheduled >= 22.1 + radius / 70.0 - 1.0e-9,
                "crater columns are not dug before their radial arrival");
            check(scheduled <= 22.1 + (radius + 8.0) / 70.0 + 1.0e-9,
                "crater columns stay within the source eight-block dig slack");
            previous = scheduled;
            previousRadius = radius;
        }
        int seed = 0x24681357;
        for (int i = 0; i < CrystalBloomGeometry.CRACK_COUNT; i++) {
            CrystalBloomGeometry.Fissure a = CrystalBloomGeometry.fissure(i, seed);
            CrystalBloomGeometry.Fissure b = CrystalBloomGeometry.fissure(i, seed);
            check(a.equals(b), "fissure path is deterministic");
            check(a.length() >= 138.0 && a.length() <= 205.0, "fissure ends within source radial bounds");
            double start = CrystalBloomGeometry.fissureAngle(i, CrystalBloomGeometry.CRACK_START_RADIUS, seed);
            double middle = CrystalBloomGeometry.fissureAngle(i, (CrystalBloomGeometry.CRACK_START_RADIUS + a.length()) * 0.5, seed);
            check(Double.isFinite(start) && Double.isFinite(middle), "fissure wander remains finite");
            double first = CrystalBloomGeometry.fissureOpenTime(CrystalBloomGeometry.CRACK_START_RADIUS);
            double last = CrystalBloomGeometry.fissureOpenTime(a.length());
            check(first >= 22.2 && last > first, "fissure opens behind the shock and crater dig");
        }
    }

    private static void mothershipAndDownfallReferencePoints() {
        checkClose(0.0, MothershipTimeline.sweepFraction(10.0), 1.0e-9, "Mothership sweep starts at target");
        checkClose(100.0, MothershipTimeline.sweepFraction(19.0) * MothershipTimeline.TRENCH_LENGTH,
            1.0e-8, "Mothership sweep reaches 100-block trench end");
        for (double u : new double[] {0.0, 0.1, 0.25, 0.5, 0.75, 0.9, 1.0}) {
            checkClose(u, MothershipTimeline.sweepFraction(
                MothershipTimeline.timeAtSweepFraction(u)), 1.0e-7, "Mothership inverse sweep");
        }
        double[] axis = MothershipTimeline.beamAxis(0, 0, 0, 1);
        checkClose(0.0, axis[0], 1.0e-9, "Mothership trench axis x");
        checkClose(-1.0, axis[1], 1.0e-9, "Mothership trench points away from player");
        checkClose(40.0, DownfallTimeline.sternRestDistance(500.0), 1.0e-9, "Downfall minimum stern offset");
        checkClose(260.0, DownfallTimeline.sternRestDistance(100.0), 1.0e-9, "Downfall keeps wreck away from nearby player");
        check(DownfallTimeline.isFalling(20.0), "Downfall fall phase");
        check(DownfallTimeline.blackHoleIsOpen(45.0), "Downfall black hole phase");
    }


    private static void crystalSpireMeshIsClosedAndLit() {
        CrystalBloomGeometry.SpireForm form = CrystalBloomGeometry.form(7, 0x13572468);
        CrystalSpireMesh.Mesh mesh = CrystalSpireMesh.buildSource(32.0, 1.0, form, form.lean());
        check(mesh.vertices().size() > 12, "source crystal has a closed multi-facet polyhedron");
        check(mesh.triangleCount() > 12, "source crystal has body, tip and closed bottom triangles");
        for (CrystalSpireMesh.Vertex vertex : mesh.vertices()) {
            double normalLength = Math.sqrt(vertex.nx() * vertex.nx()
                + vertex.ny() * vertex.ny() + vertex.nz() * vertex.nz());
            check(Double.isFinite(normalLength), "crystal vertex normal is finite");
            check(normalLength > 0.9 && normalLength < 1.1, "crystal vertex normal is normalized");
        }
        int[] indices = mesh.indices();
        indices[0] = Integer.MAX_VALUE;
        check(mesh.indices()[0] != Integer.MAX_VALUE, "mesh index array is defensively copied");
    }

    private static void crystalBloomSourceFormAndGrowthAreStable() {
        int seed = 0x13572468;
        for (int i = 0; i < CrystalBloomGeometry.SPIRE_COUNT; i++) {
            CrystalBloomGeometry.SpireForm a = CrystalBloomGeometry.form(i, seed);
            CrystalBloomGeometry.SpireForm b = CrystalBloomGeometry.form(i, seed);
            check(a.equals(b), "source crystal form is deterministic");
            check(a.radius() > 0.0 && a.lean() >= 0.0, "source crystal dimensions are valid");
            check(a.hue() >= 0.0 && a.hue() < 1.0, "source crystal hue is wrapped");
        }
        CrystalBloomGeometry.SpireForm heart = CrystalBloomGeometry.form(5, seed);
        checkClose(30.0, heart.radius(), 1.0e-9, "original heart apothem");
        checkClose(0.035, heart.lean(), 1.0e-9, "original heart lean");
        CrystalBloomGeometry.Growth leadEarly = CrystalBloomGeometry.growth(0, 0.05, 200.0);
        check(leadEarly.heightFraction() > 0.0 && leadEarly.heightFraction() < 0.06,
            "lead spire follows the original initial catch curve");
        CrystalBloomGeometry.Growth leadSurge = CrystalBloomGeometry.growth(0, 1.65, 200.0);
        check(leadSurge.heightFraction() > 0.134 && leadSurge.heightFraction() < 1.03,
            "lead spire follows the original surge curve");
        CrystalBloomGeometry.Growth bloom = CrystalBloomGeometry.growth(6, 0.5, 200.0);
        checkClose(0.3, bloom.heightFraction(), 1.0e-9, "bloom spire first growth push");
        check(CrystalBloomGeometry.growth(6, 0.0, 200.0).heightFraction() == 0.0,
            "bloom spire is absent before its start time");
    }

    private static void everyCrystalBloomSpireProducesAValidSolidMesh() {
        int seed = 37;
        List<CrystalBloomGeometry.Spire> spires = CrystalBloomGeometry.layout(seed);
        for (CrystalBloomGeometry.Spire spire : spires) {
            CrystalBloomGeometry.SpireForm form = CrystalBloomGeometry.form(spire.index(), seed);
            CrystalSpireMesh.Mesh mesh = CrystalSpireMesh.buildSource(
                spire.height(), 1.0, form, form.lean());
            check(mesh.vertices().size() >= 12, "each source spire produces a closed solid");
            check(mesh.triangleCount() >= 12, "each source spire produces visible facets");
            int[] indices = mesh.indices();
            List<CrystalSpireMesh.Vertex> vertices = mesh.vertices();
            for (int i = 0; i < indices.length; i += 3) {
                CrystalSpireMesh.Vertex a = vertices.get(indices[i]);
                CrystalSpireMesh.Vertex b = vertices.get(indices[i + 1]);
                CrystalSpireMesh.Vertex d = vertices.get(indices[i + 2]);
                double abx = b.x() - a.x(), aby = b.y() - a.y(), abz = b.z() - a.z();
                double acx = d.x() - a.x(), acy = d.y() - a.y(), acz = d.z() - a.z();
                double nx = aby * acz - abz * acy;
                double ny = abz * acx - abx * acz;
                double nz = abx * acy - aby * acx;
                check(nx * nx + ny * ny + nz * nz > 1.0e-8,
                    "source spire mesh contains no degenerate triangles");
            }
        }
    }

    private static void crystalBloomDebrisMatchesSourceChunkPlan() {
        int seed = 0x13572468;
        List<CrystalBloomDebris.Piece> pieces = CrystalBloomDebris.layout(seed);
        check(pieces.size() > 100, "source spires break into a field of solid debris pieces");
        List<CrystalBloomDebris.Piece> repeated = CrystalBloomDebris.layout(seed);
        check(pieces.size() == repeated.size(), "debris piece count is deterministic");
        for (int i = 0; i < pieces.size(); i++) {
            check(pieces.get(i).id() == repeated.get(i).id()
                && Math.abs(pieces.get(i).x() - repeated.get(i).x()) < 1.0e-9
                && Math.abs(pieces.get(i).flightTime() - repeated.get(i).flightTime()) < 1.0e-9,
                "debris trajectory is deterministic for a shader seed");
        }
        for (CrystalBloomDebris.Piece piece : pieces) {
            check(piece.mesh().triangleCount() >= 4, "every debris piece has convex 3D geometry");
            check(piece.flightTime() > 0.0 && piece.restTime() >= piece.flightTime() + 0.15,
                "debris follows the source ballistic and impact timing");
            check(Double.isFinite(piece.vx()) && Double.isFinite(piece.vy())
                && Double.isFinite(piece.vz()), "debris velocity is finite");
            check(piece.family() >= 0 && piece.family() < 6, "debris uses one of six original crystal families");
            check(!piece.restPlanes().isEmpty(), "landed fragment retains its source clipping planes");
            double restOffset = CrystalBloomDebris.restOffset(piece, 0.0, 64.0, 0.0, (x, z) -> 64);
            check(Double.isFinite(restOffset), "source ground-rest solver returns a finite offset");
            CrystalBloomDebris.RestPose rested = piece.restPose(restOffset);
            check(!rested.planes().isEmpty(), "ground-rested fragment retains a closed plane set");
            for (CrystalSpireMesh.PlaneSpec plane : rested.planes()) {
                check(Double.isFinite(plane.distance()) && Double.isFinite(plane.nx())
                    && Double.isFinite(plane.ny()) && Double.isFinite(plane.nz()),
                    "ground-rested fragment planes remain finite");
            }
        }
    }

    private static void crystalBloomShaderTableMatchesOriginalLayout() {
        int seed = 0x13572468;
        int[] words = CrystalBloomShaderData.build(seed);
        int chunkCount = words[CrystalBloomShaderData.CB_TAB];
        check(chunkCount > 150 && chunkCount < 300,
            "original Crystal Bloom shader table contains its full debris set");
        check(words.length == CrystalBloomShaderData.CB_PCB
            + chunkCount * CrystalBloomShaderData.CB_PCW,
            "shader table length matches CB_PCB + CB_PCW * chunk count");
        int cursor = 0;
        for (int i = 0; i < CrystalBloomGeometry.SPIRE_COUNT; i++) {
            int base = CrystalBloomShaderData.CB_SPB + i * CrystalBloomShaderData.CB_SPW;
            check(words[base + 31] == cursor,
                "shader table spire debris ranges are contiguous and source ordered");
            int count = words[base + 32];
            check(count >= 0 && count <= 12, "each spire debris range is bounded");
            cursor += count;
        }
        check(cursor == chunkCount, "all debris entries belong to exactly one source spire");
        for (int i = 0; i < chunkCount; i++) {
            int base = CrystalBloomShaderData.CB_PCB + i * CrystalBloomShaderData.CB_PCW;
            check(words[base + 3] / 16 == words[base + 31],
                "shader debris id and parent spire agree");
            for (int k = 0; k < 3; k++) {
                float value = Float.intBitsToFloat(words[base + 12 + k * 4 + 3]);
                check(Float.isFinite(value), "shader debris cut planes are finite");
            }
        }
        check(words[CrystalBloomShaderData.CB_TAB + 1] != 0,
            "shader table includes original fissure headings");
    }

    private static void crystalBloomOrbitersMatchSourceTimingAndGeometry() {
        int seed = 0x1234abcd;
        check(CrystalBloomOrbiters.at(seed, 15.5).isEmpty(), "orbiters do not appear before source CB_ORBIT");
        List<CrystalBloomOrbiters.Orbiter> early = CrystalBloomOrbiters.at(seed, 16.0);
        List<CrystalBloomOrbiters.Orbiter> late = CrystalBloomOrbiters.at(seed, 21.8);
        check(!early.isEmpty() && early.size() <= CrystalBloomOrbiters.COUNT,
            "orbiters are born gradually after their individual source delays");
        check(late.size() == CrystalBloomOrbiters.COUNT,
            "all 32 orbiters are present near detonation");
        check(CrystalBloomOrbiters.at(seed, 22.0).isEmpty(),
            "orbiters leave at the source detonation time");
        check(CrystalBloomOrbiters.mesh().triangleCount() == 8,
            "orbiting shard is an actual eight-facet octahedral mesh");
        for (CrystalBloomOrbiters.Orbiter orbiter : late) {
            check(orbiter.size() > 0.0 && Double.isFinite(orbiter.angle()),
                "orbiter has a positive size and finite rotation");
            check(orbiter.family() >= 0 && orbiter.family() < 6,
                "orbiter inherits one of six crystal colour families");
        }
    }


    private static void crystalBloomMotesAreDeterministicFiveLayerModels() {
        int seed = 0x51a7c0de;
        List<CrystalBloomMotes.Mote> motes = CrystalBloomMotes.layout(seed);
        check(motes.size() > 500 && motes.size() < 1800,
            "five source sheets produce a sparse field of deterministic 3D motes");
        check(motes.equals(CrystalBloomMotes.layout(seed)),
            "mote placement is deterministic for a shader seed");
        boolean[] layers = new boolean[CrystalBloomMotes.LAYERS];
        for (CrystalBloomMotes.Mote mote : motes) {
            layers[mote.layer()] = true;
            check(Math.hypot(mote.baseX(), mote.baseZ()) <= 125.0,
                "motes remain within the source crater radius");
            check(mote.size() >= 0.11 && mote.size() <= 0.20,
                "motes have small solid model dimensions");
            check(CrystalBloomMotes.height(mote, 30.0) >= -28.0
                && CrystalBloomMotes.height(mote, 30.0) <= 52.0,
                "motes rise on the original eighty-block sheets");
            check(CrystalBloomMotes.brightness(mote, 24.0) >= 0.0,
                "mote brightness remains non-negative during its rise");
            check(CrystalBloomMotes.brightness(mote, 59.0) == 0.0,
                "motes disappear at the source CB_LATE cutoff");
        }
        for (boolean present : layers) check(present, "all five rising mote sheets are populated");
    }


    private static void crystalBloomGlitterUsesFiveExpandingSourceShells() {
        int seed = 0x51a7c0de;
        List<CrystalBloomGlitter.Shard> shards = CrystalBloomGlitter.layout(seed);
        check(shards.size() > 10_000 && shards.size() < 12_000,
            "five source glitter shells produce the expected sparse 3D model field");
        check(shards.equals(CrystalBloomGlitter.layout(seed)),
            "glitter shell layout is deterministic for the event seed");
        boolean[] shells = new boolean[CrystalBloomGlitter.SHELLS];
        for (CrystalBloomGlitter.Shard shard : shards) {
            shells[shard.shell()] = true;
            double directionLength = Math.sqrt(
                shard.cosLatitude() * shard.cosLatitude()
                    + shard.sinLatitude() * shard.sinLatitude());
            checkClose(1.0, directionLength, 1.0e-9,
                "glitter shard direction is normalized on its source sphere");
            check(shard.size() >= 0.16 && shard.size() <= 0.34,
                "glitter shard has a small solid model size");
            check(CrystalBloomGlitter.density(shard, 0.0) == 0.0,
                "glitter is absent at the instant of detonation");
        }
        for (boolean present : shells) check(present, "all five source glitter shells are populated");
        for (int shell = 0; shell < CrystalBloomGlitter.SHELLS; shell++) {
            check(CrystalBloomGlitter.radius(shell, 9.0) > CrystalBloomGlitter.radius(shell, 0.1),
                "each glitter shell expands during the ten-second burst");
            check(CrystalBloomGlitter.centerY(shell, 9.0) < CrystalBloomGlitter.centerY(shell, 0.1),
                "each glitter shell falls under the source gravity curve");
        }
    }

    private static void crystalBloomStumpsFollowOriginalBreakPlanes() {
        List<CrystalBloomStumps.Stump> stumps = CrystalBloomStumps.layout(0x1234abcd);
        check(stumps.size() >= 15, "lead spires and cluster leaders leave their original lower stumps");
        check(stumps.stream().anyMatch(stump -> stump.index() == 0),
            "first lead spire keeps its broken lower half");
        check(stumps.stream().noneMatch(stump -> stump.index() == 5),
            "central heart shatters whole and leaves no stump");
        for (CrystalBloomStumps.Stump stump : stumps) {
            check(stump.mesh().triangleCount() >= 12, "each stump is a closed clipped solid mesh");
            check(stump.visibleUntil() > 22.0, "stump persists through the detonation until its ground column is built");
        }
        int seed = 0x1234abcd;
        List<CrystalBloomStumps.Cluster> clusters = CrystalBloomStumps.clusters(seed);
        List<CrystalBloomStumps.Cluster> repeated = CrystalBloomStumps.clusters(seed);
        List<CrystalBloomStumps.Solid> solids = CrystalBloomStumps.solids(seed);
        check(solids.size() == stumps.size() + clusters.size(),
            "server block solids include every original stump and foot crystal");
        for (CrystalBloomStumps.Solid solid : solids) {
            check(solid.planes().size() >= 13 && solid.reach() > 0.0,
                "each persistent stump solid retains its convex source planes and reach");
            check(solid.family() >= 0 && solid.family() < 6,
                "persistent stump solid retains its original colour family");
            for (CrystalSpireMesh.PlaneSpec plane : solid.planes()) {
                check(Double.isFinite(plane.distance()) && Double.isFinite(plane.nx())
                    && Double.isFinite(plane.ny()) && Double.isFinite(plane.nz()),
                    "persistent stump solid planes remain finite");
            }
        }
        int expectedCount = 0;
        for (CrystalBloomStumps.Stump stump : stumps) {
            expectedCount += 4 + (int)(CrystalBloomGeometry.terrainRandom(stump.index(), seed, 40) * 5.0);
        }
        check(clusters.size() == expectedCount,
            "each surviving stump receives the exact source-determined number of foot crystals");
        check(clusters.size() == repeated.size(), "foot crystal count is deterministic");
        for (int i = 0; i < clusters.size(); i++) {
            CrystalBloomStumps.Cluster cluster = clusters.get(i);
            CrystalBloomStumps.Cluster same = repeated.get(i);
            check(cluster.parent() == same.parent() && cluster.index() == same.index()
                && Math.abs(cluster.x() - same.x()) < 1.0e-9
                && Math.abs(cluster.z() - same.z()) < 1.0e-9,
                "foot crystal placement is deterministic for the source seed");
            check(cluster.mesh().triangleCount() >= 12, "each foot crystal is a closed 3D hexagonal solid");
            check(cluster.family() >= 0 && cluster.family() < 6, "foot crystals retain one of six source families");
            checkClose(22.1 + Math.hypot(cluster.x(), cluster.z()) / 70.0,
                cluster.visibleFrom(), 1.0e-9, "foot crystals follow the original outward crater-dig schedule");
        }
    }

    private static void mothershipSdfProducesFullScaleSolidHull() {
        CrystalSpireMesh.Mesh hull = MothershipMesh.build();
        check(hull.triangleCount() > 1000, "Mothership SDF becomes a real closed 3D hull mesh");
        double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (CrystalSpireMesh.Vertex vertex : hull.vertices()) {
            minX = Math.min(minX, vertex.x()); maxX = Math.max(maxX, vertex.x());
            minY = Math.min(minY, vertex.y()); maxY = Math.max(maxY, vertex.y());
            minZ = Math.min(minZ, vertex.z()); maxZ = Math.max(maxZ, vertex.z());
        }
        check(minX < -540.0 && maxX > 540.0, "Mothership hull retains its full 1120-block length");
        check(minY <= 0.0 && maxY >= 150.0, "Mothership hull retains the source tier heights");
        check(minZ < -300.0 && maxZ > 300.0, "Mothership hull includes both sponsons");
    }

    private static void crystalBloomShockwaveMatchesSourceCurves() {
        checkClose(0.0, CrystalBloomShockwave.groundRadius(22.0), 1.0e-9,
            "ground shock front begins at detonation");
        checkClose(157.76, CrystalBloomShockwave.groundRadius(23.0), 1.0e-6,
            "ground shock front follows the original one-second radius");
        checkClose(348.5, CrystalBloomShockwave.groundRadius(24.5), 1.0e-6,
            "ground shock front applies the original late speed falloff");
        double peak = CrystalBloomShockwave.groundIntensity(23.0,
            CrystalBloomShockwave.groundRadius(23.0));
        double shoulder = CrystalBloomShockwave.groundIntensity(23.0,
            CrystalBloomShockwave.groundRadius(23.0) + 5.0);
        check(peak > shoulder * 2.7,
            "ground shock front retains its five-block Gaussian half-width");
        checkClose(40.0, CrystalBloomShockwave.domeRadius(22.0), 1.0e-9,
            "shock dome starts at the original 40-block radius");
        check(CrystalBloomShockwave.domeRadius(28.0) > 299.0,
            "shock dome expands toward the original 300-block radius");
        checkClose(16.0, CrystalBloomShockwave.domeWidth(23.0, 1.0), 1.0e-9,
            "shock dome screen-space limb width follows the source");
    }

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static void checkClose(double expected, double actual, double epsilon, String label) {
        check(Math.abs(expected - actual) <= epsilon, label + ": expected " + expected + ", got " + actual);
    }
}
