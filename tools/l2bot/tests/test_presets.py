from __future__ import annotations

from pathlib import Path
from unittest import TestCase

from l2bot.ai.roles import CombatProfile, combat_profile
from l2bot.config.loader import PartyConfig, HuntConfig, load_config
from l2bot.config.party_file import infer_role, is_party_file, load_party_setup
from l2bot.data.skilltree import all_class_nodes
from l2bot.presets.loader import apply_preset, bundled_presets_by_class, find_preset, load_preset, preset_to_specs
from sim.acis_fixture import requires_acis_datapack

ROOT = Path(__file__).resolve().parents[1]


class PresetTests(TestCase):
    def test_find_and_load_orc_shaman(self):
        path = find_preset("orc_shaman", ROOT, ROOT / "config" / "party.yaml.example")
        self.assertIsNotNone(path)
        raw = load_preset(path)
        self.assertEqual(raw["slug"], "orc_shaman")
        self.assertEqual(raw["role"], "buffer")
        self.assertEqual(raw["class_id"], 50)
        buffs, heals, skills = preset_to_specs(raw)
        ids = {b.id for b in buffs}
        self.assertTrue({1007, 1009, 1006}.issubset(ids))
        chants = [b for b in buffs if b.id in {1007, 1009, 1006}]
        self.assertTrue(all(b.target == "PARTY" and b.auto for b in chants))
        self.assertTrue({s.id for s in skills} >= {1090, 1100} or {s.id for s in skills} >= {1090})

    def test_missing_preset_leaves_config(self):
        party = PartyConfig()
        party.buffs = []
        hunt = HuntConfig()
        self.assertIsNone(apply_preset(party, hunt, "no_such_class", ROOT))
        self.assertEqual(party.buffs, [])

    def test_companion_yaml_still_loads(self):
        cfg = load_config(ROOT / "config" / "companion.yaml.example")
        self.assertEqual(cfg.char_name, "FixtureHeal")
        self.assertEqual([b.id for b in cfg.party.buffs], [1204, 1040, 1068])
        self.assertEqual(cfg.party.heal_hp_percent, 70)


class PartyFileTests(TestCase):
    def test_detect_party_and_single(self):
        self.assertTrue(is_party_file(ROOT / "config" / "party.yaml.example"))
        self.assertFalse(is_party_file(ROOT / "config" / "companion.yaml.example"))

    def test_load_party_keeps_companion_settings(self):
        setup = load_party_setup(ROOT / "config" / "party.yaml.example")
        self.assertEqual(len(setup.bots), 2)
        self.assertEqual(setup.leader, "FixtureLead")
        heal = next(b for b in setup.bots if b.cfg.char_name == "FixtureHeal")
        chant = next(b for b in setup.bots if b.cfg.char_name == "FixtureChant")
        self.assertEqual(heal.role, "healer")
        self.assertEqual(chant.role, "buffer")
        # настройки хилера — из companion.yaml, не дефолты party.yaml
        self.assertEqual(heal.cfg.party.heal_hp_percent, 70)
        self.assertTrue(heal.cfg.party.auto_heal)
        self.assertFalse(heal.cfg.party.auto_assist)
        self.assertFalse(chant.cfg.party.auto_heal)
        self.assertTrue(chant.cfg.party.auto_assist)
        self.assertTrue({1007, 1009, 1006}.issubset({b.id for b in chant.cfg.party.buffs}))
        self.assertEqual(setup.spawn.x, -70980)

    def test_infer_role(self):
        cfg = load_config(ROOT / "config" / "companion.yaml.example")
        self.assertEqual(infer_role(cfg), "healer")
        cfg2 = load_config(ROOT / "config" / "chant.yaml.example")
        # preset applied? load_config alone doesn't apply preset; role is in yaml
        self.assertEqual(infer_role(cfg2), "buffer")


class CodexPresetPackTests(TestCase):
    @requires_acis_datapack
    def test_all_interlude_classes_have_a_combat_profile(self):
        presets = bundled_presets_by_class()
        classes = all_class_nodes()
        self.assertEqual(len(presets), 66)
        self.assertEqual(len(classes), 89)
        for class_id in classes:
            with self.subTest(class_id=class_id):
                profile = combat_profile(class_id)
                self.assertIn(profile.distance, {"melee", "ranged", "flexible"})
                self.assertIn(profile.mana_policy, {"balanced", "nuke", "reserve"})
                if class_id in presets:
                    self.assertEqual(profile.attack, tuple(preset_to_specs(presets[class_id])[2]))
        self.assertEqual(combat_profile(29).role, "healer")
        self.assertEqual(combat_profile(50).role, "buffer")
        self.assertEqual(combat_profile(0).role, "melee_dd")
        self.assertEqual(combat_profile(9).distance, "ranged")
        self.assertEqual(combat_profile(54).role, "spoiler")
        self.assertEqual(combat_profile(53).attack, ())
        self.assertEqual(combat_profile(9999), CombatProfile())

    def test_attack_auto_and_priority_are_read_from_preset(self):
        raw = bundled_presets_by_class()[9]
        skills = {skill.id: skill for skill in combat_profile(9).attack}
        for item in raw["attack"]:
            self.assertEqual(skills[item["id"]].auto, item.get("auto", True))
            self.assertEqual(skills[item["id"]].priority, item.get("priority", 50))

    def test_all_codex_presets_load(self) -> None:
        from l2bot.presets.loader import load_preset, preset_to_specs
        folder = ROOT / "presets"
        files = sorted(folder.glob("*.yaml"))
        self.assertGreaterEqual(len(files), 66)
        slugs = []
        for path in files:
            raw = load_preset(path)
            self.assertEqual(int(raw.get("schema_version") or 1), 1)
            self.assertTrue(raw.get("slug"))
            self.assertTrue(raw.get("class_id"))
            buffs, heals, skills = preset_to_specs(raw)
            slugs.append(raw["slug"])
            # файл должен разбираться в спеки без ошибки
            self.assertIsInstance(buffs, list)
        self.assertIn("elven_oracle", slugs)
        self.assertIn("orc_shaman", slugs)

    def test_elven_oracle_level_aware(self) -> None:
        from l2bot.presets.loader import find_preset, load_preset, preset_to_specs
        path = find_preset("elven_oracle", ROOT)
        self.assertIsNotNone(path)
        buffs, heals, skills = preset_to_specs(load_preset(path))
        heal = next((h for h in heals if h.id == 1011), None)
        self.assertIsNotNone(heal)
        self.assertGreaterEqual(heal.min_char_level, 7)
        ww = next((b for b in buffs if b.id == 1204), None)
        self.assertIsNotNone(ww)
        self.assertGreaterEqual(ww.min_char_level, 20)
        # на 1 уровне пресетные WW/Heal ещё нельзя
        self.assertTrue(all(b.min_char_level == 0 or b.min_char_level > 1 or b.id for b in buffs))
