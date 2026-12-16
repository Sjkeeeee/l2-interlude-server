#!/usr/bin/env python3
"""Send test records through a game log.cfg in an empty temporary directory."""

import argparse
from pathlib import Path
import subprocess
import tempfile


CHANNELS = ("chat", "gmaudit", "item", "audit", "enchant", "olympiad", "accounting")
ROOT_LOGGER = "org.l2jmobius.gameserver"
CORE_CFG = Path("L2J_Mobius_CT_0_Interlude/dist/game/log.cfg")
PROBE = Path(__file__).with_name("LoggingSmoke.java").resolve()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", type=Path, default=CORE_CFG)
    parser.add_argument("--java", default="java")
    parser.add_argument("--require-event-logs", action="store_true")
    args = parser.parse_args()
    config = args.config.resolve(strict=True)
    logger_names = (ROOT_LOGGER, *CHANNELS)

    with tempfile.TemporaryDirectory(prefix="l2dex-logging-") as directory:
        root = Path(directory)
        (root / "log").mkdir()
        run = subprocess.run(
            [args.java, str(PROBE), str(config), *logger_names],
            cwd=root, capture_output=True, timeout=30, check=False,
        )
        if run.returncode:
            print(run.stderr.decode(errors="replace").strip())
            return 1
        logs = {
            entry.name: entry.read_bytes()
            for entry in (root / "log").iterdir()
            if entry.is_file() and entry.suffix != ".lck"
        }

    def occurrences(logger):
        marker = f"L2DEX_LOG_QA_[{logger}]".encode()
        return [name for name, data in sorted(logs.items()) for _ in range(data.count(marker))]

    root_writes = occurrences(ROOT_LOGGER)
    root_ok = len(root_writes) == 1 and root_writes[0].startswith("java")
    events_ok = True
    for channel in CHANNELS:
        files = occurrences(channel)
        separated = len(files) == 1 and not files[0].startswith("java")
        events_ok = events_ok and separated
        print(f"{channel}: {', '.join(files) or 'MISSING'}")
    loading_error = any(
        message in run.stderr for message in (b"ClassNotFoundException", b"Can't load log handler")
    )
    print(f"root: {', '.join(root_writes) or 'MISSING'}")
    print(f"handler loading errors: {'yes' if loading_error else 'no'}")
    return int(loading_error or not root_ok or (args.require_event_logs and not events_ok))


if __name__ == "__main__":
    raise SystemExit(main())
