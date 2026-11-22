# SPDX-License-Identifier: Apache-2.0
"""Let indirect light (GI, sky, emissive blocks) pass through solid subsurface blocks such as quartz, like direct light does.

Remix lights a diffusion-profile material (quartz, sand, snow, ... with the RTX Remix Materials pack) seen directly with
evalSssDiffusionProfile, which only samples the LIGHT LIST (sun, sphere lights) with shadow rays that may pass through
subsurface materials. Everything that only arrives through indirect rays (sky, bounce light, emissive blocks that are not
lights) never reaches the far side: the first indirect ray of a quartz pixel always leaves into the room.

The first indirect ray of every pixel is chosen in integrate_direct (sampleIndirectRayForFirstBounce) and stored as
origin + direction + throughput (aliasedData0.IndirectRayOriginDirection, IndirectThroughputConeRadius). Every indirect
mode (Importance Sampled, ReSTIR GI, NRC, SHaRC) continues the path from those values. This patch edits them just before
they are written, for pixels whose G-buffer subsurface data says "diffusion profile" (maxSampleRadius > 0):

    exit   = trace sssTLAS from the ray origin along -direction (the mirror of the reflection sample = a cosine sample
             into the block), front faces culled, back face required: the face where the ray leaves the block, at t
    if exit found:
        with probability P_T:  origin = exit + EPS, direction = -direction,
                               throughput *= transmittanceColor * exp(-t / LENGTH) * STRENGTH / P_T
        otherwise:             throughput /= (1 - P_T)          (the room-side light keeps its expected value)

Gated by the live flag (ViewDistanceArgs.noiseScale > 20.0005) and the menu switch 'Better translucent scatter' (see
M_SSS_DBG below), so OFF is the shipped shader. Only modules that bind
sssTLAS and write IndirectRayOriginDirection are touched (integrate_direct, ray-tracing and compute variants).

The module grows, so it must be relocated (module_relocate.py) instead of patched in place.

Usage: sss_gi_patch.py in.dis out.dis  (friendly-name disassembly; prints a JSON summary)
"""
import json
import re
import sys

VD_MEMBER, NOISE_MEMBER, NOISE_ON_ABOVE = 8, 4, 20.0005
P_T = 0.5            # probability of taking the through-the-block ray when an exit exists
STRENGTH = 0.125     # overall multiplier of the transmitted light
LENGTH_M = 1.0       # light falls to 1/e after this many metres (blocks) of material
TMIN_M = 0.02        # skip the entry face (the ray origin sits just outside it)
TMAX_M = 4.0         # thicker than this: no exit, nothing changes
EPS_M = 0.01         # start the new ray this far past the exit face
RAY_FLAGS = 0x1 | 0x20   # opaque + cull front-facing triangles: the first hit is where the ray leaves
CULL_MASK = 0xFF
# descriptor set 0 bindings of integrate_direct (RTX Remix for Minecraft 0.1.1)
BINDINGS = {'cb': 15, 'sssTLAS': 3, 'aliasedData0.IndirectRayOriginDirection': 151, 'IndirectThroughputConeRadius': 99,
            'SharedSubsurfaceData': 45, 'SharedSubsurfaceDiffusionProfileData': 46}
M_FRAME, M_METERS = 19, 207   # RaytraceArgs members frameIdx (uint) and metersToWorldUnitScale (float)
# Menu switch 'Better translucent scatter': RaytraceArgs.sssArgs (member 14) .diffusionProfileDebuggingPixel (member 4, ushort2),
# set from rtx.subsurface.diffusionProfileDebugPixelPosition. The mod writes (65535, 65533) for ON and (65535, 65535) for OFF;
# X 65535 is off screen, so Remix's debug marker never draws. Remix's default (2147483647, 2147483647) reads as OFF (experimental, opt-in).
M_SSS, M_SSS_DBG, SCATTER_ON_Y = 14, 4, 65533


