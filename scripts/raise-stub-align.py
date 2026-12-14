#!/usr/bin/env python3
"""Raise the PT_LOAD p_align of a UML stub to 16 KiB.

The stub is linked with -n (no page alignment), so its PT_LOAD p_align stays
8 and -Wl,-z,max-page-size has no effect on it. The kernel execs it at a fixed
ET_EXEC address, never dlopen()s it, and vaddr is already congruent to offset
mod 16384, so raising p_align is metadata only and the layout is unchanged.
This is the same step Podroid's build takes (GPLv2).
"""
import struct
import sys


def main(path):
    with open(path, "rb") as f:
        d = bytearray(f.read())
    if d[:4] != b"\x7fELF" or d[4] != 2:
        raise SystemExit(f"{path}: not a 64-bit ELF")
    phoff = struct.unpack_from("<Q", d, 32)[0]
    phentsize = struct.unpack_from("<H", d, 54)[0]
    phnum = struct.unpack_from("<H", d, 56)[0]
    changed = 0
    for i in range(phnum):
        off = phoff + i * phentsize
        if struct.unpack_from("<I", d, off)[0] != 1:
            continue
        p_offset = struct.unpack_from("<Q", d, off + 8)[0]
        p_vaddr = struct.unpack_from("<Q", d, off + 16)[0]
        if (p_vaddr - p_offset) % 16384 != 0:
            raise SystemExit(f"{path}: segment vaddr/offset not congruent mod 16384")
        struct.pack_into("<Q", d, off + 48, 16384)
        changed += 1
    with open(path, "wb") as f:
        f.write(d)
    print(f"{path}: raised {changed} PT_LOAD align(s) to 16384")


if __name__ == "__main__":
    main(sys.argv[1])
