import sys
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]


class SpawnModeTests(unittest.TestCase):
    def test_quest_yaml_spawn_modes_match_acis_spawnlist(self):
        # Раунд 3: Q211 Shyslassys/Gorr/Baraham/Succubus Queen, Q225 Kalkis, Q233 Stenoa Queen, Q411 Calpico
        # были помечены script, хотя стоят в spawnlist — бот ждал скриптового спавна вместо поиска в мире.
        from l2bot.data.datapack import datapack_xml_dir
        if datapack_xml_dir() is None:
            self.skipTest("нет полного datapack")
        sys.path.insert(0, str(REPO / "tools"))
        import check_spawn_modes
        self.assertEqual(_run(check_spawn_modes), 0)


def _run(module):
    argv = sys.argv
    sys.argv = ["check_spawn_modes.py"]
    try:
        return module.main()
    finally:
        sys.argv = argv


if __name__ == "__main__":
    unittest.main()
