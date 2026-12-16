"""Static first-profession reward and entry-level checks, not a client walkthrough."""
import os
from pathlib import Path
import re
import unittest

from l2bot.data.profession_audit import ACIS_JAVA, load_yaml_quests

QUESTS = range(401, 415)
ROOT = Path(__file__).resolve().parents[3]
MOBIUS_DATA = Path(os.environ.get("L2_MOBIUS_DATAPACK") or (
    ROOT / "L2J_Mobius_CT_0_Interlude" / "dist" / "game" / "data"
))
MOBIUS_QUESTS = MOBIUS_DATA / "scripts" / "quests"
ACIS_QUESTS = ACIS_JAVA / "scripting" / "quest"


def _metadata(path):
    text = path.read_text(encoding="utf-8")
    constants = dict(re.findall(r"\b([A-Z][A-Z_0-9]+)\s*=\s*(\d+)\s*;", text))
    levels = {int(level) for level in re.findall(r"getLevel\(\)\s*<\s*(\d+)", text)}
    grants = re.findall(r"giveItems\(player,\s*([A-Z_0-9]+),\s*1\)", text)
    marks = {int(constants.get(token, token)) for token in grants if constants.get(token, token).isdigit()}
    rewards = {(int(xp), int(sp)) for xp, sp in re.findall(
        r"(?:rewardExpAndSp|addExpAndSp)\(player,\s*(\d+),\s*(\d+)\)", text
    )}
    return levels, marks, rewards


class FirstProfessionSourceChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.quests = load_yaml_quests()

    def test_yaml_coverage(self):
        for qid in QUESTS:
            with self.subTest(quest=qid):
                info = self.quests[qid]
                self.assertEqual(info["profession_level"], 1)
                self.assertGreater(info["mark_item_id"], 0)
                self.assertTrue(info["source_class_ids"])

    def _compare(self, glob_for_id):
        for qid in QUESTS:
            with self.subTest(quest=qid):
                candidates = list(glob_for_id(qid))
                self.assertEqual(len(candidates), 1)
                level, marks, rewards = _metadata(candidates[0])
                info = self.quests[qid]
                self.assertEqual(level, {info["min_level"]})
                self.assertIn(info["mark_item_id"], marks)
                self.assertEqual(rewards, {(info["rewards"]["exp"], info["rewards"]["sp"])})

    @unittest.skipUnless(MOBIUS_QUESTS.is_dir(), "Не найдены локальные скрипты квестов Mobius.")
    def test_mobius_rewards_and_entry_level(self):
        self._compare(lambda qid: MOBIUS_QUESTS.glob(f"Q00{qid}_*/Q00{qid}_*.java"))

    @unittest.skipUnless(ACIS_QUESTS.is_dir(), "Java-скрипты aCis не подключены.")
    def test_acis_rewards_and_entry_level(self):
        self._compare(lambda qid: ACIS_QUESTS.glob(f"Q{qid}_*.java"))
