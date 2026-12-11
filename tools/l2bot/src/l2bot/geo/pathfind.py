"""Bounded A* on the static cells and floor transitions used by aCis."""

from __future__ import annotations

from collections.abc import Callable, Iterator
from functools import lru_cache
from heapq import heappop, heappush
from math import ceil, dist, sqrt

from l2bot.geo.conv import CELL_SIZE, DIRECTIONS, STEP_CEILING, GeoMap, cell_center, geo_xy

Point = tuple[int, int, int]
Edge = tuple[int, int, int, int]
AggroArea = tuple[int, int, int, int]
# 12 000 не хватало на обход стен Глудио (живой прогон раунда 3: путь от точки воскрешения к GK не находился,
# воин упирался в стену). 80 000 — до ~1.5 с в худшем случае, считается в отдельном потоке.
MAX_NODES = 80_000
MAX_LEG_CELLS = 34
AGGRO_STEP_PENALTY = 8


def edge_towards(x: int, y: int, to_x: int, to_y: int) -> Edge | None:
    gx, gy = geo_xy(x, y)
    tx, ty = geo_xy(to_x, to_y)
    if gx == tx and gy != ty:
        return gx, gy, gx, gy + (1 if ty > gy else -1)
    if gy == ty and gx != tx:
        return gx, gy, gx + (1 if tx > gx else -1), gy
    return None


def _waypoints(path: list[Point]) -> list[Point]:
    waypoints: list[Point] = []
    direction = None
    cells = 0
    for prev, nxt in zip(path, path[1:]):
        step = nxt[0] - prev[0], nxt[1] - prev[1]
        if cells and (step != direction or cells == MAX_LEG_CELLS):
            waypoints.append((*cell_center(*prev[:2]), prev[2]))
            cells = 0
        cells += 1
        direction = step
    if cells:
        end = path[-1]
        waypoints.append((*cell_center(*end[:2]), end[2]))
    return waypoints


