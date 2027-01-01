#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Convert the RTX Remix Materials resource pack from Minecraft 1.21.1 to 1.20.1.

The Materials pack is plain textures (albedo, LabPBR _n/_s sidecars, the mod's
_sss sidecars and animation .mcmeta files) with no models, so a conversion only
has to deal with what differs between the two game versions' texture sets:

* pack_format: 34 (1.21.1) becomes 15 (1.20.1).
* A texture renamed between the versions keeps its content under a new name
  (RENAMES): 1.21 block/short_grass is block/grass in 1.20.1.
* A texture for something 1.20.1 does not have (tuff bricks, copper bulbs,
  copper grates, the mace, ...) is dropped. They are found by looking the
  texture up in a real 1.20.1 client jar, so a newer pack release that covers
  more 1.21 content converts without editing this file.
* A texture the two versions lay out differently is dropped, because its
  model would sample the wrong region (the bat: 64x64 in 1.20.1, 32x32 in
  1.21). Every texture is checked against the pack's own scale (4x vanilla for
  the 64x pack); one whose width scale differs is a different layout. Only the
  width is compared, since animated strips legitimately differ in height.

Nothing else is modified: textures are copied byte for byte. The pack is
CC BY 4.0, which asks that changes be indicated, so README.txt gets a
"Changes" section naming every rename and removal.

Usage:
    python convert_materials_pack.py RTX-Remix-Materials-0.61.0.zip OUT.zip [--vanilla-jar CLIENT_1.20.1.jar]
