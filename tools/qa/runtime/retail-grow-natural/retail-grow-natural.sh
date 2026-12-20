#!/usr/bin/env bash
# Boot a disposable, loopback-only server pair and collect NPC effect/packet observations.
set -euo pipefail
umask 077
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_OS:-} == Linux ]]
archive=$(realpath "${1:?pass preflight-verified server ZIP}")
expected_commit=${2:?pass expected ZIP source commit}
source_repo=$(realpath "${3:?pass source checkout}")
seconds=${NAT_WINDOW_SECONDS:-120}
cohort=${NAT_COHORT:-20554,22009,21261}
geo_mode=${NAT_GEO_MODE:-required}
focus=${NAT_FOCUS:-standard}
coords=(70400 100300 -3514 71640 99100)
tile_name=22_21.l2j
if [[ "$focus" == ol_mahum ]]; then
  [[ "$cohort" == 21261 && "$geo_mode" == required ]] || { echo 'Ol Mahum requires NAT_COHORT=21261 and geodata' >&2; exit 2; }
  coords=("${NAT_FOCUS_X:-90750}" "${NAT_FOCUS_Y:--19250}" "${NAT_FOCUS_Z:--1974}" 0 0)
  for n in "${coords[@]}"; do [[ $n =~ ^-?[0-9]{1,6}$ ]] || exit 2; done
  tile_name=22_17.l2j
elif [[ "$focus" != standard ]]; then
  exit 2
