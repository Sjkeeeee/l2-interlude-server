#!/usr/bin/env python3
"""Verify x1 player cash sheets and summarize actual measured results."""
import argparse
import json
import re
import statistics
import sys
from pathlib import Path

ROLES = {"starter", "spoil", "party"}
FIELDS = ("seconds", "wallet_before", "wallet_after", "adena_drop", "sales",
          "rewards", "purchases", "fees", "party_transfers_in", "party_transfers_out",
          "consumed_paid", "kills", "varnish")
MAX_FILE = 2_000_000


def unique_keys(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"duplicate JSON key {key}")
        result[key] = value
    return result


def nonnegative_int(row, field):
    value = row.get(field)
    if type(value) is not int or value < 0:
        raise ValueError(f"{field} must be a nonnegative integer")
    return value


def check(data, expected_commit, expected_zip):
    if not re.fullmatch(r"[a-f0-9]{40}", expected_commit):
        raise ValueError("expected SHA must name a full commit")
    if not re.fullmatch(r"[a-f0-9]{64}", expected_zip):
        raise ValueError("expected ZIP SHA-256 must be 64 lowercase hex characters")
    if not isinstance(data, dict) or type(data.get("schema")) is not int or data["schema"] != 1:
        raise ValueError("invalid input schema")
    sessions = data.get("sessions")
    if not isinstance(sessions, list) or not sessions:
        raise ValueError("no measurements recorded")
    seen, groups, rows = set(), {role: [] for role in ROLES}, []
    for row in sessions:
        if not isinstance(row, dict):
            raise ValueError("expected session object")
        label = row.get("id")
        if not isinstance(label, str) or not re.fullmatch(r"[a-zA-Z0-9_-]{1,32}", label) or label in seen:
            raise ValueError("missing, unsafe, or duplicate session ID")
        seen.add(label)
        try:
            if row.get("commit") != expected_commit or row.get("zip_sha256") != expected_zip:
                raise ValueError("different release candidate")
            if row.get("stage") != "D" or row.get("rates") != "x1":
                raise ValueError("expected D/x1")
            role = row.get("role")
            if not isinstance(role, str) or role not in ROLES:
                raise ValueError("unknown role")
            n = {key: nonnegative_int(row, key) for key in FIELDS}
            if not 60 <= n["seconds"] <= 86400:
                raise ValueError("session duration must be 60–86400 seconds")
            income = n["adena_drop"] + n["sales"] + n["rewards"]
            personal = income - n["purchases"] - n["fees"]
            transfers = n["party_transfers_in"] - n["party_transfers_out"]
            cash = n["wallet_after"] - n["wallet_before"]
            if cash != personal + transfers:
                raise ValueError(f"wallet discrepancy: observed {cash}, expected {personal + transfers}")
            net = income - n["consumed_paid"] - n["fees"]
            per_hour = round(net * 3600 / n["seconds"], 2)
            groups[role].append(per_hour)
            rows.append({"id": label, "role": role, "net_adena_per_hour": per_hour,
                         "cash_delta": cash, "kills": n["kills"], "varnish": n["varnish"]})
        except (ValueError, OverflowError) as error:
            raise ValueError(f"{label}: {error}") from error
    coverage = {role: {"sessions": len(values),
                       "median_adena_per_hour": statistics.median(values) if values else None}
                for role, values in sorted(groups.items())}
    return {"status": "ACCOUNTING_MATCHED", "coverage": coverage, "sessions": rows,
            "note": "The worksheet does not prove sessions were run by humans, or whether the economy is balanced."}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--zip-sha256", required=True)
    parser.add_argument("input", type=Path)
    args = parser.parse_args()
    try:
        with args.input.open("rb") as stream:
            raw = stream.read(MAX_FILE + 1)
        if len(raw) > MAX_FILE:
            raise ValueError("input too large")
        data = json.loads(raw, object_pairs_hook=unique_keys)
        print(json.dumps(check(data, args.commit, args.zip_sha256), indent=2))
    except (ValueError, OSError, RecursionError) as error:
        print(f"INVALID: {error}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
