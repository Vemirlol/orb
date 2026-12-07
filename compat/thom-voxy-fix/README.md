# The Heart of Magic — Voxy Compatibility

Client-side compatibility patch for Minecraft 1.21.1 / NeoForge 21.1.x and Voxy 0.6.0.

At the beginning of Voxy 0.6.0's `VoxyRenderSystem.renderOpaque()`, the mod reads
`GL_DRAW_FRAMEBUFFER_BINDING` and throws `IllegalStateException` if it is zero.
This patch restores Minecraft's main render target before Voxy snapshots the
source framebuffer. If no non-default main target is available, it cancels only
that Voxy rendering pass to avoid a client crash.

The patch does not disable The Heart of Magic, Voxy, Iris, Sodium, shaders, spell
entities, spell models, or post-processing effects.

Install this JAR on the client alongside the existing mods. No server installation
is required.
