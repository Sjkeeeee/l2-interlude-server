from copy import deepcopy
import unittest

from check_x1_sessions import FIELDS, check

C, Z = "b" * 40, "a" * 64
ROW = dict.fromkeys(FIELDS, 0) | dict(
    id="starter1", role="starter", commit=C, zip_sha256=Z, stage="D", rates="x1",
    seconds=600, wallet_before=1000, wallet_after=1025, adena_drop=30,
    purchases=8, fees=2, consumed_paid=4, party_transfers_in=5, kills=1)


class SessionTest(unittest.TestCase):
    def one(self, **updates):
        row = dict(ROW, **updates)
        return check({"schema": 1, "sessions": [row]}, C, Z)

    def test_income_vs_cash(self):
        r = self.one()["sessions"][0]
        self.assertEqual((r["cash_delta"], r["net_adena_per_hour"]), (25, 144))

    def test_missing_coverage_not_zero_farm(self):
        self.assertIsNone(self.one()["coverage"]["party"]["median_adena_per_hour"])

    def test_mismatch_refused(self):
        with self.assertRaisesRegex(ValueError, "wallet discrepancy"):
            self.one(wallet_after=1026)

    def test_repeat_candidate_refused(self):
        with self.assertRaisesRegex(ValueError, "different release"):
            self.one(zip_sha256="e" * 64)

    def test_not_x1(self):
        with self.assertRaisesRegex(ValueError, "D/x1"):
            self.one(rates="x3")

    def test_boolean_not_amount(self):
        with self.assertRaisesRegex(ValueError, "nonnegative integer"):
            self.one(kills=True)

    def test_duplicate_session_refused(self):
        with self.assertRaisesRegex(ValueError, "duplicate session ID"):
            check({"schema": 1, "sessions": [ROW, deepcopy(ROW)]}, C, Z)

    def test_negative_net_allowed(self):
        self.assertLess(self.one(consumed_paid=100)["sessions"][0]["net_adena_per_hour"], 0)

    def test_no_fake_measurements(self):
        with self.assertRaisesRegex(ValueError, "no measurements"):
            check({"schema": 1, "sessions": []}, C, Z)


if __name__ == "__main__":
    unittest.main()
