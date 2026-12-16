"""Check normal test-stand inventory operations against a recorded expectation."""
import argparse
from collections import Counter
import json
from pathlib import Path
import sys


BUCKET = {"owner", "container", "item_id", "enchant"}


def fields(row, expected):
    if not isinstance(row, dict) or set(row) != expected:
        raise ValueError(f"expected exactly these fields: {', '.join(sorted(expected))}")


def integer(value, minimum):
    if type(value) is not int or value < minimum:
        raise ValueError(f"expected integer >= {minimum}")
    return value


def bucket(row):
    for key in ("owner", "container"):
        if not isinstance(row[key], str) or not row[key].strip():
            raise ValueError(f"{key} must be a non-empty label")
    return (row["owner"], row["container"], integer(row["item_id"], 1), integer(row["enchant"], 0))


def snapshot(rows):
    if not isinstance(rows, list):
        raise ValueError("snapshot must be a list")
    objects, totals = {}, Counter()
    for row in rows:
        fields(row, BUCKET | {"object_id", "count"})
        object_id = integer(row["object_id"], 1)
        if object_id in objects:
            raise ValueError("duplicate object_id in snapshot")
        key, count = bucket(row), integer(row["count"], 1)
        objects[object_id] = (key, count)
        totals[key] += count
    return objects, totals


def check(document):
    fields(document, {"outcome", "before", "after", "expected_deltas"})
    outcome = document["outcome"]
    if outcome not in ("applied", "rejected"):
        raise ValueError("outcome must be applied or rejected")
    before, before_totals = snapshot(document["before"])
    after, after_totals = snapshot(document["after"])
    rows = document["expected_deltas"]
    if not isinstance(rows, list):
        raise ValueError("expected_deltas must be a list")

    if outcome == "rejected":
        if rows:
            raise ValueError("rejected operation must have no expected deltas")
        return [] if before == after else ["rejected operation changed inventory"]

    expected = {}
    for row in rows:
        fields(row, BUCKET | {"delta"})
        key, delta = bucket(row), row["delta"]
        if key in expected or type(delta) is not int or delta == 0:
            raise ValueError("expected deltas must be unique, nonzero integers")
        expected[key] = delta

    problems = []
    for key in sorted(before_totals.keys() | after_totals.keys() | expected.keys()):
        actual = after_totals[key] - before_totals[key]
        target = expected.get(key, 0)
        if actual != target:
            owner, container, item_id, enchant = key
            problems.append(
                f"{owner}/{container}, item {item_id}+{enchant}: expected {target:+}, observed {actual:+}"
            )
    return problems


def unique_keys(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("duplicate key in JSON")
        result[key] = value
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("fixture", type=Path)
    args = parser.parse_args()
    try:
        with args.fixture.open(encoding="utf-8") as file:
            problems = check(json.load(file, object_pairs_hook=unique_keys))
    except (OSError, ValueError) as error:
        print(f"Invalid fixture: {error}", file=sys.stderr)
        return 2
    if problems:
        print("\n".join(problems), file=sys.stderr)
        return 1
    print("Inventory matches expectation.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
