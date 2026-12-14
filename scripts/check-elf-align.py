#!/usr/bin/env python3
"""Fail if any PT_LOAD segment of the given ELF files is under 16 KiB aligned.

Android 15 (and Play from 2025) require 16 KiB page alignment for packaged
executables. The NDK link gets -Wl,-z,max-page-size=16384; this checks the
result instead of trusting the flag.
"""
import struct
import sys


def aligns(path):
    with open(path, "rb") as f:
        data = f.read()
    if data[:4] != b"\x7fELF":
        raise SystemExit(f"{path}: not an ELF file")
    if data[4] != 2:
        raise SystemExit(f"{path}: not a 64-bit ELF")
    e_phoff = struct.unpack_from("<Q", data, 32)[0]
    e_phentsize = struct.unpack_from("<H", data, 54)[0]
    e_phnum = struct.unpack_from("<H", data, 56)[0]
    out = []
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        if struct.unpack_from("<I", data, off)[0] == 1:  # PT_LOAD
            out.append(struct.unpack_from("<Q", data, off + 48)[0])
    return out


def main(paths):
    bad = 0
    for path in paths:
        a = aligns(path)
        small = [x for x in a if x < 16384]
        if small:
            print(f"FAIL {path}: PT_LOAD aligns {small}")
            bad += 1
        else:
            print(f"ok   {path}: aligns {a}")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
