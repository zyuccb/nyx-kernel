#!/usr/bin/env python3
"""Verify that the built chopin base DTB exports every stock dtbo fixup label.

Usage: check-dtb-labels.py <mt6893.dtb> <required-dtb-labels.txt>

The stock chopin dtbo applies its overlay fragments against labels in the
base DTB's __symbols__.  This parses the FDT structure block directly (no
libfdt/dtc dependency) and checks that every required label is present.
"""

import struct
import sys

FDT_MAGIC = 0xD00DFEED
FDT_BEGIN_NODE = 1
FDT_END_NODE = 2
FDT_PROP = 3
FDT_NOP = 4
FDT_END = 9


def read_symbols(path):
    with open(path, "rb") as f:
        data = f.read()
    if len(data) < 40:
        raise ValueError("DTB too short")
    (magic, _total, off_struct, off_strings, _off_mem, _ver, _last,
     _off_cpu, _size_str, size_struct) = struct.unpack(">10I", data[:40])
    if magic != FDT_MAGIC:
        raise ValueError("bad FDT magic: 0x%08x" % magic)

    pos = off_struct
    end = off_struct + size_struct
    path_stack = []
    symbols = {}
    while pos < end:
        (token,) = struct.unpack(">I", data[pos:pos + 4])
        pos += 4
        if token == FDT_BEGIN_NODE:
            nul = data.index(b"\0", pos)
            name = data[pos:nul].decode("ascii", "replace")
            pos = (nul + 4) & ~3
            path_stack.append(name)
        elif token == FDT_END_NODE:
            if path_stack:
                path_stack.pop()
        elif token == FDT_PROP:
            plen, nameoff = struct.unpack(">II", data[pos:pos + 8])
            pos += 8
            val = data[pos:pos + plen]
            pos = (pos + plen + 3) & ~3
            nul = data.index(b"\0", off_strings + nameoff)
            pname = data[off_strings + nameoff:nul].decode("ascii", "replace")
            if len(path_stack) == 2 and path_stack[1] == "__symbols__":
                symbols[pname] = True
        elif token == FDT_NOP:
            continue
        elif token == FDT_END:
            break
        else:
            raise ValueError("unexpected FDT token %d at offset %d" % (token, pos - 4))
    return symbols


def main():
    if len(sys.argv) != 3:
        print(__doc__, file=sys.stderr)
        return 2
    dtb, labels_file = sys.argv[1], sys.argv[2]
    with open(labels_file, "r", encoding="utf-8") as f:
        required = [line.strip() for line in f if line.strip() and not line.startswith("#")]
    symbols = read_symbols(dtb)
    missing = [label for label in required if label not in symbols]
    print("required=%d dtb_symbols=%d missing=%d" % (len(required), len(symbols), len(missing)))
    if missing:
        print("MISSING: " + " ".join(missing), file=sys.stderr)
        return 1
    print("all stock dtbo fixup labels present")
    return 0


if __name__ == "__main__":
    sys.exit(main())
