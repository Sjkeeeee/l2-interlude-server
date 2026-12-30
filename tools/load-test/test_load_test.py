from datetime import datetime, timezone
from types import SimpleNamespace
import unittest

from load_test import profile_metrics, stats, verified_jvm, verify_redirect


class LoadContractTest(unittest.TestCase):
    def test_matches_the_explicitly_marked_jvm_and_ports(self):
        props = (
            "sun.java.command=..\\libs\\GameServer.jar\n"
            "l2dex.loadTestId=fixture-identifier\n"
            "l2dex.loadPorts=42106,47777\n"
        )
        self.assertTrue(verified_jvm(props, "GameServer.jar", "fixture-identifier", "42106,47777"))
        self.assertFalse(verified_jvm(props, "LoginServer.jar", "fixture-identifier", "42106,47777"))
        self.assertFalse(verified_jvm(props, "GameServer.jar", "other", "42106,47777"))
        self.assertFalse(verified_jvm(props, "GameServer.jar", "fixture-identifier", "2106,7777"))

    def test_game_session_is_bound_to_one_loopback_endpoint(self):
        session = SimpleNamespace(game_host="127.0.0.1", game_port=47777, server_id=1)
        verify_redirect(session, 47777, 1)
        for host, port, sid in (("192.0.2.1", 47777, 1), ("127.0.0.1", 7777, 1), ("127.0.0.1", 47777, 2)):
            with self.assertRaises(ValueError):
                verify_redirect(SimpleNamespace(game_host=host, game_port=port, server_id=sid), 47777, 1)

    def test_only_samples_in_the_measurement_window_count(self):
        begin = datetime(2026, 12, 31, tzinfo=timezone.utc)
        end = begin.replace(second=10)
        def event(kind, second, **values):
            return {"type": kind, "values": {"startTime": begin.replace(second=second).isoformat(), **values}}
        data = profile_metrics([
            event("l2dex.GameTimeTick", 1, duration="PT0.003S", intervalNanos=101_000_000),
            event("l2dex.GameTimeTick", 12, duration="PT30S", intervalNanos=100_000_000),
            event("l2dex.LoadHeap", 2, used=1_048_576, committed=2_097_152),
            event("jdk.GarbageCollection", 3, sumOfPauses="PT0.007S"),
        ], begin, end)
        self.assertEqual(data["tick_work_ms"]["p95"], 3)
        self.assertEqual(data["tick_interval_ms"]["max"], 101)
        self.assertEqual(data["heap_used_mib"]["max"], 1)
        self.assertEqual(data["gc_pause_total_ms"], 7)
        self.assertEqual(stats([1, 3, 4, 100])["median"], 3.5)
        self.assertIsNone(stats([]))


if __name__ == "__main__":
    unittest.main()
