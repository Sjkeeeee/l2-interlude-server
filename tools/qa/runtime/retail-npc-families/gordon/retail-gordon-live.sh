#!/usr/bin/env bash
# Boot a disposable, loopback-only server pair for the native Gordon patrol and stock D control.
set -euo pipefail
umask 077
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_OS:-} == Linux ]]
archive=$(realpath "${1:?pass preflight-verified server ZIP}")
expected_commit=${2:?pass expected ZIP source commit}
source_repo=$(realpath "${3:?pass source checkout}")
mode=${RETAIL_GORDON_MODE:-stock}
[[ "$mode" == stock || "$mode" == opened || "$mode" == promote ]]
runtime_limit=420
report=$(realpath -m "${4:?pass output file}")
[[ "$expected_commit" =~ ^[0-9a-f]{40}$ ]]
git -C "$source_repo" cat-file -e "$expected_commit^{commit}"
script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
readonly schema=l2dex_test_retail_gordon
work=$(mktemp -d)
container="l2dex-retail-gordon-$RANDOM-$$"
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
tile="$server/game/data/geodata/24_16.l2j"
mkdir -p "$(dirname "$tile")"
curl --fail --location --retry 3 --max-time 120 'https://raw.githubusercontent.com/Zyno/L2J_Geodata_Hi5/2e1fd8d8c0e2db4d4a7d81786aa97d1c717198ea/geodata/24_16.l2j' -o "$tile"
test "$(stat -c%s "$tile")" = 8777826
printf '%s  %s\n' '1cff7ceab2bb5fdedd78ba39e67ec9e0ecb8d51696577ca4e65ceba01e2f6793' "$tile" | sha256sum --check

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

python3 - "$server" "$db_port" "$schema" "$mode" <<'PY'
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
expect("game/config/Development.ini", dict(NoSpawns="False"))
if sys.argv[4] == "opened":
    stage_file = root / "game/config/Custom/ServerStage.ini"
    data = stage_file.read_text()
    if "29095" in re.search(r"(?m)^BossStages[ \t]*=[ \t]*([^\n]*)$", data).group(1).split(","):
        raise SystemExit("fixture boss already restricted")
    data, count = re.subn(r"(?m)^BossStages[ \t]*=[ \t]*([^\n]*)$", lambda m: "BossStages = D:29095;" + m.group(1), data)
    if count != 1:
        raise SystemExit("exactly one BossStages declaration required")
    stage_file.write_text(data)
elif sys.argv[4] == "promote":
    stage_file = root / "game/config/Custom/ServerStage.ini"
    data = stage_file.read_text()
    match = re.search(r"(?m)^BossStages[ \t]*=([^\r\n]*)$", data)
    if not match or ";S:" not in match.group(1) or "29095" in match.group(1):
        raise SystemExit("fixture requires stock Gordon with a final S list")
    stage_file.write_text(data[:match.end()] + ",29095" + data[match.end():])

PY
wait_log() {
  local pid=$1 log=$2 text=$3
  for _ in $(seq 1 180); do
    if grep -Fq "$text" "$log"; then return 0; fi
    if grep -Fq 'GORDON_ERROR' "$log"; then return 1; fi
    kill -0 "$pid" || return 1
    sleep 1
  done
  return 1
}
javac --release 27 -cp "$server/libs/*" -d "$work/classes" \
  "$script_dir/RetailGordonLive.java"
(cd "$server/login" && exec java -XX:ActiveProcessorCount=2 -Xms128m -Xmx384m -jar ../libs/LoginServer.jar) > "$work/login.log" 2>&1 &
ls_pid=$!
wait_log "$ls_pid" "$work/login.log" 'Login client listener started'
(cd "$server/game" && exec timeout --signal=TERM --kill-after=45 "${runtime_limit}s" \
  java -XX:ActiveProcessorCount=2 -Xms256m -Xmx1500m \
  -Dretail.gordon.isolated=true -cp "$work/classes:../libs/*" RetailGordonLive "$mode") > "$work/game.log" 2>&1 &
gs_pid=$!
outcome=0
wait "$gs_pid" || outcome=1
gs_pid=
{
  printf 'RETAIL_GORDON_BUILD commit=%s zip_sha256=%s geodata=24_16 x1_D=yes no_spawns=false mode=%s shell_guard_seconds=%s\n' \
   "$expected_commit" "$(sha256sum "$archive" | cut -d ' ' -f1)" "$mode" "$runtime_limit"
  grep -E '^GORDON_' "$work/game.log" || true
} > "$report"
# A successfully executed observation with no natural clock edge is not a passing acceptance case.
grep -Eq '^GORDON_PASS( |$)' "$work/game.log" || outcome=1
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
printf 'RETAIL_GORDON_DB_RESTORE exact=yes\n' >> "$report"
exit "$outcome"
