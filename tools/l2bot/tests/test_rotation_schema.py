from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

import yaml

from l2bot.ai.rotation import attack_choices
from l2bot.config.loader import load_config
from l2bot.presets.loader import preset_to_specs
from sim.q409 import WIND_STRIKE, combat_client


class RotationSchemaTests(unittest.TestCase):
    def test_valid_yaml_can_be_run_by_rotation(self):
        raw = {
            "hunt": {
                "skills": [{
                    "id": WIND_STRIKE, "priority": 72, "auto": True,
                    "conditions": {"self_mp_above": 30, "max_range": 400, "min_targets": 1},
                }],
            },
        }
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "companion.yaml"
            path.write_text(yaml.safe_dump(raw), encoding="utf-8")
            config = load_config(path)
        client = combat_client()
        target = client.spawn(10, 20545, 200)  # Young Keltir, data/xml/npcs/20000-20999.xml
        choices = attack_choices(client.world, target, config.hunt.skills, (), {}, 0)
        self.assertEqual([(choice.spec.id, choice.spec.priority) for choice in choices], [(WIND_STRIKE, 72)])

    def test_invalid_conditions_include_rule_location(self):
        invalid = [
            (["bad"], "словарём"),
            ({"typo": 20}, "conditions.typo"),
            ({"min_targets": False}, "conditions.min_targets"),
            ({"target_hp_above": 101}, "conditions.target_hp_above"),
            ({"self_mp_above": "20"}, "conditions.self_mp_above"),
            ({"max_range": float("inf")}, "conditions.max_range"),
            ({"min_range": 400, "max_range": 200}, "min_range"),
            ({"target_hp_above": 50, "target_hp_below": 50}, "target_hp_above"),
        ]
        for conditions, reason in invalid:
            with self.subTest(conditions=conditions):
                raw = {"slug": "oracle", "attack": [{"id": WIND_STRIKE, "conditions": conditions}]}
                with self.assertRaisesRegex(ValueError, reason) as error:
                    preset_to_specs(raw)
                self.assertIn(f"oracle.attack[id={WIND_STRIKE}]", str(error.exception))

    def test_yaml_bool_must_be_a_bool(self):
        raw = {"slug": "oracle", "attack": [{"id": WIND_STRIKE, "auto": "false"}]}
        with self.assertRaisesRegex(ValueError, r"\.auto"):
            preset_to_specs(raw)
