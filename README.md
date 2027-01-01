# MCmod_Iris_quadaFork

A fork of [Iris](https://github.com/IrisShaders/Iris) (IrisShaders), on top of Iris `1.12.6` for Minecraft 26.4.1.
It splits translucent drawing into several passes, so a shader pack can blend translucency order-independently (OIT).
The changes in this fork were written with an AI coding tool (Claude Code) and checked in real use by the maintainer.

## At a glance

| Item | Value |
|---|---|
| Version | `1.12.6.1+mc26.4.1` (upstream `1.12.6` + fork build 1) |
| Target | Minecraft 26.4.1, Fabric, client only (NeoForge is not built) |
| Build JDK | 25 |
| Swapping in | Remove the upstream `iris-fabric-*.jar` and add this jar (same mod id `iris`, settings kept) |
| Shader packs | Packs that do not use the fork's values run exactly as on upstream |

Downloads are on the [Releases](https://github.com/kwangsoo-assemble/MCmod_Iris_quadaFork/releases) page.

## What it does

- Draws the translucent batch in several passes when a pack uses `radOitPass`.
- Skips empty draws per pass, and logs per-pass timing, when the pack asks for it.
- Draws stacked mod particles once instead of four times, when the pack supports it.
- Loads shader packs faster on Vulkan, by leaving most shader optimization to the graphics driver.
- Builds a smaller particle shader per material when a mod names the material in its pipeline.
- Adds the blend name `RAD_MAX`.
- Keeps the vanilla stencil test when it swaps in a pack program.
- Lets another mod draw its own work inside each translucent pass.
- Widens particle vertices for upstream's particle IDs only when the pack has `particle.properties`.

## More

The [wiki](https://github.com/kwangsoo-assemble/MCmod_Iris_quadaFork/wiki) has the details.

- [Translucent passes](https://github.com/kwangsoo-assemble/MCmod_Iris_quadaFork/wiki/Translucent-Passes): the passes, pass skipping, timing and MAX blend
- [Stencil and hooks](https://github.com/kwangsoo-assemble/MCmod_Iris_quadaFork/wiki/Stencil-And-Hooks): stencil follow-through and the between-pass hook
- [For pack authors](https://github.com/kwangsoo-assemble/MCmod_Iris_quadaFork/wiki/For-Pack-Authors): what a pack uses
- [Building](https://github.com/kwangsoo-assemble/MCmod_Iris_quadaFork/wiki/Building)
- [History](https://github.com/kwangsoo-assemble/MCmod_Iris_quadaFork/wiki/History)

## License

LGPL-3.0 (`LICENSE`), the same as upstream.
