"""Read the L2OFF regions used by the local aCis GeoEngine."""

from __future__ import annotations

import logging
import os
import struct
from array import array
from collections.abc import Iterator
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path

CELL_SIZE = 16
STEP_CEILING = 48
MOVE_Z_SHIFT = 16  # aCis: getHeight(next, curZ + 2 * CELL_HEIGHT)
BLOCK_CELLS = 8
REGION_BLOCKS = 256
REGION_CELLS = REGION_BLOCKS * BLOCK_CELLS
WORLD_MIN_X, WORLD_MIN_Y = -131072, -262144
FIRST_REGION_X, FIRST_REGION_Y = 16, 10
HEADER_BYTES = 18
FLAT_BLOCK, COMPLEX_BLOCK = 0, 64
SOUTH, NORTH, WEST, EAST = 4, 8, 2, 1
ALL_DIRECTIONS = NORTH | SOUTH | WEST | EAST
DIRECTIONS = {(0, -1): NORTH, (0, 1): SOUTH, (-1, 0): WEST, (1, 0): EAST}
_UNSIGNED_SHORT = struct.Struct("<H")
_SIGNED_SHORT = struct.Struct("<h")
_LOGGER = logging.getLogger(__name__)


def geo_xy(x: int, y: int) -> tuple[int, int]:
    return (x - WORLD_MIN_X) // CELL_SIZE, (y - WORLD_MIN_Y) // CELL_SIZE


def cell_center(gx: int, gy: int) -> tuple[int, int]:
    return WORLD_MIN_X + gx * CELL_SIZE + CELL_SIZE // 2, WORLD_MIN_Y + gy * CELL_SIZE + CELL_SIZE // 2


@dataclass(frozen=True, slots=True)
class Cell:
    height: int
    directions: int

    @classmethod
    def unpack(cls, packed: int) -> Cell:
        return cls((packed & ~ALL_DIRECTIONS) >> 1, packed & ALL_DIRECTIONS)


class ConvRegion:
    def __init__(self, data: bytes, *, blocks_per_side: int = REGION_BLOCKS):
        if blocks_per_side < 1 or len(data) < HEADER_BYTES:
            raise ValueError("Invalid L2OFF region header or dimensions")
        self._data = data
        self._blocks_per_side = blocks_per_side
        self._offsets = array("I")
        offset = HEADER_BYTES
        try:
            for _ in range(blocks_per_side * blocks_per_side):
                self._offsets.append(offset)
                kind, = _UNSIGNED_SHORT.unpack_from(data, offset)
                offset += 2
                if kind == FLAT_BLOCK:
                    offset += 4
                elif kind == COMPLEX_BLOCK:
                    offset += BLOCK_CELLS ** 2 * 2
                else:
                    for _ in range(BLOCK_CELLS ** 2):
                        offset += 2 + self._layers(offset) * 2
        except struct.error as exc:
            raise ValueError("Truncated L2OFF region") from exc
        if offset != len(data):
            raise ValueError("L2OFF region size does not match its blocks")

    def _layers(self, offset: int) -> int:
        count, = _UNSIGNED_SHORT.unpack_from(self._data, offset)
        if not 1 <= count <= 127:
            raise ValueError(f"Invalid L2OFF layer count at offset {offset}: {count}")
        return count

    def _cell_layers(self, x: int, y: int) -> Iterator[Cell]:
        block_x, local_x = divmod(x, BLOCK_CELLS)
        block_y, local_y = divmod(y, BLOCK_CELLS)
        if not 0 <= block_x < self._blocks_per_side or not 0 <= block_y < self._blocks_per_side:
            raise IndexError((x, y))
        offset = self._offsets[block_x * self._blocks_per_side + block_y]
        kind, = _UNSIGNED_SHORT.unpack_from(self._data, offset)
        offset += 2
        cell_index = local_x * BLOCK_CELLS + local_y
        if kind == FLAT_BLOCK:
            height, = _SIGNED_SHORT.unpack_from(self._data, offset)
            yield Cell(height, ALL_DIRECTIONS)
            return
        if kind == COMPLEX_BLOCK:
            packed, = _SIGNED_SHORT.unpack_from(self._data, offset + cell_index * 2)
            yield Cell.unpack(packed)
            return
        for _ in range(cell_index):
            offset += 2 + self._layers(offset) * 2
        count = self._layers(offset)
        layers = self._data[offset + 2:offset + 2 + count * 2]
        for (packed,) in _SIGNED_SHORT.iter_unpack(layers):
            yield Cell.unpack(packed)

    def cell(self, x: int, y: int, near_z: int) -> Cell:
        return min(self._cell_layers(x, y), key=lambda layer: (abs(layer.height - near_z), layer.height))

    def layer_below(self, x: int, y: int, ceiling: int) -> Cell | None:
        return next((layer for layer in self._cell_layers(x, y) if layer.height < ceiling), None)


