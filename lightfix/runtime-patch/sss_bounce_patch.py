# SPDX-License-Identifier: Apache-2.0
"""Let the light that scatters through a subsurface block (quartz, ...) reach bounce rays: world GI and blurry reflections.

Remix shows the glow of a diffusion-profile material only for the surface seen directly (evalSssDiffusionProfile in
integrate_direct). A bounce ray that hits such a block shades it as plain opaque: light behind the block never reaches it, so the
glow lights nothing and is missing from reflections. Every bounce hit is shaded the same way (integratePathVertex): material,
light sample + shadow ray (NEE), then the next direction, all read from the hit's surface and material variables.

This patch, at a bounce hit whose material has a diffusion profile (maxSampleRadius > 0), traces through the block along
-triangleNormal (main TLAS, front faces culled, back face required, at most TMAX_M) and, if the block's far face is found:
  with probability P: shade the hit as the FAR face, so NEE and the next bounce pick up what lights the far side (sun, lights,
                      sky, GI): position = exit point, triangle normal / shading normal / view direction negated,
                      albedo' = albedo * albedo (transmittance ~ albedo in the materials pack) * exp(-t / LENGTH_M) * STRENGTH / P,
                      base reflectivity 0 (no specular through the block)
  otherwise:          albedo and base reflectivity / (1 - P)  (the room side keeps its expected value)
Gated by the master switch (noiseScale > 20.0005) and 'Better translucent scatter' (sssArgs.diffusionProfileDebuggingPixel.y
== 65533, written only by the mod: experimental, off by default), like sss_gi_patch.py. Modules with sssTLAS (integrate_direct) are left to sss_gi_patch.py.

Resources are found by binding (set 0): cb 15, topLevelAS 0. Hit variables are found by the shape of the store batches Remix
emits when it builds the hit's surface interaction (position v3, positionError f, 3 x v3, v2, v4, v2, v2, v4), its ray interaction
(f, viewDirection v3, f, u, u, u) and its opaque material interaction (4 x v3, 5 x f, 3 x u, 3 x u8; shading normal, albedo,
base reflectivity first; maxSampleRadius = the 2nd u8).

Usage: sss_bounce_patch.py in.dis out.dis  (friendly-name disassembly, names may be stripped; prints a JSON summary)
"""
import json
import re
import sys

P_T = 0.7            # far side taken more often: smaller weights, less noise (user: 'needs to look cleaner')
STRENGTH = 2.0
LENGTH_M = 1.0
TMIN_M = 0.02
TMAX_M = 1.5          # one block wall (oblique up to ~1.4); a quartz block backed by stone has no quartz far face -> no exit
RAY_FLAGS = 0x1 | 0x20
# How the ray that hit the quartz was made (PathState.solidAnglePdf, member 7 of the ray payload, half): exactly 1 = a Dirac lobe
# (glass reflection/refraction; 0 = first bounce off a translucent primary), <= 1/pi = diffuse bounce, above = glossy/specular
# reflection off an opaque surface (iron, polished blocks). The glow is weighted per kind (user tuning 2026-11-18).
K_GLASS, K_DIFFUSE, K_SPECULAR = 2.0, 32.0, 0.5
# specular reflections off ROUGH surfaces (floors, walls; previous surface perceptual roughness >= ROUGH_MIN) are weaker than
# off smooth ones (iron): PathState._roughness, payload member 15, u8 = perceptual roughness * 255
K_ROUGH_SPECULAR, ROUGH_MEMBER, ROUGH_MIN_U8 = 0.35, 15, 128
PDF_MEMBER, DIFFUSE_PDF_MAX = 7, 0.3184
CULL_MASK = 0xFF
VD_MEMBER, NOISE_MEMBER, NOISE_ON_ABOVE = 8, 4, 20.0005
M_FRAME, M_METERS, M_SSS, M_SSS_DBG, SCATTER_ON_Y = 19, 207, 14, 4, 65533
B_CB, B_TLAS, B_SSSTLAS = 15, 0, 3

SURF = ['v3', 'f', 'v3', 'v3', 'v3', 'v2', 'v4', 'v2', 'v2', 'v4']
RAYI = ['f', 'v3', 'f', 'u', 'u', 'u']
MAT = ['v3', 'v3', 'v3', 'v3', 'f', 'f', 'f', 'f', 'f', 'u', 'u', 'u', 'c', 'c', 'c']


