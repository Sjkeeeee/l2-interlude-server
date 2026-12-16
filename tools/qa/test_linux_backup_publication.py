"""Run with python3 -m unittest discover -s tools/qa -p test_linux_backup_publication.py."""

import gzip
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import unittest

SOURCE = Path(__file__).resolve().parents[2] / "windows-package" / "backup_db.sh"


@unittest.skipUnless(all(shutil.which(x) for x in ("bash", "flock", "gzip")), "needs Linux tools")
class LinuxBackupTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="l2dex backup ")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.backup = self.root / "backup folder"
        self.backup.mkdir()
        bin_dir = self.root / "bin"
        bin_dir.mkdir()
        self.env = {
            **os.environ,
            "BACKUP_DIR": str(self.backup),
            "PATH": f"{bin_dir}:{os.environ['PATH']}",
            "READY": str(self.root / "ready"),
            "RELEASE": str(self.root / "release"),
        }
        dump = bin_dir / "mariadb-dump"
        dump.write_text(
            "#!/bin/sh\n"
            "case \"$MODE\" in\n"
            "fail) echo partial; exit 1;;\n"
            "wait) echo partial; touch \"$READY\"; while [ ! -e \"$RELEASE\" ]; do sleep .1; done;;\n"
            "esac\n"
            "echo complete\n"
        )
        dump.chmod(0o700)

    def invoke(self, mode):
        return subprocess.run(
            ["bash", str(SOURCE)], env={**self.env, "MODE": mode},
            capture_output=True, timeout=10,
        )

    def committed(self):
        return sorted(self.backup.glob("l2jmobiusinterlude_*.sql.gz"))

    def seed(self, count):
        for day in range(1, count + 1):
            (self.backup / f"l2jmobiusinterlude_200001{day:02d}_000000.sql.gz").write_bytes(b"old")

    def test_partial_dump_failure_retains_all_copies(self):
        self.seed(8)
        prior = self.committed()
        result = self.invoke("fail")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(b"dump or compression", result.stderr)
        self.assertEqual(self.committed(), prior)
        self.assertTrue(all(path.read_bytes() == b"old" for path in prior))
        self.assertEqual(list(self.backup.glob(".l2backup.*")), [])

    def test_invalid_compressed_dump_is_not_published(self):
        self.seed(8)
        prior = self.committed()
        command = Path(self.env["PATH"].split(os.pathsep)[0]) / "gzip"
        real_gzip = shutil.which("gzip")
        command.write_text(
            "#!/bin/sh\n"
            f'if [ "$1" = -t ]; then exec "{real_gzip}" "$@"; fi\n'
            "cat >/dev/null\n"
            "echo not-gzip\n"
        )
        command.chmod(0o700)
        result = self.invoke("ok")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(b"compressed dump is incomplete", result.stderr)
        self.assertEqual(self.committed(), prior)
        self.assertEqual(list(self.backup.glob(".l2backup.*")), [])

    def test_success_rotates_only_named_backups(self):
        self.seed(7)
        other = self.backup / "manual.sql.gz"
        other.touch()
        result = self.invoke("ok")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(self.committed()), 7)
        self.assertEqual(gzip.decompress(self.committed()[-1].read_bytes()), b"complete\n")
        self.assertTrue(other.is_file())

    def test_parallel_dump_does_not_publish_partial_file(self):
        with subprocess.Popen(
            ["bash", str(SOURCE)], env={**self.env, "MODE": "wait"},
            stdout=subprocess.PIPE, stderr=subprocess.PIPE,
        ) as first:
            try:
                deadline = time.monotonic() + 5
                ready = self.root / "ready"
                while not ready.is_file() and first.poll() is None and time.monotonic() < deadline:
                    time.sleep(.025)
                self.assertTrue(ready.is_file(), "first dump did not start")
                self.assertEqual(self.committed(), [])
                competing = self.invoke("ok")
                self.assertNotEqual(competing.returncode, 0)
                self.assertIn(b"another backup", competing.stderr)
                self.assertEqual(self.committed(), [])
            finally:
                (self.root / "release").touch()
                _, error = first.communicate(timeout=10)
            self.assertEqual(first.returncode, 0, error)
        first_path, = self.committed()
        self.assertEqual(self.invoke("ok").returncode, 0)
        self.assertEqual(len(self.committed()), 2)
        self.assertTrue(first_path.is_file())
