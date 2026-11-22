# SPDX-License-Identifier: Apache-2.0
"""Move embedded SPIR-V modules of the Remix runtime into a new PE section so they can GROW.

Every shader module in d3d9.dll is a constant array in .rdata, referenced from .text by RIP-relative LEAs, each with the
module length passed as an immediate close to the LEA:
    ray tracing modules:  lea rcx, [rip+module] ... mov r9d, <size in bytes>
    small compute ones:   lea r8,  [rip+module] ... mov edx, <size in 32-bit words>
relocate() appends a new section (".rtxsh", read-only initialised data) holding the new module bytes, points every LEA at
the copy and rewrites the size immediates. The original bytes stay where they were (unused). Nothing else in the DLL
changes, so a module can now carry code that does not fit in its original size.

Usage (library): relocate(dll_bytes, {module_file_offset: new_module_bytes, ...}, {module_file_offset: old_size, ...})
"""
import re
import struct

SECTION_NAME = b'.rtxsh\x00\x00'
LEA_RIP = re.compile(rb'[\x48\x4c]\x8d[\x05\x0d\x15\x1d\x25\x2d\x35\x3d]')
MOV_R9D = b'\x41\xb9'
MOV_EDX = 0xBA


class PE:
    def __init__(self, data):
        self.d = data
        self.pe = struct.unpack_from('<I', data, 0x3c)[0]
        self.nsec = struct.unpack_from('<H', data, self.pe + 6)[0]
        self.optsz = struct.unpack_from('<H', data, self.pe + 20)[0]
        self.opt = self.pe + 24
        self.sec_tab = self.opt + self.optsz
        self.secs = []
        for i in range(self.nsec):
            o = self.sec_tab + 40 * i
            vsize, va, rsize, raw = struct.unpack_from('<IIII', data, o + 8)
            self.secs.append({'name': data[o:o + 8], 'vsize': vsize, 'va': va, 'rsize': rsize, 'raw': raw})
        self.sect_align = struct.unpack_from('<I', data, self.opt + 32)[0]
        self.file_align = struct.unpack_from('<I', data, self.opt + 36)[0]

    def off2rva(self, off):
        for s in self.secs:
            if s['raw'] <= off < s['raw'] + s['rsize']:
                return s['va'] + off - s['raw']
        raise ValueError(hex(off))

    def text(self):
        return next(s for s in self.secs if s['name'].rstrip(b'\x00') == b'.text')


def _align(x, a):
    return (x + a - 1) // a * a


def find_reference(pe, module_off, module_size):
    """[(lea_file_offset, size_imm_file_offset, kind), ...] for every LEA that loads the module; kind 'bytes' or 'words'."""
    d = pe.d
    rva = pe.off2rva(module_off)
    t = pe.text()
    t0, t1 = t['raw'], t['raw'] + t['rsize']
    leas = []
    for m in LEA_RIP.finditer(d, t0, t1):
        i = m.start()
        if pe.off2rva(i) + 7 + struct.unpack_from('<i', d, i + 3)[0] == rva:
            leas.append(i)
    if not leas:
        raise RuntimeError(f'module {module_off:#x}: no LEA reference')
    refs = []
    for lea in leas:
        cands = []
        # any "mov r32, imm32" (B8+r, or 41 B8+r for r8d..r15d) whose immediate is the size in bytes or in words
        for i in range(lea - 96, lea + 96):
            for at in ((i + 2) if d[i] == 0x41 and 0xB8 <= d[i + 1] <= 0xBF else None,
                       (i + 1) if 0xB8 <= d[i] <= 0xBF and d[i - 1] != 0x41 else None):
                if at is None:
                    continue
                v = struct.unpack_from('<I', d, at)[0]
                if v == module_size:
                    cands.append((at, 'bytes'))
                elif v * 4 == module_size:
                    cands.append((at, 'words'))
        cands = sorted(set(cands))
        if len(cands) != 1:
            raise RuntimeError(f'module {module_off:#x}: LEA at {lea:#x} has {len(cands)} size immediates nearby (need exactly 1)')
        refs.append((lea, cands[0][0], cands[0][1]))
    return refs


def relocate(data, new_modules, old_sizes):
    """new_modules: {module_file_offset: bytes}; old_sizes: {module_file_offset: original size in bytes}."""
    pe = PE(bytes(data))
    if any(s['name'] == SECTION_NAME for s in pe.secs):
        raise RuntimeError('DLL already has a relocated-shader section')
    if pe.sec_tab + 40 * (pe.nsec + 1) > min(s['raw'] for s in pe.secs):
        raise RuntimeError('no room for another section header')
    refs = {off: find_reference(pe, off, old_sizes[off]) for off in new_modules}

    last = max(pe.secs, key=lambda s: s['va'])
    new_va = _align(last['va'] + last['vsize'], pe.sect_align)
    new_raw = _align(len(data), pe.file_align)
    blob = bytearray()
    placed = {}
    for off, mod in sorted(new_modules.items()):
        if len(mod) % 4:
            raise RuntimeError('module size not a multiple of 4')
        blob += b'\x00' * (_align(len(blob), 16) - len(blob))
        placed[off] = len(blob)
        blob += mod
    vsize = len(blob)
    rsize = _align(vsize, pe.file_align)
    out = bytearray(data) + b'\x00' * (new_raw - len(data))
    out += blob + b'\x00' * (rsize - vsize)

    h = pe.sec_tab + 40 * pe.nsec
    out[h:h + 40] = SECTION_NAME + struct.pack('<IIIIIIHHI', vsize, new_va, rsize, new_raw, 0, 0, 0, 0, 0x40000040)
    struct.pack_into('<H', out, pe.pe + 6, pe.nsec + 1)
    struct.pack_into('<I', out, pe.opt + 56, _align(new_va + vsize, pe.sect_align))   # SizeOfImage
    struct.pack_into('<I', out, pe.opt + 64, 0)                                        # CheckSum (not enforced for DLLs)

    info = {}
    for off, lst in refs.items():
        target = new_va + placed[off]
        n = len(new_modules[off])
        for lea, simm, kind in lst:
            struct.pack_into('<i', out, lea + 3, target - (pe.off2rva(lea) + 7))
            struct.pack_into('<I', out, simm, n if kind == 'bytes' else n // 4)
        info[off] = {'refs': len(lst), 'kind': lst[0][2], 'rva': target}
    return bytes(out), info
