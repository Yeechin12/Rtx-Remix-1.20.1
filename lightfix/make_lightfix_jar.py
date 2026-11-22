#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Put the light-fix runtime into a built mod jar.

    python make_lightfix_jar.py --jar rtx-remix-renderer-fabric-mc1.20.1-...-win64.jar \
        --dll d3d9.lightfix.dll --out rtx-remix-renderer-fabric-mc1.20.1-...-win64-lightfix.jar

The jar is the one `gradlew package -Parch=win64` makes: it embeds NVIDIA's pinned runtime as
native/remix-sdk-win64/d3d9.dll. This copies the jar entry by entry and replaces only that one file with the
patched runtime from build_patched_runtime.py. The jar version marker is untouched, so the mod extracts the
runtime on first launch exactly as before, and NVIDIA's build and its read-only runtime cache are never modified.
"""
import argparse
import hashlib
import sys
import zipfile

ENTRY = 'native/remix-sdk-win64/d3d9.dll'
PRISTINE_MD5 = '1ae89b5ebcd2a4dad175d96b1806d5f0'


def md5(data):
    return hashlib.md5(data).hexdigest()


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--jar', required=True, help='the packaged mod jar (pristine runtime inside)')
    ap.add_argument('--dll', required=True, help='the patched runtime from build_patched_runtime.py')
    ap.add_argument('--out', required=True, help='the jar to write')
    a = ap.parse_args()
    if a.jar == a.out:
        sys.exit('--out must be a different file')

    with open(a.dll, 'rb') as f:
        patched = f.read()
    with zipfile.ZipFile(a.jar) as zin:
        if ENTRY not in zin.namelist():
            sys.exit(f'{a.jar} has no {ENTRY}: build it with -Parch=win64')
        inside = md5(zin.read(ENTRY))
        if inside != PRISTINE_MD5:
            sys.exit(f'{ENTRY} in the jar is not the pinned runtime (md5 {inside}, want {PRISTINE_MD5})')
        with zipfile.ZipFile(a.out, 'w') as zout:
            for info in zin.infolist():
                data = patched if info.filename == ENTRY else zin.read(info)
                zout.writestr(info, data, compress_type=info.compress_type)

    with zipfile.ZipFile(a.out) as z:
        assert z.testzip() is None
        assert md5(z.read(ENTRY)) == md5(patched)
    print(f'wrote {a.out} with {ENTRY} md5 {md5(patched)}')


if __name__ == '__main__':
    main()
