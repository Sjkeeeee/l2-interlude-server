"""Юнит-тесты веб-панели: сериализация состояния, YAML, HTTP API и команды."""

from __future__ import annotations

import asyncio
import json
import time
import urllib.error
import urllib.request
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
from unittest import TestCase

from l2bot.ai.companion import Companion, Mode
from l2bot.ai.coordinator import Coordinator
from l2bot.ai.learner import LearnController
from l2bot.ai.quester import QuestController
from l2bot.ai.shopper import ShopController
from l2bot.ai.zone_guide import ZoneGuide
from l2bot.commands.intents import Command, Intent
from l2bot.config.loader import BotConfig, HuntConfig, NluConfig, PartyConfig, load_config
from l2bot.config.party_file import FormationConfig, PartySetup, SpawnConfig
from l2bot.data.quests import load_quests
from l2bot.data.shops import ADENA_ID
from l2bot.data.zones import load_zones
from l2bot.panel.classes import class_name
from l2bot.panel.settings import apply_party_settings, format_scalar, patch_yaml_section
from l2bot.panel.snapshot import build_snapshot, dispatch_text
from l2bot.panel.server import PanelServer
from l2bot.world.state import Actor, ChatLine, InventoryItem, PartyMember, WorldState


class FakeClient:
    def __init__(self) -> None:
        self.world = WorldState()
        self.world.entered = True
        self.world.me = Actor(
            object_id=100,
            name="TestHeal",
            x=-70980,
            y=258465,
            z=-2280,
            hp=640,
            max_hp=800,
            mp=400,
            max_mp=600,
            cp=200,
            max_cp=400,
            level=20,
            class_id=29,
        )


class FakeCompanion:
    def __init__(self) -> None:
        self.client = FakeClient()
        self.config = PartyConfig(
            enabled=True,
            leader="TestLead",
            auto_heal=True,
            auto_buff=True,
            auto_assist=False,
            heal_hp_percent=70,
            follow_distance=150,
            follow_mode="free",
        )
        self.nlu = NluConfig(enabled=True, ollama=False)
        self.mode = Mode.FOLLOW
        self.follow_mode = "free"
        self.handled: list[Command] = []
        self._native_follow_active = False

    def handle(self, command: Command) -> str:
        self.handled.append(command)
        return Companion.handle(self, command)  # type: ignore[arg-type]


