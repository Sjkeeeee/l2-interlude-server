#!/usr/bin/env bash
# Boot a disposable, loopback-only server pair for isolated NPC clan aggro, support and leash QA.
set -euo pipefail
umask 077
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_OS:-} == Linux ]]
archive=$(realpath "${1:?pass preflight-verified server ZIP}")
expected_commit=${2:?pass expected ZIP source commit}
source_repo=$(realpath "${3:?pass source checkout}")
mode=${RETAIL113_MODE:-support}
profile=${RETAIL113_PROFILE:-candidate}
optin=${RETAIL113_LEASH_OPTIN:-false}
[[ "$mode" == support || "$mode" == assist || "$mode" == leash ]]
[[ "$profile" == baseline || "$profile" == candidate ]]
[[ "$optin" == false || ("$optin" == true && "$mode" == leash) ]]
case "$mode" in
  support) coords=(189500 -83850 -5850) ;;
  assist) coords=(70400 100300 -3514) ;;
  leash) coords=(-13435 121541 -2966) ;;
esac
expect_haste=false
if [[ "$profile" == candidate && "$mode" == support ]]; then expect_haste=true; fi
report=$(realpath -m "${4:?pass output file}")
[[ "$expected_commit" =~ ^[0-9a-f]{40}$ ]]
git -C "$source_repo" cat-file -e "$expected_commit^{commit}"
[[ "$(git -C "$source_repo" rev-parse HEAD)" == "$expected_commit" ]]
script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
readonly schema=l2dex_test_retail_clan_assist
work=$(mktemp -d)
container="l2dex-retail-clan-assist-$RANDOM-$$"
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
  for name in game login; do
    if [[ -f "$work/$name.log" ]]; then cp -- "$work/$name.log" "$report.$name.log" || code=1; fi
  done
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
geo=false
geo_digest=not-used
if [[ -n ${RETAIL113_GEO_FILE:-} ]]; then
  [[ ${RETAIL113_GEO_TILE:-} =~ ^[0-9]{2}_[0-9]{2}$ && ${RETAIL113_GEO_SHA:-} =~ ^[0-9a-f]{64}$ ]]
  geo_digest=$(sha256sum "$RETAIL113_GEO_FILE" | cut -d ' ' -f1)
  [[ "$geo_digest" == "$RETAIL113_GEO_SHA" ]]
  mkdir -p "$server/game/data/geodata"
  cp -- "$RETAIL113_GEO_FILE" "$server/game/data/geodata/$RETAIL113_GEO_TILE.l2j"
  geo=true
fi
[[ "$optin" == false || "$geo" == true ]]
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

python3 - "$server" "$db_port" "$schema" "$optin" <<'PY'
from pathlib import Path
import re, socket, sys
root, db, schema, optin = Path(sys.argv[1]), *sys.argv[2:]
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
expect("game/config/NPC.ini", {"AggroDistanceCheckEnabled":"False"})
if optin == "true":
    patch("game/config/NPC.ini", dict(AggroDistanceCheckEnabled="True"))
PY
wait_log() {
  local pid=$1 log=$2 text=$3
  for _ in $(seq 1 180); do
    if grep -Fq "$text" "$log"; then return 0; fi
    if grep -Fq 'RETAIL_ALLY_FIXTURE_ERROR' "$log"; then return 1; fi
    kill -0 "$pid" || return 1
    sleep 1
  done
  return 1
}
javac --release 27 -cp "$server/libs/*" -d "$work/classes" "$script_dir/RetailAllyAssist.java"
(cd "$server/login" && exec java -XX:ActiveProcessorCount=2 -Xms128m -Xmx384m -jar ../libs/LoginServer.jar) > "$work/login.log" 2>&1 &
ls_pid=$!
wait_log "$ls_pid" "$work/login.log" 'Login client listener started'
(cd "$server/game" && exec timeout --signal=TERM --kill-after=45 200s \
  java -XX:ActiveProcessorCount=2 -Xms128m -Xmx960m -Dretail.fixture.isolated=true \
  -Dfixture.geo.required="$geo" -Dfixture.expectHasteAlly="$expect_haste" \
  -cp "$work/classes:../libs/*" RetailAllyAssist "$mode" "${coords[@]}") > "$work/game.log" 2>&1 &
gs_pid=$!
outcome=0
wait "$gs_pid" || outcome=1
gs_pid=
{
  printf 'RETAIL_ALLY_BUILD commit=%s zip_sha256=%s fixture_sha256=%s geodata=%s x1_D=yes mode=%s profile=%s leash_optin=%s\n' \
   "$expected_commit" "$(sha256sum "$archive" | cut -d ' ' -f1)" \
   "$(sha256sum "$script_dir/RetailAllyAssist.java" | cut -d ' ' -f1)" "$geo_digest" "$mode" "$profile" "$optin"
  grep -aE 'QA |GeoEngine: Loaded|Registered on login as Server|Shutdown persistence outcome:' "$work/game.log" || true
} > "$report"
grep -Fq "QA FIXTURE_COMPLETE mode=$mode" "$work/game.log" || outcome=1
grep -Fq 'Registered on login as Server' "$work/game.log" || outcome=1
grep -Fq 'Shutdown persistence outcome: no reported error' "$work/game.log" || outcome=1
if grep -Fq 'Shutdown persistence outcome: NOT_CONFIRMED' "$work/game.log"; then outcome=1; fi
stop_pid "$ls_pid" || outcome=1
ls_pid=
if grep -aE '\b(WARNING|SEVERE|ERROR)\b' "$work/login.log" "$work/game.log"; then outcome=1; fi
"${sql[@]}" -e "DROP DATABASE $schema; CREATE DATABASE $schema CHARACTER SET utf8mb4"
"${sql[@]}" "$schema" < "$work/pre.sql"
"${dump[@]}" > "$work/restored.sql"
cmp "$work/pre.sql" "$work/restored.sql"
printf 'RETAIL_ALLY_DB_RESTORE exact=yes\n' >> "$report"
exit "$outcome"