def main():
    src, dst = sys.argv[1], sys.argv[2]
    L = open(src, encoding='utf-8').read().split('\n')

    def done(info, lines=None):
        open(dst, 'w', encoding='utf-8').write('\n'.join(lines if lines is not None else L))
        print(json.dumps(info))

    # Resources by descriptor binding (set 0), so this works on name-stripped modules too (build_runtime strips names).
    binding, dset = {}, {}
    for l in L:
        m = re.match(r'\s*OpDecorate (%\S+) (Binding|DescriptorSet) (\d+)\s*$', l)
        if m:
            (binding if m.group(2) == 'Binding' else dset)[m.group(1)] = int(m.group(3))
    by_binding = {b: v for v, b in binding.items() if dset.get(v) == 0}
    names = {n: by_binding.get(b) for n, b in BINDINGS.items()}
    if not all(names.values()):
        return done({'sss_gi_sites': 0, 'note': 'not integrate_direct'})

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

    fl, bo, u32, i32 = tid('OpTypeFloat 32'), tid('OpTypeBool'), tid('OpTypeInt 32 0'), tid('OpTypeInt 32 1')
    u16, f16 = tid('OpTypeInt 16 0'), tid('OpTypeFloat 16')
    v3f = tid('OpTypeVector ' + re.escape(fl) + ' 3') if fl else None
    v4u = tid('OpTypeVector ' + re.escape(u32) + ' 4') if u32 else None
    v3b = tid('OpTypeVector ' + re.escape(bo) + ' 3') if bo else None
    pf = tid('OpTypePointer Uniform ' + re.escape(fl)) if fl else None
    v2s = tid('OpTypeVector ' + re.escape(u16) + ' 2') if u16 else None
    pv2s = tid('OpTypePointer Uniform ' + re.escape(v2s)) if v2s else None
    pu = tid('OpTypePointer Uniform ' + re.escape(u32)) if u32 else None
    rqt = tid('OpTypeRayQueryKHR')
    prq = tid('OpTypePointer Function ' + re.escape(rqt)) if rqt else None
    glsl = next((re.match(r'\s*(%\S+) = OpExtInstImport "GLSL.std.450"', l).group(1)
                 for l in L if re.match(r'\s*%\S+ = OpExtInstImport "GLSL.std.450"', l)), None)
    cb = names['cb']
    # cb's struct: member 8 = ViewDistanceArgs (member 4 noiseScale float), frameIdx uint, metersToWorldUnitScale float
    ok_cb = False
    try:
        st_id = defs[defs[cb][2][0]][2][1]                     # OpVariable %ptr Uniform -> OpTypePointer Uniform %S
        mem = defs[st_id][2]
        vd = defs[mem[VD_MEMBER]]
        ok_cb = defs[st_id][1] == 'OpTypeStruct' and vd[1] == 'OpTypeStruct' and vd[2][NOISE_MEMBER] == fl \
            and mem[M_FRAME] == u32 and mem[M_METERS] == fl
        sss = defs[mem[M_SSS]]
        ok_cb = ok_cb and sss[1] == 'OpTypeStruct' and sss[2][M_SSS_DBG] == v2s
    except (KeyError, IndexError):
        pass
    m_frame, m_meters = M_FRAME, M_METERS
    if not all([fl, bo, u32, i32, u16, f16, v3f, v4u, v3b, pf, pu, v2s, pv2s, rqt, prq, glsl, ok_cb]):
        return done({'sss_gi_sites': 0, 'note': 'missing types / constant buffer layout'})

    # the store: OpImageWrite %img %coord %val, %img = OpLoad .. %aliasedData0_IndirectRayOriginDirection
    def find_write(var):
        for i, l in enumerate(L):
            m = re.match(r'\s*OpImageWrite (%\S+) (%\S+) (%\S+)\s*$', l)
            if m and defs.get(m.group(1), (0, '', []))[1] == 'OpLoad' and defs[m.group(1)][2][1] == var:
                return i, m.group(2), m.group(3)
        return None
    w1, w2 = find_write(names['aliasedData0.IndirectRayOriginDirection']), find_write(names['IndirectThroughputConeRadius'])
    if not w1 or not w2 or w1[1] != w2[1]:
        return done({'sss_gi_sites': 0, 'note': 'stores not found'})
    _, coord, val = w1
    c = defs.get(val)
    if not c or c[1] != 'OpCompositeConstruct' or len(c[2]) != 3:
        return done({'sss_gi_sites': 0, 'note': 'origin/direction value shape'})
    orig = defs.get(c[2][1])
    if not orig or orig[1] != 'OpLoad' or orig[2][0] != v3f:
        return done({'sss_gi_sites': 0, 'note': 'origin not a Function-variable load'})
    ins = orig[0]
    origvar = orig[2][1]
    md = re.match(r'\s*%\S+ = OpLoad ' + re.escape(v3f) + r' (%\S+)\s*$', L[ins + 1])
    if not md:
        return done({'sss_gi_sites': 0, 'note': 'direction load does not follow the origin load'})
    dirvar = md.group(1)
    c2 = defs.get(w2[2])
    th = defs.get(c2[2][1]) if c2 and c2[1] == 'OpCompositeConstruct' else None
    if not th or th[1] != 'OpLoad' or th[2][0] != v3f:
        return done({'sss_gi_sites': 0, 'note': 'throughput not a Function-variable load'})
    thrvar = th[2][1]
    if defs.get(coord, (0, '', []))[2][:1] != [tid('OpTypeVector ' + re.escape(u32) + ' 2')]:
        return done({'sss_gi_sites': 0, 'note': 'coordinate is not a uint2'})
    img_t = defs[names['SharedSubsurfaceData']][2][0]          # pointer type
    img_t = defs[img_t][2][1]                                 # OpTypePointer UniformConstant %img
    acc_t = defs[defs[names['sssTLAS']][2][0]][2][1]

    k = lambda t, v, n: f'%sg_{n} = OpConstant {t} {v}'
    glob = [k(i32, VD_MEMBER, 'c8'), k(i32, NOISE_MEMBER, 'c4'), k(fl, repr(NOISE_ON_ABOVE), 'thr'),
            k(i32, m_frame, 'cfr'), k(i32, m_meters, 'cme'), k(i32, M_SSS, 'c14'), k(i32, M_SSS_DBG, 'cdb'), k(u16, SCATTER_ON_Y, 'yon'),
            k(u32, 0, 'u0'), k(u32, 1, 'u1'), k(u32, 4, 'u4'), k(u32, 5, 'u5'), k(u32, 8, 'u8'), k(u32, 11, 'u11'),
            k(u32, 15, 'u15'), k(u32, 16, 'u16'), k(u32, 22, 'u22'), k(u32, 255, 'u255'), k(u32, 2047, 'u2047'),
            k(u32, 1023, 'u1023'), k(u32, RAY_FLAGS, 'flags'), k(u32, CULL_MASK, 'mask'),
            k(u32, 1973, 'h1'), k(u32, 9277, 'h2'), k(u32, 26699, 'h3'), k(u32, 0x7feb352d, 'h4'), k(u32, 0x846ca68b, 'h5'),
            k(fl, repr(1.0 / 16777216.0), 'inv24'), k(fl, repr(P_T), 'pt'), k(fl, repr(STRENGTH / P_T), 'kpt'),
            k(fl, repr(1.0 / (1.0 - P_T)), 'inv1mp'), k(fl, repr(LENGTH_M), 'len'), k(fl, repr(TMIN_M), 'tmin'),
            k(fl, repr(TMAX_M), 'tmax'), k(fl, repr(EPS_M), 'eps')]

    subst = {'$F': fl, '$B': bo, '$U': u32, '$H': f16, '$S': u16, '$V3': v3f, '$V4U': v4u, '$B3': v3b, '$PF': pf, '$PU': pu, '$V2S': v2s, '$PV2S': pv2s,
             '$IMG': img_t, '$ACC': acc_t, '$GL': glsl, '$CB': cb, '$CO': coord, '$OV': origvar, '$DV': dirvar, '$TV': thrvar,
             '$SSD': names['SharedSubsurfaceData'], '$SDP': names['SharedSubsurfaceDiffusionProfileData'],
             '$TLAS': names['sssTLAS']}
    keys = sorted(subst, key=len, reverse=True)          # longest first: '$SSD' before '$S'
    pat = re.compile('|'.join(re.escape(x) for x in keys))
    T = lambda s: pat.sub(lambda m: subst[m.group(0)], s)

    def unpack(ch, shift, mask, up):
        sh = f'%sg_{ch}s = OpShiftRightLogical $U %sg_pk %sg_{shift}' if shift else f'%sg_{ch}s = OpCopyObject $U %sg_pk'
        return [sh, f'%sg_{ch}a = OpBitwiseAnd $U %sg_{ch}s %sg_{mask}', f'%sg_{ch}b = OpShiftLeftLogical $U %sg_{ch}a %sg_{up}',
                f'%sg_{ch}c = OpUConvert $S %sg_{ch}b', f'%sg_{ch}d = OpBitcast $H %sg_{ch}c', f'%sg_{ch}f = OpFConvert $F %sg_{ch}d']

    block = [
        # is this pixel a diffusion-profile subsurface material, and is the fix on?
        '%sg_im = OpLoad $IMG $SSD', '%sg_sd = OpImageFetch $V4U %sg_im $CO', '%sg_sy = OpCompositeExtract $U %sg_sd 1',
        '%sg_sr = OpShiftRightLogical $U %sg_sy %sg_u8', '%sg_sm = OpBitwiseAnd $U %sg_sr %sg_u255',
        '%sg_isd = OpINotEqual $B %sg_sm %sg_u0',
        '%sg_np = OpAccessChain $PF $CB %sg_c8 %sg_c4', '%sg_ns = OpLoad $F %sg_np', '%sg_on = OpFOrdGreaterThan $B %sg_ns %sg_thr',
        '%sg_dbp = OpAccessChain $PV2S $CB %sg_c14 %sg_cdb', '%sg_dbv = OpLoad $V2S %sg_dbp',
        '%sg_dby = OpCompositeExtract $S %sg_dbv 1', '%sg_sct = OpIEqual $B %sg_dby %sg_yon',
        '%sg_on2 = OpLogicalAnd $B %sg_on %sg_sct',
        '%sg_go = OpLogicalAnd $B %sg_isd %sg_on2',
        'OpSelectionMerge %sg_M None', 'OpBranchConditional %sg_go %sg_T %sg_M',
        '%sg_T = OpLabel',
        '%sg_o = OpLoad $V3 $OV', '%sg_d = OpLoad $V3 $DV', '%sg_th = OpLoad $V3 $TV', '%sg_nd = OpFNegate $V3 %sg_d',
        '%sg_mp = OpAccessChain $PF $CB %sg_cme', '%sg_m = OpLoad $F %sg_mp',
        '%sg_t0 = OpFMul $F %sg_m %sg_tmin', '%sg_t1 = OpFMul $F %sg_m %sg_tmax',
        '%sg_tl = OpLoad $ACC $TLAS',
        'OpRayQueryInitializeKHR %sg_rq %sg_tl %sg_flags %sg_mask %sg_o %sg_t0 %sg_nd %sg_t1',
        'OpBranch %sg_LH',
        '%sg_LH = OpLabel', 'OpLoopMerge %sg_LM %sg_LC None', 'OpBranch %sg_LB',
        '%sg_LB = OpLabel', '%sg_pr = OpRayQueryProceedKHR $B %sg_rq',
        'OpSelectionMerge %sg_LS None', 'OpBranchConditional %sg_pr %sg_LS %sg_LX',
        '%sg_LX = OpLabel', 'OpBranch %sg_LM',
        '%sg_LS = OpLabel', 'OpBranch %sg_LC',
        '%sg_LC = OpLabel', 'OpBranch %sg_LH',
        '%sg_LM = OpLabel',
        '%sg_ty = OpRayQueryGetIntersectionTypeKHR $U %sg_rq %sg_u1', '%sg_tri = OpIEqual $B %sg_ty %sg_u1',
        '%sg_ff = OpRayQueryGetIntersectionFrontFaceKHR $B %sg_rq %sg_u1', '%sg_bk = OpLogicalNot $B %sg_ff',
        '%sg_hit = OpLogicalAnd $B %sg_tri %sg_bk',
        '%sg_t = OpRayQueryGetIntersectionTKHR $F %sg_rq %sg_u1',
        # per-pixel, per-frame random number (integer hash)
        '%sg_cx = OpCompositeExtract $U $CO 0', '%sg_cy = OpCompositeExtract $U $CO 1',
        '%sg_fp = OpAccessChain $PU $CB %sg_cfr', '%sg_fi = OpLoad $U %sg_fp',
        '%sg_a0 = OpIMul $U %sg_cx %sg_h1', '%sg_a1 = OpIMul $U %sg_cy %sg_h2', '%sg_a2 = OpIMul $U %sg_fi %sg_h3',
        '%sg_a3 = OpIAdd $U %sg_a0 %sg_a1', '%sg_a4 = OpIAdd $U %sg_a3 %sg_a2',
        '%sg_a5 = OpShiftRightLogical $U %sg_a4 %sg_u16', '%sg_a6 = OpBitwiseXor $U %sg_a4 %sg_a5', '%sg_a7 = OpIMul $U %sg_a6 %sg_h4',
        '%sg_a8 = OpShiftRightLogical $U %sg_a7 %sg_u15', '%sg_a9 = OpBitwiseXor $U %sg_a7 %sg_a8', '%sg_aa = OpIMul $U %sg_a9 %sg_h5',
        '%sg_ab = OpShiftRightLogical $U %sg_aa %sg_u16', '%sg_ac = OpBitwiseXor $U %sg_aa %sg_ab',
        '%sg_ad = OpShiftRightLogical $U %sg_ac %sg_u8', '%sg_ae = OpConvertUToF $F %sg_ad', '%sg_rn = OpFMul $F %sg_ae %sg_inv24',
        '%sg_lt = OpFOrdLessThan $B %sg_rn %sg_pt', '%sg_take = OpLogicalAnd $B %sg_hit %sg_lt',
        # transmittance colour (R11G11B10) of the diffusion profile
        '%sg_im2 = OpLoad $IMG $SDP', '%sg_dp = OpImageFetch $V4U %sg_im2 $CO', '%sg_pk = OpCompositeExtract $U %sg_dp 0',
    ] + unpack('r', None, 'u2047', 'u4') + unpack('g', 'u11', 'u2047', 'u4') + unpack('b', 'u22', 'u1023', 'u5') + [
        '%sg_tc = OpCompositeConstruct $V3 %sg_rf %sg_gf %sg_bf',
        # fading through the thickness t
        '%sg_ln = OpFMul $F %sg_m %sg_len', '%sg_tn = OpFDiv $F %sg_t %sg_ln', '%sg_tg = OpFNegate $F %sg_tn',
        '%sg_ex = OpExtInst $F $GL Exp %sg_tg', '%sg_w = OpFMul $F %sg_ex %sg_kpt',
        '%sg_tw = OpVectorTimesScalar $V3 %sg_tc %sg_w', '%sg_thT = OpFMul $V3 %sg_th %sg_tw',
        '%sg_thR = OpVectorTimesScalar $V3 %sg_th %sg_inv1mp',
        # the new ray starts just past the exit face, continuing in the same direction
        '%sg_e = OpFMul $F %sg_m %sg_eps', '%sg_of = OpFAdd $F %sg_t %sg_e', '%sg_mv = OpVectorTimesScalar $V3 %sg_nd %sg_of',
        '%sg_no = OpFAdd $V3 %sg_o %sg_mv',
        '%sg_bt = OpCompositeConstruct $B3 %sg_take %sg_take %sg_take', '%sg_bh = OpCompositeConstruct $B3 %sg_hit %sg_hit %sg_hit',
        '%sg_o2 = OpSelect $V3 %sg_bt %sg_no %sg_o', '%sg_d2 = OpSelect $V3 %sg_bt %sg_nd %sg_d',
        '%sg_tx = OpSelect $V3 %sg_bt %sg_thT %sg_thR', '%sg_t2 = OpSelect $V3 %sg_bh %sg_tx %sg_th',
        'OpStore $OV %sg_o2', 'OpStore $DV %sg_d2', 'OpStore $TV %sg_t2',
        'OpBranch %sg_M',
        '%sg_M = OpLabel',
    ]
    block = [T(s) for s in block]

    fn = next(i for i, l in enumerate(L) if re.match(r'\s*%\S+ = OpFunction ', l))
    entry = next(i for i in range(fn, len(L)) if re.match(r'\s*%\S+ = OpLabel', L[i]))
    out = L[:fn] + glob + L[fn:entry + 1] + [f'%sg_rq = OpVariable {prq} Function'] + L[entry + 1:ins] + block + L[ins:]
    return done({'sss_gi_sites': 1, 'origin_var': origvar, 'dir_var': dirvar, 'thr_var': thrvar, 'coord': coord}, out)


if __name__ == '__main__':
    main()
