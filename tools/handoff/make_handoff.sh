#!/usr/bin/env bash
# Builds grok-handoff-YYYYMMDD-HHMM.zip in the repo root with all codex/* work.
# Usage (from anywhere):  bash tools/handoff/make_handoff.sh
# Zip contents:
#   codex-branches.bundle  git bundle of all codex/* branches (local + origin/) relative to origin/main
#   patches/               format-patch series per branch (always added; used if bundle is not possible)
#   HANDOFF.md             description filled in by Codex before running this script
#   commits.txt            git log --oneline origin/main..<branch> per branch
#   diffstat.txt           git diff --stat origin/main...<branch> per branch
set -u

ROOT="$(git rev-parse --show-toplevel 2>/dev/null)" || { echo "ERROR: not inside a git repository."; exit 1; }
cd "$ROOT"

BASE=origin/main
if ! git rev-parse -q --verify "$BASE" >/dev/null; then
  if git rev-parse -q --verify main >/dev/null; then BASE=main; echo "WARNING: origin/main not found, using local main.";
  else echo "ERROR: neither origin/main nor main exists. Run: git fetch origin"; exit 1; fi
fi
git fetch -q origin 2>/dev/null || true

if [ ! -s HANDOFF.md ]; then
  echo "ERROR: HANDOFF.md is missing or empty in the repo root."
  echo "Fill HANDOFF.md first (per item: what changed, files, how tested, unfinished, risks), then run again."
  exit 1
fi

# Collect codex branches: local refs/heads/codex/* and remote refs/remotes/origin/codex/*.
declare -A TIPS=()
while read -r ref; do
  [ -z "$ref" ] && continue
  name="${ref#refs/heads/}"; name="${name#refs/remotes/origin/}"
  key="${name//\//__}"
  TIPS["$key"]="${TIPS[$key]:-} $ref"
done < <(git for-each-ref --format='%(refname)' 'refs/heads/codex/*' 'refs/remotes/origin/codex/*')

if [ ${#TIPS[@]} -eq 0 ]; then
  echo "ERROR: no codex/* branches found (local or origin/codex/*). Nothing to hand off."
  exit 1
fi

STAMP="$(date +%Y%m%d-%H%M)"
OUT="$ROOT/grok-handoff-$STAMP.zip"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/patches"

REVS=()
: > "$TMP/commits.txt"
: > "$TMP/diffstat.txt"
for key in $(printf '%s\n' "${!TIPS[@]}" | sort); do
  # pick the tip with the newest commit if local and remote differ
  best=""; besttime=0
  for r in ${TIPS[$key]}; do
    t=$(git log -1 --format=%ct "$r")
    if [ "$t" -gt "$besttime" ]; then besttime=$t; best=$r; fi
  done
  ahead=$(git rev-list --count "$BASE..$best")
  label="${key//__//}"
  if [ "$ahead" -eq 0 ]; then
    echo "skip $label (no commits ahead of $BASE)"
    continue
  fi
  echo "branch $label: $ahead commit(s) ahead of $BASE"
  REVS+=("$best")
  { echo "=== $label ($best) ==="; git log --oneline "$BASE..$best"; echo; } >> "$TMP/commits.txt"
  { echo "=== $label ($best) ==="; git diff --stat "$BASE...$best"; echo; } >> "$TMP/diffstat.txt"
  mkdir -p "$TMP/patches/$key"
  git format-patch -q -o "$TMP/patches/$key" "$BASE..$best" >/dev/null
done

if [ ${#REVS[@]} -eq 0 ]; then
  echo "ERROR: codex/* branches exist but none has commits ahead of $BASE."
  exit 1
fi

if git bundle create -q "$TMP/codex-branches.bundle" "${REVS[@]}" --not "$BASE" 2>/dev/null; then
  git bundle verify -q "$TMP/codex-branches.bundle" >/dev/null 2>&1 && echo "bundle: codex-branches.bundle created (verified)" || echo "bundle: codex-branches.bundle created"
else
  rm -f "$TMP/codex-branches.bundle"
  echo "bundle: not possible here, the patches/ folder is the fallback"
fi

cp HANDOFF.md "$TMP/HANDOFF.md"
{
  echo "Grok handoff built $(date '+%Y-%m-%d %H:%M %Z')"
  echo "Base: $BASE = $(git rev-parse --short "$BASE")"
  echo
  echo "Apply on the Grok side:"
  echo "  git bundle verify codex-branches.bundle"
  echo "  git bundle list-heads codex-branches.bundle"
  echo "  git fetch codex-branches.bundle 'refs/heads/codex/*:refs/remotes/codex/*'"
  echo "  (fallback) git am patches/<branch>/*.patch   on a new branch from $BASE"
} > "$TMP/README_HANDOFF.txt"

rm -f "$OUT"
if command -v zip >/dev/null 2>&1; then
  (cd "$TMP" && zip -qr "$OUT" .)
elif command -v python3 >/dev/null 2>&1; then
  python3 - "$TMP" "$OUT" <<'PY'
import os, sys, zipfile
src, out = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for d, _, files in os.walk(src):
        for f in files:
            p = os.path.join(d, f)
            z.write(p, os.path.relpath(p, src))
PY
else
  echo "ERROR: neither zip nor python3 found to create the archive."
  exit 1
fi

echo
echo "Created: $OUT"
if command -v unzip >/dev/null 2>&1; then unzip -l "$OUT"; else python3 -m zipfile -l "$OUT"; fi