"""
import argparse
import collections
import glob
import json
import os
import re
import struct
import sys
import tempfile
import zipfile

TARGET = "1.20.1"
TARGET_PACK_FORMAT = 15
TEXTURES = "assets/minecraft/textures/"

# Stem renames, applied to the albedo, every sidecar and the .mcmeta alike.
RENAMES = {
    "block/short_grass": "block/grass",
}

STEM = re.compile(r"^(?P<stem>.*?)(?:_(?P<kind>n|s|e|sss))?\.png(?P<meta>\.mcmeta)?$")


def find_vanilla_jar(explicit):
    if explicit:
        return explicit
    home = os.path.expanduser("~")
    appdata = os.environ.get("APPDATA", os.path.join(home, "AppData", "Roaming"))
    patterns = [
        os.path.join(appdata, ".minecraft", "versions", TARGET, TARGET + ".jar"),
        os.path.join(appdata, "ModrinthApp", "meta", "versions", TARGET + "-*", TARGET + "-*.jar"),
        os.path.join(appdata, "PrismLauncher", "libraries", "com", "mojang", "minecraft", TARGET, "*client.jar"),
        os.path.join(home, ".gradle", "caches", "fabric-loom", TARGET, "minecraft-client.jar"),
    ]
    for pattern in patterns:
        for path in sorted(glob.glob(pattern)):
            return path
    sys.exit("No Minecraft %s client jar found; pass --vanilla-jar." % TARGET)


def png_size(data):
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError("not a PNG")
    return struct.unpack(">II", data[16:24])


def plan(src, vanilla_names, vanilla):
    """Decide the fate of every texture file: returns (kept, dropped, renamed, scale)."""
    planned, dropped, renamed = [], collections.OrderedDict(), []
    for info in src.infolist():
        name = info.filename
        if info.is_dir() or not name.startswith(TEXTURES):
            continue
        rel = name[len(TEXTURES):]
        m = STEM.match(rel)
        if not m:
            dropped[name] = "not a recognised texture file"
            continue
        stem = m.group("stem")
        new_stem = RENAMES.get(stem, stem)
        if TEXTURES + new_stem + ".png" not in vanilla_names:
            dropped[name] = "no %s in Minecraft %s" % (new_stem + ".png", TARGET)
            continue
        out = TEXTURES + new_stem + rel[len(stem):]
        planned.append((info, out, new_stem, bool(m.group("meta"))))
        if new_stem != stem:
            renamed.append((name, out))

    # The pack is a uniform multiple of vanilla; an outlier is a different layout.
    ratios = collections.Counter()
    width_scale = {}
    for info, out, new_stem, is_meta in planned:
        if is_meta:
            continue
        pack_w, _ = png_size(src.read(info.filename))
        vanilla_w, _ = png_size(vanilla.read(TEXTURES + new_stem + ".png"))
        width_scale[info.filename] = pack_w / vanilla_w
        ratios[pack_w / vanilla_w] += 1
    if not ratios:
        sys.exit("no textures left to convert")
    scale = ratios.most_common(1)[0][0]
    odd_stems = set(s for info, out, s, is_meta in planned
                    if not is_meta and width_scale[info.filename] != scale)

    kept = []
    for info, out, new_stem, is_meta in planned:
        if new_stem in odd_stems:
            dropped[info.filename] = "texture layout differs from Minecraft %s (pack is %gx vanilla)" % (TARGET, scale)
        else:
            kept.append((info, out))
    if len(set(o for _, o in kept)) != len(kept):
        sys.exit("two pack files would be written to the same name")
    return kept, dropped, renamed, scale


def changes_text(renamed, dropped):
    lines = ["Changes", "-------", "",
             "This copy was converted from the Minecraft 1.21.1 release of the pack for",
             "Minecraft %s (pack_format %d) by convert_materials_pack.py. It is" % (TARGET, TARGET_PACK_FORMAT),
             "licensed under the same CC BY 4.0 terms as the original; textures are copied",
             "unchanged apart from the renames below.", ""]
    if renamed:
        lines.append("Renamed (same content, the name Minecraft %s uses):" % TARGET)
        lines += ["  %s -> %s" % (a[len(TEXTURES):], b[len(TEXTURES):]) for a, b in renamed]
        lines.append("")
    if dropped:
        lines.append("Removed (Minecraft %s has no such texture, or lays it out differently):" % TARGET)
        lines += ["  " + n[len(TEXTURES):] for n in sorted(dropped)]
        lines.append("")
    return "\n".join(lines)


def write_pack(src, kept, renamed, dropped, dest):
    with zipfile.ZipFile(dest, "w", zipfile.ZIP_DEFLATED) as out_zip:
        def put(info, out_name, data):
            zi = zipfile.ZipInfo(out_name, date_time=info.date_time)
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = info.external_attr
            out_zip.writestr(zi, data)

        for info in src.infolist():
            n = info.filename
            if info.is_dir() or n.startswith(TEXTURES):
                continue
            if n == "pack.mcmeta":
                meta = json.loads(src.read(n).decode("utf-8"))
                meta["pack"]["pack_format"] = TARGET_PACK_FORMAT
                # A range written for the source version would contradict pack_format 15; 1.20.1
                # reads the single format, so the range goes.
                meta["pack"].pop("supported_formats", None)
                # description may be a text component (dict/list), not only a string; only a string
                # gets the suffix, a component is left exactly as the pack wrote it.
                description = meta["pack"].get("description", "")
                if isinstance(description, str):
                    meta["pack"]["description"] = description + " (converted for Minecraft %s)" % TARGET
                put(info, n, (json.dumps(meta, indent=4) + "\n").encode("utf-8"))
            elif n == "README.txt":
                text = src.read(n).decode("utf-8").replace("Minecraft Java Edition 1.21.1", "Minecraft Java Edition " + TARGET)
                put(info, n, (text.rstrip("\n") + "\n\n\n" + changes_text(renamed, dropped)).encode("utf-8"))
            else:
                put(info, n, src.read(n))
        for info, out_name in kept:
            put(info, out_name, src.read(info.filename))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("source", help="RTX Remix Materials pack zip for Minecraft 1.21.1")
    ap.add_argument("dest", help="zip to write for Minecraft " + TARGET)
    ap.add_argument("--vanilla-jar", help="Minecraft %s client jar (found automatically when omitted)" % TARGET)
    args = ap.parse_args()
    if os.path.abspath(args.source) == os.path.abspath(args.dest):
        sys.exit("dest must not be the source")

    vanilla = zipfile.ZipFile(find_vanilla_jar(args.vanilla_jar))
    src = zipfile.ZipFile(args.source)
    kept, dropped, renamed, scale = plan(src, set(vanilla.namelist()), vanilla)

    # Write beside the destination and rename over it, so a failure mid-conversion (a malformed
    # pack.mcmeta, a full disk) never leaves a half-written zip where a good pack was expected.
    dest_dir = os.path.dirname(os.path.abspath(args.dest))
    fd, tmp_dest = tempfile.mkstemp(prefix=".convert-materials-", suffix=".zip", dir=dest_dir)
    os.close(fd)
    try:
        write_pack(src, kept, renamed, dropped, tmp_dest)
        os.replace(tmp_dest, args.dest)
    except BaseException:
        try:
            os.unlink(tmp_dest)
        except OSError:
            pass
        raise

    print("source      : %s" % args.source)
    print("vanilla jar : %s" % vanilla.filename)
    print("pack scale  : %gx vanilla" % scale)
    print("written     : %s (%d texture files kept)" % (args.dest, len(kept)))
    print("renamed     : %d files" % len(renamed))
    for a, b in renamed:
        print("    %s -> %s" % (a[len(TEXTURES):], b[len(TEXTURES):]))
    print("dropped     : %d files" % len(dropped))
    for n, why in dropped.items():
        print("    %-52s %s" % (n[len(TEXTURES):], why))


if __name__ == "__main__":
    main()
