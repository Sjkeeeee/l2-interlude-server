"""Bounded manual QA runs against the local Mobius test server only."""
import argparse
import asyncio
import logging
from dataclasses import replace

from l2bot.ai.enter import connect_and_enter
from l2bot.ai.hunter import Hunter
from l2bot.ai.quester import QuestController, run_profession_quest
from l2bot.config.loader import load_config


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
                report = await run_profession_quest(controller, lambda: False)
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
    p.add_argument("--timeout", type=float, default=90)
    args = p.parse_args()
    if args.timeout <= 0:
        p.error("--timeout must be positive")
    if args.q409:
        logging.basicConfig(format="%(name)s %(message)s")
        logging.getLogger("l2bot.ai.quester").setLevel(logging.INFO)
    asyncio.run(check(args))


if __name__ == "__main__":
    main()
