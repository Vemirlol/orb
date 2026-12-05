# Original-event fidelity requirements

This document is the acceptance checklist for the four-event NeoForge port. A successful Java build or a valid WGSL parse is not evidence that an event is faithfully ported.

## Non-negotiable acceptance criteria

Each event is incomplete until all three layers match the original source:

1. **World consequences:** the same terrain/block edits, timing, debris, damage/removal behavior, and protected-block rules. Edits must be bounded, chunk-safe, and scheduled so the server does not freeze.
2. **Visual effects:** the original animation, geometry, materials, color, lighting, depth interaction, particles, sounds, camera response, and event timing. Vanilla particles may supplement an effect but must not replace the original effect.
3. **Geometry/models:** preserve the original shape, dimensions, orientation, motion, and procedural detail. In the source project, ships and several large objects are generated in WGSL; these are not standalone model files. Porting them means porting their procedural shader geometry, not substituting particle silhouettes or generic entity models.

No approximation may be described as the original effect. A feature is marked complete only after source-level comparison and in-game validation.

## Source-to-port map

| Event | Original implementation | Required result |
|---|---|---|
| Mothership | `mod/src/strike.rs` (`mothership_plan`, `mothership_crater`); `shaders/strike.wgsl`; shared Horizon post pass | Procedural mothership hull and flight/arrival/departure; charging beam and sweep; original crater/shaft/trench and all staged terrain edits; matching sounds, particles and camera response |
| Downfall | `mod/src/strike.rs` (`downfall_plan`, `df_impact`, `df_level`, `df_cut`, `df_pile`, `df_forceload`); `shaders/downfall.wgsl`; shared Horizon post pass | Same mothership geometry and flight, roof batteries, meteor approach/split/impacts, falling/crashing ship, wreckage, gouge/crater, black-hole ingestion/collapse, staged terrain and entity effects |
| Crystal Bloom | `mod/src/strike/crystal.rs` (`cb_place`, `cb_form`, `cb_break`, `cb_chunks`, `CbSolid::column`, `crystalbloom_plan`); `shaders/strike.wgsl` | Same 46-spire layout, crystal families, procedural meshes, growth and shatter; same shard trajectories, crater/well, stumps, fissures, frost and block aftermath |
| Tsunami | `mod/src/strike/tsunami.rs` (`TsGeo`, swath/read/edit pipeline); `shaders/tsunami.wgsl`; shared Horizon post pass | Same procedural water surface and wave motion; same debris response and player carry; same staged swath terrain transformation, wreckage, protected blocks and entity effects |

## Concrete source facts to preserve

- **Crystal Bloom:** 46 procedural spires; the source has six early lead spires, a crater bowl of about 88 blocks radius, a central well about 10 blocks radius, depth parameters and nine outward fissures reaching up to about 205 blocks. The original aftermath is not a few decorative amethyst stumps: it includes the crater, bedrock-directed well, fractured spires/shards, fissures and crystal-frosted land.
- **Tsunami:** the source describes a wave about 320 blocks high and more than five kilometres wide, crossing the land at about 100 blocks/second. Its terrain swath is roughly 690 blocks wide, with source-defined material classification, protected blocks, scouring, debris and chunk-staged edits. The shader's water surface is procedural geometry, not a particle line.
- **Downfall:** the source includes a large ship crash path, a crater at the stern impact, a long gouge/slide, wreckage piles, and a black-hole stage that draws in nearby land. These are separate timed stages and cannot be replaced by one small crater or a portal-particle effect.
- **Mothership:** the ship and beam are procedural post-pass geometry; the beam's sweep has a corresponding staged terrain trench/crater operation.

## Current port status at this commit

The Java event classes still contain particle stand-ins. In particular, the current Crystal Bloom aftermath places only small inert remnants, the Tsunami class does not implement the original terrain swath, and Mothership/Downfall use particle silhouettes rather than the original procedural ship geometry. These are known incomplete areas, not accepted final behavior.

The WGSL resources and shared Horizon prelude are preserved and pass Naga validation when composed with the source's shared shader code. That validation checks WGSL parsing/semantics only; it does not mean Minecraft executes those shaders.

## Porting order

1. Implement and test the client renderer adapter: scene color/depth, camera/frame uniforms, per-event parameter block, event data buffer, shader pass lifecycle and render-target safety.
2. Port the original event parameter/timeline and deterministic geometry inputs; synchronize authoritative event state from server to every client.
3. Port each event's terrain consequences and protected-block rules as staged server work with bounded per-tick budgets and explicit chunk-loading policy.
4. Replace particle silhouettes with the original procedural geometry and materials. Keep supplemental vanilla particles only where the source uses them.
5. Validate each event in a disposable world against the source timeline and geometry before calling it complete.

## Safety constraints for multiplayer

- The server is authoritative for event start, seed, target and world edits; all clients receive the same event state.
- Do not silently force-load thousands of chunks. Any chunk ticketing must be bounded, tracked and always released on completion, cancellation or server stop.
- Never overwrite block entities or protected blocks unless the original explicitly does so and the user has opted into that destructive behavior.
- Do not execute unbounded world edits on a single server tick. Preserve source ordering/timing using a staged work queue.
- Keep the existing 180-second manual activation and one-event-at-a-time behavior unless the user changes it.
