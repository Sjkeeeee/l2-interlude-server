"""Управляемая модель действий клиента. Ответы сценария задаёт тест."""

from __future__ import annotations

from collections.abc import Callable

from l2bot.data.combat_stats import skill_combat_stats
from l2bot.world.state import Actor, InventoryItem, SkillKnown, WorldState


class FakeClient:
    def __init__(self, world: WorldState):
        self.world = world
        self.now = 0.0
        self.events: list[tuple] = []
        self.first_hit: dict[int, int] = {}
        self.on_hit: Callable[[int], None] | None = None
        self.on_sleep: Callable[[], None] | None = None
        self.on_action: Callable[[int], None] | None = None
        self.on_bypass: Callable[[str], None] | None = None
        self.reject_targets: set[int] = set()
        self.consume_items = False

    def clock(self) -> float:
        return self.now

    async def sleep(self, seconds: float) -> None:
        self.now += seconds
        if self.on_sleep:
            self.on_sleep()

    def spawn(self, object_id: int, npc_id: int, x: int, y: int = 0, z: int = 0, *, attackable=True) -> Actor:
        actor = Actor(object_id, npc_id=npc_id, x=x, y=y, z=z, is_npc=True, is_attackable=attackable)
        self.world.upsert_npc(actor)
        return actor

    def set_cond(self, quest_id: int, cond: int | str) -> None:
        if cond == "completed":
            self.world.quests.pop(quest_id, None)
        elif isinstance(cond, int):
            self.world.quests[quest_id] = 0x80000000 | ((1 << cond) - 1)
        else:
            raise ValueError(cond)

    def put_item(self, object_id: int, item_id: int, count: int = 1) -> None:
        self.world.upsert_inventory(InventoryItem(object_id, item_id, count))

    def learn(self, skill_id: int, level: int = 1) -> None:
        self.world.skills[skill_id] = SkillKnown(skill_id, level)

    def start_combat(self, attacker: int, victim: int | None = None) -> None:
        victim = self.world.me.object_id if victim is None else victim
        self.world.mark_combat(attacker, stance=True)
        self.world.mark_combat(victim)
        self.world.last_aggressors[attacker] = self.world.last_combat_at[attacker]

    def end_combat(self) -> None:
        self.world.attack_stance.clear()
        self.world.last_combat_at.clear()
        self.world.last_aggressors.clear()

    def die(self, object_id: int) -> None:
        actor = self.world.me if object_id == self.world.me.object_id else self.world.npcs[object_id]
        actor.is_dead = True
        actor.hp = 0

    def page(self, object_id: int, html: str) -> None:
        self.world.last_html_npc = object_id
        self.world.last_html = html

    async def action(self, object_id: int, shift: bool = False) -> None:
        self.events.append(("action", object_id))
        if object_id not in self.reject_targets:
            self.world.target_id = object_id
        if self.on_action:
            self.on_action(object_id)

    async def wait_target(self, object_id: int, timeout: float = 1.0) -> bool:
        return self.world.target_id == object_id

    async def cancel_target(self) -> None:
        self.world.target_id = 0

    async def use_skill(self, skill_id: int, ctrl: bool = True, shift: bool = False) -> None:
        oid = self.world.target_id
        caster = self.world.me.object_id
        self.events.append(("skill", skill_id, oid))
        if not self.world.has_skill(skill_id):
            raise AssertionError(f"Unlearned skill {skill_id}")
        stats = skill_combat_stats(skill_id, self.world.skills[skill_id].level)
        if stats is not None:
            if self.world.me.mp < stats.mp:
                raise AssertionError(f"Not enough MP for skill {skill_id}")
            self.world.me.mp -= stats.mp
        self.world.record_cast(caster, oid, skill_id)
        if oid in self.world.npcs and self.world.npcs[oid].is_attackable:
            self._hit(oid)

    async def attack(self, object_id: int, shift: bool = False) -> None:
        self.events.append(("attack", object_id))
        self._hit(object_id)

    def _hit(self, object_id: int) -> None:
        self.first_hit.setdefault(object_id, self.world.me.object_id)
        self.world.own_npc_hits.add(object_id)
        if self.on_hit:
            self.on_hit(object_id)

    async def move_to(self, x: int, y: int, z: int) -> None:
        self.events.append(("move", x, y, z))
        self.world.sync_actor_position(self.world.me.object_id, x, y, z)

    async def use_item(self, object_id: int, ctrl: bool = False) -> None:
        self.events.append(("item", object_id))
        if self.consume_items:
            item = self.world.inventory[object_id]
            self.put_item(object_id, item.item_id, item.count - 1)

    async def sit(self) -> None:
        self.events.append(("sit",))
        self.world.sitting = True

    async def stand(self) -> None:
        self.events.append(("stand",))
        self.world.sitting = False

    async def bypass(self, command: str) -> None:
        self.events.append(("bypass", command))
        if self.on_bypass:
            self.on_bypass(command)

    def clear_html(self) -> None:
        self.page(0, "")

    async def wait_html(self, timeout: float = 4.0) -> str:
        return self.world.last_html

    async def say_party(self, message: str) -> None:
        self.events.append(("say_party", message))

    async def say_all(self, message: str) -> None:
        self.events.append(("say_all", message))

    async def request_quest_list(self) -> None:
        self.events.append(("quests",))

    async def wait_quests(self, timeout: float = 3.0) -> dict[int, int]:
        self.world.quest_updated += 1
        return self.world.quests.copy()

    async def wait_inventory(self, timeout: float = 3.0) -> bool:
        return True

    async def request_skill_list(self) -> None:
        self.events.append(("skills",))

    def clear_teleport(self) -> None:
        self.world.last_teleport = None

    async def request_restart_point(self, point: int = 0) -> None:
        self.events.append(("restart", point))

    async def wait_teleport(self, timeout: float = 25.0):
        return self.world.last_teleport

    async def appearing(self) -> None:
        self.events.append(("appearing",))

    async def validate_position(self) -> None:
        pass

    def add_listener(self, listener) -> None:
        pass
