"""Bounded manual QA runs against the local Mobius test server only."""
import argparse
import asyncio
import logging
from dataclasses import replace

from l2bot.ai.enter import connect_and_enter
from l2bot.ai.hunter import Hunter
from l2bot.ai.quester import QuestController, run_profession_quest
from l2bot.config.loader import load_config


# Restrict diagnostics to route telemetry; never dump raw NPC dialogs, configs,
# or arbitrary LogRecord extras (e.g. from the connection or login layers).
_ROUTE_EVENTS = {
    "gk_routes": ("to", "routes"),
    "gk_walk_fallback": ("dist",),
    "learn_gk_teleport": ("desc", "pos"),
    "learn_geo_no_path": ("from", "to"),
    "learn_geo_plan_done": ("from", "to", "replans", "elapsed_s"),
    "learn_geo_replan_timeout": ("from", "to", "replans", "elapsed_s"),
    "learn_geo_walk_budget": ("distance", "hops", "seconds"),
    "learn_geo_replan_aggro": ("at", "n"),
    "learn_geo_replan_position": ("at",),
    "learn_walk_start": ("from", "to", "hops"),
    "learn_walk_end": ("ok", "at", "want", "dist"),
}


def _route_event(record: logging.LogRecord) -> bool:
    return record.name == "l2bot.ai" and isinstance(record.msg, str) and record.msg in _ROUTE_EVENTS


class _RouteFormatter(logging.Formatter):
    def format(self, record: logging.LogRecord) -> str:
        fields = {
            key: getattr(record, key)
            for key in _ROUTE_EVENTS.get(record.msg, ())
            if hasattr(record, key)
        }
        return f"{record.msg} {fields}"


def _enable_route_log() -> None:
    route_logger = logging.getLogger("l2bot.ai")
    route_logger.setLevel(logging.INFO)
    handler = logging.StreamHandler()
    handler.addFilter(_route_event)
    handler.setFormatter(_RouteFormatter())
    route_logger.addHandler(handler)
    # A root handler does not check the root logger's level for propagated
    # records. Keep unrelated learner records out of the root smoke log.
    root = logging.getLogger()
    for root_handler in root.handlers:
        root_handler.addFilter(lambda record: _normal_smoke_log(record, root.level))


def _normal_smoke_log(record: logging.LogRecord, root_level: int) -> bool:
    if record.name == "l2bot.ai":
        return False
    if record.name.startswith("l2bot.ai.") and record.name != "l2bot.ai.quester":
        return record.levelno >= root_level
    return True


async def check(args) -> None:
    cfg = load_config(args.config)
    if cfg.server != "mobius" or cfg.start_mode != "fresh":
        raise ValueError("Требуется server: mobius и start_mode: fresh")
    async with asyncio.timeout(args.timeout):
        game = await connect_and_enter(cfg)
        try:
            me = game.world.me
            print(f"login + enter: OK (class={me.class_id}, level={me.level})")
            if args.move:
                origin = me.x, me.y, me.z
                await game.move_to(*args.move)
                for _ in range(30):
                    if (me.x, me.y, me.z) != origin:
                        break
                    await asyncio.sleep(0.2)
                else:
                    raise RuntimeError("Не получено подтверждение смены координат")
                print(f"move: OK ({me.x}, {me.y}, {me.z})")
            if args.kill:
                before = game.world.kills
                await Hunter(game, cfg.hunt).run(max_kills=before + 1, max_seconds=args.timeout)
                if game.world.kills <= before:
                    raise RuntimeError("Убийство не подтверждено")
                print("kill: OK")
            if args.q409:
                if me.class_id != 25 or me.level < 20:
                    raise ValueError("Q409: нужен Elven Mystic (25) не ниже 20-го уровня")
                controller = QuestController(game, replace(cfg.party, quest_prefer="409"))
                quest = controller.chosen()
                if quest is None or quest.quest_id != 409:
                    raise RuntimeError("Сценарий не выбрал Q409")
                try:
                    report = await run_profession_quest(controller, lambda: False)
                finally:
                    if args.q409_route_log:
                        current = game.world.me
                        hp = game.world.hp_percent()
                        mp = game.world.mp_percent()
                        print(f"Q409 final: class={current.class_id} level={current.level} "
                              f"position=({current.x},{current.y},{current.z}) hp={hp:.0f}% mp={mp:.0f}%")
                print(report)
                if me.class_id != 29:
                    raise RuntimeError("Смена класса на Elven Oracle (29) не подтверждена")
                print("Q409 + first class change: OK")
        finally:
            await game.close()


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("config")
    p.add_argument("--backup-verified", action="store_true", required=True)
    p.add_argument("--move", nargs=3, type=int, metavar=("X", "Y", "Z"))
    p.add_argument("--kill", action="store_true")
    p.add_argument("--q409", action="store_true")
    p.add_argument("--q409-route-log", action="store_true",
                   help="Вывести ход навигации и финальное HP/MP для изолированного прогона Q409")
    p.add_argument("--timeout", type=float, default=90)
    args = p.parse_args()
    if args.timeout <= 0:
        p.error("--timeout must be positive")
    if args.q409_route_log and not args.q409:
        p.error("--q409-route-log требует --q409")
    if args.q409:
        logging.basicConfig(format="%(name)s %(message)s")
        logging.getLogger("l2bot.ai.quester").setLevel(logging.INFO)
    if args.q409_route_log:
        _enable_route_log()
    asyncio.run(check(args))


if __name__ == "__main__":
    main()
