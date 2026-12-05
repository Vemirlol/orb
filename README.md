# Orbital Events — NeoForge 1.21.1

Standalone NeoForge project for porting four events from Orbital Laser to Minecraft Java Edition.

## Current status: early development, not a release

The repository now contains:
- four manually used designator items with original 16×16 icon artwork and Russian/English names;
- the source-derived deterministic Crystal Bloom layout for all 46 spires;
- a Java port of the original Tsunami wave kinematics (42-second timeline, speed curve, face profile, envelope, drain and player-impact timing);
- a server-side 180-second launch queue;
- an initial moving Tsunami particle front that uses the ported geometry and does not force-load chunks.

**This is still not a faithful/complete port and is not ready for a valuable survival world.** The current Mothership and Downfall effects remain rough prototypes. Crystal Bloom uses a low-resolution block/particle stand-in, not the original animated 3D spires and shatter. Tsunami currently renders a particle front only; the original GPU water mesh, carried-player sequence, sounds and staged terrain aftermath are not implemented.

## Known limitations

- The launch queue is in memory and is lost if the server stops.
- Only one event can be queued at a time across the server.
- No custom ship meshes, client renderer, shader port or original sound integration yet.
- World damage is simplified and not source-equivalent. Test only in a disposable world.
- The event geometry is being ported in stages; math being ported does not imply the full event is implemented.

## Build

Java 21, Minecraft 1.21.1, NeoForge 21.1.172. GitHub Actions builds a development JAR artifact from the main branch.

## Attribution

The source-derived geometry and event concepts are ported from Orbital Laser by Stink-O, under the MIT License. See `LICENSE`. Original project: https://github.com/Stink-O/orbital-laser
