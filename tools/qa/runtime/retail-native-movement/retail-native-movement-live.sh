#!/usr/bin/env bash
# Native movement QA only. Fresh loopback SQL/LS/GS; no release or remote actions.
set -euo pipefail
umask 077
package=$(realpath "${1:?server ZIP}")
commit=${2:?exact package commit}
tile=$(realpath "${3:?approved 22_21.l2j}")
checkout=$(realpath "${4:?source checkout containing release preflight}")
report=$(realpath -m "${5:?new report directory outside temporary runtime}")
[[ "$commit" =~ ^[0-9a-f]{40}$ ]]
if [[ ${GITHUB_ACTIONS:-} == true ]]; then
  [[ ${RUNNER_OS:-} == Linux && -z ${MOVE115_MARIADB_BASEDIR:-} ]]
  backend=docker
else
  [[ ${MOVE115_LOCAL_ISOLATED:-} == true && -n ${MOVE115_MARIADB_BASEDIR:-} ]]
  backend=local
fi
readonly tile_hash=0cb853cd598383d674d089baf02debe7c6f5f7102438a704b08097183a5ae54b
[[ $(stat -c%s "$tile") == 8195692 ]]
printf '%s  %s\n' "$tile_hash" "$tile" | sha256sum --check
[[ ! -e "$report" ]]
mkdir -p "$report"
script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
readonly schema=l2dex_test_move115
readonly work=$(mktemp -d)
readonly server="$work/server"
readonly container="l2dex-move115-${RANDOM}-$$"
ls_pid= gs_pid= db_pid= launched=no
stop_pid() {
  local pid=$1
  [[ -n "$pid" ]] || return 0
  kill -TERM "$pid" 2>/dev/null || true
  for _ in {1..100}; do
    if ! kill -0 "$pid" 2>/dev/null; then wait "$pid" 2>/dev/null || true; return 0; fi
    sleep .2
  done
  kill -KILL "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
  return 1
}
clean() {
  local code=$?
  trap - EXIT
  stop_pid "$gs_pid" || code=1
  stop_pid "$ls_pid" || code=1
  if [[ "$launched" == yes ]]; then
    docker logs "$container" > "$report/mariadb.log" 2>&1 || true
    docker rm -fv "$container" >/dev/null 2>&1 || code=1
  fi
  stop_pid "$db_pid" || code=1
  for log in login.log game.log mariadb.log db-install.log; do
    if [[ -f "$work/$log" ]]; then cp "$work/$log" "$report/$log" || code=1; fi
  done
  printf 'runner_exit=%d\n' "$code" >> "$report/status.txt"
  rm -rf -- "$work"
  exit "$code"
}
trap clean EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
{
  printf 'source_commit=%s\ngeodata_sha256=%s\nmariadb_backend=%s\n' "$commit" "$tile_hash" "$backend"
  sha256sum "$package"
  java -version
  javac -version
} > "$report/provenance.txt" 2>&1
python3 - "$package" "$commit" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as z:
    expected=f"Source commit : {sys.argv[2]}"
    if expected not in z.read("VERSIONS.txt").decode("utf-8-sig").splitlines():
        raise SystemExit("Package source commit differs from run provenance")
PY
python3 "$checkout/tools/ci/check_windows_release.py" "$package"
unzip -q "$package" -d "$server"
install -D -m 0644 "$tile" "$server/game/data/geodata/22_21.l2j"
if [[ "$backend" == docker ]]; then
  docker run -d --rm --name "$container" --publish 127.0.0.1::3306 \
    -e MARIADB_ALLOW_EMPTY_ROOT_PASSWORD=1 -e MARIADB_ROOT_HOST=% \
    mariadb:11.8.9@sha256:e1d5495f445654134f226f55a41ce0da227116f6f27f283101f405c794d841fc >/dev/null
  launched=yes
  db_port=$(docker port "$container" 3306/tcp | sed -n 's/^127[.]0[.]0[.]1:\([0-9][0-9]*\)$/\1/p')
  [[ "$db_port" =~ ^[0-9]+$ ]]
  sql=(docker exec -i "$container" mariadb --protocol=tcp -h127.0.0.1 -uroot --skip-ssl -NB)
  dump=(docker exec "$container" mariadb-dump --protocol=tcp -h127.0.0.1 -uroot --skip-ssl --skip-comments --skip-dump-date --order-by-primary "$schema")
