import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from check import GATES

SCRIPT = Path(__file__).with_name("check.py")
COMMIT = "a" * 40


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


class GateCLI(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.manifest = self.root / "manifest.json"
        self.archive = self.root / "build.zip"
        self.receipt = self.root / "receipt.json"
        self.logs = self.root / "logs"
        self.logs.mkdir()
        self.log = self.logs / "probe.txt"
        self.log.write_text("test-only result\n", encoding="utf-8")
        self.archive.write_bytes(b"synthetic archive bytes")
        self.put(self.manifest, {"schema": 1, "source_commit": COMMIT,
                 "archive": self.archive.name, "archive_sha256": digest(self.archive)})
        self.expect(0, "init")

    def put(self, path, value):
        path.write_text(json.dumps(value), encoding="utf-8")

    def invoke(self, command):
        return subprocess.run(
            [sys.executable, str(SCRIPT), command, "--expected-commit", COMMIT,
             "--manifest", str(self.manifest), "--archive", str(self.archive),
             "--receipt", str(self.receipt), "--evidence-dir", str(self.logs)],
            capture_output=True, text=True, timeout=15)

    def expect(self, code, command="check", detail=None):
        proc = self.invoke(command)
        self.assertEqual(proc.returncode, code, (proc.stdout, proc.stderr))
        if detail:
            self.assertIn(detail, proc.stdout + proc.stderr)
        return proc

    def fill(self):
        receipt = json.loads(self.receipt.read_text(encoding="utf-8"))
        for row in receipt["checks"].values():
            row.update(status="passed", summary="Synthetic pass",
                       evidence=[{"file": self.log.name, "sha256": digest(self.log)}])
        return receipt

    def row_change(self, **updates):
        receipt = self.fill()
        receipt["checks"]["windows_install"].update(updates)
        self.put(self.receipt, receipt)

    def test_initialized_receipt_holds(self):
        proc = self.expect(10)
        report = json.loads(proc.stdout)
        self.assertEqual(report["result"], "HOLD")
        self.assertEqual(report["checks"], dict.fromkeys(GATES, "pending"))

    def test_all_confirmed_ready_for_review(self):
        self.put(self.receipt, self.fill())
        self.expect(0, detail="READY_FOR_REVIEW")

    def test_recorded_failure_holds(self):
        self.row_change(status="failed")
        self.expect(10, detail='"windows_install": "failed"')

    def test_other_commit_rejected(self):
        self.row_change(source_commit="b" * 40)
        self.expect(2, detail="different commit or ZIP")

    def test_other_zip_rejected_for_one_check(self):
        self.row_change(archive_sha256="b" * 64)
        self.expect(2, detail="windows_install: evidence is from a different")

    def test_archive_modified(self):
        self.archive.write_bytes(b"changed")
        self.expect(2, detail="archive SHA-256 differs")

    def test_manifest_has_wrong_commit(self):
        data = json.loads(self.manifest.read_text())
        data["source_commit"] = "b" * 40
        self.put(self.manifest, data)
        self.expect(2, detail="differs from expected commit")

    def test_tampered_log(self):
        self.put(self.receipt, self.fill())
        self.log.write_text("changed")
        self.expect(2, detail="evidence SHA-256 differs")

    def test_proof_file_missing(self):
        self.put(self.receipt, self.fill())
        self.log.unlink()
        self.expect(2, detail="missing regular file")

    def test_no_proof(self):
        self.row_change(evidence=[])
        self.expect(2, detail="missing evidence files")

    def test_traversal_and_absolute_path_rejected(self):
        for name in ("../probe.txt", "/etc/passwd", "C:\\x", "NUL.txt"):
            with self.subTest(name=name):
                self.row_change(evidence=[{"file": name, "sha256": "a" * 64}])
                self.expect(2, detail="evidence path" if name.endswith("NUL.txt") else "relative path")

    def test_in_root_symlink_rejected(self):
        link = self.logs / "alias.txt"
        try:
            link.symlink_to(self.log)
        except (OSError, NotImplementedError):
            self.skipTest("symlinks not available on this runner")
        self.row_change(evidence=[{"file": link.name, "sha256": digest(self.log)}])
        self.expect(2, detail="must not use a symlink")

    def test_duplicate_json_key_rejected(self):
        self.receipt.write_text('{"schema": 1, "schema": 1, "checks": {}}')
        self.expect(2, detail="duplicate JSON key")

    def test_unknown_or_missing_check_rejected(self):
        receipt = self.fill()
        receipt["checks"].pop("windows_restore")
        receipt["checks"]["misspelled"] = {}
        self.put(self.receipt, receipt)
        self.expect(2, detail="exactly the required checks")

    def test_init_does_not_overwrite(self):
        before = self.receipt.read_bytes()
        self.expect(2, "init")
        self.assertEqual(self.receipt.read_bytes(), before)

    def test_empty_summary_rejected(self):
        self.row_change(summary=" \t")
        self.expect(2, detail="missing summary")


if __name__ == "__main__":
    unittest.main()
