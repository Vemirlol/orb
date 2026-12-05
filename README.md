# Orbital Events — NeoForge 1.21.1

Standalone NeoForge project for a Java port of four Orbital Laser events.

## Current status: development scaffold only

The project currently registers four manual-use items and a server-side event queue with a 180-second delay. **The event implementations are temporary bounded prototypes, not faithful reproductions of the original events.** They do not reproduce Horizon's shaders, geometry, animations, full strike plans, audio, or world simulation.

Events:
- Mothership
- Downfall
- Crystal Bloom
- Tsunami

## Known limitations — do not use in a valuable world yet

- The queue is in memory and is lost when the server stops.
- Only one event can be queued at a time.
- The four effects are simplified test implementations.
- Item models/textures and custom client rendering are not yet implemented.
- The Tsunami is not the original moving wave; Downfall and Mothership are not the original animated ship sequences.
- Full port requires reimplementing the source strike plans and shaders in Java/NeoForge.

The current code avoids forced chunk loading and skips block entities in crater edits. Still, test only in a disposable world.

## Build

Java 21, Minecraft 1.21.1, NeoForge 21.1.172:

`./gradlew build`

GitHub Actions builds a development artifact when the project changes. A successful build only means this scaffold compiles; it does not mean the four events are complete.