class SnapshotTests(TestCase):
    def test_class_name_oracle(self):
        self.assertEqual(class_name(29), "Оракул Евы")
        self.assertEqual(class_name(0), "Воин")

    def test_offline_snapshot(self):
        snap = build_snapshot(None, status="waiting")
        self.assertFalse(snap["online"])
        self.assertEqual(snap["status"], "waiting")
        self.assertEqual(snap["me"]["name"], "")
        self.assertEqual(snap["mode_label"], "Не в игре")
        self.assertEqual(snap["party"], [])

    def test_live_snapshot_bars_party_buffs_chat(self):
        bot = FakeCompanion()
        world = bot.client.world
        world.party_leader_id = 200
        world.in_party = True
        world.party[200] = PartyMember(
            object_id=200, name="TestLead", hp=900, max_hp=1000, level=20, class_id=0,
            x=-71000, y=258465, z=-2280,
        )
        world.target_id = 200
        world.sitting = False
        world.buff_until[(200, 1204)] = time.monotonic() + 90
        world.buff_until[(100, 1040)] = time.monotonic() + 12
        world.chat.append(ChatLine(object_id=200, say_type=3, name="TestLead", text="за мной"))
        snap = build_snapshot(bot, logs=[{"ts": "12:00:00", "msg": "command follow", "level": "INFO"}])
        self.assertTrue(snap["online"])
        self.assertEqual(snap["me"]["name"], "TestHeal")
        self.assertEqual(snap["me"]["class_name"], "Оракул Евы")
        self.assertEqual(snap["me"]["level"], 20)
        self.assertEqual(snap["me"]["hp"]["cur"], 640)
        self.assertEqual(snap["me"]["hp"]["max"], 800)
        self.assertAlmostEqual(snap["me"]["hp"]["pct"], 80.0)
        self.assertEqual(snap["me"]["x"], -70980)
        self.assertEqual(snap["target"]["name"], "TestLead")
        self.assertEqual(snap["mode"], "follow")
        self.assertEqual(snap["mode_label"], "Следую")
        self.assertEqual(snap["follow_mode"], "free")
        self.assertEqual(len(snap["party"]), 1)
        self.assertTrue(snap["party"][0]["leader"])
        self.assertEqual(snap["party"][0]["hp"]["cur"], 900)
        names = {b["name"] for b in snap["buffs"]}
        self.assertIn("Хождение по ветру", names)
        self.assertIn("Щит", names)
        ww = next(b for b in snap["buffs"] if b["skill_id"] == 1204)
        self.assertGreater(ww["left"], 80)
        self.assertLessEqual(ww["left"], 90)
        self.assertEqual(snap["chat"][-1]["text"], "за мной")
        self.assertEqual(snap["settings"]["heal_hp_percent"], 70)
        self.assertTrue(snap["ok"])

    def test_summary_reports_mission_modes_quest_progress_and_weight(self):
        bot = FakeCompanion()
        world = bot.client.world
        bot.config.learn_skills = "auto_full"
        bot.config.shop_mode = "off"
        bot.config.quest_mode = "ask"
        bot.learn = LearnController(bot.client, bot.config)
        bot.shop = ShopController(bot.client, bot.config)
        bot.quest = QuestController(bot.client, bot.config)
        quest = load_quests()[409]
        step = next(step for step in quest.steps if step.id == "kill_lizards")
        bot.quest.quest = quest
        world.me.class_id = quest.source_class_ids[0]
        world.quests[quest.quest_id] = ((1 << step.cond_from) - 1) | 0x80000000
        world.upsert_inventory(InventoryItem(73, ADENA_ID, 350))
        world.inventory_weight, world.inventory_weight_limit = 1200, 8200

        server = PanelServer(BotConfig(), Path("companion.yaml"))
        server.attach(bot)
        snap = server.snapshot()["bots"][0]
        self.assertEqual((snap["learn"]["mode"], snap["shop"]["mode"], snap["quest"]["mode"]), ("auto_full", "off", "ask"))
        self.assertEqual((snap["quest"]["id"], snap["quest"]["cond"]), (quest.quest_id, step.cond_from))
        self.assertEqual((snap["me"]["adena"], snap["me"]["weight"], snap["me"]["weight_limit"]), (350, 1200, 8200))
        self.assertEqual(snap["mission_safety"], {"busy": False, "safe": True, "reason": ""})

        bot.quest.busy = True
        world.mark_combat(world.me.object_id)
        snap = server.snapshot()["bots"][0]
        self.assertTrue(snap["quest"]["busy"])
        self.assertEqual(snap["mission_safety"], {"busy": True, "safe": False, "reason": "я в бою"})

        bot.client.connected = False
        snap = server.snapshot()["bots"][0]
        self.assertFalse(snap["online"])
        self.assertEqual(snap["mission_safety"]["reason"], "не в игре")

    def test_single_companion_fallback_serializes_without_reference_cycle(self):
        server = PanelServer(BotConfig(), Path("companion.yaml"))
        server.companion = FakeCompanion()
        snap = json.loads(json.dumps(server.snapshot()))
        self.assertEqual(snap["bots"][0]["me"]["name"], "TestHeal")

    def test_map_uses_known_positions_and_limits_pins_to_npcs_in_radius(self):
        bot = FakeCompanion()
        bot.hunt = HuntConfig(radius=500)
        world = bot.client.world
        me = world.me
        leader = PartyMember(20, "Leader", x=me.x + 250, y=me.y, z=me.z)
        world.upsert_party_member(leader)
        world.party_leader_id = leader.object_id
        world.upsert_npc(Actor(21, name="Mob", x=me.x + 50, y=me.y, z=me.z, is_attackable=True))
        world.upsert_npc(Actor(22, name="Far", x=me.x + bot.hunt.radius + 1, y=me.y, z=me.z))
        world.players[23] = Actor(23, name="Other", x=me.x + 60, y=me.y, z=me.z)
        world.upsert_npc(world.players[23])
        bot.client.move_destination = (me.x + 110, me.y, me.z)

        nearby = json.loads(json.dumps(build_snapshot(bot)))["map"]
        self.assertEqual(nearby["radius"], bot.hunt.radius)
        self.assertEqual(nearby["center"], {"x": me.x, "y": me.y, "z": me.z})
        self.assertEqual(nearby["leader"]["x"], leader.x)
        self.assertEqual(nearby["destination"]["x"], me.x + 110)
        self.assertEqual([(npc["object_id"], npc["attackable"]) for npc in nearby["npcs"]], [(21, True)])
        self.assertIsNone(build_snapshot()["map"])

    def test_solo_map_points_to_current_hunting_location(self):
        bot = FakeCompanion()
        bot.zones = ZoneGuide(bot.client, bot.config)
        zone = load_zones()["talking_island_outskirts"]
        bot.zones._start_route(zone)
        point = bot.zones.current_point
        nearby = build_snapshot(bot)["map"]
        self.assertEqual(nearby["zone"], zone.name())
        self.assertEqual(nearby["destination"], {"x": point.x, "y": point.y, "z": point.z})

    def test_expired_buffs_omitted(self):
        bot = FakeCompanion()
        bot.client.world.buff_until[(100, 1204)] = time.monotonic() - 1
        snap = build_snapshot(bot)
        self.assertEqual(snap["buffs"], [])