@lru_cache(maxsize=4)
def _read_region(root: Path, region_x: int, region_y: int) -> ConvRegion | None:
    path = root / f"{region_x:02d}_{region_y:02d}_conv.dat"
    try:
        return ConvRegion(path.read_bytes())
    except FileNotFoundError:
        return None
    except (OSError, ValueError) as exc:
        _LOGGER.warning("geodata_region_unavailable %s: %s", path.name, exc)
        return None


class GeoMap:
    def __init__(self, root: Path):
        self.root = root

    def _locate(self, gx: int, gy: int) -> tuple[ConvRegion | None, int, int]:
        region_x, x = divmod(gx, REGION_CELLS)
        region_y, y = divmod(gy, REGION_CELLS)
        region = _read_region(self.root, region_x + FIRST_REGION_X, region_y + FIRST_REGION_Y)
        return region, x, y

    def cell(self, gx: int, gy: int, near_z: int) -> Cell | None:
        region, x, y = self._locate(gx, gy)
        return region.cell(x, y, near_z) if region is not None else None

    def layers(self, gx: int, gy: int) -> tuple[Cell, ...]:
        region, x, y = self._locate(gx, gy)
        return tuple(region._cell_layers(x, y)) if region is not None else ()

    def landing(self, gx: int, gy: int, from_z: int) -> Cell | None:
        """Слой, на который реально встанет персонаж при шаге из высоты from_z.

        Как в aCis PlayerMove: следующая высота берётся как ближайший слой к z+16, а canMoveToTarget
        требует, чтобы это был слой под z+48. Если над обрывом есть ближайший «потолок»/навес, сервер
        шаг не пускает (живой круг 4: обрыв -1696 → -3488 у Shyslassys, навес -960 — бот стоял на месте).
        """
        region, x, y = self._locate(gx, gy)
        if region is None:
            return None
        below = region.layer_below(x, y, from_z + STEP_CEILING)
        if below is None:
            return None
        if region.cell(x, y, from_z + MOVE_Z_SHIFT).height != below.height:
            return None
        return below

    def height_at(self, x: int, y: int, near_z: int) -> int | None:
        cell = self.cell(*geo_xy(x, y), near_z)
        return cell.height if cell is not None else None

    def can_step(self, gx: int, gy: int, z: int, to_gx: int, to_gy: int) -> bool | None:
        """Check a cardinal step with aCis's exit mask and height limit."""
        direction = DIRECTIONS.get((to_gx - gx, to_gy - gy))
        if direction is None:
            raise ValueError("A step needs adjacent cardinal cells")
        cell = self.cell(gx, gy, z)
        if cell is None or self.cell(to_gx, to_gy, cell.height) is None:
            return None
        return bool(cell.directions & direction) and self.landing(to_gx, to_gy, cell.height) is not None


def configured_geomap() -> GeoMap | None:
    root = geodata_root()
    return GeoMap(root) if root is not None else None


def geodata_root() -> Path | None:
    """Каталог *_conv.dat: L2_GEODATA, data/geodata бота или geodata тестового сервера рядом.

    Раньше искали только data/geodata — в Windows-пакете geodata лежит в server/gameserver/data/geodata,
    и бот ходил «по прямой» без поиска пути (живой прогон раунда 3: воин 30 с упирался в стену в Глудио).
    """
    configured = os.environ.get("L2_GEODATA", "").strip()
    if configured:
        root = Path(configured).expanduser()
        return root if root.is_dir() else None
    repo = Path(__file__).resolve().parents[3]
    for root in (repo / "data" / "geodata", repo / "server" / "gameserver" / "data" / "geodata",
                 repo / "server" / "dist" / "gameserver" / "data" / "geodata"):
        if root.is_dir() and any(root.glob("*_conv.dat")):
            return root
    return None
