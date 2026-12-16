from copy import deepcopy
import json
from pathlib import Path
import subprocess
import sys
import unittest

from check_snapshots import check


HERE = Path(__file__).parent
EXAMPLE = HERE / "freight.example.json"


class SnapshotTests(unittest.TestCase):
    def setUp(self):
        self.case = json.loads(EXAMPLE.read_text(encoding="utf-8"))

    def test_normal_transfer_and_fee(self):
        self.assertEqual(check(self.case), [])

    def test_lost_item_detected(self):
        self.case["after"].pop()
        self.assertTrue(check(self.case))

    def test_extra_item_detected(self):
        self.case["after"][-1]["count"] += 1
        self.assertTrue(check(self.case))

    def test_wrong_recipient_detected_even_with_equal_total(self):
        self.case["after"][-1]["owner"] = "other"
        self.assertEqual(len(check(self.case)), 2)

    def test_wrong_fee_detected(self):
        self.case["after"][0]["count"] -= 1
        self.assertTrue(check(self.case))

    def test_duplicate_object_id_is_invalid(self):
        self.case["after"].append(deepcopy(self.case["after"][-1]))
        with self.assertRaisesRegex(ValueError, "duplicate object_id"):
            check(self.case)

    def test_rejected_operation_leaves_objects_unchanged(self):
        self.case.update(outcome="rejected", expected_deltas=[], after=deepcopy(self.case["before"]))
        self.assertEqual(check(self.case), [])
        self.case["after"][0]["count"] -= 1
        self.assertEqual(check(self.case), ["rejected operation changed inventory"])

    def test_applied_operation_may_split_stack(self):
        moved = self.case["after"][-1]
        moved["count"] = 1
        self.case["after"].append(dict(moved, object_id=4))
        self.assertEqual(check(self.case), [])

    def test_cli(self):
        result = subprocess.run(
            [sys.executable, str(HERE / "check_snapshots.py"), str(EXAMPLE)],
            capture_output=True, text=True, check=True,
        )
        self.assertIn("matches expectation", result.stdout)


if __name__ == "__main__":
    unittest.main()
