from __future__ import annotations

import os
import struct
import unittest
from pathlib import Path
from unittest.mock import patch

from l2bot.geo.conv import ALL_DIRECTIONS, Cell, GeoMap, MobiusRegion, configured_geomap, geo_xy


FLAT = b"\x00" + struct.pack("<h", -1100)
PACKED = struct.pack("<h", (-1000 << 1) | 2)
COMPLEX = b"\x01" + PACKED * 64
CELL = b"\x02" + struct.pack("<hh", (-1000 << 1) | 2, (-1120 << 1) | 8)
MULTI = b"\x02" + CELL * 64


class MobiusRegionTests(unittest.TestCase):
    def test_decodes_all_storage_types_and_nearest_ties(self):
        flat = MobiusRegion(FLAT, blocks_per_side=1)
        self.assertEqual(flat.cell(5, 6, 0), Cell(-1100, ALL_DIRECTIONS))
        complex_ = MobiusRegion(COMPLEX, blocks_per_side=1)
        self.assertEqual(complex_.cell(5, 6, 0), Cell(-1000, 2))
        multi = MobiusRegion(MULTI, blocks_per_side=1)
        self.assertEqual(multi.cell(0, 0, -1060), Cell(-1000, 2))
        self.assertEqual(multi.layer_below(0, 0, -1000), Cell(-1120, 8))

    def test_rejects_malformed_and_trailing_payload(self):
        for bad in (FLAT[:-1], COMPLEX[:-1], MULTI[:-1], MULTI + b"x", b"\x03", b"\x02\x00", b"\x02\x7e"):
            with self.subTest(data=bad[:8]), self.assertRaises(ValueError):
                MobiusRegion(bad, blocks_per_side=1)

    def test_reads_correct_region_and_format_only_when_opted_in(self):
        with patch.dict(os.environ, {"L2_GEODATA_FORMAT": "mobius", "L2_GEODATA": "/map"}):
            with patch("l2bot.geo.conv.Path.is_dir", return_value=True):
                terrain = configured_geomap()
        self.assertIsInstance(terrain, GeoMap)
        self.assertEqual(terrain.format, "mobius")
        with patch("l2bot.geo.conv._read_region", return_value=None) as reader:
            self.assertIsNone(terrain.cell(*geo_xy(-83464, 152040), -3120))
        reader.assert_called_once_with(Path("/map"), 17, 22, "mobius")
        self.assertEqual(GeoMap(Path("/map")).format, "conv")


if __name__ == "__main__":
    unittest.main()
