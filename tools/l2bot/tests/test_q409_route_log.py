"""Diagnostic output for an isolated Q409 smoke run."""
import importlib.util
import logging
from pathlib import Path
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "scripts" / "mobius_smoke.py"
SPEC = importlib.util.spec_from_file_location("mobius_smoke", SCRIPT)
smoke = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(smoke)


class Q409RouteLogTests(unittest.TestCase):
    def test_includes_only_approved_route_fields(self):
        record = logging.LogRecord("l2bot.ai", logging.INFO, "learner.py", 1, "learn_geo_no_path", (), None)
        record.__dict__.update({"from": "1,2,3", "to": "4,5,6", "payload": "NOT_FOR_OUTPUT"})
        self.assertTrue(smoke._route_event(record))
        self.assertEqual(smoke._RouteFormatter().format(record),
                         "learn_geo_no_path {'from': '1,2,3', 'to': '4,5,6'}")

    def test_rejects_dialog_and_other_loggers(self):
        for name, message in (("l2bot.ai", "gk_no_html"), ("l2bot.network", "learn_geo_no_path"),
                              ("l2bot.ai.quester", "learn_geo_no_path")):
            with self.subTest(name=name, message=message):
                record = logging.LogRecord(name, logging.INFO, "learner.py", 1, message, (), None)
                self.assertFalse(smoke._route_event(record))

    def test_route_debug_does_not_raise_verbosity_for_other_ai_loggers(self):
        for name, level, allowed in (("l2bot.ai", logging.WARNING, False),
                                     ("l2bot.ai.combat", logging.INFO, False),
                                     ("l2bot.ai.combat", logging.WARNING, True),
                                     ("l2bot.ai.quester", logging.INFO, True)):
            with self.subTest(name=name, level=level):
                record = logging.LogRecord(name, level, "", 1, "message", (), None)
                self.assertEqual(smoke._normal_smoke_log(record, logging.WARNING), allowed)
