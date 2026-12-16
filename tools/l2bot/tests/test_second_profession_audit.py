"""Офлайн-сверка квестов 2-й профессии со скриптами и датапаком aCis."""
from __future__ import annotations

import unittest

from l2bot.data.profession_audit import (
    ACIS_JAVA,
    CLASS_ID_JAVA,
    HTML_QUEST_DIR,
    SECOND_QUEST_IDS,
    error_tuples,
    load_java_quests,
    load_yaml_quests,
    parse_second_class_change,
    run_audit,
)
from l2bot.data.quests import load_class_paths, load_quests


REQUIRES_ACIS_JAVA = unittest.skipUnless(
    ACIS_JAVA.is_dir(), "Нет исходников aCis; задайте L2_ACIS_GAMESERVER или L2_DATAPACK."
)


class SecondProfessionCoverageTests(unittest.TestCase):
    @REQUIRES_ACIS_JAVA
    def test_all_interlude_second_classes_have_paths(self):
        java = parse_second_class_change()
        paths = [p for p in load_class_paths() if p.profession_level == 2]
        self.assertEqual(len(java), 31)
        self.assertEqual(len(paths), 31)
        self.assertEqual({p.key for p in paths}, set(java))
        text = CLASS_ID_JAVA.read_text(encoding="utf-8")
        # id идёт по порядковому номеру enum, profession level — третий аргумент конструктора
        import re
        body = text.split("{", 1)[1]
        expected = []
        idx = 0
        for match in re.finditer(
            r"^\s*([A-Z][A-Z0-9_]*)\s*\(\s*ClassRace\.[A-Z_]+\s*,\s*ClassType\.[A-Z]+\s*,\s*(-?\d+)",
            body,
            re.M,
        ):
            if int(match.group(2)) == 2:
                expected.append((idx, match.group(1)))
            idx += 1
        have = {p.target_class_id for p in paths}
        missing = [name for cid, name in expected if cid not in have]
        self.assertEqual(missing, [], msg=f"нет пути для {missing}")

    def test_quest_yaml_covers_211_to_233(self):
        quests = load_quests()
        self.assertEqual({qid for qid, q in quests.items() if q.profession_level == 2}, set(SECOND_QUEST_IDS))
        paths = [p for p in load_class_paths() if p.profession_level == 2]
        self.assertEqual(len(paths), 31)

    @REQUIRES_ACIS_JAVA
    def test_java_quest_scripts_cover_211_to_233(self):
        self.assertEqual(set(load_java_quests()), set(SECOND_QUEST_IDS))

    @REQUIRES_ACIS_JAVA
    def test_marks_and_required_quests_match_second_class_change(self):
        java_paths = parse_second_class_change()
        yaml_quests = load_yaml_quests()
        for path in load_class_paths():
            if path.profession_level != 2:
                continue
            with self.subTest(path=path.key):
                java = java_paths[path.key]
                self.assertEqual(path.source_class_id, java["source_class_id"])
                self.assertEqual(path.target_class_id, java["target_class_id"])
                self.assertEqual(path.mark_item_ids, java["mark_item_ids"])
                self.assertEqual(len(path.required_quest_ids), 3)
                marks = tuple(int(yaml_quests[qid]["mark_item_id"]) for qid in path.required_quest_ids)
                self.assertEqual(marks, path.mark_item_ids)


@REQUIRES_ACIS_JAVA
@unittest.skipUnless(HTML_QUEST_DIR.is_dir(), "Нет HTML квестов aCis; задайте L2_DATAPACK.")
class SecondProfessionScriptAuditTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.audits, cls.path_issues = run_audit()
        cls.by_id = {a.quest_id: a for a in cls.audits}

    def test_no_data_errors_against_java_and_datapack(self):
        errors = error_tuples(self.audits, self.path_issues)
        self.assertEqual(errors, [], msg="\n".join(f"Q{q} {k}: {m}" for q, _, k, m in errors))

    def test_all_kill_credits_are_last_hit(self):
        yaml_quests = load_yaml_quests()
        java = load_java_quests()
        for qid in SECOND_QUEST_IDS:
            with self.subTest(quest=qid):
                self.assertTrue(java[qid].last_hit_only, msg=f"Q{qid} Java onMyDying")
                self.assertEqual(yaml_quests[qid].get("kill_credit"), "last_hit")
                self.assertIn("last_hit", self.by_id[qid].last_hit)

    def test_q215_matches_known_script_values(self):
        java = load_java_quests()[215]
        data = load_yaml_quests()[215]
        self.assertEqual(java.min_level, 35)
        self.assertEqual(data["min_level"], 35)
        self.assertEqual(java.mark_item_id, 2721)
        self.assertEqual(sorted(java.class_ids), [15, 29, 42, 50])
        # Essence of Flame / Hair of Nahir / Debris of Willow — 20%
        chances = {d.item_id: d.chance_raw for d in java.drops}
        self.assertEqual(chances[2725], 200000)
        self.assertEqual(chances[2729], 200000)
        self.assertEqual(chances[2732], 200000)
        drops = {
            item["id"]: item["chance_raw"]
            for step in data["steps"]
            for item in step.get("drop_items") or ()
            if item.get("chance_raw") is not None
        }
        self.assertEqual(drops[2725], 200000)
        # Andellia требует 36
        levels = [int((s.get("prerequisites") or {}).get("min_level") or 0) for s in data["steps"]]
        self.assertIn(36, levels)

    def test_nahir_has_nearby_raid_warning(self):
        risks = " ".join(self.by_id[215].risks)
        self.assertIn("Discarded Guardian", risks)
        self.assertIn("25372", risks)


if __name__ == "__main__":
    unittest.main()
