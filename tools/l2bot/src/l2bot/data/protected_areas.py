"""Known arena, Olympiad and siege boundaries from local aCis XML."""

from __future__ import annotations

import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from functools import lru_cache

from l2bot.data.datapack import datapack_xml_dir

Point = tuple[int, int, int]
XY = tuple[float, float]


def _side(a: XY, b: XY, point: XY) -> float:
    cross = (b[0] - a[0]) * (point[1] - a[1]) - (b[1] - a[1]) * (point[0] - a[0])
    return 0.0 if abs(cross) < 0.0001 else cross


def _segments_touch(a: XY, b: XY, c: XY, d: XY) -> bool:
    for axis in (0, 1):
        if max(a[axis], b[axis]) < min(c[axis], d[axis]) or max(c[axis], d[axis]) < min(a[axis], b[axis]):
            return False
    return _side(a, b, c) * _side(a, b, d) <= 0 and _side(c, d, a) * _side(c, d, b) <= 0


@dataclass(frozen=True, slots=True)
class ProtectedArea:
    kind: str
    label: str
    min_z: int
    max_z: int
    vertices: tuple[tuple[int, int], ...]
    _bounds: tuple[int, int, int, int] = field(init=False, repr=False)

    def __post_init__(self) -> None:
        xs, ys = zip(*self.vertices)
        object.__setattr__(self, "_bounds", (min(xs), min(ys), max(xs), max(ys)))

    def _contains_xy(self, point: XY) -> bool:
        x, y = point
        xmin, ymin, xmax, ymax = self._bounds
        if not (xmin <= x <= xmax and ymin <= y <= ymax):
            return False
        inside = False
        for a, b in zip(self.vertices, self.vertices[1:] + self.vertices[:1]):
            if _segments_touch(a, b, point, point):
                return True
            ax, ay = a
            bx, by = b
            if (ay > y) != (by > y) and x < ax + (bx - ax) * (y - ay) / (by - ay):
                inside = not inside
        return inside

    def contains(self, point: Point) -> bool:
        return self.min_z <= point[2] <= self.max_z and self._contains_xy(point[:2])

    def crosses(self, start: Point, end: Point) -> bool:
        if max(start[2], end[2]) < self.min_z or min(start[2], end[2]) > self.max_z:
            return False
        xmin, ymin, xmax, ymax = self._bounds
        if (max(start[0], end[0]) < xmin or min(start[0], end[0]) > xmax
                or max(start[1], end[1]) < ymin or min(start[1], end[1]) > ymax):
            return False
        dz = end[2] - start[2]
        a, b = start[:2], end[:2]
        if dz:
            low, high = sorted(((self.min_z - start[2]) / dz, (self.max_z - start[2]) / dz))
            first, last = max(0, low), min(1, high)
            dx, dy = end[0] - start[0], end[1] - start[1]
            a = start[0] + first * dx, start[1] + first * dy
            b = start[0] + last * dx, start[1] + last * dy
        if self._contains_xy(a) or self._contains_xy(b):
            return True
        return any(_segments_touch(a, b, c, d) for c, d in zip(self.vertices, self.vertices[1:] + self.vertices[:1]))


@lru_cache(maxsize=1)
def protected_areas() -> tuple[ProtectedArea, ...]:
    xml = datapack_xml_dir()
    if xml is None:
        return ()
    areas = []
    for kind, label, name in (
        ("siege", "зона осады", "SiegeZone.xml"),
        ("arena", "PvP-арена", "ArenaZone.xml"),
        ("olympiad", "стадион олимпиады", "OlympiadStadiumZone.xml"),
    ):
        try:
            zones = ET.parse(xml / "zones" / name).getroot()
        except (OSError, ET.ParseError):
            continue
        for zone in zones.iter("zone"):
            try:
                points = tuple((int(node.attrib["x"]), int(node.attrib["y"])) for node in zone.findall("node"))
                minimum, maximum = sorted((int(zone.attrib["minZ"]), int(zone.attrib["maxZ"])))
            except (KeyError, ValueError):
                continue
            if zone.get("shape") == "Cuboid" and len(points) == 2:
                (x0, y0), (x1, y1) = points
                points = (x0, y0), (x1, y0), (x1, y1), (x0, y1)
            elif zone.get("shape") != "NPoly" or len(points) < 3:
                continue
            areas.append(ProtectedArea(kind, label, minimum, maximum, points))
    return tuple(areas)


def protected_area_at(point: Point) -> ProtectedArea | None:
    return next((area for area in protected_areas() if area.contains(point)), None)


def protected_entry(start: Point, end: Point) -> ProtectedArea | None:
    return next((area for area in protected_areas()
                 if area.contains(end) or (not area.contains(start) and area.crosses(start, end))), None)
