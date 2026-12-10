import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2bot.data import datapack


class DatapackDirTests(unittest.TestCase):
    def test_partial_xml_does_not_shadow_full_datapack_and_warns(self):
        with tempfile.TemporaryDirectory() as tmp:
            partial = Path(tmp) / "partial"
            (partial / "zones").mkdir(parents=True)
            (partial / "recipes.xml").write_text("<list/>")
            full = Path(tmp) / "full"
            for name in datapack.REQUIRED_DIRS:
                (full / name).mkdir(parents=True)
            datapack._warn_partial.cache_clear()
            with patch.dict(os.environ, {"L2_DATAPACK": str(partial)}), \
                    self.assertLogs("l2bot.data", level="WARNING") as logs, \
                    patch.object(Path, "cwd", return_value=full.parent / "nowhere"):
                found = datapack.datapack_xml_dir()
            self.assertNotEqual(found, partial.resolve())
            self.assertIn("datapack_partial", "\n".join(logs.output))
            with patch.dict(os.environ, {"L2_DATAPACK": str(full)}):
                self.assertEqual(datapack.datapack_xml_dir(), full.resolve())


if __name__ == "__main__":
    unittest.main()