class DispatchTests(TestCase):
    def test_follow_and_stay_go_through_command(self):
        bot = FakeCompanion()
        r = asyncio.run(dispatch_text(bot, "за мной"))
        self.assertTrue(r["ok"])
        self.assertEqual(r["intents"], ["follow"])
        self.assertEqual(bot.mode, Mode.FOLLOW)
        r = asyncio.run(dispatch_text(bot, "стой"))
        self.assertTrue(r["ok"])
        self.assertEqual(bot.mode, Mode.STAY)
        self.assertEqual(bot.handled[-1].intent, Intent.STAY)
        self.assertEqual(bot.handled[-1].source, "panel")

    def test_follow_mode_phrases(self):
        bot = FakeCompanion()
        r = asyncio.run(dispatch_text(bot, "ходи по привязке"))
        self.assertTrue(r["ok"])
        self.assertEqual(bot.follow_mode, "target")
        r = asyncio.run(dispatch_text(bot, "ходи сам"))
        self.assertEqual(bot.follow_mode, "free")

    def test_unknown_and_empty(self):
        bot = FakeCompanion()
        r = asyncio.run(dispatch_text(bot, "   "))
        self.assertFalse(r["ok"])
        r = asyncio.run(dispatch_text(bot, "принеси пиццу"))
        self.assertFalse(r["ok"])
        self.assertTrue(r.get("unknown"))
        self.assertTrue(r.get("reply"))
        r = asyncio.run(dispatch_text(None, "за мной"))
        self.assertFalse(r["ok"])


class YamlPatchTests(TestCase):
    def test_preserves_comments_and_updates_value(self):
        src = (
            "# шапка\n"
            "party:\n"
            "  leader: TestLead  # лидер\n"
            "  auto_heal: true\n"
            "  follow_mode: free\n"
            "\n"
            "panel:\n"
            "  port: 8080\n"
        )
        out = patch_yaml_section(src, "party", {"auto_heal": False, "follow_mode": "target", "follow_distance": 200})
        self.assertIn("auto_heal: false", out)
        self.assertIn("follow_mode: target", out)
        self.assertIn("follow_distance: 200", out)
        self.assertIn("leader: TestLead  # лидер", out)
        self.assertIn("# шапка", out)
        self.assertIn("panel:\n  port: 8080", out)

    def test_adds_missing_section(self):
        src = "party:\n  auto_heal: true\n"
        out = patch_yaml_section(src, "panel", {"port": 18080, "enabled": True})
        self.assertIn("panel:", out)
        self.assertIn("port: 18080", out)
        self.assertIn("enabled: true", out)

    def test_format_scalar(self):
        self.assertEqual(format_scalar(True), "true")
        self.assertEqual(format_scalar(False), "false")
        self.assertEqual(format_scalar(70), "70")
        self.assertEqual(format_scalar("free"), "free")

    def test_apply_and_clamp(self):
        party = PartyConfig()
        written = apply_party_settings(party, {
            "auto_assist": True,
            "heal_hp_percent": 200,
            "follow_distance": 10,
            "follow_mode": "привязка",
        })
        self.assertTrue(party.auto_assist)
        self.assertEqual(party.heal_hp_percent, 100)
        self.assertEqual(party.follow_distance, 50)
        self.assertEqual(party.follow_mode, "target")
        self.assertEqual(written["follow_mode"], "target")

    def test_loader_reads_panel_section(self):
        cfg = load_config(Path(__file__).resolve().parents[1] / "config" / "companion.yaml.example")
        self.assertTrue(cfg.panel.enabled)
        self.assertEqual(cfg.panel.host, "127.0.0.1")
        self.assertEqual(cfg.panel.port, 8080)


