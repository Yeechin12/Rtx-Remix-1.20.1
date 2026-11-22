# Materials Pack For Minecraft 1.20.1

The RTX Remix Materials resource pack is published for Minecraft 1.21.1. It is
plain textures with no models, so it converts to 1.20.1 mechanically.
`convert_materials_pack.py` does it:

```powershell
python convert_materials_pack.py RTX-Remix-Materials-0.61.0.zip RTX-Remix-Materials-0.61.0-mc1.20.1.zip
```

It needs only Python 3 and a Minecraft 1.20.1 client jar (found in the
Minecraft launcher, Modrinth, Prism or Loom locations, or passed as
`--vanilla-jar`). The converted zip goes in the `resourcepacks` folder like the
original.

What it changes, checked against the real 1.20.1 texture set:

- `pack_format` 34 becomes 15.
- `block/short_grass` and its `_n`, `_s` and `_sss` sidecars become
  `block/grass`, the same texture under its 1.20.1 name.
- Textures for blocks and items 1.20.1 does not have (tuff bricks, copper bulbs
  and grates, copper trapdoors, the mace) are dropped.
- `entity/bat` is dropped. The 1.21 bat texture is 32x32 and 1.20.1's is 64x64,
  so the pack's bat would be drawn from the wrong regions. The vanilla bat has
  no PBR maps.

Everything else is copied byte for byte. The pack is CC BY 4.0, so the
converted README lists each change. Converted packs are not committed here;
convert your own copy.

The mod's built-in baseline textures under
`versions/1.20.1/minecraft/main/resources/assets/minecraft/` follow the same
rules: `grass_s.png` and `grass_sss.png` instead of the `short_grass` pair, and
no copper bulb glow maps.
