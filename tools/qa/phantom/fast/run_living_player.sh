#!/usr/bin/env bash
# LivingPlayerLive runner. Run it from the game directory of a QA COPY (the folder that holds config/ and libs/),
# never from the live server. Usage: run_living_player.sh [phantoms] [minutes] [--accel RATE]
set -euo pipefail
QA_DIR="${QA_DIR:-$PWD}"
REPO="${REPO:-/workspace/l2-craft-economy}"
JDK="${JDK:-/workspace/l2-interlude-setup/tools/jdk-27.0.1.1+4}"
N="${1:-6}"; MIN="${2:-60}"; ACCEL=0
if [ "${3:-}" = "--accel" ]; then ACCEL="${4:-5}"; fi
cd "$QA_DIR"
case "$QA_DIR" in
  *l2-full-qa*|*l2-lv1-qa*) echo "Refusing: $QA_DIR is a QA stand that may be running a live check. Use a separate copy."; exit 2;;
esac
if ss -ltn 2>/dev/null | grep -q ':7777 '; then echo "Warning: something listens on 7777 (a GameServer?). Run one GameServer at a time."; fi
OUT="$QA_DIR/living_player_harness"
mkdir -p "$OUT"
CP="$QA_DIR/libs/GameServer.jar:$QA_DIR/libs/*"
"$JDK/bin/javac" -nowarn -encoding UTF-8 -cp "$CP" -d "$OUT" "$REPO/tools/qa/phantom/fast/PhantomLiveMonitor.java" "$REPO/tools/qa/phantom/fast/LivingPlayerLive.java"
CFG="$REPO/tools/qa/phantom/fast/living_player.properties"
echo "Starting LivingPlayerLive phantoms=$N minutes=$MIN accel=$ACCEL (log: $QA_DIR/living_player.log)"
exec "$JDK/bin/java" -Dfile.encoding=UTF-8 -Dliving.count="$N" -Dliving.minutes="$MIN" -Dliving.accel="$ACCEL" -Dliving.config="$CFG" \
  -cp "$CP:$OUT" LivingPlayerLive