fi
[[ "$seconds" =~ ^[0-9]{3}$ && "$cohort" =~ ^[0-9]{5}(,[0-9]{5}){0,7}$ ]]
((10#$seconds >= 120 && 10#$seconds <= 300))
[[ "$geo_mode" == required || "$geo_mode" == no-geo-smoke ]]
report=$(realpath -m "${4:?pass output file}")
[[ "$expected_commit" =~ ^[0-9a-f]{40}$ ]]
git -C "$source_repo" cat-file -e "$expected_commit^{commit}"
script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
readonly schema=l2dex_test_retail_natural
work=$(mktemp -d)
container="l2dex-retail-natural-$RANDOM-$$"
ls_pid= gs_pid= launched=no

stop_pid() {
  local pid=$1
  [[ -n "$pid" ]] || return 0
  kill -TERM "$pid" 2>/dev/null || true
  for _ in {1..100}; do
    if ! kill -0 "$pid" 2>/dev/null; then
      wait "$pid" 2>/dev/null || true
      return 0
    fi
    sleep .2
  done
  kill -KILL "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
  return 1
}
clean() {
  code=$?
  trap - EXIT
  stop_pid "$gs_pid" || code=1
  stop_pid "$ls_pid" || code=1
  if [[ "$launched" == yes ]]; then docker rm -fv "$container" >/dev/null 2>&1 || code=1; fi
  if (( code != 0 )); then
    for log in "$work"/login.log "$work"/game.log; do
      if [[ -f "$log" ]]; then tail -45 "$log" >&2; fi
    done
  fi
  rm -rf -- "$work"
  exit "$code"
}
trap clean EXIT
mkdir -p "$(dirname "$report")"
readonly server="$work/server"
python3 - "$archive" "$expected_commit" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as z:
    v=z.read("VERSIONS.txt").decode("utf-8-sig").splitlines()
    assert f"Source commit : {sys.argv[2]}" in v, v[:8]
PY
git -C "$source_repo" show "$expected_commit:tools/ci/check_windows_release.py" > "$work/preflight.py"
python3 "$work/preflight.py" "$archive"
unzip -q "$archive" -d "$server"
readonly app=L2J_Mobius_CT_0_Interlude
git -C "$source_repo" archive "$expected_commit" "$app/java" | tar -xf - -C "$work"
python3 "$script_dir/prepare_overlay.py" "$work/$app/java" "$work/overlay"
find "$work/overlay" -type f -name '*.java' -print > "$work/overlay.files"
geo_tile="$server/game/data/geodata/$tile_name"
geo_digest=none
if [[ -n ${NAT_GEO_TILE:-} ]]; then
  [[ "$geo_mode" == required && ${NAT_GEO_SHA256:-} =~ ^[0-9a-f]{64}$ ]]
  [[ $(sha256sum "$NAT_GEO_TILE" | cut -d ' ' -f1) == "$NAT_GEO_SHA256" ]]
  cp -- "$NAT_GEO_TILE" "$geo_tile"
fi
if [[ -s "$geo_tile" ]]; then
  geo_digest=$(sha256sum "$geo_tile" | cut -d ' ' -f1)
elif [[ "$geo_mode" == required ]]; then
  echo "Missing $tile_name; supply approved NAT_GEO_TILE and SHA-256." >&2
  exit 1
fi
if [[ "$focus" == ol_mahum ]]; then
  [[ "$geo_digest" == b5bf773f441480ddb74d9cfdaeb73327e791f816ed2d51f00623fcd1f4892d7c ]]
  [[ $(stat -c%s "$geo_tile") == 6619788 ]]
fi

docker run -d --rm --name "$container" --publish 127.0.0.1::3306 \
  -e MARIADB_ALLOW_EMPTY_ROOT_PASSWORD=1 -e MARIADB_ROOT_HOST=% \
  mariadb:11.8.9@sha256:e1d5495f445654134f226f55a41ce0da227116f6f27f283101f405c794d841fc >/dev/null
launched=yes
db_port=$(docker port "$container" 3306/tcp | sed -n 's/^127[.]0[.]0[.]1:\([0-9][0-9]*\)$/\1/p')
[[ $db_port =~ ^[0-9]+$ ]]
sql=(docker exec -i "$container" mariadb --protocol=tcp -h127.0.0.1 -uroot --skip-ssl -NB)
dump=(docker exec "$container" mariadb-dump --protocol=tcp -h127.0.0.1 -uroot --skip-ssl --skip-comments --skip-dump-date --order-by-primary "$schema")
ready=no
for _ in $(seq 1 90); do
  if "${sql[@]}" -e 'SELECT 1' >/dev/null 2>&1; then ready=yes; break; fi
  sleep 1
done
[[ "$ready" == yes ]]
"${sql[@]}" -e "CREATE DATABASE $schema CHARACTER SET utf8mb4"
for f in "$server"/db_installer/sql/{login,game}/*.sql; do
  "${sql[@]}" "$schema" < "$f" || { echo "SQL import failed: ${f##*/}" >&2; exit 1; }
done
[[ "$("${sql[@]}" "$schema" -e 'SELECT (SELECT COUNT(*) FROM accounts),(SELECT COUNT(*) FROM characters)')" == $'0\t0' ]]
"${dump[@]}" > "$work/pre.sql"
test -s "$work/pre.sql"

python3 - "$server" "$db_port" "$schema" <<'PY'
from pathlib import Path
import re, socket, sys
root, db, schema = Path(sys.argv[1]), sys.argv[2], sys.argv[3]
with socket.socket() as a, socket.socket() as b, socket.socket() as c:
    for s in (a, b, c):
        s.bind(("127.0.0.1", 0))
    lp, gp, bridge = (s.getsockname()[1] for s in (a,b,c))
def patch(relpath, values):
    f = root / relpath
    s = f.read_text()
    for k, v in values.items():
        s, n = re.subn(rf"(?m)^{k}[ \t]*=[ \t]*[^\n]*$", lambda _: f"{k} = {v}", s)
        if n != 1:
            raise SystemExit(f"Expected one field: {relpath} {k}")
    f.write_text(s)
def expect(relpath, values):
    ini = (root / relpath).read_text()
    for k, v in values.items():
        found = [m.strip() for m in re.findall(rf"(?m)^{k}[ \t]*=([^\n]*)$", ini)]
        if found != [v]:
            raise SystemExit(f"Control mismatch: {relpath} {k} {found!r}")
expect("game/config/Rates.ini", {k:"1" for k in (
    "RateXp","RateSp","RateQuestRewardXP","RateQuestRewardSP","RateQuestRewardAdena","RateQuestReward",
    "RateQuestRewardPotion","RateQuestRewardScroll","RateQuestRewardRecipe","RateQuestRewardMaterial")})
expect("game/config/Custom/ServerStage.ini", {"StartStage":"D"})
expect("game/config/Custom/Phantom.ini", {"Enabled":"False", "GrokApiKey":""})
expect("game/config/General.ini", {"GridsAlwaysOn":"False"})
for app in ("login", "game"):
    patch(f"{app}/config/Database.ini", dict(URL=f"jdbc:mysql://127.0.0.1:{db}/{schema}", Login="root", Password=""))
patch("login/config/Server.ini", dict(LoginserverHostname="127.0.0.1", LoginserverPort=lp, LoginHostname="127.0.0.1", LoginPort=bridge))
patch("game/config/Server.ini", dict(GameserverHostname="127.0.0.1", GameserverPort=gp, LoginHost="127.0.0.1", LoginPort=bridge))
patch("game/config/Development.ini", dict(NoSpawns="True"))
PY
wait_log() {
  local pid=$1 log=$2 text=$3
  for _ in $(seq 1 180); do
    if grep -Fq "$text" "$log"; then return 0; fi
    if grep -Fq 'RETAIL_GROW_FIXTURE_ERROR' "$log"; then return 1; fi
    kill -0 "$pid" || return 1
    sleep 1
  done
  return 1
}
javac --release 27 -cp "$server/libs/*" -d "$work/classes" @"$work/overlay.files" \
  "$script_dir/RetailGrowTrace.java" "$script_dir/RetailGrowNatural.java"
(cd "$server/login" && exec java -XX:ActiveProcessorCount=2 -Xms128m -Xmx384m -jar ../libs/LoginServer.jar) > "$work/login.log" 2>&1 &
ls_pid=$!
wait_log "$ls_pid" "$work/login.log" 'Login client listener started'
IFS=, read -ra ids <<< "$cohort"
windows=0
for id in "${ids[@]}"; do if [[ "$id" == 21261 ]]; then ((windows+=2)); else ((windows+=4)); fi; done
[[ "$focus" != ol_mahum ]] || windows=1
runtime_limit=$(( windows * 10#$seconds + 240 ))
((runtime_limit <= 6000)) || { echo 'Split cohort into smaller sequential shards.' >&2; exit 2; }
(cd "$server/game" && exec timeout --signal=TERM --kill-after=45 "${runtime_limit}s" \
  java -XX:ActiveProcessorCount=2 -Xms256m -Xmx1000m \
  -Dretail.grow.focus="$focus" -Dretail.grow.isolated=true -Dretail.grow.geo="$geo_mode" -Dretail.grow.cohort="$cohort" \
  -cp "$work/classes:../libs/*" RetailGrowNatural "${coords[@]}" "$seconds" 1) > "$work/game.log" 2>&1 &
gs_pid=$!
outcome=0
wait "$gs_pid" || outcome=1
gs_pid=
{
  printf 'NAT_BUILD commit=%s zip_sha256=%s geodata=%s geodata_sha256=%s cohort=%s x1_D=yes\n' \
   "$expected_commit" "$(sha256sum "$archive" | cut -d ' ' -f1)" "$geo_mode" "$geo_digest" "$cohort"
  grep '^NAT ' "$work/game.log" || true
} > "$report"
python3 "$script_dir/summarize.py" < "$report" > "$report.json" || outcome=1
grep -Fq 'Registered on login as Server' "$work/game.log" || outcome=1
grep -Fq 'Shutdown persistence outcome: no reported error' "$work/game.log" || outcome=1
if grep -Fq 'Shutdown persistence outcome: NOT_CONFIRMED' "$work/game.log"; then outcome=1; fi
stop_pid "$ls_pid" || outcome=1
ls_pid=
if grep -E '\b(WARNING|SEVERE|ERROR)\b' "$work/login.log" "$work/game.log"; then outcome=1; fi
"${sql[@]}" -e "DROP DATABASE $schema; CREATE DATABASE $schema CHARACTER SET utf8mb4"
"${sql[@]}" "$schema" < "$work/pre.sql"
"${dump[@]}" > "$work/restored.sql"
cmp "$work/pre.sql" "$work/restored.sql"
printf 'NAT_DB_RESTORE exact=yes\n' >> "$report"
exit "$outcome"
