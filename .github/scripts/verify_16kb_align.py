#!/usr/bin/env python3
"""Verify every PT_LOAD segment of an ELF64-LE file has p_align >= 16384.

Port of Podroid's ``verify_16kb_align`` shell function (``build-all.sh``,
lines 65-85 at Podroid pin 7f2fa7b): read e_phoff/e_phentsize/e_phnum from
the ELF64 header, collect p_align (program-header offset +48) of every
PT_LOAD (p_type == 1) segment, fail if any is < 16384. Android requires
16 KB page alignment for native libraries loaded on 16 KB-page devices.

Extensions over the original (behaviour-identical for well-formed ELF64-LE):
  * multiple files per invocation, and directories (``*.so`` inside, sorted)
  * clear errors for truncated / non-ELF / non-64-bit / big-endian inputs
    instead of struct.error tracebacks
  * per-file OK line listing the observed PT_LOAD aligns

Exit status: 0 = every file passed, 1 = any failure (wrong align, unreadable,
malformed, or no files matched). Known limitation inherited from the
original: e_phnum == PN_XNUM (0xffff, real count in section[0].sh_info) is
not handled -- no artifact we ship has that many program headers.

Usage:
    verify_16kb_align.py FILE.so [FILE.so ...]
    verify_16kb_align.py DIR          # checks DIR/*.so
    verify_16kb_align.py --min-align 16384 FILE...
"""
import struct
import sys
from pathlib import Path

PT_LOAD = 1
ELF_MAGIC = b"\x7fELF"
ELFCLASS64 = 2
ELFDATA2LSB = 1


def check_file(path: Path, min_align: int) -> list[int]:
    """Return the PT_LOAD p_align values of *path*, or raise ValueError."""
    data = path.read_bytes()
    if len(data) < 64 or data[:4] != ELF_MAGIC:
        raise ValueError("not an ELF file (bad magic or truncated header)")
    if data[4] != ELFCLASS64:
        raise ValueError(f"not ELF64 (EI_CLASS={data[4]})")
    if data[5] != ELFDATA2LSB:
        raise ValueError(f"not little-endian (EI_DATA={data[5]})")
    e_phoff = struct.unpack_from("<Q", data, 32)[0]
    e_phentsize = struct.unpack_from("<H", data, 54)[0]
    e_phnum = struct.unpack_from("<H", data, 56)[0]
    if e_phoff == 0 or e_phentsize == 0 or e_phnum == 0:
        raise ValueError("no program headers (e_phoff/e_phentsize/e_phnum is 0)")
    if e_phoff + e_phentsize * e_phnum > len(data):
        raise ValueError(
            f"program header table truncated: need {e_phoff + e_phentsize * e_phnum} "
            f"bytes, file has {len(data)}"
        )
    aligns: list[int] = []
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        if struct.unpack_from("<I", data, off)[0] == PT_LOAD:
            aligns.append(struct.unpack_from("<Q", data, off + 48)[0])
    if not aligns:
        raise ValueError("no PT_LOAD segments")
    return aligns


def main(argv: list[str]) -> int:
    min_align = 16384
    args: list[str] = []
    i = 0
    while i < len(argv):
        if argv[i] == "--min-align":
            if i + 1 >= len(argv):
                print("error: --min-align needs a value", file=sys.stderr)
                return 1
            try:
                min_align = int(argv[i + 1], 0)
            except ValueError:
                print(f"error: bad --min-align value: {argv[i + 1]!r}", file=sys.stderr)
                return 1
            i += 2
        elif argv[i] in ("-h", "--help"):
            print(__doc__.strip())
            return 0
        else:
            args.append(argv[i])
            i += 1
    if not args:
        print("error: no files given (see --help)", file=sys.stderr)
        return 1

    files: list[Path] = []
    for a in args:
        p = Path(a)
        if p.is_dir():
            files.extend(sorted(p.glob("*.so")))
        else:
            files.append(p)
    if not files:
        print(f"error: no .so files matched: {' '.join(args)}", file=sys.stderr)
        return 1

    failed = 0
    for f in files:
        try:
            aligns = check_file(f, min_align)
        except (OSError, ValueError, struct.error) as exc:
            print(f"FAILED: {f}: {exc}")
            failed += 1
            continue
        bad = [a for a in aligns if a < min_align]
        if bad:
            print(
                f"FAILED: {f} is not {min_align}-byte page aligned! "
                f"PT_LOAD p_align values: {aligns}"
            )
            failed += 1
        else:
            print(f"OK: {f} PT_LOAD p_align={aligns} (all >= {min_align})")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
