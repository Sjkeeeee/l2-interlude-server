#!/usr/bin/env python3
"""Pair and score consenting L2Dex participants; never reads clips or contacts people."""
import argparse
import csv
import json
from pathlib import Path
import random
import re

PASSES = (1, 5, 15, 30)
EXAMPLES = {"human", "phantom"}
ANSWERS = EXAMPLES | {"unsure"}
ANON = re.compile(r"[A-Za-z0-9][A-Za-z0-9_-]{0,47}")
CONTEXT = ("class_id", "level", "stage", "gear_band", "buff_profile", "scenario")
PACK_FIELDS = ("clip", "checkpoint_min", "scenario")
ANSWER_FIELDS = ("rater_code", "clip", "checkpoint_min", "guess", "reason")


def read_csv(path):
    with open(path, newline="", encoding="utf-8-sig") as file:
        return list(csv.DictReader(file))


def write_new_csv(path, fields, rows):
    with path.open("x", encoding="utf-8", newline="") as file:
        writer = csv.DictWriter(file, fieldnames=fields, extrasaction="ignore")
        writer.writeheader()
        writer.writerows(rows)


def code(value, name):
    if not ANON.fullmatch(value or ""):
        raise ValueError(f"{name}: use a short pseudonymous code, not a name or path")
    return value


def prepare(manifest, seed):
    if not manifest:
        raise ValueError("the organizer manifest is empty")
    pairs, refs = {}, set()
    for row in manifest:
        pair = code(row["pair"], "pair")
        reference = code(row["media_ref"], "media_ref")
        if reference in refs:
            raise ValueError("media_ref must be unique")
        refs.add(reference)
        kind = row["kind"]
        if kind not in EXAMPLES or row["consent"] != "yes" or row["masked"] != "yes":
            raise ValueError("every clip needs kind, explicit consent and masking marked yes")
        if int(row["minutes_captured"]) < PASSES[-1]:
            raise ValueError("each recording needs at least 30 minutes")
        group = pairs.setdefault(pair, {})
        if kind in group:
            raise ValueError("exactly one human and one phantom per pair")
        group[kind] = row
    key, packs = [], []
    rng = random.Random(seed)
    index = 0
    for checkpoint in PASSES:
        rows = []
        for same in pairs.values():
            if same.keys() != EXAMPLES or any(same["human"][k] != same["phantom"][k] for k in CONTEXT):
                raise ValueError("pair does not match class, level, stage, equipment, buffs and scenario")
            for row in same.values():
                code(row["scenario"], "scenario")
                rows.append(row)
        rng.shuffle(rows)
        for row in rows:
            index += 1
            clip = f"C{index:04d}"
            public_row = {"clip": clip, "checkpoint_min": checkpoint, "scenario": row["scenario"]}
            packs.append(public_row)
            key.append(dict(public_row, kind=row["kind"], pair=row["pair"], media_ref=row["media_ref"]))
    return key, packs


def score(key, ballots):
    expected = {}
    seen = set()
    result = {str(n): {
        "phantom_called_phantom": 0, "human_called_phantom": 0,
        "phantom_called_human": 0, "human_called_human": 0,
        "unsure_human": 0, "unsure_phantom": 0,
        "unique_raters": 0, "clips_with_ratings": 0, "clips_planned": 0,
        "one_sided_pairs": 0
    } for n in PASSES}
    for row in key:
        clip, point, kind = row["clip"], str(row["checkpoint_min"]), row["kind"]
        if clip in expected or point not in result or kind not in EXAMPLES:
            raise ValueError("invalid or duplicate organizer clip")
        expected[clip] = (point, kind, row["pair"])
        result[point]["clips_planned"] += 1
    if not expected:
        raise ValueError("empty organizer key")
    raters = {str(n): set() for n in PASSES}
    rated_clips = {str(n): set() for n in PASSES}
    rates_per_pair = {}
    for row in ballots:
        rater = code(row["rater_code"], "rater_code")
        clip, guess = row["clip"], row["guess"]
        if clip not in expected or guess not in ANSWERS or (rater, clip) in seen:
            raise ValueError("unknown clip, invalid guess or duplicate rater/clip")
        seen.add((rater, clip))
        point, kind, pair = expected[clip]
        if str(row["checkpoint_min"]) != point:
            raise ValueError("checkpoint disagrees with the organizer key")
        raters[point].add(rater)
        rated_clips[point].add(clip)
        rates_per_pair.setdefault((point, pair), set()).add(kind)
        tag = f"unsure_{kind}" if guess == "unsure" else f"{kind}_called_{guess}"
        result[point][tag] += 1
    for point in result:
        result[point]["unique_raters"] = len(raters[point])
        result[point]["clips_with_ratings"] = len(rated_clips[point])
        result[point]["one_sided_pairs"] = sum(
            len(kinds) == 1 for (duration, _), kinds in rates_per_pair.items() if duration == point
        )
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    pack = commands.add_parser("prepare")
    pack.add_argument("manifest")
    pack.add_argument("output")
    pack.add_argument("--private-seed", type=int, required=True)
    report = commands.add_parser("score")
    report.add_argument("organizer_key")
    report.add_argument("ballots")
    args = parser.parse_args()
    try:
        if args.command == "prepare":
            key, task = prepare(read_csv(args.manifest), args.private_seed)
            private = Path(args.output) / "organizer-only"
            public = Path(args.output) / "for-reviewers"
            private.mkdir(parents=True, exist_ok=True)
            public.mkdir(parents=True, exist_ok=True)
            write_new_csv(private / "key.csv", PACK_FIELDS + ("kind", "pair", "media_ref"), key)
            write_new_csv(public / "clips.csv", PACK_FIELDS, task)
            write_new_csv(public / "ballots.csv", ANSWER_FIELDS, [])
        else:
            print(json.dumps(score(read_csv(args.organizer_key), read_csv(args.ballots)), indent=2))
    except (ValueError, KeyError, OSError) as exc:
        parser.exit(2, f"{exc}\n")


if __name__ == "__main__":
    main()
