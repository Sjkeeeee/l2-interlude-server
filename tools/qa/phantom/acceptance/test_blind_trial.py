import unittest

from blind_trial import PASSES, prepare, score


class BlindTrialTest(unittest.TestCase):
    def rows(self):
        base = dict(pair="P01", minutes_captured="30", consent="yes", masked="yes", class_id="55",
                    level="40", stage="C", gear_band="C1", buff_profile="B1", scenario="Farm")
        return [dict(base, kind="human", media_ref="V01"), dict(base, kind="phantom", media_ref="V02")]

    def test_blind_pack_and_matched_design(self):
        key, pack = prepare(self.rows(), 21)
        self.assertEqual(len(key), 8)
        self.assertEqual(len({row["clip"] for row in key}), 8)
        self.assertEqual({row["checkpoint_min"] for row in pack}, set(PASSES))
        self.assertTrue(all(set(row) == {"clip", "checkpoint_min", "scenario"} for row in pack))
        self.assertEqual((key, pack), prepare(self.rows(), 21))

    def test_consent_masking_match_and_full_duration(self):
        for field, attr in [("consent", "no"), ("masked", "no"), ("stage", "D"), ("minutes_captured", "29")]:
            rows = self.rows()
            rows[1][field] = attr
            with self.assertRaises(ValueError):
                prepare(rows, 1)

    def test_score_keeps_false_accusations_uncertainty_and_missing(self):
        key, _ = prepare(self.rows(), 27)
        ballots = []
        for row in key:
            if row["checkpoint_min"] == 1:
                ballots.append(dict(rater_code="R01", clip=row["clip"], checkpoint_min=1,
                                    guess="phantom" if row["kind"] == "human" else "unsure"))
            if row["checkpoint_min"] == 5 and row["kind"] == "phantom":
                ballots.append(dict(rater_code="R02", clip=row["clip"], checkpoint_min=5, guess="human"))
        scores = score(key, ballots)
        self.assertEqual(scores["1"]["human_called_phantom"], 1)
        self.assertEqual(scores["1"]["unsure_phantom"], 1)
        self.assertEqual(scores["1"]["unique_raters"], 1)
        self.assertEqual(scores["5"]["phantom_called_human"], 1)
        self.assertEqual(scores["5"]["one_sided_pairs"], 1)
        self.assertEqual(scores["15"]["clips_with_ratings"], 0)
        self.assertEqual(scores["15"]["clips_planned"], 2)

    def test_rejects_duplicate_wrong_checkpoint_and_unknown_clip(self):
        key, _ = prepare(self.rows(), 27)
        row = dict(rater_code="R01", clip=key[0]["clip"], checkpoint_min=1, guess="phantom")
        for ballots in ([row, row], [dict(row, checkpoint_min=5)], [dict(row, clip="unknown")]):
            with self.assertRaises(ValueError):
                score(key, ballots)


if __name__ == "__main__":
    unittest.main()