def _search(
    terrain: GeoMap, start: Point, goal: Point, stop_at: int, *,
    max_nodes: int, blocked_edges: frozenset[Edge] = frozenset(),
    aggro_areas: tuple[AggroArea, ...] = (),
    blocked_position: Callable[[Point], bool] | None = None,
    weight: float = 1.0,
    max_drop: int | None = None,
    cancelled: Callable[[], bool] | None = None,
    reverse: bool = False,
) -> tuple[list[Point] | None, bool, list[Point]]:
    """Вернуть путь, точное совпадение и ближайший пройденный участок при исчерпанном лимите."""
    if cancelled is not None and cancelled():
        return None, False, []
    start_xy = geo_xy(*start[:2])
    goal_xy = geo_xy(*goal[:2])
    cell_at = lru_cache(maxsize=None)(terrain.cell)
    @lru_cache(maxsize=None)
    def landing_at(gx: int, gy: int, height: int):
        landing = terrain.landing(gx, gy, height)
        if landing is not None and max_drop is not None and height - landing.height > max_drop:
            return None
        return landing

    layers_at = lru_cache(maxsize=max_nodes)(terrain.layers) if reverse else None
    blocked_at = lru_cache(maxsize=max_nodes)(blocked_position) if blocked_position is not None else None
    first = cell_at(*start_xy, start[2])
    last = cell_at(*goal_xy, goal[2])
    if first is None or last is None:
        return None, False, []
    start_cell = (*start_xy, first.height)
    arrival_cells = ceil(sqrt(2) * stop_at / CELL_SIZE)

    def estimate(point: Point) -> float:
        return weight * max(0, abs(point[0] - goal_xy[0]) + abs(point[1] - goal_xy[1]) - arrival_cells)

    def step_cost(point: Point) -> int:
        if not aggro_areas:
            return 1
        x, y = cell_center(*point[:2])
        exposure = sum(
            (x - mx) ** 2 + (y - my) ** 2 + (point[2] - mz) ** 2 < radius ** 2
            for mx, my, mz, radius in aggro_areas
        )
        return 1 + exposure * AGGRO_STEP_PENALTY

    risk_cost = lru_cache(maxsize=max_nodes)(step_cost) if aggro_areas else step_cost

    def trace(cell: Point) -> list[Point]:
        path = [cell]
        while path[-1] in came_from:
            path.append(came_from[path[-1]])
        path.reverse()
        return path

    def goal_gap(cell: Point) -> tuple[int, int]:
        return abs(cell[0] - goal_xy[0]) + abs(cell[1] - goal_xy[1]), abs(cell[2] - last.height)

    def connected_cells(point: Point) -> Iterator[Point]:
        gx, gy, height = point
        if layers_at is not None:
            # Предшественник должен пройти проверку шага к текущему слою.
            for (dx, dy), direction in DIRECTIONS.items():
                px, py = gx - dx, gy - dy
                if (px, py, gx, gy) in blocked_edges:
                    continue
                for layer in layers_at(px, py):
                    if layer.directions & direction:
                        landing = landing_at(gx, gy, layer.height)
                        if landing is not None and landing.height == height:
                            yield px, py, layer.height
            return

        current = cell_at(gx, gy, height)
        if current is None:
            return
        for (dx, dy), direction in DIRECTIONS.items():
            nx, ny = gx + dx, gy + dy
            if not current.directions & direction or (gx, gy, nx, ny) in blocked_edges:
                continue
            landing = landing_at(nx, ny, height)
            if landing is not None:
                yield nx, ny, landing.height

    distances = {start_cell: 0}
    settled: set[Point] = set()
    came_from: dict[Point, Point] = {}
    start_est = estimate(start_cell)
    queue = [(start_est, start_est, start_cell)]
    closest, closest_gap = start_cell, goal_gap(start_cell)
    examined = 0
    while queue and examined < max_nodes:
        if cancelled is not None and cancelled():
            return None, False, []
        total, remaining, here = heappop(queue)
        steps = distances[here]
        if total != steps + remaining or here in settled:
            continue
        if reverse:
            settled.add(here)
        examined += 1
        gx, gy, height = here
        exact_cell = (gx, gy) == goal_xy and height == last.height
        near_goal = abs(height - last.height) < STEP_CEILING and dist((*cell_center(gx, gy), height), goal) <= stop_at
        if exact_cell or near_goal:
            return trace(here), exact_cell, []
        gap = goal_gap(here)
        if gap < closest_gap:
            closest, closest_gap = here, gap

        for nxt in connected_cells(here):
            if nxt in settled or (blocked_at is not None and blocked_at((*cell_center(*nxt[:2]), nxt[2]))):
                continue
            cost = steps + risk_cost(here if reverse else nxt)
            if nxt in distances and distances[nxt] <= cost:
                continue
            distances[nxt] = cost
            came_from[nxt] = here
            remaining = estimate(nxt)
            heappush(queue, (cost + remaining, remaining, nxt))
    return None, False, trace(closest) if queue else []


def _finish(cells: list[Point], start: Point, goal: Point, exact_cell: bool) -> list[Point]:
    points = _waypoints(cells)
    if exact_cell:
        destination = (*goal[:2], cells[-1][2])
        if points:
            points[-1] = destination
        elif start != destination:
            points.append(destination)
    return points


def find_path(
    terrain: GeoMap, start: Point, goal: Point, stop_at: int, *,
    max_nodes: int = MAX_NODES, blocked_edges: frozenset[Edge] = frozenset(),
    aggro_areas: tuple[AggroArea, ...] = (),
    blocked_position: Callable[[Point], bool] | None = None,
    weight: float = 1.0,
    max_drop: int | None = None,
    cancelled: Callable[[], bool] | None = None,
) -> list[Point] | None:
    cells, exact_cell, _closest = _search(
        terrain, start, goal, stop_at, max_nodes=max_nodes, blocked_edges=blocked_edges,
        aggro_areas=aggro_areas, blocked_position=blocked_position, weight=weight,
        max_drop=max_drop, cancelled=cancelled,
    )
    return None if cells is None else _finish(cells, start, goal, exact_cell)


def walkable_forward(terrain: GeoMap, cells: list[Point]) -> bool:
    """Каждый шаг проходим в прямом направлении (NSWE исходной клетки и посадка как в aCis)."""
    for (gx, gy, height), (nx, ny, nh) in zip(cells, cells[1:]):
        direction = DIRECTIONS.get((nx - gx, ny - gy))
        here = terrain.cell(gx, gy, height)
        if direction is None or here is None or here.height != height or not here.directions & direction:
            return False
        landing = terrain.landing(nx, ny, height)
        if landing is None or landing.height != nh:
            return False
    return True