def main():
    src, dst = sys.argv[1], sys.argv[2]
    L = open(src, encoding='utf-8').read().split('\n')

    def done(info, lines=None):
        open(dst, 'w', encoding='utf-8').write('\n'.join(lines if lines is not None else L))
        print(json.dumps(info))

    binding, dset = {}, {}
    for l in L:
        m = re.match(r'\s*OpDecorate (%\S+) (Binding|DescriptorSet) (\d+)\s*$', l)
        if m:
            (binding if m.group(2) == 'Binding' else dset)[m.group(1)] = int(m.group(3))
    by_b = {b: v for v, b in binding.items() if dset.get(v) == 0}
    if B_SSSTLAS in by_b and any(re.match(r'\s*' + re.escape(by_b[B_SSSTLAS]) + r' = OpVariable', l) for l in L) \
            and 'AccelerationStructure' in ''.join(l for l in L if 'OpTypeAccelerationStructureKHR' in l):
        # binding 3 is sssTLAS only in integrate_direct; elsewhere it may be another resource, so check its type below
        pass
    defs = {}
    for i, l in enumerate(L):
        m = re.match(r'\s*(%\S+) = (Op\w+) ?(.*)$', l)
        if m:
            defs[m.group(1)] = (i, m.group(2), m.group(3).split())

    def tid(p):
        for l in L:
            m = re.match(r'\s*(%\S+) = ' + p + r'\s*$', l)
            if m:
                return m.group(1)
        return None

    acc_t = tid('OpTypeAccelerationStructureKHR')
    # skip integrate_direct: it has an acceleration structure at binding 3 (sssTLAS)
    v3b = by_b.get(B_SSSTLAS)
    if v3b and acc_t and defs.get(v3b, (0, '', []))[1] == 'OpVariable' and defs[defs[v3b][2][0]][2][1] == acc_t:
        return done({'sss_bounce_sites': 0, 'note': 'integrate_direct (sssTLAS), see sss_gi_patch.py'})
    cb, tlas = by_b.get(B_CB), by_b.get(B_TLAS)
    if not cb or not tlas or not acc_t or defs.get(tlas, (0, '', []))[1] != 'OpVariable' or defs[defs[tlas][2][0]][2][1] != acc_t:
        return done({'sss_bounce_sites': 0, 'note': 'no cb / topLevelAS'})

    fl, bo, u32, i32 = tid('OpTypeFloat 32'), tid('OpTypeBool'), tid('OpTypeInt 32 0'), tid('OpTypeInt 32 1')
    u16, u8 = tid('OpTypeInt 16 0'), tid('OpTypeInt 8 0')
    vec = lambda t, n: tid('OpTypeVector ' + re.escape(t) + f' {n}') if t else None
    v2f, v3f, v4f, v3b_, v2s = vec(fl, 2), vec(fl, 3), vec(fl, 4), vec(bo, 3), vec(u16, 2)
    pf = tid('OpTypePointer Uniform ' + re.escape(fl)) if fl else None
    pu = tid('OpTypePointer Uniform ' + re.escape(u32)) if u32 else None
    pv2s = tid('OpTypePointer Uniform ' + re.escape(v2s)) if v2s else None
    new_types = []
    if v2s and not pv2s:
        pv2s = '%sb_pv2s'
        new_types.append(f'%sb_pv2s = OpTypePointer Uniform {v2s}')
    rqt = tid('OpTypeRayQueryKHR')
    prq = tid('OpTypePointer Function ' + re.escape(rqt)) if rqt else None
    glsl = next((re.match(r'\s*(%\S+) = OpExtInstImport "GLSL.std.450"', l).group(1)
                 for l in L if re.match(r'\s*%\S+ = OpExtInstImport "GLSL.std.450"', l)), None)
    if not all([fl, bo, u32, i32, u16, u8, v2f, v3f, v4f, v3b_, v2s, pf, pu, pv2s, rqt, prq, glsl]):
        return done({'sss_bounce_sites': 0, 'note': 'missing types'})
    ok_cb = False
    try:
        st = defs[defs[cb][2][0]][2][1]
        mem = defs[st][2]
        ok_cb = defs[st][1] == 'OpTypeStruct' and defs[mem[VD_MEMBER]][2][NOISE_MEMBER] == fl and mem[M_FRAME] == u32 \
            and mem[M_METERS] == fl and defs[mem[M_SSS]][2][M_SSS_DBG] == v2s
    except (KeyError, IndexError):
        pass
    if not ok_cb:
        return done({'sss_bounce_sites': 0, 'note': 'constant buffer layout'})

    f16 = tid('OpTypeFloat 16')
    payload = None
    for l in L:
        m = re.match(r'\s*(%\S+) = OpVariable (%\S+) IncomingRayPayloadKHR\s*$', l)
        if m and f16:
            st_p = defs[m.group(2)][2][1]
            mm = defs.get(st_p, (0, '', []))
            v3h = tid('OpTypeVector ' + re.escape(f16) + ' 3')
            if mm[1] == 'OpTypeStruct' and len(mm[2]) >= 16 and mm[2][0] == v3f and mm[2][4] == v3h and mm[2][PDF_MEMBER] == f16 and mm[2][ROUGH_MEMBER] == u8:
                payload = m.group(1)
    if payload:
        pph = tid('OpTypePointer IncomingRayPayloadKHR ' + re.escape(f16))
        if not pph:
            pph = '%sb_pph'
            new_types.append(f'%sb_pph = OpTypePointer IncomingRayPayloadKHR {f16}')
        ppc = tid('OpTypePointer IncomingRayPayloadKHR ' + re.escape(u8))
        if not ppc:
            ppc = '%sb_ppc'
            new_types.append(f'%sb_ppc = OpTypePointer IncomingRayPayloadKHR {u8}')
    short = {v3f: 'v3', fl: 'f', v2f: 'v2', v4f: 'v4', u32: 'u', u8: 'c'}

    def vtype(x):
        d = defs.get(x)
        if not d:
            return None, True
        if d[1] in ('OpConstant', 'OpConstantComposite', 'OpConstantNull', 'OpConstantTrue', 'OpConstantFalse',
                    'OpUndef', 'OpSpecConstant'):
            return (short.get(d[2][0]) if d[2] else None), True
        return (short.get(d[2][0]) if d[2] else None), False

    # store batches: runs of consecutive OpStore lines
    batches, i = [], 0
    while i < len(L):
        if re.match(r'\s*OpStore ', L[i]):
            a = i
            while i + 1 < len(L) and re.match(r'\s*OpStore ', L[i + 1]):
                i += 1
            items = []
            for k in range(a, i + 1):
                m = re.match(r'\s*OpStore (%\S+) (%\S+)', L[k])
                t, const = vtype(m.group(2))
                items.append((k, m.group(1), m.group(2), t, const))
            batches.append(items)
        i += 1

    def find(pattern, items, need_nonconst):
        """index in items where the type pattern starts (all non-constant at need_nonconst positions), or -1"""
        n = len(pattern)
        for s in range(len(items) - n + 1):
            if all(items[s + k][3] == pattern[k] for k in range(n)) and all(not items[s + k][4] for k in need_nonconst):
                return s
        return -1

    mats = {}
    for bi, items in enumerate(batches):
        s = find(MAT, items, [0, 13])
        if s >= 0:
            mats[bi] = items[s:s + len(MAT)]
    # Remix copies the material interaction into another set of variables and back (inlined helpers); those copies only
    # reload variables of another material batch. Patch the original batch only: the copies carry the edited values along.
    mat_vars = {it[1] for m in mats.values() for it in m}

    def is_copy(m):
        d = defs.get(m[0][2])
        return d is not None and d[1] == 'OpLoad' and d[2][1] in mat_vars
    sites = []
    for bi, mat in mats.items():
        if is_copy(mat):
            continue
        items = batches[bi]
        end_line = items[-1][0]
        # closest preceding surface and ray interaction batches
        surf = rayi = None
        for bj in range(bi - 1, -1, -1):
            if surf is None:
                t = find(SURF, batches[bj], [0, 2])
                if t >= 0:
                    surf = batches[bj][t:t + len(SURF)]
            if rayi is None:
                t = find(RAYI, batches[bj], [1])
                if t >= 0:
                    rayi = batches[bj][t:t + len(RAYI)]
            if surf and rayi:
                break
        if not surf or not rayi:
            continue
        sites.append({'line': end_line, 'pos': surf[0][1], 'tn': surf[2][1], 'view': rayi[1][1],
                      'sn': mat[0][1], 'alb': mat[1][1], 'refl': mat[2][1], 'radius': mat[13][2]})
    if not sites:
        return done({'sss_bounce_sites': 0, 'note': 'no material batch with surface/ray batches'})

    k = lambda t, v, n: f'%sb_{n} = OpConstant {t} {v}'
    glob = new_types + [k(i32, VD_MEMBER, 'c8'), k(i32, NOISE_MEMBER, 'c4'), k(fl, repr(NOISE_ON_ABOVE), 'thr'), k(i32, M_FRAME, 'cfr'),
            k(i32, M_METERS, 'cme'), k(i32, M_SSS, 'c14'), k(i32, M_SSS_DBG, 'cdb'), k(u16, SCATTER_ON_Y, 'yon'),
            k(u8, 0, 'c0'), k(u32, 1, 'u1'), k(u32, 8, 'u8'), k(u32, 15, 'u15'), k(u32, 16, 'u16'),
            k(u32, RAY_FLAGS, 'flags'), k(u32, CULL_MASK, 'mask'), k(u32, 0x9E3779B1, 'h1'), k(u32, 0x85EBCA77, 'h2'),
            k(u32, 0xC2B2AE3D, 'h3'), k(u32, 0x27D4EB2F, 'h4'), k(u32, 0x7feb352d, 'h5'), k(u32, 0x846ca68b, 'h6'),
            k(fl, repr(1.0 / 16777216.0), 'inv24'), k(fl, repr(P_T), 'pt'), k(fl, repr(STRENGTH / P_T), 'kpt'),
            k(fl, repr(1.0 / (1.0 - P_T)), 'inv1mp'), k(fl, repr(LENGTH_M), 'len'), k(fl, repr(TMIN_M), 'tmin'),
            k(fl, repr(TMAX_M), 'tmax'), k(fl, '0', 'f0'), k(fl, '1', 'f1'), k(i32, PDF_MEMBER, 'c7'),
            k(fl, repr(DIFFUSE_PDF_MAX), 'dmax'), k(fl, repr(K_GLASS), 'kg'), k(fl, repr(K_DIFFUSE), 'kd'), k(fl, repr(K_SPECULAR), 'ks'),
            k(fl, repr(K_ROUGH_SPECULAR), 'kr'), k(i32, ROUGH_MEMBER, 'c15'), k(u8, ROUGH_MIN_U8, 'rmin')]
    glob.append(f'%sb_z3 = OpConstantComposite {v3f} %sb_f0 %sb_f0 %sb_f0')
    sub = {'$F': fl, '$B': bo, '$U': u32, '$S': u16, '$C': u8, '$V3': v3f, '$B3': v3b_, '$PF': pf, '$PU': pu,
           '$V2S': v2s, '$PV2S': pv2s, '$ACC': acc_t, '$GL': glsl, '$CB': cb, '$TLAS': tlas}

    def block(n, s):
        if payload:
            kind = [f'%sb_pa# = OpAccessChain {pph} {payload} %sb_c7', f'%sb_ph# = OpLoad {f16} %sb_pa#', '%sb_pf# = OpFConvert $F %sb_ph#',
                    '%sb_g1# = OpFOrdEqual $B %sb_pf# %sb_f1', '%sb_g2# = OpFOrdLessThanEqual $B %sb_pf# %sb_f0',
                    '%sb_gl# = OpLogicalOr $B %sb_g1# %sb_g2#', '%sb_df# = OpFOrdLessThanEqual $B %sb_pf# %sb_dmax',
                    f'%sb_ra# = OpAccessChain {ppc} {payload} %sb_c15', f'%sb_rg# = OpLoad {u8} %sb_ra#',
                    '%sb_ro# = OpUGreaterThanEqual $B %sb_rg# %sb_rmin', '%sb_k0# = OpSelect $F %sb_ro# %sb_kr %sb_ks',
                    '%sb_k1# = OpSelect $F %sb_df# %sb_kd %sb_k0#', '%sb_kf# = OpSelect $F %sb_gl# %sb_kg %sb_k1#']
        else:
            kind = ['%sb_kf# = OpCopyObject $F %sb_kd']
        d = dict(sub)
        d.update({'$POS': s['pos'], '$TN': s['tn'], '$VW': s['view'], '$SN': s['sn'], '$AL': s['alb'], '$RF': s['refl'],
                  '$RAD': s['radius'], '$RQ': '%sb_rq', '#': str(n)})
        keys = sorted(d, key=len, reverse=True)
        pat = re.compile('|'.join(re.escape(x) for x in keys))
        T = lambda x: pat.sub(lambda m: d[m.group(0)], x)
        b = [
            '%sb_isd# = OpINotEqual $B $RAD %sb_c0',
            '%sb_np# = OpAccessChain $PF $CB %sb_c8 %sb_c4', '%sb_ns# = OpLoad $F %sb_np#', '%sb_on# = OpFOrdGreaterThan $B %sb_ns# %sb_thr',
            '%sb_dp# = OpAccessChain $PV2S $CB %sb_c14 %sb_cdb', '%sb_dv# = OpLoad $V2S %sb_dp#', '%sb_dy# = OpCompositeExtract $S %sb_dv# 1',
            '%sb_sc# = OpIEqual $B %sb_dy# %sb_yon', '%sb_o1# = OpLogicalAnd $B %sb_on# %sb_sc#',
            '%sb_go# = OpLogicalAnd $B %sb_isd# %sb_o1#',
            'OpSelectionMerge %sb_M# None', 'OpBranchConditional %sb_go# %sb_T# %sb_M#',
            '%sb_T# = OpLabel',
            '%sb_p# = OpLoad $V3 $POS', '%sb_n# = OpLoad $V3 $TN', '%sb_v# = OpLoad $V3 $VW', '%sb_s# = OpLoad $V3 $SN',
            '%sb_a# = OpLoad $V3 $AL', '%sb_r# = OpLoad $V3 $RF', '%sb_nd# = OpFNegate $V3 %sb_n#',
            '%sb_mp# = OpAccessChain $PF $CB %sb_cme', '%sb_m# = OpLoad $F %sb_mp#',
            '%sb_t0# = OpFMul $F %sb_m# %sb_tmin', '%sb_t1# = OpFMul $F %sb_m# %sb_tmax', '%sb_tl# = OpLoad $ACC $TLAS',
            'OpRayQueryInitializeKHR $RQ %sb_tl# %sb_flags %sb_mask %sb_p# %sb_t0# %sb_nd# %sb_t1#',
            'OpBranch %sb_LH#',
            '%sb_LH# = OpLabel', 'OpLoopMerge %sb_LM# %sb_LC# None', 'OpBranch %sb_LB#',
            '%sb_LB# = OpLabel', '%sb_pr# = OpRayQueryProceedKHR $B $RQ', 'OpSelectionMerge %sb_LS# None',
            'OpBranchConditional %sb_pr# %sb_LS# %sb_LX#',
            '%sb_LX# = OpLabel', 'OpBranch %sb_LM#', '%sb_LS# = OpLabel', 'OpBranch %sb_LC#', '%sb_LC# = OpLabel', 'OpBranch %sb_LH#',
            '%sb_LM# = OpLabel',
            '%sb_ty# = OpRayQueryGetIntersectionTypeKHR $U $RQ %sb_u1', '%sb_tri# = OpIEqual $B %sb_ty# %sb_u1',
            '%sb_ff# = OpRayQueryGetIntersectionFrontFaceKHR $B $RQ %sb_u1', '%sb_bk# = OpLogicalNot $B %sb_ff#',
            '%sb_hit# = OpLogicalAnd $B %sb_tri# %sb_bk#', '%sb_t# = OpRayQueryGetIntersectionTKHR $F $RQ %sb_u1',
            # random number from the hit position and the frame
            '%sb_px# = OpCompositeExtract $F %sb_p# 0', '%sb_py# = OpCompositeExtract $F %sb_p# 1', '%sb_pz# = OpCompositeExtract $F %sb_p# 2',
            '%sb_bx# = OpBitcast $U %sb_px#', '%sb_by# = OpBitcast $U %sb_py#', '%sb_bz# = OpBitcast $U %sb_pz#',
            '%sb_fp# = OpAccessChain $PU $CB %sb_cfr', '%sb_fi# = OpLoad $U %sb_fp#',
            '%sb_e0# = OpIMul $U %sb_bx# %sb_h1', '%sb_e1# = OpIMul $U %sb_by# %sb_h2', '%sb_e2# = OpIMul $U %sb_bz# %sb_h3',
            '%sb_e3# = OpIMul $U %sb_fi# %sb_h4', '%sb_e4# = OpBitwiseXor $U %sb_e0# %sb_e1#', '%sb_e5# = OpBitwiseXor $U %sb_e4# %sb_e2#',
            '%sb_e6# = OpIAdd $U %sb_e5# %sb_e3#',
            '%sb_e7# = OpShiftRightLogical $U %sb_e6# %sb_u16', '%sb_e8# = OpBitwiseXor $U %sb_e6# %sb_e7#', '%sb_e9# = OpIMul $U %sb_e8# %sb_h5',
            '%sb_ea# = OpShiftRightLogical $U %sb_e9# %sb_u15', '%sb_eb# = OpBitwiseXor $U %sb_e9# %sb_ea#', '%sb_ec# = OpIMul $U %sb_eb# %sb_h6',
            '%sb_ed# = OpShiftRightLogical $U %sb_ec# %sb_u16', '%sb_ee# = OpBitwiseXor $U %sb_ec# %sb_ed#',
            '%sb_ef# = OpShiftRightLogical $U %sb_ee# %sb_u8', '%sb_eg# = OpConvertUToF $F %sb_ef#', '%sb_rn# = OpFMul $F %sb_eg# %sb_inv24',
            '%sb_lt# = OpFOrdLessThan $B %sb_rn# %sb_pt', '%sb_tk# = OpLogicalAnd $B %sb_hit# %sb_lt#',
            # far-face values
            '%sb_ln# = OpFMul $F %sb_m# %sb_len', '%sb_tn# = OpFDiv $F %sb_t# %sb_ln#', '%sb_tg# = OpFNegate $F %sb_tn#',
            '%sb_ex# = OpExtInst $F $GL Exp %sb_tg#', '%sb_w0# = OpFMul $F %sb_ex# %sb_kpt',
        ] + kind + [
            '%sb_w# = OpFMul $F %sb_w0# %sb_kf#',
            '%sb_aa# = OpFMul $V3 %sb_a# %sb_a#', '%sb_aT# = OpVectorTimesScalar $V3 %sb_aa# %sb_w#',
            '%sb_mv# = OpVectorTimesScalar $V3 %sb_nd# %sb_t#', '%sb_pT# = OpFAdd $V3 %sb_p# %sb_mv#',
            '%sb_vT# = OpFNegate $V3 %sb_v#', '%sb_sT# = OpFNegate $V3 %sb_s#',
            # room-side values (exit found but not taken)
            '%sb_aR# = OpVectorTimesScalar $V3 %sb_a# %sb_inv1mp', '%sb_rR# = OpVectorTimesScalar $V3 %sb_r# %sb_inv1mp',
            '%sb_ct# = OpCompositeConstruct $B3 %sb_tk# %sb_tk# %sb_tk#', '%sb_ch# = OpCompositeConstruct $B3 %sb_hit# %sb_hit# %sb_hit#',
            '%sb_P# = OpSelect $V3 %sb_ct# %sb_pT# %sb_p#', '%sb_N# = OpSelect $V3 %sb_ct# %sb_nd# %sb_n#',
            '%sb_V# = OpSelect $V3 %sb_ct# %sb_vT# %sb_v#', '%sb_S# = OpSelect $V3 %sb_ct# %sb_sT# %sb_s#',
            '%sb_A1# = OpSelect $V3 %sb_ct# %sb_aT# %sb_aR#', '%sb_A# = OpSelect $V3 %sb_ch# %sb_A1# %sb_a#',
            '%sb_R1# = OpSelect $V3 %sb_ct# %sb_z3 %sb_rR#', '%sb_R# = OpSelect $V3 %sb_ch# %sb_R1# %sb_r#',
            'OpStore $POS %sb_P#', 'OpStore $TN %sb_N#', 'OpStore $VW %sb_V#', 'OpStore $SN %sb_S#', 'OpStore $AL %sb_A#',
            'OpStore $RF %sb_R#',
            'OpBranch %sb_M#',
            '%sb_M# = OpLabel',
        ]
        return [T(x) for x in b]

    at = {s['line']: (n, s) for n, s in enumerate(sites, 1)}
    fn = next(i for i, l in enumerate(L) if re.match(r'\s*%\S+ = OpFunction ', l))
    # every material batch must be in the entry point function (the only function in these modules)
    if sum(1 for l in L if re.match(r'\s*%\S+ = OpFunction ', l)) != 1:
        return done({'sss_bounce_sites': 0, 'note': 'more than one function'})
    entry = next(i for i in range(fn, len(L)) if re.match(r'\s*%\S+ = OpLabel', L[i]))
    out = []
    for i, l in enumerate(L):
        if i == fn:
            out += glob
        out.append(l)
        if i == entry:
            out.append(f'%sb_rq = OpVariable {prq} Function')
        if i in at:
            out += block(*at[i])
    return done({'sss_bounce_sites': len(sites), 'payload': bool(payload), 'sites': [{x: s[x] for x in ('pos', 'tn', 'view', 'sn', 'alb', 'radius')} for s in sites]}, out)


if __name__ == '__main__':
    main()
