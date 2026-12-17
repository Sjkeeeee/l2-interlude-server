import tempfile
import unittest
from fractions import Fraction
from pathlib import Path
from unittest.mock import patch

import sample


class SampleReferenceTest(unittest.TestCase):
    def test_scoped_xml_lines_ignore_inner_npcs(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            p = root / "npcs"
            p.mkdir()
            (p / "npc.xml").write_text(
                '<list>\n<npc id="90" name="Scenario" level="20">\n'
                '<parameters><npc id="90"/></parameters>\n'
                '<dropLists><drop><group chance="40">\n'
                '<item id="57" chance="25" min="2" max="4"/>\n'
                '</group></drop></dropLists>\n</npc>\n</list>',
                encoding="utf-8",
            )
            with patch.object(sample, "IDS", frozenset({90})):
                npc = sample.source_data(root, Path("npcs"), True)[90]
            entries, metrics = sample.point_map(npc, True)
            self.assertEqual((npc["line"], npc["end"]), (2, 7))
            self.assertEqual(entries["drop", 57], [(4, 5, "40", "25", 2, 4)])
            self.assertEqual(metrics["drop",57], (10,2,4,3))
            self.assertEqual(sample.refs("https://example.test/",npc,entries["drop",57]),
                             "https://example.test/npcs/npc.xml#L4-L5")
            self.assertEqual(sample.refs("https://example.test/",npc,[]),
                             "https://example.test/npcs/npc.xml#L2-L7")

    def test_independent_spoil_shares_category_gate(self):
        npc = {"groups": {("spoil",1,"50",False):[(57,"2","4","25",2),(57,"2","4","25",3)]}}
        _, metrics = sample.point_map(npc, False)
        self.assertEqual(metrics["spoil",57], (Fraction(175,8),2,8,Fraction(24,7)))

    def test_zero_chance_and_invalid_range_have_no_quantity_metrics(self):
        npc = {"groups": {("drop",1,"70",True):[(57,"56398","11510","100",2)],
                         ("drop",3,"0",True):[(1,"1","2","100",4)]}}
        _, metrics = sample.point_map(npc, True)
        self.assertEqual(metrics["drop",57], (70,None,None,None))
        self.assertEqual(metrics["drop",1], (0,None,None,None))


if __name__ == "__main__":
    unittest.main()
