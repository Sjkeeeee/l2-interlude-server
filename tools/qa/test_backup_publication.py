"""Exercise Windows package PowerShell backup logic with a fake dump on Linux.

Run from repository root with PowerShell 7 on PATH:
python3 -m unittest discover -s tools/qa -p test_backup_publication.py
"""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import unittest

SOURCE = Path(__file__).resolve().parents[2] / "windows-package" / "backup_db.ps1"
FAKE_DUMP = """#!/bin/sh
for arg in "$@"; do case "$arg" in --result-file=*) output=${arg#*=} ;; esac; done
test -n "$output" || exit 98
case "$DUMP_MODE" in
fail) printf 'unfinished' > "$output"; exit 1 ;;
empty) : > "$output"; exit 0 ;;
wait) printf 'unfinished' > "$output"; touch "$BACKUP_TEST_READY"
      while [ ! -e "$BACKUP_TEST_RELEASE" ]; do sleep 0.1; done ;;
esac
printf 'complete\n' > "$output"
"""


@unittest.skipUnless(os.name == "posix" and shutil.which("pwsh"), "requires POSIX and pwsh")
class BackupPublicationTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="l2dex backup 'qa' ")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        shutil.copyfile(SOURCE, self.root / SOURCE.name)
        dump = self.root / "runtime/mariadb/bin/mariadb-dump.exe"
        dump.parent.mkdir(parents=True)
        dump.write_text(FAKE_DUMP)
        dump.chmod(0o700)
        self.backup = self.root / "backup"
        self.backup.mkdir()
        self.command = ["pwsh", "-NoProfile", "-File", str(self.root / SOURCE.name)]
        self.release = self.root / "release"
        self.ready = self.root / "ready"

    def run_backup(self, mode):
        return subprocess.run(
            self.command, env={**os.environ, "DUMP_MODE": mode},
            capture_output=True, timeout=15, check=False,
        )

    def committed(self):
        return sorted(self.backup.glob("l2jmobiusinterlude_*.sql"))

    def test_failed_or_empty_dump_keeps_every_existing_backup(self):
        for day in range(1, 9):
            old = self.backup / f"l2jmobiusinterlude_200001{day:02d}_000000.sql"
            old.write_text("existing")
        previous = self.committed()
        for mode in ("fail", "empty"):
            with self.subTest(mode=mode):
                result = self.run_backup(mode)
                self.assertNotEqual(result.returncode, 0)
                expected = b"returned exit code" if mode == "fail" else b"returned an empty dump"
                self.assertIn(expected, result.stderr)
                self.assertEqual(self.committed(), previous)
                self.assertTrue(all(path.read_text() == "existing" for path in previous))
                self.assertEqual(list(self.backup.glob("*.partial")), [])

    def test_success_rotates_only_completed_dump_names(self):
        for day in range(1, 8):
            (self.backup / f"l2jmobiusinterlude_200001{day:02d}_000000.sql").touch()
        other = self.backup / "manual.sql"
        other.touch()
        partial = self.backup / "l2jmobiusinterlude_20000101_000000.sql.partial"
        partial.touch()
        result = self.run_backup("success")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(self.committed()), 7)
        self.assertEqual(self.committed()[-1].read_text(), "complete\n")
        self.assertTrue(other.exists() and partial.exists())

    def test_concurrent_backup_does_not_publish_or_overwrite(self):
        env = {
            **os.environ, "DUMP_MODE": "wait",
            "BACKUP_TEST_READY": str(self.ready), "BACKUP_TEST_RELEASE": str(self.release),
        }
        with subprocess.Popen(self.command, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as first:
            try:
                deadline = time.monotonic() + 10
                while not self.ready.exists() and first.poll() is None and time.monotonic() < deadline:
                    time.sleep(.05)
                self.assertTrue(self.ready.exists(), "first dump did not start")
                self.assertEqual(self.committed(), [])
                competing = self.run_backup("success")
                self.assertNotEqual(competing.returncode, 0)
                self.assertIn(b".backup.lock", competing.stderr)
                self.assertEqual(self.committed(), [])
            finally:
                self.release.touch()
                _, error = first.communicate(timeout=15)
            self.assertEqual(first.returncode, 0, error)
        first_path, = self.committed()
        second = self.run_backup("success")
        self.assertEqual(second.returncode, 0, second.stderr)
        self.assertEqual(len(self.committed()), 2)
        self.assertTrue(first_path.is_file())
        self.assertTrue(all(p.read_text() == "complete\n" for p in self.committed()))
