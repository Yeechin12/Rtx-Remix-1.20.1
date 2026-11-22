#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Build the light-fix runtime (patched d3d9.dll) from NVIDIA's pinned RTX Remix runtime.

    python build_patched_runtime.py --dll <pinned runtime>/d3d9.dll --out d3d9.lightfix.dll --spirv-tools <dir>

The pinned runtime is the one the build fetches into remix-runtime/win64 (packman package
minecraft-rtx2-a00da12a): d3d9.dll, 309,016,064 bytes, md5 1ae89b5ebcd2a4dad175d96b1806d5f0. The script refuses any
other file. --spirv-tools is a folder with spirv-as, spirv-dis and spirv-val (Khronos SPIRV-Tools).

Two stages, both size-preserving patches of the SPIR-V shaders embedded in the DLL:

  1. runtime-patch/build_runtime.py: shadow rays and bounce rays absorb by distance travelled, the sky through glass
     keeps its tint, thin glass depth, water reflections, the NEE cache tint, the texture blend (mip cap) patch and
     the live on/off channel. This is what the settings menu switches.
  2. Better translucent scatter (experimental, off by default): sss_gi_patch.py (primary rays) and sss_bounce_patch.py
     (bounce rays, the modules listed in runtime-patch/bounce_targets.json) let light pass through subsurface blocks
     such as quartz. These modules grow, so module_relocate.py moves them to a new PE section.

The result is checked against the md5 of the runtime this was developed with; a mismatch means a tool or script
changed and is reported (the file is still written).
"""
import argparse
import hashlib
import json
import os
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
PATCHES = os.path.join(HERE, 'runtime-patch')

PRISTINE_MD5 = '1ae89b5ebcd2a4dad175d96b1806d5f0'
PRISTINE_SIZE = 309016064
STAGE1_MD5 = 'bf6e363954b40068a1543d3760a712cd'
FINAL_MD5 = 'ee60f8b3a7db538155734fd848ce0bfd'

# the options of the shipped light fix (see README: what each one does)
STAGE1_ARGS = ['--k', '0.5', '--glass-clear', '0.9', '--bounce-clear', '0.9', '--live-flag', '--sat-slider',
               '--pane-depth', '--psr-water', '--water-reflect', '--sss-psr', '--nee-reservoir', '--mip-cap', '5']

# integrate_direct (ray tracing compute) modules; the patch checks the bindings itself and refuses anything else
INTEGRATE_DIRECT = [0x0b680700, 0x0b841860]


def md5(data):
    return hashlib.md5(data).hexdigest()


def tool(tools, name):
    for cand in (os.path.join(tools, name + '.exe'), os.path.join(tools, name)):
        if os.path.isfile(cand):
            return cand
    sys.exit(f'{name} not found in {tools}')


def run(args, **kw):
    r = subprocess.run(args, capture_output=True, text=True, **kw)
    if r.returncode != 0:
        sys.exit(f'{os.path.basename(args[0])} failed ({r.returncode}):\n{r.stdout}\n{r.stderr}')
    return r.stdout


def patch_module(tools, work, data, off, size, patcher, suffix, key):
    """Disassemble one module, run a patcher on it, reassemble and validate. Returns (bytes or None, info)."""
    base = os.path.join(work, f'{off:08x}')
    spv, dis, pdis, out = base + '.spv', base + '.dis', base + '.' + suffix + '.dis', base + '.' + suffix + '.spv'
    with open(spv, 'wb') as f:
        f.write(data[off:off + size])
    run([tool(tools, 'spirv-dis'), spv, '-o', dis])
    stdout = run([sys.executable, '-I', os.path.join(PATCHES, patcher), dis, pdis])
    info = json.loads(stdout.strip().splitlines()[-1])
    patched = None
    if info.get(key, 0) > 0:
        run([tool(tools, 'spirv-as'), '--target-env', 'vulkan1.2', '--preserve-numeric-ids', pdis, '-o', out])
        run([tool(tools, 'spirv-val'), '--target-env', 'vulkan1.2', '--scalar-block-layout', out])
        with open(out, 'rb') as f:
            patched = f.read()
    for p in (spv, dis, pdis, out):
        if os.path.exists(p):
            os.remove(p)
    return patched, info


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--dll', required=True, help='the pinned runtime d3d9.dll')
    ap.add_argument('--out', required=True, help='where to write the patched runtime')
    ap.add_argument('--spirv-tools', required=True, help='folder with spirv-as, spirv-dis, spirv-val')
    ap.add_argument('--work', default=None, help='scratch folder (default: a temporary one)')
    ap.add_argument('--no-scatter', action='store_true', help='stop after stage 1 (no better translucent scatter)')
    a = ap.parse_args()

    with open(a.dll, 'rb') as f:
        pristine = f.read()
    if len(pristine) != PRISTINE_SIZE or md5(pristine) != PRISTINE_MD5:
        sys.exit(f'{a.dll} is not the supported runtime (want {PRISTINE_SIZE} bytes, md5 {PRISTINE_MD5}; '
                 f'got {len(pristine)} bytes, md5 {md5(pristine)})')

    work = a.work or tempfile.mkdtemp(prefix='lightfix_runtime_')
    os.makedirs(work, exist_ok=True)

    print('stage 1: light fix shaders (this takes a few minutes)')
    stage1 = os.path.join(work, 'stage1.dll')
    print(run([sys.executable, '-I', os.path.join(PATCHES, 'build_runtime.py'), '--dll', a.dll, '--out', stage1,
               '--spirv-tools', a.spirv_tools] + STAGE1_ARGS).strip())
    with open(stage1, 'rb') as f:
        data = f.read()
    print('stage 1 md5', md5(data), '(expected %s)' % STAGE1_MD5 if md5(data) != STAGE1_MD5 else '(as expected)')

    if a.no_scatter:
        final = data
    else:
        print('stage 2: better translucent scatter')
        sys.path.insert(0, PATCHES)
        import build_runtime as br
        import module_relocate as mr
        sizes = {m['off']: m['size'] for m in br.find_modules(data)}
        new = {}
        for off in INTEGRATE_DIRECT:
            patched, info = patch_module(a.spirv_tools, work, data, off, sizes[off], 'sss_gi_patch.py', 'sg', 'sss_gi_sites')
            if info.get('sss_gi_sites') != 1 or patched is None:
                sys.exit(f'primary-ray scatter patch did not apply to module {off:#x}: {info}')
            new[off] = patched
            print(f'  integrate_direct {off:#010x}: {sizes[off]} -> {len(patched)} bytes')
        with open(os.path.join(PATCHES, 'bounce_targets.json')) as f:
            candidates = [int(x, 16) for x in json.load(f)['bounce_candidates']]
        skipped = 0
        for off in candidates:
            patched, info = patch_module(a.spirv_tools, work, data, off, sizes[off], 'sss_bounce_patch.py', 'sb', 'sss_bounce_sites')
            if patched is None:
                skipped += 1
            else:
                new[off] = patched
        print(f'  bounce modules patched: {len(new) - len(INTEGRATE_DIRECT)}, skipped (no opaque hit pattern): {skipped}')
        final, info = mr.relocate(data, new, sizes)
        print('  relocated', {hex(k): v for k, v in info.items()})

    with open(a.out, 'wb') as f:
        f.write(final)
    digest = md5(final)
    print(f'wrote {a.out}: {len(final)} bytes, md5 {digest}')
    if not a.no_scatter:
        print('matches the runtime this release was developed with' if digest == FINAL_MD5
              else f'NOTE: md5 differs from the development runtime {FINAL_MD5}; a tool or patch script changed')


if __name__ == '__main__':
    main()
