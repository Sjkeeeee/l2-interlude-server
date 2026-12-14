"""Планировщик изучения скиллов: ready / need_sp / need_book / need_adena."""

from __future__ import annotations

from dataclasses import dataclass, field

from l2bot.data.skilltree import (
    SkillNode,
    item_name,
    shops_for_item,
    skill_name,
    skill_nodes_for_class,
)
from l2bot.world.state import WorldState


STATUS_READY = "ready"
STATUS_NEED_SP = "need_sp"
STATUS_NEED_BOOK = "need_book"
STATUS_NEED_ADENA = "need_adena"
STATUS_KNOWN = "known"
STATUS_LOCKED = "locked"


@dataclass
class PlannedSkill:
    skill_id: int
    level: int
    name: str
    sp_cost: int
    adena_cost: int
    min_level: int
    book_id: int
    book_count: int
    book_name: str = ""
    status: str = STATUS_LOCKED
    need_sp: int = 0
    need_adena: int = 0
    shop_hint: str = ""

    def label(self) -> str:
        base = f"{self.name} {self.level}"
        return base.strip()


@dataclass
class LearnPlan:
    class_id: int
    level: int
    sp: int
    adena: int
    skills: list[PlannedSkill] = field(default_factory=list)

    def by_status(self, status: str) -> list[PlannedSkill]:
        return [s for s in self.skills if s.status == status]

    @property
    def ready(self) -> list[PlannedSkill]:
        return self.by_status(STATUS_READY)

    @property
    def blockers(self) -> list[PlannedSkill]:
        return [s for s in self.skills if s.status in {STATUS_NEED_SP, STATUS_NEED_BOOK, STATUS_NEED_ADENA}]

    def to_dict(self) -> dict:
        return {
            "class_id": self.class_id,
            "level": self.level,
            "sp": self.sp,
            "adena": self.adena,
            "skills": [
                {
                    "skill_id": s.skill_id,
                    "level": s.level,
                    "name": s.name,
                    "sp_cost": s.sp_cost,
                    "adena_cost": s.adena_cost,
                    "min_level": s.min_level,
                    "book_id": s.book_id,
                    "book_count": s.book_count,
                    "book_name": s.book_name,
                    "status": s.status,
                    "need_sp": s.need_sp,
                    "need_adena": s.need_adena,
                    "shop_hint": s.shop_hint,
                }
                for s in self.skills
            ],
        }


def _shop_hint(item_id: int) -> str:
    shops = shops_for_item(item_id)
    if not shops:
        return ""
    shop = shops[0]
    return f"можно купить у {shop.npc_name} за {shop.price} аден"


def classify_node(
    node: SkillNode,
    *,
    char_level: int,
    sp: int,
    adena: int,
    known: dict[int, int],
    item_counts: dict[int, int],
) -> PlannedSkill | None:
    have = int(known.get(node.skill_id, 0) or 0)
    if have >= node.level:
        return None
    # Учим строго по порядку: lvl N только если уже есть N-1 (или это первый уровень).
    if node.level > 1 and have < node.level - 1:
        return None
    if have != node.level - 1 and not (node.level == 1 and have == 0):
        return None
    planned = PlannedSkill(
        skill_id=node.skill_id,
        level=node.level,
        name=skill_name(node.skill_id),
        sp_cost=node.sp_cost,
        adena_cost=node.adena_cost,
        min_level=node.min_level,
        book_id=node.book_id,
        book_count=node.book_count,
        book_name=item_name(node.book_id) if node.book_id else "",
    )
    if char_level < node.min_level:
        planned.status = STATUS_LOCKED
        return planned
    # Приоритет статусов: книга / адена / SP — можно иметь несколько нехваток,
    # в отчёт идёт самая «блокирующая» для поездки (без книги не едем ради этого скилла,
    # но другие ready всё равно учим). Если не хватает нескольких — need_book важнее
    # need_adena, need_adena важнее need_sp? Требование: classify ready / need_sp /
    # need_book / need_adena. Если книга нужна и её нет — need_book (даже при нехватке SP).
    if node.book_id and item_counts.get(node.book_id, 0) < max(1, node.book_count):
        planned.status = STATUS_NEED_BOOK
        planned.shop_hint = _shop_hint(node.book_id)
        if sp < node.sp_cost:
            planned.need_sp = node.sp_cost - sp
        return planned
    if node.adena_cost and adena < node.adena_cost:
        planned.status = STATUS_NEED_ADENA
        planned.need_adena = node.adena_cost - adena
        if sp < node.sp_cost:
            planned.need_sp = node.sp_cost - sp
        return planned
    if sp < node.sp_cost:
        planned.status = STATUS_NEED_SP
        planned.need_sp = node.sp_cost - sp
        return planned
    planned.status = STATUS_READY
    return planned