def _http(method: str, url: str, body: dict | None = None, token: str | None = None, timeout: float = 3.0):
    data = None
    headers = {}
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
    if token:
        headers["X-Panel-Token"] = token
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read()
            ctype = resp.headers.get("Content-Type", "")
            if "json" in ctype or raw.startswith(b"{") or raw.startswith(b"["):
                return resp.status, json.loads(raw.decode("utf-8"))
            return resp.status, raw
    except urllib.error.HTTPError as exc:
        raw = exc.read()
        try:
            parsed = json.loads(raw.decode("utf-8"))
        except Exception:
            parsed = raw
        return exc.code, parsed


class HttpApiTests(TestCase):
    def setUp(self):
        self.cfg = BotConfig()
        self.cfg.panel.host = "127.0.0.1"
        self.cfg.panel.port = 0  # ephemeral
        self.cfg.panel.token = ""
        self.cfg.panel.enabled = True
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.tmp = Path(directory.name) / "companion.yaml"
        self.tmp.write_text(
            "party:\n  auto_heal: true\n  auto_buff: true\n  auto_assist: false\n"
            "  heal_hp_percent: 70\n  follow_distance: 150\n  follow_mode: free\n",
            encoding="utf-8",
        )

    def test_state_command_settings_and_static(self):
        async def scenario():
            server = PanelServer(self.cfg, self.tmp)
            bot = FakeCompanion()
            await server.start()
            try:
                server.attach(bot)
                url = f"http://127.0.0.1:{server.port}"
                status, page = await asyncio.to_thread(_http, "GET", url + "/")
                self.assertEqual(status, 200)
                self.assertIn(b"L2 Companion", page)
                self.assertIn(b"/panel.css", page)
                status, css = await asyncio.to_thread(_http, "GET", url + "/panel.css")
                self.assertEqual(status, 200)
                self.assertTrue(css)
                status, state = await asyncio.to_thread(_http, "GET", url + "/api/state")
                self.assertEqual(status, 200)
                self.assertTrue(state["online"])
                self.assertEqual(state["me"]["name"], "TestHeal")
                self.assertEqual(state["me"]["class_name"], "Оракул Евы")
                status, result = await asyncio.to_thread(
                    _http, "POST", url + "/api/command", {"text": "стой"}
                )
                self.assertEqual(status, 200)
                self.assertTrue(result["ok"])
                self.assertEqual(result["intents"], ["stay"])
                self.assertEqual(bot.mode, Mode.STAY)
                self.assertTrue(bot.handled)
                self.assertEqual(bot.handled[-1].source, "panel")
                status, saved = await asyncio.to_thread(
                    _http, "POST", url + "/api/settings",
                    {"auto_assist": True, "heal_hp_percent": 55, "follow_distance": 220},
                )
                self.assertEqual(status, 200)
                self.assertTrue(saved["ok"])
                self.assertTrue(saved["saved"])
                self.assertTrue(bot.config.auto_assist)
                self.assertEqual(bot.config.heal_hp_percent, 55)
                text = self.tmp.read_text(encoding="utf-8")
                self.assertIn("auto_assist: true", text)
                self.assertIn("heal_hp_percent: 55", text)
                self.assertIn("follow_distance: 220", text)
            finally:
                await server.close()

        asyncio.run(scenario())

    def test_missing_party_target_cannot_dispatch_or_update_the_shared_config(self):
        async def scenario():
            server = PanelServer(self.cfg, self.tmp)
            coordinator = Coordinator(PartySetup(str(self.tmp), "TestLead", SpawnConfig(),
                                                FormationConfig(), self.cfg.panel))
            healer, buffer = FakeCompanion(), FakeCompanion()
            buffer.client.world.me.name = "TestChant"
            server.attach_coordinator(coordinator)
            for bot in (healer, buffer):
                coordinator.register(bot)
                server.attach(bot, name=bot.char_name)
            await server.start()
            try:
                url = f"http://127.0.0.1:{server.port}"
                original = self.tmp.read_bytes()
                for missing in ("UnknownBot", "TestChant"):
                    if missing == "TestChant":
                        coordinator.unregister(missing, expected=buffer)
                        server.detach(missing, buffer)
                    with self.subTest(missing=missing):
                        status, reply = await asyncio.to_thread(
                            _http, "POST", url + "/api/command", {"bot": missing, "text": "стой"}
                        )
                        self.assertEqual(status, 404)
                        self.assertFalse(reply["ok"])
                        self.assertEqual(healer.mode, Mode.FOLLOW)
                        self.assertEqual(buffer.mode, Mode.FOLLOW)
                        status, reply = await asyncio.to_thread(
                            _http, "POST", url + "/api/settings", {"bot": missing, "heal_hp_percent": 55}
                        )
                        self.assertEqual(status, 404)
                        self.assertFalse(reply["ok"])
                        self.assertEqual(self.tmp.read_bytes(), original)
                        self.assertEqual(healer.config.heal_hp_percent, 70)
                        self.assertEqual(buffer.config.heal_hp_percent, 70)
                self.assertEqual([bot["id"] for bot in reply["state"]["bots"]], ["TestHeal"])
                status, reply = await asyncio.to_thread(
                    _http, "POST", url + "/api/command", {"bot": "testheal", "text": "стой"}
                )
                self.assertEqual((status, reply["intents"]), (200, ["stay"]))
                self.assertEqual(healer.mode, Mode.STAY)
            finally:
                await server.close()

        asyncio.run(scenario())

    def test_panel_remains_responsive_while_ollama_answers(self):
        from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
        from threading import Event, Thread

        async def scenario():
            started, release = Event(), Event()
            requests = []

            class OllamaHandler(BaseHTTPRequestHandler):
                def do_POST(self):
                    payload = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                    requests.append((self.path, payload))
                    started.set()
                    intents = ["stay"] if release.wait(5) else []
                    body = json.dumps({"message": {"content": json.dumps({"intents": intents})}}).encode()
                    self.send_response(200)
                    self.send_header("Content-Type", "application/json")
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)

                def log_message(self, *args):
                    pass

            with ThreadingHTTPServer(("127.0.0.1", 0), OllamaHandler) as ollama:
                worker = Thread(target=ollama.serve_forever, daemon=True)
                worker.start()
                server = PanelServer(self.cfg, self.tmp)
                pending = None
                try:
                    bot = FakeCompanion()
                    bot.nlu.ollama = True
                    bot.nlu.ollama_host = f"http://127.0.0.1:{ollama.server_port}"
                    bot.nlu.ollama_timeout = 7.0
                    await server.start()
                    server.attach(bot)
                    url = f"http://127.0.0.1:{server.port}"
                    status, reply = await asyncio.to_thread(
                        _http, "POST", url + "/api/command", {"text": "за мной"}
                    )
                    self.assertEqual((status, reply["intents"]), (200, ["follow"]))
                    self.assertFalse(started.is_set())

                    phrase = "zqxv plmq 481"
                    pending = asyncio.create_task(asyncio.to_thread(
                        _http, "POST", url + "/api/command", {"text": phrase}, None, 8.0,
                    ))
                    self.assertTrue(await asyncio.to_thread(started.wait, 3))
                    status, state = await asyncio.to_thread(_http, "GET", url + "/api/state")
                    self.assertEqual(status, 200)
                    self.assertTrue(state["online"])
                    self.assertFalse(pending.done())
                    release.set()
                    status, reply = await pending
                    self.assertEqual((status, reply["intents"]), (200, ["stay"]))
                    self.assertEqual(bot.mode, Mode.STAY)
                    self.assertEqual(bot.handled[-1].source, "ollama")
                    [(endpoint, payload)] = requests
                    self.assertEqual(endpoint, "/api/chat")
                    self.assertEqual(payload["model"], bot.nlu.ollama_model)
                    self.assertEqual(payload["format"], "json")
                    self.assertFalse(payload["stream"])
                    self.assertEqual(payload["messages"][-1], {"role": "user", "content": phrase})
                finally:
                    release.set()
                    if pending is not None:
                        await asyncio.gather(pending, return_exceptions=True)
                    await server.close()
                    await asyncio.to_thread(ollama.shutdown)
                    worker.join()

        asyncio.run(scenario())

    def test_token_required(self):
        async def scenario():
            self.cfg.panel.token = "secret-token"
            server = PanelServer(self.cfg, self.tmp)
            await server.start()
            try:
                url = f"http://127.0.0.1:{server.port}"
                status, body = await asyncio.to_thread(_http, "GET", url + "/api/state")
                self.assertEqual(status, 401)
                status, body = await asyncio.to_thread(
                    _http, "GET", url + "/api/state", None, "secret-token"
                )
                self.assertEqual(status, 200)
                self.assertFalse(body["online"])
            finally:
                await server.close()

        asyncio.run(scenario())


if __name__ == "__main__":
    import unittest
    unittest.main()
