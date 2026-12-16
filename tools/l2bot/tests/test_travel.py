from types import SimpleNamespace
import unittest
from unittest.mock import AsyncMock, patch

from l2bot.ai.learner import _gatekeeper_towards, _take_gatekeeper
from l2bot.ai.zone_guide import travel_to_point
from l2bot.data.quests import load_quests
from l2bot.data.spawns import spawn_search_points
from l2bot.data.travel import (
    ADENA_ID, SOE_ITEM_ID, GatekeeperRoute, GatekeeperSpawn, TeleportDest,
    all_gatekeepers, all_teleports, dest_is_town, elven_ruins_transition, gatekeeper_routes,
)
from l2bot.world.state import Actor, WorldState
from sim.fake_client import FakeClient
from sim.acis_fixture import requires_acis_datapack


class TravelTests(unittest.IsolatedAsyncioTestCase):
    @requires_acis_datapack
    def test_route_from_gludio_to_allana_uses_regular_gatekeeper_and_gludin(self):
        gludio = next(gk for gk in all_gatekeepers() if gk.name == "Bella")
        allana = load_quests()[409].npc(30424)
        budgets = {ADENA_ID: 100_000}
        routes = gatekeeper_routes(gludio.x, gludio.y, allana.x, allana.y, budgets, better_than_walk=True)
        self.assertEqual(routes[0].gatekeeper, gludio)
        self.assertEqual(routes[0].dest.desc, "The Village of Gludin")

        destinations = {d.desc: d for choices in all_teleports().values() for d in choices}
        self.assertFalse(dest_is_town(destinations["Ketra Orc Village"]))
        self.assertTrue(dest_is_town(destinations["Town of Oren"]))

    @requires_acis_datapack
    def test_route_from_gludio_to_santiago_considers_an_onward_hop_from_gludin(self):
        gludio = next(gk for gk in all_gatekeepers() if gk.name == "Bella")
        quest = load_quests()[215]
        santiago = quest.npc(quest.steps[0].npc_id)
        routes = gatekeeper_routes(
            gludio.x, gludio.y, santiago.x, santiago.y, {ADENA_ID: 100_000}, better_than_walk=True,
        )
        route = routes[0]
        self.assertEqual(route.gatekeeper, gludio)
        self.assertEqual(route.dest.desc, "The Village of Gludin")
        self.assertLess(route.onward, route.dest.distance_xy(santiago.x, santiago.y) / 2)

        first_hop_only = {ADENA_ID: route.dest.price_count}
        routes = gatekeeper_routes(gludio.x, gludio.y, santiago.x, santiago.y, first_hop_only, better_than_walk=True)
        self.assertEqual(routes[0].dest, route.dest)
        self.assertEqual(routes[0].onward, route.dest.distance_xy(santiago.x, santiago.y))

    async def test_travel_prefers_foot_nearby_and_aborts_gatekeeper_fallback(self):
        client = SimpleNamespace(world=WorldState())
        client.world.me = Actor(1, x=0, y=0, z=0)
        with patch("l2bot.ai.zone_guide._walk_far", AsyncMock(return_value=True)) as walk, patch(
            "l2bot.ai.zone_guide._gatekeeper_towards", AsyncMock(),
        ) as gates:
            self.assertEqual(await travel_to_point(client, 4000, 0, 0, lambda: False), (True, ""))
        walk.assert_awaited_once()
        gates.assert_not_awaited()

        gates = [GatekeeperSpawn(i, f"GK {i}", 0, 0, 0) for i in (1, 2)]
        routes = [GatekeeperRoute(g, TeleportDest(g.npc_id, 0, "Elven Village", "STANDARD", 57, 0, 1, 2, 3), 0, 0)
                  for g in gates]
        abort = False

        async def take(client_arg, route, aborting):
            nonlocal abort
            abort = True
            return False, "не виден"

        with patch("l2bot.ai.learner.gatekeeper_routes", return_value=routes), patch(
            "l2bot.ai.learner._take_gatekeeper", AsyncMock(side_effect=take),
        ) as teleport:
            self.assertFalse((await _gatekeeper_towards(client, 1, 2, lambda: abort))[0])
        teleport.assert_awaited_once()

    @requires_acis_datapack
    async def test_finds_distant_gatekeeper_when_leaving_santiago_without_soe(self):
        quest = load_quests()[215]
        santiago = quest.npc(quest.steps[0].npc_id)
        tanapi = quest.npc(quest.steps[1].npc_id)
        client = SimpleNamespace(world=WorldState(adena=100_000))
        client.world.me = Actor(1, x=santiago.x, y=santiago.y, z=santiago.z)

        async def teleport(client, route, aborting):
            self.assertEqual(route.gatekeeper.name, "Richlin")
            self.assertEqual(route.dest.desc, "Orc Village")
            self.assertGreater(route.approach, 40_000)
            client.world.me.x, client.world.me.y, client.world.me.z = route.dest.x, route.dest.y, route.dest.z
            return True, ""

        with patch("l2bot.ai.zone_guide._escape_pocket", AsyncMock(return_value=False)), patch(
            "l2bot.ai.learner._take_gatekeeper", AsyncMock(side_effect=teleport),
        ) as take, patch("l2bot.ai.zone_guide._walk_far", AsyncMock(return_value=True)) as walk:
            self.assertEqual(await travel_to_point(client, tanapi.x, tanapi.y, tanapi.z, lambda: False), (True, ""))
        take.assert_awaited_once()
        walk.assert_awaited_once()

    @requires_acis_datapack
    async def test_q215_uses_escape_scroll_before_long_approach_to_richlin(self):
        quest = load_quests()[215]
        step = next(step for step in quest.steps if step.id == "bring_flame_to_martankus")
        npc = quest.npc(step.npc_id)
        richlin = next(gk for gk in all_gatekeepers() if gk.name == "Richlin")
        world = WorldState(adena=40_000)
        world.me = Actor(1, x=-60625, y=182266, z=-4808)  # Saved approach in Forgotten Temple.
        client = FakeClient(world)
        client.put_item(12, SOE_ITEM_ID, 1)
        used = []

        async def recall(client, oid, aborting):
            self.assertEqual(oid, 12)
            used.append("scroll")
            world.sync_actor_position(world.me.object_id, richlin.x, richlin.y, richlin.z)
            return True

        async def teleport(client, route, aborting):
            self.assertEqual(used[0], "scroll")
            used.append(route.dest.desc)
            world.sync_actor_position(world.me.object_id, route.dest.x, route.dest.y, route.dest.z)
            return True, ""

        with patch("l2bot.ai.zone_guide._escape_pocket", AsyncMock(return_value=False)), patch(
            "l2bot.ai.zone_guide._use_soe", AsyncMock(side_effect=recall),
        ), patch("l2bot.ai.learner._take_gatekeeper", AsyncMock(side_effect=teleport)), patch(
            "l2bot.ai.zone_guide._walk_far", AsyncMock(return_value=True),
        ):
            self.assertEqual(await travel_to_point(client, npc.x, npc.y, npc.z, lambda: False), (True, ""))

        self.assertEqual(used, ["scroll", "Orc Village", "Cave of Trials"])

    @requires_acis_datapack
    async def test_q215_travels_from_petron_to_nahir_and_back_via_ruins_gatekeepers(self):
        petron = load_quests()[215].npc(30036)
        home = (petron.x, petron.y, petron.z)
        target = spawn_search_points({27117}, home)[0]
        me = Actor(1, x=home[0], y=home[1], z=home[2])
        client = FakeClient(WorldState(me=me, adena=2000))
        gates = []

        async def teleport(client, route, aborting):
            gates.append((route.gatekeeper.npc_id, route.dest.typ, route.dest.desc))
            client.world.sync_actor_position(me.object_id, route.dest.x, route.dest.y, route.dest.z)
            return True, ""

        async def walk(client, x, y, z, *args, **kwargs):
            client.world.sync_actor_position(me.object_id, x, y, z)
            return True

        with patch("l2bot.ai.zone_guide._escape_pocket", AsyncMock(return_value=False)), patch(
            "l2bot.ai.zone_guide._walk_far", AsyncMock(side_effect=walk),
        ), patch("l2bot.ai.learner._take_gatekeeper", AsyncMock(side_effect=teleport)), patch(
            "l2bot.ai.zone_guide._take_gatekeeper", AsyncMock(side_effect=teleport),
        ) as portal:
            self.assertEqual(await travel_to_point(client, *target, lambda: False), (True, ""))
            self.assertEqual(await travel_to_point(client, *home, lambda: False), (True, ""))
        self.assertEqual(gates, [
            (30006, "STANDARD", "Elven Ruins"),
            (30427, "INSTANT", "Elven Ruins"),
            (30429, "INSTANT", "Elven Ruins entrance"),
        ])
        exit_gate = portal.await_args_list[1].args[1].gatekeeper
        self.assertEqual((exit_gate.x, exit_gate.y, exit_gate.z), (49328, 248416, -5952))

    @requires_acis_datapack
    async def test_instant_portal_uses_only_the_link_offered_by_the_gatekeeper(self):
        target = spawn_search_points({27117}, (0, 0, 0))[0]
        route = elven_ruins_transition((-113490, 235526, -3646), target)
        gate = route.gatekeeper
        client = FakeClient(WorldState(me=Actor(1, x=gate.x, y=gate.y, z=gate.z)))
        npc = client.spawn(23, gate.npc_id, gate.x, gate.y, gate.z, attackable=False)
        location = (route.dest.x, route.dest.y, route.dest.z)
        client.wait_teleport = AsyncMock(return_value=location)
        with patch("l2bot.ai.learner._open_gk_dialog", AsyncMock(return_value='<html>Quest</html>')) as dialog:
            self.assertFalse((await _take_gatekeeper(client, route, lambda: False))[0])
            self.assertFalse([e for e in client.events if e[0] == "bypass"])
            dialog.return_value = f'<a action="bypass -h npc_{npc.object_id}_instant_teleport 0">Enter</a>'
            self.assertEqual(await _take_gatekeeper(client, route, lambda: False), (True, ""))
        self.assertEqual([e for e in client.events if e[0] == "bypass"], [("bypass", "npc_23_instant_teleport 0")])

    async def test_mobius_paces_the_destination_request_after_the_menu(self):
        gate = GatekeeperSpawn(30320, "Richlin", -80752, 149776, -3044)
        dest = TeleportDest(30320, 0, "The Town of Gludio", "MOBIUS_NORMAL", ADENA_ID, 0, -12694, 122776, -3114)
        route = GatekeeperRoute(gate, dest, 0, 0)
        client = FakeClient(WorldState(me=Actor(1, x=gate.x, y=gate.y, z=gate.z)))
        client.spawn(23, gate.npc_id, gate.x, gate.y, gate.z, attackable=False)
        client.wait_html = AsyncMock(return_value='<a action="bypass -h npc_23_teleport NORMAL 0">Gludio</a>')
        client.wait_teleport = AsyncMock(return_value=(dest.x, dest.y, dest.z))
        menu_html = '<a action="bypass -h npc_23_showTeleports">Teleport</a>'

        async def record_wait(seconds):
            client.events.append(("wait", seconds))

        with (
            patch("l2bot.ai.learner._open_gk_dialog", AsyncMock(return_value=menu_html)),
            patch("l2bot.ai.learner._hold_for_interact", AsyncMock()),
            patch("l2bot.data.mobius.server_bypass_interval", return_value=0.3),
            patch("l2bot.ai.learner.asyncio.sleep", side_effect=record_wait),
        ):
            self.assertEqual(await _take_gatekeeper(client, route, lambda: False), (True, ""))
        commands = [event for event in client.events if event[0] == "bypass" or event == ("wait", 0.3)]
        self.assertEqual(commands, [
            ("bypass", "npc_23_showTeleports"),
            ("wait", 0.3),
            ("bypass", "npc_23_teleport NORMAL 0"),
        ])

    async def test_gatekeeper_search_allows_incoming_events_before_starting_travel(self):
        import asyncio
        from threading import Event

        client = SimpleNamespace(world=WorldState())
        gatekeeper = GatekeeperSpawn(1, "GK", 0, 0, 0)
        dest = TeleportDest(1, 0, "Elven Village", "STANDARD", ADENA_ID, 0, 1, 2, 3)
        route = GatekeeperRoute(gatekeeper, dest, 0, 0)
        attacked = Event()
        loop = asyncio.get_running_loop()

        def plan(*args, **kwargs):
            loop.call_soon_threadsafe(attacked.set)
            attacked.wait(1.0)
            return [route]

        with (
            patch("l2bot.ai.learner.gatekeeper_routes", side_effect=plan),
            patch("l2bot.ai.learner._take_gatekeeper", AsyncMock(return_value=(True, ""))) as take,
        ):
            ok, _ = await _gatekeeper_towards(client, 1, 2, attacked.is_set)
        self.assertTrue(attacked.is_set())
        self.assertFalse(ok)
        take.assert_not_awaited()

    async def test_try_second_gatekeeper_when_first_is_missing(self):
        client = SimpleNamespace(world=WorldState())
        routes = [
            GatekeeperRoute(gk, TeleportDest(gk.npc_id, 0, "Elven Village", "STANDARD", 57, 0, 1, 2, 3), 0, 0)
            for gk in [GatekeeperSpawn(i, f"GK {i}", 0, 0, 0) for i in (1, 2)]
        ]
        with patch("l2bot.ai.learner.gatekeeper_routes", return_value=routes), patch(
            "l2bot.ai.learner._take_gatekeeper", AsyncMock(side_effect=[(False, "не виден"), (True, "")]),
        ) as take:
            self.assertEqual(await _gatekeeper_towards(client, 1, 2, lambda: False), (True, ""))
        self.assertEqual([call.args[1] for call in take.await_args_list], routes)
