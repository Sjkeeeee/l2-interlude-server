from __future__ import annotations

from l2bot.world.state import Actor, WorldState


def make_world(**actor_fields) -> WorldState:
    fields = {"object_id": 1, "hp": 100, "max_hp": 100, "mp": 100, "max_mp": 100}
    fields.update(actor_fields)
    return WorldState(me=Actor(**fields), entered=True)
