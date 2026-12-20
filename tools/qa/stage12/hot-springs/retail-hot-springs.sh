#!/usr/bin/env bash
# Boot a disposable, loopback-only server pair for native Hot Springs diseases and drowning QA.
set -euo pipefail
umask 077
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_OS:-} == Linux ]]
archive=$(realpath "${1:?pass preflight-verified server ZIP}")
expected_commit=${2:?pass expected ZIP source commit}
source_repo=$(realpath "${3:?pass source checkout}")
report=$(realpath -m "${4:?pass output file}")
[[ "$expected_commit" =~ ^[0-9a-f]{40}$ ]]
cap_mode=${6:-guard}
[[ "$cap_mode" == guard || "$cap_mode" == baseline ]]
expect_no_refresh=false
if [[ "$cap_mode" == guard ]]; then expect_no_refresh=true; fi
git -C "$source_repo" cat-file -e "$expected_commit^{commit}"
[[ "$(git -C "$source_repo" rev-parse HEAD)" == "$expected_commit" ]]
geo_tile=$(realpath "${5:?pass the project-pinned tile 24_14.l2j}")
geo_sha=5568b18ba8c089d62b151adeca1916bcb9b417eb2c3bf11c76efcbc382f8b87d
[[ "$(sha256sum "$geo_tile" | cut -d ' ' -f1)" == "$geo_sha" ]]
script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
readonly schema=l2dex_test_retail_hot_springs
work=$(mktemp -d)
container="l2dex-retail-hot-springs-$RANDOM-$$"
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
redact() { sed -E 's/192[.]0[.]2[.][0-9]{1,3}/[fixture-peer]/g; s/2001:db8:[0-9a-fA-F:]*/[fixture-peer]/g; s/127[.]0[.]0[.]1/[loopback]/g'; }
clean() {
  code=$?
  trap - EXIT
  stop_pid "$gs_pid" || code=1
  stop_pid "$ls_pid" || code=1
  if [[ "$launched" == yes ]]; then docker rm -fv "$container" >/dev/null 2>&1 || code=1; fi
  for name in game login; do
    if [[ -f "$work/$name.log" ]]; then redact < "$work/$name.log" > "$report.$name.log" || code=1; fi
  done
  if (( code != 0 )); then
    for log in "$work"/login.log "$work"/game.log; do
      if [[ -f "$log" ]]; then tail -45 "$log" | redact >&2; fi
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
find "$server/libs" -maxdepth 1 -name '*-sources.jar' -delete
mkdir -p "$server/game/data/geodata"
cp -- "$geo_tile" "$server/game/data/geodata/24_14.l2j"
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
root, db, schema = Path(sys.argv[1]), *sys.argv[2:]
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
expect("game/config/General.ini", {"GridsAlwaysOn":"False", "AllowWater":"True"})
expect("game/config/Development.ini", {"NoSpawns":"False"})
for app in ("login", "game"):
    patch(f"{app}/config/Database.ini", dict(URL=f"jdbc:mysql://127.0.0.1:{db}/{schema}", Login="root", Password=""))
patch("login/config/Server.ini", dict(LoginserverHostname="127.0.0.1", LoginserverPort=lp, LoginHostname="127.0.0.1", LoginPort=bridge))
patch("game/config/Server.ini", dict(GameserverHostname="127.0.0.1", GameserverPort=gp, LoginHost="127.0.0.1", LoginPort=bridge))
patch("game/config/Development.ini", dict(NoSpawns="True"))
(root / "game/config/ipconfig.xml").write_text(
    '<gameserver address="127.0.0.1" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" '
    'xsi:noNamespaceSchemaLocation="../data/xsd/ipconfig.xsd"><define subnet="127.0.0.0/8" '
    'address="127.0.0.1" /></gameserver>' + chr(10), encoding="utf-8")


PY
wait_log() {
  local pid=$1 log=$2 text=$3
  for _ in $(seq 1 180); do
    if grep -Fq "$text" "$log"; then return 0; fi
    if grep -Fq 'RETAIL_HOT_FIXTURE_ERROR' "$log"; then return 1; fi
    kill -0 "$pid" || return 1
    sleep 1
  done
  return 1
}
javac --release 27 -cp "$server/libs/*" -d "$work/classes" "$script_dir/RetailHotSpringsLive.java"
(cd "$server/login" && exec java -XX:ActiveProcessorCount=2 -Xms128m -Xmx384m -jar ../libs/LoginServer.jar) > "$work/login.log" 2>&1 &
ls_pid=$!
wait_log "$ls_pid" "$work/login.log" 'Login client listener started'
(cd "$server/game" && exec timeout --signal=TERM --kill-after=45 325s \
  java -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xms128m -Xmx720m -Dretail.hot.isolated=true -Dretail.hot.expectNoRefresh="$expect_no_refresh" \
  -cp "$work/classes:../libs/*" RetailHotSpringsLive) > "$work/game.log" 2>&1 &
gs_pid=$!
outcome=0
wait "$gs_pid" || outcome=1
gs_pid=
{
  printf 'RETAIL_HOT_BUILD commit=%s zip_sha256=%s fixture_sha256=%s geo_sha256=%s x1_D=yes\n' \
   "$expected_commit" "$(sha256sum "$archive" | cut -d ' ' -f1)" \
   "$(sha256sum "$script_dir/RetailHotSpringsLive.java" | cut -d ' ' -f1)" "$geo_sha"
  tr -d '\007' < "$work/game.log" | grep -aE '^RETAIL_HOT_' | redact || true
} > "$report"
grep -Fxq 'RETAIL_HOT_COMPLETE' "$work/game.log" || outcome=1
if [[ "$cap_mode" == guard ]]; then
  grep -Fq 'RETAIL_HOT_CAP_GUARD_PASS' "$work/game.log" || outcome=1
else
  grep -Fq 'RETAIL_HOT_CAP_REFRESH' "$work/game.log" || outcome=1
fi
grep -Fq 'Registered on login as Server' "$work/game.log" || outcome=1
grep -Fq 'Shutdown persistence outcome: no reported error' "$work/game.log" || outcome=1
if grep -Fq 'Shutdown persistence outcome: NOT_CONFIRMED' "$work/game.log"; then outcome=1; fi
stop_pid "$ls_pid" || outcome=1
ls_pid=
if grep -qaE '\b(WARNING|SEVERE|ERROR)\b' "$work/login.log" "$work/game.log"; then
  grep -aE '\b(WARNING|SEVERE|ERROR)\b' "$work/login.log" "$work/game.log" | redact >&2
  outcome=1
fi
"${sql[@]}" -e "DROP DATABASE $schema; CREATE DATABASE $schema CHARACTER SET utf8mb4"
"${sql[@]}" "$schema" < "$work/pre.sql"
"${dump[@]}" > "$work/restored.sql"
cmp "$work/pre.sql" "$work/restored.sql"
printf 'RETAIL_HOT_DB_RESTORE exact=yes\n' >> "$report"
exit "$outcome"
