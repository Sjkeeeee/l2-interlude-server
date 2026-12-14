from __future__ import annotations

from l2bot.ai.combat import HEAL
from l2bot.data.quests import load_quests
from sim.fake_client import FakeClient
from sim.world_factory import make_world

WIND_STRIKE = 1177
QUEST = load_quests()[409]
STEP = next(step for step in QUEST.steps if step.id == "kill_lizards")


def combat_client(*, hp=100, mp=100) -> FakeClient:
    world = make_world(hp=hp, mp=mp, level=QUEST.min_level, class_id=QUEST.source_class_ids[0])
    client = FakeClient(world)
    client.set_cond(QUEST.quest_id, STEP.cond_from)
    client.learn(WIND_STRIKE, 5)
    client.learn(HEAL)
    return client