def build_plan(
    *,
    class_id: int,
    char_level: int,
    sp: int,
    adena: int,
    known: dict[int, int],
    item_counts: dict[int, int],
) -> LearnPlan:
    skills: list[PlannedSkill] = []
    remaining_sp = int(sp)
    # Готовые скиллы «резервируют» SP по возрастанию стоимости, чтобы need_sp
    # следующих учитывал то, что будет потрачено.
    reserved = 0
    nodes = skill_nodes_for_class(int(class_id))
    for node in nodes:
        if node.sp_cost == 0 and node.level == 1 and int(known.get(node.skill_id, 0) or 0) >= 1:
            continue
        # нулевой SP на 1-м уровне обычно выдаётся сервером сам (giveSkills)
        if node.sp_cost == 0:
            continue
        counts = dict(item_counts)
        planned = classify_node(
            node,
            char_level=int(char_level),
            sp=max(0, remaining_sp),
            adena=int(adena),
            known=known,
            item_counts=counts,
        )
        if planned is None:
            continue
        if planned.status == STATUS_LOCKED:
            continue
        if planned.status == STATUS_READY:
            remaining_sp -= node.sp_cost
            reserved += node.sp_cost
        skills.append(planned)
    return LearnPlan(
        class_id=int(class_id),
        level=int(char_level),
        sp=int(sp),
        adena=int(adena),
        skills=skills,
    )


def plan_from_world(world: WorldState, class_id: int | None = None, *, level: int | None = None) -> LearnPlan:
    me = world.me
    known = {sid: sk.level for sid, sk in world.skills.items()}
    return build_plan(
        class_id=int(class_id or me.class_id or 0),
        char_level=int(level if level is not None else me.level or 1),
        sp=int(getattr(world, "sp", 0) or 0),
        adena=int(getattr(world, "adena", 0) or 0),
        known=known,
        item_counts=world.item_counts() if hasattr(world, "item_counts") else {},
    )


def format_ask(plan: LearnPlan) -> str:
    names = [s.name for s in plan.ready]
    listed = ", ".join(names[:8])
    if len(names) > 8:
        listed += "…"
    return f"Доступны новые скиллы: {listed}. Сходить в город?"


def format_need_reports(plan: LearnPlan) -> list[str]:
    msgs: list[str] = []
    sps = plan.by_status(STATUS_NEED_SP)
    if sps:
        parts = [f"{s.name} (нужно {s.sp_cost}, не хватает {s.need_sp})" for s in sps[:6]]
        more = f" и ещё {len(sps) - 6}" if len(sps) > 6 else ""
        msgs.append("Не хватает SP: " + "; ".join(parts) + more + f". Сейчас {plan.sp} SP.")
    books = plan.by_status(STATUS_NEED_BOOK)
    if books:
        parts = []
        for s in books[:5]:
            book = s.book_name or f"item {s.book_id}"
            hint = f", {s.shop_hint}" if s.shop_hint else ""
            parts.append(f"{s.name} — {book} (id {s.book_id}){hint}")
        more = f" и ещё {len(books) - 5}" if len(books) > 5 else ""
        msgs.append("Нужны книги: " + "; ".join(parts) + more + ".")
    adenas = plan.by_status(STATUS_NEED_ADENA)
    if adenas:
        parts = [f"{s.name} (нужно {s.adena_cost}, не хватает {s.need_adena})" for s in adenas[:5]]
        msgs.append("Не хватает адены: " + "; ".join(parts) + f". Сейчас {plan.adena}.")
    return msgs