# Длинный маршрут (круг 4): A* aCis рассчитан на короткие ходы (MaxIterations 10000), а у бота переходы
# в десятки тысяч единиц. Обычный A* застревал в «карманах» у цели: из подземной Деревни Тёмных Эльфов
# поиск доходил до гребня в 3,5 тыс. от Shyslassys, а с гребня путь вниз находится за секунды.
ROUTE_STAGES = 5
ROUTE_STAGE_NODES = 400_000
ROUTE_WEIGHT = 3.0
ROUTE_MIN_PROGRESS = 40  # клеток (~640 ед.) — меньше считаем, что этап топчется на месте


def find_route(
    terrain: GeoMap, start: Point, goal: Point, stop_at: int, *,
    max_nodes: int = MAX_NODES, blocked_edges: frozenset[Edge] = frozenset(),
    aggro_areas: tuple[AggroArea, ...] = (),
    blocked_position: Callable[[Point], bool] | None = None,
    stages: int = ROUTE_STAGES, stage_nodes: int = ROUTE_STAGE_NODES,
    max_drop: int | None = None, cancelled: Callable[[], bool] | None = None,
) -> list[Point] | None:
    """Путь для дальнего перехода: обычный A*, затем этапы взвешенного A* от ближайшей достигнутой клетки
    и обратный поиск от цели (с проверкой каждого шага в прямом направлении)."""
    options = dict(
        blocked_edges=blocked_edges, aggro_areas=aggro_areas, blocked_position=blocked_position,
        max_drop=max_drop, cancelled=cancelled,
    )
    cells, exact_cell, closest = _search(terrain, start, goal, stop_at, max_nodes=max_nodes, **options)
    if cells is not None:
        return _finish(cells, start, goal, exact_cell)
    if not closest:
        return None
    route: list[Point] = []
    here = start
    goal_xy = geo_xy(*goal[:2])

    def gap(cell: Point) -> int:
        return abs(cell[0] - goal_xy[0]) + abs(cell[1] - goal_xy[1])

    for _ in range(max(1, stages)):
        cells, exact_cell, closest = _search(
            terrain, here, goal, stop_at, max_nodes=stage_nodes, weight=ROUTE_WEIGHT, **options,
        )
        if cells is not None:
            return _finish(route + cells[1:] if route else cells, start, goal, exact_cell)
        if not closest:
            break
        back, _exact, _ = _search(
            terrain, goal, here, 0, max_nodes=stage_nodes, weight=ROUTE_WEIGHT, reverse=True, **options,
        )
        if back is not None:
            forward = back[::-1]
            if forward[0][:2] == geo_xy(*here[:2]) and walkable_forward(terrain, forward):
                return _finish(route + forward[1:] if route else forward, start, goal, True)
        if gap(closest[0]) - gap(closest[-1]) < ROUTE_MIN_PROGRESS:
            break
        route = route + closest[1:] if route else closest
        end = closest[-1]
        here = (*cell_center(*end[:2]), end[2])
    return None


def trapped(terrain: GeoMap, point: Point, limit: int = 400) -> bool:
    """Карман геодаты: с текущей клетки по правилам шага aCis достижимо меньше limit клеток.

    Живой круг 4: бот оказался на уступе у Shyslassys (одна клетка, выход только обрывом под навес) —
    ни пешком, ни поиском пути оттуда не уйти, нужен SoE.
    """
    gx, gy = geo_xy(*point[:2])
    first = terrain.cell(gx, gy, point[2])
    if first is None:
        return False
    start = (gx, gy, first.height)
    seen = {start}
    stack = [start]
    while stack:
        x, y, height = stack.pop()
        here = terrain.cell(x, y, height)
        if here is None:
            continue
        for (dx, dy), direction in DIRECTIONS.items():
            if not here.directions & direction:
                continue
            land = terrain.landing(x + dx, y + dy, height)
            if land is None:
                continue
            nxt = (x + dx, y + dy, land.height)
            if nxt not in seen:
                seen.add(nxt)
                if len(seen) >= limit:
                    return False
                stack.append(nxt)
    return True