else
  p=$(realpath "$MOVE115_MARIADB_BASEDIR")
  export LD_LIBRARY_PATH="$p/lib/x86_64-linux-gnu"
  export PATH="$p/bin:$p/sbin:$PATH"
  db_port=$(python3 - <<'PY'
import socket
with socket.socket() as s:
    s.bind(("127.0.0.1",0))
    print(s.getsockname()[1])
PY
)
  mariadb-install-db --no-defaults --basedir="$p" --datadir="$work/db" --auth-root-authentication-method=normal \
    --skip-test-db --innodb-log-file-size=16M > "$work/db-install.log" 2>&1
  mariadbd --no-defaults --basedir="$p" --datadir="$work/db" --socket= --bind-address=127.0.0.1 \
    --port="$db_port" --pid-file="$work/db.pid" --log-error="$work/mariadb.log" --innodb-log-file-size=16M &
  db_pid=$!
  sql=(mariadb --no-defaults --protocol=tcp -h127.0.0.1 "-P$db_port" -uroot --skip-ssl -NB)
  dump=(mariadb-dump --no-defaults --protocol=tcp -h127.0.0.1 "-P$db_port" -uroot --skip-ssl --skip-comments --skip-dump-date --order-by-primary "$schema")
fi
ready=no
for _ in {1..90}; do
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
    for s in (a, b, c): s.bind(("127.0.0.1", 0))
    lp, gp, bridge = (s.getsockname()[1] for s in (a,b,c))
def update(relpath, values, dry=False):
    f = root / relpath
    s = f.read_text()
    for k, v in values.items():
        pattern = rf"(?m)^{k}[ \t]*=([^\n]*)$"
        if dry:
            assert [x.strip() for x in re.findall(pattern,s)] == [v], (relpath,k)
            continue
        s, n = re.subn(pattern, lambda _: f"{k} = {v}", s)
        if n != 1: raise SystemExit(f"Expected one field: {relpath} {k}")
    if not dry: f.write_text(s)
update("game/config/GeoEngine.ini", {"PathFinding":"2", "GeoDataPath":"./data/geodata/"}, True)
update("game/config/Rates.ini", {k:"1" for k in ("RateXp","RateSp","RateQuestReward","RateQuestRewardXP","RateQuestRewardSP","RateQuestRewardAdena")}, True)
update("game/config/Custom/ServerStage.ini", {"StartStage":"D"}, True)
update("game/config/Custom/Phantom.ini", {"Enabled":"False", "GrokApiKey":""}, True)
for app in ("login", "game"):
    update(f"{app}/config/Database.ini", dict(URL=f"jdbc:mysql://127.0.0.1:{db}/{schema}", Login="root", Password=""))
update("login/config/Server.ini", dict(LoginserverHostname="127.0.0.1", LoginserverPort=lp, LoginHostname="127.0.0.1", LoginPort=bridge))
update("game/config/Server.ini", dict(GameserverHostname="127.0.0.1", GameserverPort=gp, LoginHost="127.0.0.1", LoginPort=bridge))
update("game/config/Development.ini", dict(NoSpawns="True"))
PY
javac --release 27 -cp "$server/libs/*" -d "$work/classes" "$script_dir/RetailMove115.java"
(cd "$server/login" && exec java -XX:ActiveProcessorCount=2 -Xms96m -Xmx384m -jar ../libs/LoginServer.jar) > "$work/login.log" 2>&1 &
ls_pid=$!
for _ in {1..90}; do
  if grep -Fq 'Login client listener started' "$work/login.log"; then break; fi
  kill -0 "$ls_pid"
  sleep 1
done
grep -Fq 'Login client listener started' "$work/login.log"
(cd "$server/game" && exec timeout --signal=TERM --kill-after=20 180s java -XX:ActiveProcessorCount=2 -Xms200m -Xmx1000m \
  -Dl2dex.move115.isolated=true -cp "$work/classes:../libs/*" RetailMove115 ci) > "$work/game.log" 2>&1 &
gs_pid=$!
outcome=0
wait "$gs_pid" || outcome=1
gs_pid=
grep -a 'MOVE115 ' "$work/game.log" | tr -d '\007' > "$report/observations.txt" || outcome=1
python3 "$script_dir/verify_move115.py" "$report/observations.txt" > "$report/summary.json" || outcome=1
grep -Fq 'Registered on login as Server' "$work/game.log" || outcome=1
grep -Fq 'Shutdown persistence outcome: no reported error' "$work/game.log" || outcome=1
if grep -Fq 'Shutdown persistence outcome: NOT_CONFIRMED' "$work/game.log"; then outcome=1; fi
stop_pid "$ls_pid" || outcome=1
ls_pid=
if grep -E '\b(WARNING|SEVERE|ERROR)\b' "$work/login.log" "$work/game.log" > "$report/application-diagnostics.txt"; then outcome=1; fi
"${sql[@]}" -e "DROP DATABASE $schema; CREATE DATABASE $schema CHARACTER SET utf8mb4"
"${sql[@]}" "$schema" < "$work/pre.sql"
"${dump[@]}" > "$work/restored.sql"
cmp "$work/pre.sql" "$work/restored.sql"
(cd "$work" && sha256sum pre.sql restored.sql) > "$report/db-restoration.sha256"
printf 'db_restored_exact=yes\n' > "$report/status.txt"
cat "$report/summary.json"
exit "$outcome"
