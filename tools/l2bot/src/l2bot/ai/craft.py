"""Confirm local recipe requirements before requesting one personal craft."""

from __future__ import annotations

import asyncio
import time
from collections.abc import Callable

from l2bot.data.recipes import load_recipes
from l2bot.data.shops import item_name
from l2bot.protocol.game import GameClient

# aCis RequestRecipeItemMakeSelf отказывает при isInCombat(): боевая стойка держится 15 с
# после последнего удара (AttackStanceTaskManager). Ждём с запасом.
COMBAT_STANCE_SECONDS = 16.0


async def craft_item(
    client: GameClient, recipe_id: int, aborting: Callable[[], bool], *, learn_recipe: bool = False,
) -> tuple[bool, str]:
    recipe = load_recipes().get(recipe_id)
    if recipe is None:
        return False, "Рецепт отсутствует в локальном recipes.xml."
    world = client.world

    def blocked() -> bool:
        me = world.me
        return aborting() or not world.entered or me.is_dead or world.in_dangerous_zone() or world.in_combat(me.object_id, window=COMBAT_STANCE_SECONDS)

    if blocked():
        return False, "Крафт возможен в безопасном окне."
    book = await client.request_recipe_book(recipe.dwarven)
    if book is None:
        return False, "Сервер не прислал книгу рецептов."
    if recipe.id not in book:
        scroll = world.item_object_id(recipe.scroll_id) if learn_recipe else None
        if not scroll:
            return False, f"Сначала изучите {item_name(recipe.scroll_id)}."
        if blocked():
            return False, "Крафт возможен в безопасном окне."
        await client.use_item(scroll)
        book = await client.request_recipe_book(recipe.dwarven)
        if not book or recipe.id not in book:
            return False, f"Сервер не подтвердил изучение {item_name(recipe.scroll_id)}."
    if blocked() or not await client.refresh_inventory():
        return False, "Для крафта нужен свежий список инвентаря в безопасном окне."
    counts = world.item_counts()
    missing = [f"{item_name(item_id)} x{short}"
               for item_id, required in recipe.ingredients if (short := required - counts.get(item_id, 0)) > 0]
    if missing:
        return False, "Не хватает материалов: " + ", ".join(missing) + "."
    if world.me.mp < recipe.mp:
        return False, f"Для крафта нужно {recipe.mp} MP."
    if blocked():
        return False, "Крафт возможен в безопасном окне."
    product_before = counts.get(recipe.product_id, 0)
    product_consumed = dict(recipe.ingredients).get(recipe.product_id, 0)
    expected = product_before - product_consumed + recipe.product_count
    revision = world.inv_revision
    await client.make_recipe(recipe_id)
    deadline = time.monotonic() + 6.0
    while not blocked():
        if world.inv_revision > revision and world.item_count(recipe.product_id) >= expected:
            return True, f"Изготовил {item_name(recipe.product_id)} x{recipe.product_count}."
        if time.monotonic() >= deadline:
            break
        await asyncio.sleep(0.15)
    return False, "Результат крафта пока не подтверждён инвентарём."
