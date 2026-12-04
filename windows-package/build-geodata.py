#!/usr/bin/env python3
"""Build the separate geodata archives for the Windows package.

Geodata is NOT stored in git and NOT in the main server zip. This script takes a
checkout of the open L2J geodata repo (https://github.com/Zyno/L2J_Geodata_Hi5,
GPL-3.0, commit pinned below) and produces:

  <out>/geodata/L2Mobius-Geodata-Interlude-partNN-of-MM.zip   independent zips, each < 24 MiB,
                                                              every part holds geodata/X_Y.l2j files
  <out>/geodata/geodata-manifest.txt                          file name, size, SHA256 of every .l2j
  windows-package/geodata-manifest.txt                        same manifest (hashes only, goes into git)

Only the regions Mobius CT_0_Interlude can load (x 16..26, y 10..25) are packed.

Usage:
  git clone https://github.com/Zyno/L2J_Geodata_Hi5.git /tmp/L2J_Geodata_Hi5
  git -C /tmp/L2J_Geodata_Hi5 checkout 2e1fd8d8c0e2db4d4a7d81786aa97d1c717198ea
  python3 windows-package/build-geodata.py /tmp/L2J_Geodata_Hi5
"""
from __future__ import annotations

import argparse
import hashlib
import re
import sys
import zipfile
from pathlib import Path

SOURCE_URL = "https://github.com/Zyno/L2J_Geodata_Hi5"
SOURCE_COMMIT = "2e1fd8d8c0e2db4d4a7d81786aa97d1c717198ea"
TILE_X = range(16, 27)   # World.TILE_X_MIN..MAX
TILE_Y = range(10, 26)   # World.TILE_Y_MIN..MAX
PART_LIMIT = 22 * 1024 * 1024  # compressed bytes per part, stays far below 25 MB
PKG = Path(__file__).resolve().parent


def valid_l2j(data: bytes) -> bool:
    """Walk the whole region file the way GeoEngine does; true only if it ends exactly at EOF."""
    o, n = 0, len(data)
    try:
        for _ in range(65536):
            t = data[o]
            o += 1
            if t == 0:
                o += 2
            elif t == 1:
                o += 128
            elif t == 2:
                for _c in range(64):
                    layers = data[o]
                    o += 1
                    if not 0 < layers <= 125:
                        return False
                    o += 2 * layers
            else:
                return False
    except IndexError:
        return False
    return o == n


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("checkout", type=Path, help="checkout of Zyno/L2J_Geodata_Hi5 at the pinned commit")
    ap.add_argument("--out", type=Path, default=Path("/workspace/l2-windows-package"))
    args = ap.parse_args()
    src = args.checkout / "geodata"
    out = args.out / "geodata"
    out.mkdir(parents=True, exist_ok=True)
    for old in out.glob("L2Mobius-Geodata-Interlude-part*.zip"):
        old.unlink()

    files = []
    for p in sorted(src.glob("*.l2j")):
        m = re.fullmatch(r"(\d+)_(\d+)\.l2j", p.name)
        if m and int(m[1]) in TILE_X and int(m[2]) in TILE_Y:
            files.append(p)
    if not files:
        print("no region files found in", src, file=sys.stderr)
        return 1

    manifest = [
        "# L2Mobius Interlude geodata manifest (hashes only, no geodata in git)",
        f"# source {SOURCE_URL}",
        f"# commit {SOURCE_COMMIT}",
        "# license GPL-3.0 (L2J geodata project, High Five geodata, same terrain for Interlude regions)",
        "# columns: file<TAB>size<TAB>sha256",
    ]
    parts: list[list[tuple[Path, bytes]]] = [[]]
    used = 0
    import zlib
    for p in files:
        data = p.read_bytes()
        if not valid_l2j(data):
            print("INVALID region file, refusing to pack:", p.name, file=sys.stderr)
            return 1
        manifest.append(f"{p.name}\t{len(data)}\t{hashlib.sha256(data).hexdigest()}")
        csize = len(zlib.compress(data, 9))
        if used + csize > PART_LIMIT and parts[-1]:
            parts.append([])
            used = 0
        parts[-1].append((p, data))
        used += csize

    total = len(parts)
    for i, items in enumerate(parts, 1):
        name = out / f"L2Mobius-Geodata-Interlude-part{i:02d}-of-{total:02d}.zip"
        with zipfile.ZipFile(name, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
            for p, data in items:
                zi = zipfile.ZipInfo(f"geodata/{p.name}", date_time=(2026, 12, 4, 0, 0, 0))
                zi.compress_type = zipfile.ZIP_DEFLATED
                zf.writestr(zi, data, compresslevel=9)
        print(f"{name.name}: {len(items)} regions, {name.stat().st_size} bytes")

    text = "\n".join(manifest) + "\n"
    (out / "geodata-manifest.txt").write_text(text, encoding="utf-8", newline="\n")
    (PKG / "geodata-manifest.txt").write_text(text, encoding="utf-8", newline="\n")
    print(f"{len(files)} regions in {total} parts; manifest written")
    return 0


if __name__ == "__main__":
    sys.exit(main())
