# Minecraft RTX Remix 1.20.1 backport with the Lightfix

[NVIDIA's RTX Remix for Minecraft](https://github.com/NVIDIAGameWorks/rtx-remix-minecraft) path traces Minecraft 1.21.1.
This repository is a fork of it that adds two things:

1. **A Minecraft 1.20.1 (Fabric) port of the renderer**, as a new version layer in `versions/1.20.1/` next to
   NVIDIA's `versions/1.21.1/`. Everything shared stays in `renderer-core/`.
2. **The Lightfix**: water and glass colour the light that passes through them (torch light, sun, sky seen through
   glass, bounce light), plus a settings page for it. It is real source here, not a binary patch of a release jar.

It is not affiliated with NVIDIA, Mojang or Microsoft. NVIDIA's own README is [`README.md`](../README.md) at the root.
No NVIDIA binary is in this repository: the runtime is fetched by NVIDIA's build, and the Lightfix runtime is built
from it by the scripts in [`lightfix/`](../lightfix).

## Status

| Item | State |
|---|---|
| 1.20.1 layer builds and its tests pass (`./gradlew test`), NVIDIA's 1.21.1 layer still builds and passes | Yes |
| All 72 mixins apply in a real production (intermediary-mapped) client | Yes, checked by loading every target |
| The world renders: terrain, entities, sky, clouds, particles, menus | Yes, checked with an offline test client and screenshots of the game framebuffer |
| Settings pages and the Lightfix page lay out correctly | Yes, same method |
| Lightfix runtime reproduces the one tested on 1.21.1 byte for byte | Yes (md5 `ee60f8b3a7db538155734fd848ce0bfd`) |
| Lightfix effects on 1.20.1 (tint by thickness, contact faces, sky through glass, scatter, ...) | **Smoke-tested only**: it loads, the options are written, nothing errors. The same effects were confirmed in game on 1.21.1; confirming each on 1.20.1 is open |
| Far-chunk visibility optimisation and integrated-server chunk pacing of the 1.21.1 layer | Not ported: vanilla traversal is used, so performance at high render distance may be lower |
| Forge, NeoForge | Not ported |
| Release installer | Not made yet: build from source |

Found a bug? Open an issue with `logs/latest.log` and, for rendering problems, a screenshot.

## Settings

In game: Options, RTX Remix Settings, **Light Transform Modifications**. The master switch (Numpad 1 by default) turns
everything off and gives back the shipped rendering exactly.

| Setting | Effect |
|---|---|
| Master switch | Off = NVIDIA's rendering (shaders, geometry, options) |
| GI Spread and reach | Off, Low (default), Medium, High: Russian roulette and the indirect ray spread |
| Glass Color Saturation, Glass Pane Depth Effect | How strongly glass colours the light and what you see through a pane |
| Glass Block Depth, Water Blue | Block tint depth and water blue transmittance; apply after a resource reload |
| Texture blend/horizon fix | Stops neighbouring block textures blending at coarse mips (violet GI, red tints, glowing distant blocks) |
| Better translucent scatter (Experimental) | Light also shines through quartz and similar blocks; off by default |
| Fast light fade | Cached light fades in 10 frames instead of lingering for seconds |
| Glass Layer Gap, Water Off Glass, Water Surface Underside | Geometry switches for glass and water faces that touch |
| Sun Size | Bigger sun and moon give softer shadow edges |
| Hotkeys | Master switch, Water Underside and Water Off Glass keys, assignable here |

How and why each one works: [`lightfix/docs/TECHNICAL.md`](../lightfix/docs/TECHNICAL.md).

## Build and install

You need Windows, JDK 21, the Visual Studio C++ tools (NVIDIA's build compiles the JNI bridge), Python 3 with Pillow
only for the pack converter, and [Khronos SPIRV-Tools](https://github.com/KhronosGroup/SPIRV-Tools) (`spirv-as`,
`spirv-dis`, `spirv-val`) for the Lightfix runtime. Java 17 runs the result.

```powershell
# 1. build the mod; this also fetches NVIDIA's pinned runtime into remix-runtime/
.\gradlew.bat package "-PmcVersion=1.20.1" "-Ploader=fabric" -Parch=win64
# the jar is in versions/1.20.1/fabric/build/distributions/

# 2. build the Lightfix runtime from the pinned runtime (a few minutes)
python lightfix\build_patched_runtime.py --dll remix-runtime\win64\d3d9.dll `
    --out d3d9.lightfix.dll --spirv-tools C:\path\to\spirv-tools

# 3. put it into the jar
python lightfix\make_lightfix_jar.py --jar <the jar from step 1> --dll d3d9.lightfix.dll `
    --out rtx-remix-renderer-1.20.1-lightfix.jar
```

Without steps 2 and 3 you get the plain 1.20.1 backport, which has the settings page but no shader fix. Put the jar and
`fabric-api-0.92.12+1.20.1` in the `mods` folder of a Minecraft 1.20.1 instance with Fabric Loader 0.16.10 or newer.

The RTX Remix Materials resource pack is published for 1.21.1. `versions/1.20.1/materials-pack/convert_materials_pack.py`
converts your copy of it for 1.20.1; see the README beside it. Converted packs are not committed.

## Layout

| Path | What |
|---|---|
| `renderer-core/` | Version-neutral renderer (NVIDIA), plus `lightfix/LightFixState` |
| `versions/1.20.1/` | The 1.20.1 layer: `minecraft/` (shared integration) and `fabric/` (loader adapter) |
| `versions/1.20.1/materials-pack/` | Converter for the Materials pack |
| `lightfix/` | Runtime patch scripts, the runtime build and jar scripts, and the technical notes |
| `versions/1.21.1/` | NVIDIA's layer, unchanged |

## Credits and licence

The renderer is NVIDIA's work, licensed Apache-2.0; their headers are kept on every file that came from them. The
changes and additions here are Apache-2.0 too ([`LICENSE`](../LICENSE)). The texture blend finding (atlas mip bleed) is
credited to kazumasa200. The RTX Remix Materials pack is by an art team at NVIDIA under CC BY 4.0.

If this is useful to you, support is appreciated and nothing is paywalled: https://www.patreon.com/cw/Purrsian
