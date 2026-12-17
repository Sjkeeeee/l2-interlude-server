import csv
from decimal import Decimal as D
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import audit


def entry(i=57, minimum=2, maximum=4, chance="25"):
    return audit.Item(i, minimum, maximum, D(chance))


class SemanticsTest(unittest.TestCase):
    def test_group_gate_and_no_drop_remainder(self):
        group = audit.category([entry(), entry(100, chance="50")], D("40"), True)
        self.assertEqual(group[57].chance, D("0.1"))
        self.assertEqual(group[57].expected, D("0.3"))
        self.assertEqual(sum(r.chance for r in group.values()), D("0.3"))

    def test_exclusive_clips_weights_in_order(self):
        group = audit.category([entry(chance="75"), entry(100, chance="80")], D(100), True)
        self.assertEqual(group[100].chance, D("0.25"))

    def test_same_item_with_two_exclusive_outcomes(self):
        group = audit.category([entry(minimum=1, maximum=1), entry(minimum=4, maximum=8)], D(100), True)
        self.assertEqual(group[57], audit.Result(D("0.50"), 1, 8, D("1.75")))

    def test_spoil_category_gate_not_independent_for_each_row(self):
        group = audit.category([entry(), entry()], D("50"), False)
        self.assertEqual(group[57], audit.Result(D("0.21875"), 2, 8, D("0.75")))

    def test_same_item_across_independent_groups(self):
        result = audit.combine([audit.Result(D("0.6"), 2, 3, D("1.5")),
                                audit.Result(D("0.5"), 4, 5, D("2.25"))])
        self.assertEqual(result, audit.Result(D("0.8"), 2, 8, D("3.75")))

    def test_minimum_counts_guaranteed_groups(self):
        result = audit.combine([audit.Result(D(1), 4, 5, D("4.5")),
                                audit.Result(D("0.5"), 1, 2, D("0.75"))])
        self.assertEqual((result.minimum, result.maximum), (4, 7))

    def test_zero_chance_still_preserves_declared_item(self):
        group = audit.category([entry()], D(0), True)
        self.assertEqual(group[57].chance, 0)
        self.assertEqual(audit.combine(list(group.values())).maximum, 0)

    def test_threshold_is_relative_strict_and_directional_baseline(self):
        reference = audit.Profile(D("20"), 10, 20, D("15"))
        within = audit.Profile(D("22"), 11, 22, D("16.5"))
        below = audit.Profile(D("17.99"), 10, 20, D("15"))
        self.assertFalse(audit.changed(within, reference))
        self.assertEqual(audit.changed(below, reference), {"chance_pct": D("10.05")})
        self.assertEqual(audit.pct_delta(1, 0), D("Infinity"))


class XmlTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.mobius = self.root / audit.MOBIUS_NPCS
        self.acis = self.root / audit.ACIS_NPCS
        (self.mobius / "custom").mkdir(parents=True)
        self.acis.mkdir(parents=True)

    def test_source_specific_group_order_and_independent_spoil(self):
        (self.mobius / "custom/n.xml").write_text("""
        <list><npc id="90" type="RaidBoss" name="Boss"><dropLists><drop>
        <group chance="40"><item id="1" chance="90" min="1" max="1"/>
        <item id="2" chance="40" min="2" max="3"/></group></drop><spoil>
        <item id="1" chance="80" min="1" max="1"/></spoil></dropLists></npc></list>""")
        (self.acis / "n.xml").write_text("""
        <list><npc id="90" name="Boss"><set name="type" val="RaidBoss"/><drops>
        <category type="DROP" chance="40"><drop itemid="1" chance="90" min="1" max="1"/>
        <drop itemid="2" chance="40" min="2" max="3"/></category><category type="SPOIL">
        <drop itemid="1" chance="80" min="1" max="1"/></category></drops></npc></list>""")
        m, mw = audit.read_npcs(self.mobius, "mobius")
        a, aw = audit.read_npcs(self.acis, "acis")
        rows, npcs = audit.compare(m, a)
        self.assertEqual((m[90].items["drop", 2].chance_pct, a[90].items["drop", 2].chance_pct), (16, 4))
        self.assertEqual((m[90].items["spoil", 1].chance_pct, a[90].items["spoil", 1].chance_pct), (80, 80))
        self.assertEqual((len(mw), len(aw), len(rows)), (1, 1, 2))
        self.assertEqual((npcs[0]["boss_class"], rows[0]["mobius_file"]), ("raid", "custom/n.xml"))

    def test_missing_npcs_and_items_are_distinct(self):
        (self.mobius / "n.xml").write_text('<list><npc id="1"/><npc id="29001"/></list>')
        (self.acis / "n.xml").write_text("""<list><npc id="2"/><npc id="29001"><drops>
              <category type="CURRENCY"><drop itemid="57" chance="100" min="11" max="22"/>
              </category></drops></npc></list>""")
        m, _ = audit.read_npcs(self.mobius, "mobius")
        a, _ = audit.read_npcs(self.acis, "acis")
        rows, npcs = audit.compare(m, a)
        self.assertEqual([(n["npc_id"], n["status"]) for n in npcs],
                         [(1, "only_mobius"), (2, "only_acis"), (29001, "different")])
        self.assertEqual([(r["boss_class"], r["item_id"], r["status"]) for r in rows],
                         [("epic", 57, "only_acis")])

    def test_bad_amount_is_not_ranked_as_numeric_quantity(self):
        (self.mobius / "n.xml").write_text("""<list><npc id="1"><dropLists><spoil>
             <item id="57" chance="25" min="4" max="2"/></spoil></dropLists></npc></list>""")
        (self.acis / "n.xml").write_text("""<list><npc id="1"><drops><category type="SPOIL">
             <drop itemid="57" chance="25" min="2" max="4"/></category></drops></npc></list>""")
        m, warnings = audit.read_npcs(self.mobius, "mobius")
        a, _ = audit.read_npcs(self.acis, "acis")
        rows, _ = audit.compare(m, a)
        self.assertIsNone(m[1].items["spoil", 57].max_on_success)
        self.assertEqual(warnings, [("mobius", "n.xml", 1, 57, "invalid_amount_4_2")])
        self.assertEqual((rows[0]["status"], rows[0]["invalid_amount_side"]), ("invalid_amount", "mobius"))

    def test_duplicate_npc_fails(self):
        (self.mobius / "n.xml").write_text('<list><npc id="1"/><npc id="1"/></list>')
        with self.assertRaisesRegex(ValueError, "duplicate NPC ID 1"):
            audit.read_npcs(self.mobius, "mobius")

    def test_wrong_and_modified_acis_fail(self):
        with patch("audit.git", return_value="not-the-correct-sha"):
            with self.assertRaisesRegex(ValueError, "rev 409"):
                audit.verify_acis(self.root)
        with patch("audit.git", side_effect=[audit.ACIS_SHA, " M npc.xml"]):
            with self.assertRaisesRegex(ValueError, "modifications"):
                audit.verify_acis(self.root)

    def test_reports_named_and_reproducible(self):
        (self.mobius / "n.xml").write_text('<list><npc id="1"/></list>')
        (self.acis / "n.xml").write_text('<list><npc id="1"/></list>')
        outputs = [self.root / f'out{i}' for i in range(2)]
        for output in outputs:
            with patch("audit.git", side_effect=[audit.ACIS_SHA, "", "test-sha", ""]):
                with patch("builtins.print"):
                    self.assertEqual(audit.main(["--acis", str(self.root), "--mobius", str(self.root),
                                                 "--out", str(output)]), 0)
        files = {"report.csv", "npcs.csv", "raid.csv", "epic.csv", "warnings.csv", "summary.txt"}
        self.assertEqual({p.name for p in outputs[0].iterdir()}, files)
        self.assertTrue(all((outputs[0] / f).read_bytes() == (outputs[1] / f).read_bytes() for f in files))
        with (outputs[0] / "npcs.csv").open(newline="") as stream:
            self.assertEqual(list(csv.DictReader(stream))[0]["status"], "within_scope")


if __name__ == "__main__":
    unittest.main()
