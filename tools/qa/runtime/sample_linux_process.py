"""Sample CPU, RSS and threads for one local Linux process; no JVM attachment."""
import argparse
import csv
import os
from pathlib import Path
import sys
import time


def counters(pid):
    proc = Path("/proc") / str(pid)
    raw = (proc / "stat").read_text(encoding="utf-8")
    fields = raw.rsplit(") ", 1)[1].split()
    if fields[0] == "Z":
        raise ProcessLookupError(pid)
    ticks = int(fields[11]) + int(fields[12])
    threads, started = int(fields[17]), int(fields[19])
    resident_pages = int(fields[21])
    return ticks, threads, started, resident_pages


def sample(pid, duration, interval, stream):
    writer = csv.writer(stream, lineterminator="\n")
    hz = os.sysconf("SC_CLK_TCK")
    page = os.sysconf("SC_PAGE_SIZE")
    previous, _, started, _ = counters(pid)
    start = previous_time = time.monotonic()
    writer.writerow(("elapsed_s", "cpu_pct_one_core", "rss_mib", "threads"))
    while previous_time < start + duration:
        time.sleep(min(interval, start + duration - previous_time))
        now = time.monotonic()
        ticks, threads, identity, resident = counters(pid)
        if identity != started:
            raise ProcessLookupError("PID was reused")
        cpu = (ticks - previous) / hz / (now - previous_time) * 100
        writer.writerow((f"{now-start:.3f}", f"{cpu:.2f}", f"{resident*page/1048576:.2f}", threads))
        stream.flush()
        previous, previous_time = ticks, now


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--pid", type=int, required=True)
    parser.add_argument("--seconds", type=int, default=30)
    parser.add_argument("--interval", type=float, default=2)
    args = parser.parse_args()
    if not sys.platform.startswith("linux") or not 1 <= args.seconds <= 86400 or not 0.1 <= args.interval <= args.seconds or args.pid <= 0:
        parser.error("Linux, a positive PID, and a valid sampling window are required")
    try:
        sample(args.pid, args.seconds, args.interval, sys.stdout)
    except (OSError, ValueError, IndexError) as error:
        print(f"Sampling stopped: {error}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
