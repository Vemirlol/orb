# Orbital Events — NeoForge 1.21.1

Standalone NeoForge project for porting four events from Orbital Laser to Minecraft Java Edition.

## Current status: early development, not a release

The repository now contains:
- four manually used designator items with original 16×16 icon artwork and Russian/English names;
- the source-derived deterministic Crystal Bloom layout for all 46 spires;
- a Java port of the original Tsunami wave kinematics (42-second timeline, speed curve, face profile, envelope, drain and player-impact timing);
- a server-side 180-second launch queue saved to world data, so the countdown survives server restarts;
- a moving Tsunami particle front driven by the ported wave geometry;
- source-timed Mothership arrival, hull-silhouette, beam and 100-block sweep particle sequence;
- source-timed Downfall hull, battery-fire, meteor-fall, impact and black-hole particle sequence;
- original item textures/models and localized names stored in the correct Minecraft resource path;
- 17 original OGG sound assets with server-triggered cues timed to the four event sequences.

**This is still not a faithful/complete port and is not ready for a valuable survival world.** Mothership and Downfall now have source-timed server-particle sequences, but their original 3D ship/meteor meshes, client-side animation and terrain aftermath are not implemented. Crystal Bloom uses a low-resolution block/particle stand-in, not the original animated 3D spires and shatter. Tsunami currently renders a particle front only; the original GPU water mesh, carried-player sequence and staged terrain aftermath are not implemented. A first set of original audio cues is integrated, but the complete distance-aware sound mix is not.

## Known limitations

- The queued 180-second countdown is saved with the world. An event that has already started is not yet resumed if the server stops.
- Only one event can be queued at a time across the server.
- No custom ship meshes, client renderer or shader port yet; only a subset of the original event sound cues is integrated.
- World damage is simplified and not source-equivalent. Test only in a disposable world.
- The event geometry is being ported in stages; math being ported does not imply the full event is implemented.

## Build

Java 21, Minecraft 1.21.1, NeoForge 21.1.172. GitHub Actions builds a development JAR artifact from the main branch.

## Attribution

The source-derived geometry and event concepts are ported from Orbital Laser by Stink-O, under the MIT License. See `LICENSE`. Original project: https://github.com/Stink-O/orbital-laser
