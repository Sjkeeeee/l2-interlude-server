import csv
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "retail_fidelity_audit.py"


class RetailAuditCLI(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.repo = self.root / "repo"
        self.module = self.repo / "L2J_Mobius_CT_0_Interlude"

    def record(self, relative, content):
        path = self.module / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    def fixture(self):
        self.record("dist/game/data/stats/npcs/20500-20599.xml", """<list>
          <npc id="20554" name="Grandis" type="Monster"><parameters>
              <skill level="1" id="4091" name="SelfBuff4"/>
              <skill name="Sleep" id="9" level="1"/>
              <param name="Skill01_Prob" value="0"/>
              <param name="SetAggressiveTime" value="10"/>
              <param name="GrowRadius" value="0"/>
            </parameters><skillList><skill id="4091" level="1"/></skillList>
            <collision><radius normal="17" grown="20"/><height normal="39" grown="48"/></collision>
          </npc>
          <npc id="20555" name="Второй" type="Monster"><parameters>
              <!-- <skill level="1" id="4091" name="SelfBuff" /> -->
              <param name="IsTransformation" value="2"/>
              <param name="IgnoredByComment" value="true"/>
            </parameters><skillList><skill id="4091" level="1"/></skillList>
            <collision><radius normal="13" /><height normal="26"/></collision>
          </npc>
          <npc id="20556" name="No Grow" type="Folk" />
        </list>""")
        self.record("dist/game/data/stats/npcs/21900-21999.xml", """<list><npc id="21901"><parameters><skill name="SelfBuff" id="4091" level="1" /></parameters></npc></list>""")
        self.record("dist/game/data/stats/npcs/custom/20500-20599.xml", """<list><npc id="20554"/></list>""")
        self.record("dist/game/data/stats/skills/s.xml", """<list>
          <skill id="4091" levels="1" name="NPC Ogre Spirit Totem"><abnormalVisualEffect>BIG_BODY</abnormalVisualEffect><effects><effect name="Grow"/></effects></skill>
          <skill id="9" levels="1" name="Sleep"><effects><effect name="Sleep"/></effects></skill>
          <skill id="10" levels="1" name="Shop test"><effects><effect name="Dispel"><dispel>DANCE_OF_BLADESTORM</dispel></effect></effects></skill>
        </list>""")
        self.record("dist/game/data/spawns/s0.xml", """<list><spawn><npc id="20554" /><npc id="99999" /></spawn><spawn enabled="false"><npc id="20554" /></spawn></list>""")
        self.record("dist/game/data/scripts/ai/a.xml", '<list><npc id="20555" /></list>')
        self.record("java/NpcData.java", 'switch (type) { case "parameters": … case "skilllist": … }')
        self.record("java/AttackableAI.java", '''
        private static final int MAX_PARAMETERIZED_SKILL_SLOTS = 5;
        void typed() {
            params.getInt("SetAggressiveTime", -1);
            // params.getInt("IgnoredByComment", 10);
            /* params.getInt("IgnoredByComment", 10); */
            final String prefix = "Skill0" + slot + "_";
            params.getInt(prefix + "Prob", 0);
            actor.getTemplate().getAISkills(AISkillScope.BUFF);
        }''')
        self.record("dist/game/data/scripts/handlers/Grow.java",
                    'void onStart() { npc.setCollisionRadius(npc.getTemplate().getCollisionRadiusGrown()); }')

    def run_audit(self, filename="first", success=True):
        report = self.root / (filename + ".json")
        registry = self.root / (filename + ".csv")
        result = subprocess.run([sys.executable, str(SCRIPT), "--repo", str(self.repo), "--json",
                                 str(report), "--registry", str(registry)], capture_output=True, check=False)
        self.assertEqual(result.returncode, 0 if success else 1, (result.stdout, result.stderr))
        with registry.open(encoding="utf-8", newline="") as src:
            return json.loads(report.read_bytes()), list(csv.DictReader(src)), (report.read_bytes(), registry.read_bytes())

    def test_scopes_and_evidence(self):
        self.fixture()
        report, rows, _ = self.run_audit()
        self.assertEqual(report["totals"]["npc_declarations"], 5)
        self.assertEqual(report["totals"]["unique_npc_ids"], 4)
        legacy = report["legacy_1853_sample"]
        self.assertEqual(legacy["npc_declarations"], 3)
        self.assertEqual(legacy["named_selfbuff_active_npc_ids"], [20554])
        self.assertEqual(legacy["named_selfbuff_commented_npc_ids"], [20555])
        self.assertEqual(legacy["active_or_commented_unique_npc"], 2)
        self.assertEqual(report["totem_references"]["4091"]["npc_count"], 3)
        self.assertEqual(report["totem_references"]["4091"]["legacy_sample_npc_count"], 2)
        self.assertEqual(report["totals"]["spawn_ids_missing_in_npc_xml"], 1)
        grandis = next(r for r in rows if r["name"] == "Grandis")
        self.assertEqual((grandis["spawn_entries"], grandis["enabled_spawn_entries"]), ("2", "1"))
        self.assertEqual(grandis["collision_grown_height"], "48")
        self.assertIn("SelfBuff4:4091/1", grandis["named_skills"])
        status = {k:v["status"] for k,v in report["parameters"].items()}
        self.assertEqual(status["Skill01_Prob"], "recognized_dynamic_reader")
        self.assertEqual(status["SetAggressiveTime"], "literal_reader_found_receiver_unverified")
        self.assertEqual(status["IgnoredByComment"], "declared_no_literal_reader_found")
        self.assertEqual(len(report["references"]["effect_and_packet_symbol_refs"]["getCollisionRadiusGrown"]), 1)
        self.assertEqual(report["references"]["effect_and_packet_symbol_refs"]["getCollisionHeightGrown"], [])
        self.assertEqual(report["finding_counts"]["grow_missing_grown_dimension_candidate"], 4)
        self.assertEqual(report["finding_counts"]["nonpositive_dimension_candidate"], 1)
        self.assertTrue(any(f["scope"]=="skill" and f["id"]==10 for f in report["later_era_review_candidates"]))
        self.assertEqual(report["references"]["ai_xml_direct_npc_refs"]["20555"], ["dist/game/data/scripts/ai/a.xml"])

    def test_outputs_are_byte_reproducible(self):
        self.fixture()
        self.assertEqual(self.run_audit("a")[2], self.run_audit("b")[2])

    def test_malformed_xml_produces_diagnostic_and_fails(self):
        self.fixture()
        self.record("dist/game/data/stats/skills/broken.xml", "<list>")
        report, _, _ = self.run_audit(success=False)
        self.assertEqual(report["totals"]["xml_parse_failures"], 1)
        self.assertEqual(report["xml_errors"][0]["xml"], "dist/game/data/stats/skills/broken.xml")


if __name__ == "__main__":
    unittest.main()
